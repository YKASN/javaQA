import time
from threading import Event, Lock
from concurrent.futures import ThreadPoolExecutor
import pytest
from retrieval.gpu_stage_scheduler import GPUStages


def test_embedding_and_rerank_overlap_is_default(monkeypatch):
    from retrieval.gpu_stage_scheduler import scheduling_enabled
    monkeypatch.delenv('GPU_STAGE_SCHEDULING_ENABLED',raising=False)
    monkeypatch.setenv('QUERY_EMBEDDING_BATCH_ENABLED','true')
    monkeypatch.setenv('LOCAL_EMBEDDING_DEVICE','cuda:0')
    monkeypatch.setenv('RERANK_DEVICE','cuda:0')
    assert not scheduling_enabled()
    monkeypatch.setenv('GPU_STAGE_SCHEDULING_ENABLED','true')
    assert scheduling_enabled()

def wait_for(condition):
    until=time.monotonic()+2
    while time.monotonic()<until and not condition():time.sleep(.002)
    assert condition()

def test_eight_reranks_then_embedding_phase_blocks_new_reranks():
    s=GPUStages(8)
    for _ in range(8):assert s.try_rerank()
    assert not s.try_rerank()
    entered=Event();release=Event()
    def encoding():
        with s.embedding(time.monotonic()+2):entered.set();assert release.wait(2)
    with ThreadPoolExecutor(max_workers=1) as p:
        f=p.submit(encoding)
        wait_for(lambda:s.snapshot()['embedding_waiting']==1)
        assert not entered.is_set()
        for _ in range(8):s.release_rerank()
        assert entered.wait(1) and not s.try_rerank()
        release.set();f.result(2)
    assert s.try_rerank();s.release_rerank()
    assert s.snapshot()==dict(rerank_active=0,embedding_active=False,embedding_waiting=0,rerank_waiting=0,rerank_quota=0)

def test_expired_encoder_wait_releases_pending_writer_and_notifies_outside_lock():
    s=GPUStages();notified=[]
    s.set_notifier(lambda:notified.append(s.snapshot()))
    assert s.try_rerank()
    with pytest.raises(TimeoutError):
        with s.embedding(time.monotonic()+.01):pytest.fail('active rerank must block encoder')
    assert s.snapshot()['embedding_waiting']==0 and s.can_rerank()
    s.release_rerank();assert notified

def test_model_wait_keeps_gpu_and_model_free_and_refreshes_checks(monkeypatch):
    import retrieval.reranker as r
    from types import SimpleNamespace
    s=GPUStages();s.set_notifier(r._notify_gpu_stage_available)
    monkeypatch.setattr(r,'GPU_STAGES',s);monkeypatch.setattr(r,'scheduling_enabled',lambda:True)
    monkeypatch.setattr(r,'_INFERENCE_LOCK',Lock())
    monkeypatch.setattr(r,'_load_model',lambda *a:SimpleNamespace())
    first=Event();blocked=Event();checks=[]
    original_count=r.count
    def counted(name,amount=1):
        if name=='reranker.gpu_phase_blocked':blocked.set()
        original_count(name,amount)
    monkeypatch.setattr(r,'count',counted)
    def check(rows):
        assert not r._INFERENCE_LOCK.locked();checks.append(1);first.set()
    def work():
        with r.model_lease(check,[],1):
            assert s.snapshot()['rerank_active']==1
            raise ValueError('controlled')
    with ThreadPoolExecutor(max_workers=1) as p:
        with s.embedding(time.monotonic()+2):
            f=p.submit(work);assert first.wait(1) and blocked.wait(1)
            assert not r._INFERENCE_LOCK.locked() and not f.done()
        with pytest.raises(ValueError,match='controlled'):f.result(2)
    assert len(checks)>=2 and not r._INFERENCE_LOCK.locked()
    assert s.snapshot()['rerank_active']==0


def test_queued_encoder_cannot_take_reserved_rerank_turn():
    s=GPUStages();s.register_reader()
    entered=Event();release=Event()
    def next_encoder():
        with s.embedding(time.monotonic()+2):entered.set();assert release.wait(2)
    with ThreadPoolExecutor(max_workers=1) as p:
        with s.embedding(time.monotonic()+2):pass
        f=p.submit(next_encoder)
        wait_for(lambda:s.snapshot()['embedding_waiting']==1)
        assert not entered.is_set() and s.try_rerank()
        s.reader_started();s.release_rerank()
        assert entered.wait(1);release.set();f.result(2)
    assert s.snapshot()['rerank_waiting']==s.snapshot()['rerank_quota']==0

def test_cancelled_reserved_reader_does_not_block_next_encoder():
    s=GPUStages();s.register_reader()
    with s.embedding(time.monotonic()+1):pass
    with ThreadPoolExecutor(max_workers=1) as p:
        f=p.submit(lambda:acquire_encoder(s))
        wait_for(lambda:s.snapshot()['embedding_waiting']==1)
        s.cancel_reader();assert f.result(1)=='encoded'

def acquire_encoder(s):
    with s.embedding(time.monotonic()+2):return 'encoded'
