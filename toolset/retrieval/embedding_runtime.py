"""Bound CPU query embedding separately from the full retrieval worker budget."""
import os
from functools import lru_cache
from threading import BoundedSemaphore
from runtime_support.performance import span, count

@lru_cache(maxsize=8)
def _gate(size):
    return BoundedSemaphore(size)

def embed_query(query):
    from pipeline.indexing.embedder import embed_texts
    from retrieval.reranker import remaining_time, RerankDeadlineExceeded
    if os.getenv('QUERY_EMBEDDING_BATCH_ENABLED','false').lower()=='true':
        from retrieval.query_batcher import configured_batcher
        from concurrent.futures import TimeoutError
        from retrieval.reranker import RERANK_DEADLINE
        remaining_time()
        batcher=configured_batcher()
        future=batcher.submit(query,RERANK_DEADLINE.get())
        try:
            with span('retrieval.embedding_batch_wait'):
                result=future.result(timeout=remaining_time())
            remaining_time()
        except BaseException:
            future.cancel();raise
        count('embedding.device_cuda',1)
        count('embedding.fp32',1)
        count('embedding.microbatch_enabled',1)
        count('embedding.workers',batcher.workers)
        count('embedding.batch_size',result.size)
        count('embedding.batch_id',result.batch_id)
        count('embedding.queue_wait_us',round(result.queue_ms*1000))
        count('embedding.batch_compute_us',round(result.compute_ms*1000))
        count('embedding.gpu_phase_wait_us',round(result.gpu_phase_wait_ms*1000))
        return result.vector
    count('embedding.device_cuda',int(os.getenv('LOCAL_EMBEDDING_DEVICE','cpu').startswith('cuda')))
    count('embedding.microbatch_enabled',0)
    size=int(os.getenv('QUERY_EMBEDDING_CONCURRENCY','1'))
    if not 1<=size<=32:raise ValueError('invalid_query_embedding_concurrency')
    remaining=remaining_time()
    gate=_gate(size)
    with span('retrieval.embedding_wait'):
        acquired=gate.acquire(timeout=remaining)
    if not acquired:raise RerankDeadlineExceeded('embedding_deadline_exceeded')
    try:
        remaining_time()
        count('embedding.concurrency_limit',size)
        with span('retrieval.embedding_compute'):
            return embed_texts([query])[0]
    finally:
        gate.release()
