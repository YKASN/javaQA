import threading
import time
from concurrent.futures import ThreadPoolExecutor
from types import SimpleNamespace
import pytest
import retrieval.reranker as rank


@pytest.mark.parametrize('size',[2,8])
def test_independent_model_leases_bound_parallelism_and_release_on_failure(monkeypatch,size):
    monkeypatch.setenv('RERANK_ENABLED','true');monkeypatch.setenv('RERANK_CONCURRENCY',str(size))
    monkeypatch.setenv('RERANK_DEVICE','test')
    rank._pool.cache_clear();rank._POOLS.clear()
    state=dict(active=0,peak=0);lock=threading.Lock()
    models=[]
    def load(*args):
        local=threading.Lock()
        def predict(pairs,**kwargs):
            assert local.acquire(blocking=False),'A replica was reused concurrently'
            with lock:state['active']+=1;state['peak']=max(state['peak'],state['active'])
            try:
                time.sleep(.025)
                if pairs[0][0]=='fail':raise RuntimeError('controlled failure')
                return [1.]
            finally:
                with lock:state['active']-=1
                local.release()
        model=SimpleNamespace(tokenizer=lambda *a,**k:{'input_ids':[1]},predict=predict,_javaqa_fingerprint='a'*64)
        models.append(model);return model
    # Production uses an lru-cached model loader, including identity lookup.
    from functools import lru_cache
    monkeypatch.setattr(rank,'_load_model',lru_cache(None)(load))
    with ThreadPoolExecutor(max_workers=8) as workers:
        results=list(workers.map(lambda q:rank.rerank(q,[dict(doc_id='one',chunk_text='Fact',score=1)],1),['fail']+['Question']*15))
    assert state==dict(active=0,peak=size)
    assert results[0][0]['rerank_status']=='degraded'
    assert all(r[0]['rerank_status']=='completed' for r in results[1:])
    assert len(models)==size
    rank._pool.cache_clear();rank._POOLS.clear()


@pytest.mark.parametrize('size',[1,2,8])
def test_source_preparation_never_holds_a_model_and_failures_return_it(monkeypatch,size):
    from runtime_support.performance import CURRENT, Observation
    monkeypatch.setenv('RERANK_DEVICE','test')
    monkeypatch.setattr(rank,'_INFERENCE_LOCK',threading.Lock())
    rank._pool.cache_clear();rank._POOLS.clear()
    models=[SimpleNamespace(_javaqa_fingerprint='same') for _ in range(size)]
    monkeypatch.setattr(rank,'_load_model',lambda path,device,replica=0:models[replica])
    available=rank._pool(str(rank.model_path()),'test',size) if size>1 else None
    checks=[]
    def check(rows):
        assert not rank._INFERENCE_LOCK.locked()
        if available is not None:assert available.qsize()==size
        checks.append(1)
    observation=Observation();token=CURRENT.set(observation)
    try:
        with pytest.raises(RuntimeError,match='controlled'):
            with rank.model_lease(check,[{'doc_id':'one'}],size):
                if size==1:assert rank._INFERENCE_LOCK.locked()
                else:assert available.qsize()==size-1
                raise RuntimeError('controlled inference failure')
    finally:
        CURRENT.reset(token)
    assert checks==[1] and not rank._INFERENCE_LOCK.locked()
    if available is not None:assert available.qsize()==size
    spans=observation.snapshot()['spans']
    prep=next(s for s in spans if s['name']=='reranker.source_prepare')
    held=next(s for s in spans if s['name']=='reranker.lease_hold')
    assert prep['start_ms']+prep['duration_ms'] <= held['start_ms']+.01
    rank._pool.cache_clear();rank._POOLS.clear()


def test_slow_source_preparation_allows_another_request_to_use_single_model(monkeypatch):
    monkeypatch.setenv('RERANK_DEVICE','test')
    monkeypatch.setattr(rank,'_INFERENCE_LOCK',threading.Lock())
    model=SimpleNamespace()
    monkeypatch.setattr(rank,'_load_model',lambda *args:model)
    preparing=threading.Event();finish_preparing=threading.Event()
    def slow_check(rows):
        preparing.set()
        if not finish_preparing.wait(2):raise RuntimeError('controlled preparation deadline')
    def first():
        with rank.model_lease(slow_check,[{'doc_id':'slow'}],1):return 'first'
    with ThreadPoolExecutor(max_workers=1) as workers:
        pending=workers.submit(first)
        try:
            assert preparing.wait(2)
            # Source I/O in the first request must not reserve the machine.
            with rank.model_lease(None,[{'doc_id':'ready'}],1) as borrowed:
                assert borrowed is model
            assert not pending.done()
        finally:finish_preparing.set()
        assert pending.result(timeout=2)=='first'
    assert not rank._INFERENCE_LOCK.locked()



def test_wait_deadline_exits_without_borrowing_model(monkeypatch):
    monkeypatch.setattr(rank, '_INFERENCE_LOCK', threading.Lock())
    monkeypatch.setattr(rank, '_load_model', lambda *args: SimpleNamespace())
    rank._INFERENCE_LOCK.acquire()
    token=rank.RERANK_DEADLINE.set(time.monotonic()+.02)
    try:
        with pytest.raises(rank.RerankDeadlineExceeded):
            with rank.model_lease(None, [], 1):pytest.fail('Expired waiter borrowed model')
        assert rank._INFERENCE_LOCK.locked()
    finally:
        rank.RERANK_DEADLINE.reset(token);rank._INFERENCE_LOCK.release()


@pytest.mark.parametrize('size',['0','9'])
def test_model_pool_rejects_out_of_range_concurrency(monkeypatch,size):
    monkeypatch.setenv('RERANK_CONCURRENCY',size)
    with pytest.raises(ValueError,match='invalid_reranker_concurrency'):
        rank.concurrency()
