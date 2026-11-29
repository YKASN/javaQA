import time
from concurrent.futures import ThreadPoolExecutor
from threading import Lock
import pytest
from retrieval import embedding_runtime as e
from retrieval.reranker import RERANK_DEADLINE, RerankDeadlineExceeded

def test_query_embedding_is_bounded_and_exception_releases(monkeypatch):
    monkeypatch.setenv('QUERY_EMBEDDING_CONCURRENCY','2');e._gate.cache_clear()
    state={'active':0,'peak':0};lock=Lock()
    def fake(q):
        with lock:state['active']+=1;state['peak']=max(state['peak'],state['active'])
        try:
            time.sleep(.01)
            if q==['fail']:raise ValueError('controlled')
            return [[1.,2.]]
        finally:
            with lock:state['active']-=1
    monkeypatch.setattr('pipeline.indexing.embedder.embed_texts',fake)
    def call(i):
        try:return e.embed_query('fail' if i==0 else 'question')
        except ValueError:return None
    with ThreadPoolExecutor(max_workers=8) as pool:r=list(pool.map(call,range(16)))
    assert state=={'active':0,'peak':2} and r[0] is None
    assert e.embed_query('again')==[1.,2.]
    e._gate.cache_clear()

def test_waiting_embedding_deadline_prevents_new_compute(monkeypatch):
    monkeypatch.setenv('QUERY_EMBEDDING_CONCURRENCY','1');e._gate.cache_clear()
    gate=e._gate(1);gate.acquire()
    monkeypatch.setattr('pipeline.indexing.embedder.embed_texts',lambda q:pytest.fail('expired work must not start'))
    token=RERANK_DEADLINE.set(time.monotonic()+.02)
    try:
        with pytest.raises(RerankDeadlineExceeded):e.embed_query('question')
    finally:RERANK_DEADLINE.reset(token);gate.release();e._gate.cache_clear()
