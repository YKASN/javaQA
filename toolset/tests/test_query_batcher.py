import time
from threading import Event
from contextvars import ContextVar
from concurrent.futures import CancelledError
import pytest
from retrieval.query_batcher import QueryBatcher, EmbeddingCapacityExhausted, EmbeddingDeadlineExceeded

def test_microbatch_routes_only_own_vector_and_keeps_actor_out_of_worker():
    actor=ContextVar('test_batch_actor',default=None);seen=[]
    def encode(qs):
        seen.append((list(qs),actor.get()))
        return [[float(len(q))] for q in qs]
    token=actor.set('employee-a');b=QueryBatcher(encode,max_batch=8,wait_ms=20,max_pending=8)
    try:
        a=b.submit('one');other=b.submit('second');cancelled=b.submit('cancelled')
        assert cancelled.cancel()
        x=a.result(1);y=other.result(1)
        assert x.vector==[3.] and y.vector==[6.]
        assert x.batch_id==y.batch_id and x.size==y.size==2
        assert seen==[(['one','second'],None)] and actor.get()=='employee-a'
        with pytest.raises(CancelledError):cancelled.result()
    finally:b.close();actor.reset(token)

def test_full_queue_rejects_and_failure_does_not_leak_capacity():
    entered=Event();release=Event();calls=[]
    def encode(qs):
        calls.extend(qs)
        if qs==['block']:
            entered.set();assert release.wait(2)
        if qs==['fail']:raise ValueError('controlled')
        return [[float(len(q))] for q in qs]
    b=QueryBatcher(encode,max_batch=1,wait_ms=0,max_pending=2)
    try:
        first=b.submit('block');assert entered.wait(1)
        second=b.submit('fail');third=b.submit('third')
        with pytest.raises(EmbeddingCapacityExhausted):b.submit('excess')
        release.set();assert first.result(2).vector==[5.]
        with pytest.raises(ValueError,match='controlled'):second.result(2)
        assert third.result(2).vector==[5.]
        assert b.submit('recovered').result(2).vector==[9.]
    finally:release.set();b.close()

def test_expired_and_cancelled_jobs_never_start_encoding():
    entered=Event();release=Event();calls=[]
    def encode(qs):
        calls.extend(qs);entered.set();assert release.wait(2)
        return [[1.] for _ in qs]
    b=QueryBatcher(encode,max_batch=1,wait_ms=0,max_pending=3)
    try:
        first=b.submit('running');assert entered.wait(1)
        expired=b.submit('expired',time.monotonic()+.02)
        cancelled=b.submit('cancelled');assert cancelled.cancel()
        time.sleep(.03);release.set();first.result(2)
        with pytest.raises(EmbeddingDeadlineExceeded):expired.result(2)
        b.queue.join();assert calls==['running']
        with pytest.raises(EmbeddingDeadlineExceeded):b.submit('already-expired',time.monotonic()-1)
    finally:release.set();b.close()

def test_bad_batch_output_fails_all_own_futures_and_next_batch_recovers():
    state={'bad':True}
    def encode(qs):
        if state['bad']:return []
        return [[2.] for _ in qs]
    b=QueryBatcher(encode,max_batch=8,wait_ms=20,max_pending=8)
    try:
        jobs=[b.submit('q') for _ in range(3)]
        for f in jobs:
            with pytest.raises(ValueError,match='invalid_query_embedding_batch'):f.result(2)
        state['bad']=False;assert b.submit('q').result(2).vector==[2.]
    finally:b.close()
    with pytest.raises(RuntimeError,match='stopped'):b.submit('closed')

@pytest.mark.parametrize('kwargs',[{'max_batch':0},{'max_batch':65},{'wait_ms':-1},{'wait_ms':float('nan')},{'max_pending':0}])
def test_invalid_configuration_is_visible(kwargs):
    with pytest.raises(ValueError,match='invalid_query_batch_configuration'):QueryBatcher(lambda q:[],**kwargs)


def test_parallel_workers_overlap_and_share_one_bounded_queue():
    from threading import Barrier, Lock
    barrier=Barrier(4);release=Event();lock=Lock();seen=[]
    actor=ContextVar('parallel_actor',default=None)
    def factory():
        def encode(qs):
            with lock:seen.append((qs[0],actor.get()))
            barrier.wait(timeout=2)
            assert release.wait(2)
            return [[float(q)] for q in qs]
        return encode
    token=actor.set('private-actor')
    b=QueryBatcher(encoder_factory=factory,workers=4,max_batch=1,wait_ms=0,max_pending=2)
    jobs=[]
    try:
        # Submit gradually so each worker removes its job before testing queue capacity.
        for i in range(4):
            jobs.append(b.submit(str(i)))
            until=time.monotonic()+1
            while len(seen)<i+1 and time.monotonic()<until:time.sleep(.001)
            assert len(seen)==i+1
        queued=b.submit('4');cancelled=b.submit('5');assert cancelled.cancel()
        with pytest.raises(EmbeddingCapacityExhausted):b.submit('6')
        release.set()
        results=[f.result(2) for f in jobs]
        assert [r.vector for r in results]==[[0.],[1.],[2.],[3.]]
        assert len({r.batch_id for r in results})==4
        assert all(value is None for _,value in seen[:4])
        # Remaining job intentionally enters a new barrier round; release it as a controlled error.
        barrier.abort()
        with pytest.raises(Exception):queued.result(2)
    finally:
        release.set();barrier.abort();b.close();actor.reset(token)
    assert not any(t.is_alive() for t in b.threads)


def test_parallel_worker_failure_does_not_stop_other_workers():
    from threading import Barrier
    barrier=Barrier(2)
    def factory():
        def encode(qs):
            barrier.wait(timeout=2)
            if qs==['fail']:raise ValueError('controlled')
            return [[2.] for _ in qs]
        return encode
    b=QueryBatcher(encoder_factory=factory,workers=2,max_batch=1,wait_ms=0)
    try:
        failed=b.submit('fail');ok=b.submit('ok')
        with pytest.raises(ValueError,match='controlled'):failed.result(2)
        assert ok.result(2).vector==[2.]
    finally:b.close()


def test_hybrid_retrieval_does_not_hide_embedding_overload_as_keyword_fallback(monkeypatch,tmp_path):
    from tool_layer.search_tool import SearchTool
    tool=SearchTool(documents_dir=str(tmp_path))
    def overloaded(*a,**k):raise EmbeddingCapacityExhausted('embedding_capacity_exhausted')
    monkeypatch.setattr(tool,'_vector_search',overloaded)
    monkeypatch.setattr(tool,'_bm25_search',lambda *a,**k:pytest.fail('capacity must not silently change retrieval mode'))
    with pytest.raises(EmbeddingCapacityExhausted):tool._search_uncached('question',5,'hybrid',{'doc_ids':['doc']})
