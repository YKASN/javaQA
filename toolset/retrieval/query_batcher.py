"""Bounded online query microbatches; vectors return only through their own Future."""
from concurrent.futures import Future
from contextvars import Context
from dataclasses import dataclass
from queue import Queue, Empty, Full
from threading import Thread, Event, Lock
import atexit
import time
import math
import os
from contextlib import nullcontext

class EmbeddingCapacityExhausted(RuntimeError):
    retrieval_control_failure = True

class EmbeddingDeadlineExceeded(TimeoutError):
    retrieval_control_failure = True

@dataclass
class _Job:
    query: str
    deadline: float | None
    future: Future
    enqueued: float

@dataclass(frozen=True)
class BatchResult:
    vector: list
    size: int
    batch_id: int
    queue_ms: float
    compute_ms: float
    gpu_phase_wait_ms: float = 0.0

class QueryBatcher:
    def __init__(self, encode=None, *, max_batch=16, wait_ms=3, max_pending=32, workers=1, encoder_factory=None):
        if not 1<=max_batch<=64 or not 0<=wait_ms<=20 or not 1<=max_pending<=256 or not 1<=workers<=8:
            raise ValueError('invalid_query_batch_configuration')
        if encoder_factory is None and (encode is None or workers!=1):
            raise ValueError('parallel_query_workers_require_encoder_factory')
        self.max_batch=max_batch;self.wait_ms=wait_ms;self.workers=workers
        self.queue=Queue(maxsize=max_pending);self.stop=Event();self.sequence=0;self.lifecycle=Lock();self.sequence_lock=Lock()
        encoders=[encoder_factory() for _ in range(workers)] if encoder_factory else [encode]
        self.encoders=encoders
        self.threads=[Thread(target=lambda encoder=encoder:Context().run(self._run,encoder),
                             name=f'gpu-query-batcher-{i}',daemon=True) for i,encoder in enumerate(encoders)]
        for thread in self.threads:thread.start()

    def submit(self, query, deadline=None):
        with self.lifecycle:
            if self.stop.is_set():raise RuntimeError('query_encoder_stopped')
            if deadline is not None and (not math.isfinite(deadline) or time.monotonic()>=deadline):
                raise EmbeddingDeadlineExceeded('embedding_deadline_exceeded')
            future=Future()
            try:self.queue.put_nowait(_Job(query,deadline,future,time.perf_counter()))
            except Full:raise EmbeddingCapacityExhausted('embedding_capacity_exhausted') from None
        return future

    def _run(self, encode):
        while not self.stop.is_set():
            try:first=self.queue.get(timeout=.05)
            except Empty:continue
            jobs=[first];collect_until=time.monotonic()+self.wait_ms/1000
            while len(jobs)<self.max_batch:
                try:
                    remaining=collect_until-time.monotonic()
                    if remaining<=0:break
                    jobs.append(self.queue.get(timeout=remaining))
                except Empty:break
            try:
                live=[]
                for job in jobs:
                    if not job.future.set_running_or_notify_cancel():continue
                    if job.deadline is not None and time.monotonic()>=job.deadline:
                        job.future.set_exception(EmbeddingDeadlineExceeded('embedding_deadline_exceeded'))
                    else:live.append(job)
                if not live:continue
                try:
                    if hasattr(encode,'prepare'):encode.prepare()
                    deadline=None if any(j.deadline is None for j in live) else max(j.deadline for j in live)
                    waiting=time.perf_counter()
                    context=encode.batch_context(deadline) if hasattr(encode,'batch_context') else nullcontext()
                    with context:
                        started=time.perf_counter()
                        valid=[]
                        for job in live:
                            if job.deadline is not None and time.monotonic()>=job.deadline:
                                job.future.set_exception(EmbeddingDeadlineExceeded('embedding_deadline_exceeded'))
                            else:valid.append(job)
                        live=valid
                        if not live:continue
                        with self.sequence_lock:
                            self.sequence+=1;batch_id=self.sequence
                        vectors=encode([job.query for job in live])
                        if len(vectors)!=len(live) or any(not vector or any(not math.isfinite(float(x)) for x in vector) for vector in vectors):
                            raise ValueError('invalid_query_embedding_batch')
                        finished=time.perf_counter()
                        for job,vector in zip(live,vectors):
                            if job.deadline is not None and time.monotonic()>=job.deadline:
                                job.future.set_exception(EmbeddingDeadlineExceeded('embedding_deadline_exceeded'))
                            else:job.future.set_result(BatchResult(vector,len(live),batch_id,
                                (started-job.enqueued)*1000,(finished-started)*1000,(started-waiting)*1000))
                except BaseException as error:
                    for job in live:
                        if not job.future.done():job.future.set_exception(error)
            finally:
                for _ in jobs:self.queue.task_done()
        while True:
            try:job=self.queue.get_nowait()
            except Empty:break
            if job.future.set_running_or_notify_cancel():job.future.set_exception(RuntimeError('query_encoder_stopped'))
            self.queue.task_done()

    def close(self):
        with self.lifecycle:self.stop.set()
        deadline=time.monotonic()+5
        for thread in self.threads:thread.join(timeout=max(0,deadline-time.monotonic()))

_MODEL_INIT_LOCK=Lock()

class _GPUEncoder:
    def __init__(self, device):self.device=device;self.stream=None;self.model=None
    def batch_context(self, deadline):
        from retrieval.gpu_stage_scheduler import GPU_STAGES, scheduling_enabled
        return GPU_STAGES.embedding(deadline) if scheduling_enabled() else nullcontext()
    def prepare(self):
        if self.model is not None:return
        import torch
        from copy import deepcopy
        from pipeline.indexing.embedder import _get_local_model
        if os.getenv('EMBEDDING_PROVIDER','local')!='local':raise ValueError('gpu_query_batch_requires_local_model')
        # Loading/copying is serialized once; inference never holds this lock.
        with _MODEL_INIT_LOCK:
            base=_get_local_model()
            if base.device.type!='cuda' or next(base.parameters()).dtype!=torch.float32:
                raise RuntimeError('embedding_actual_device_or_dtype_mismatch')
            self.stream=torch.cuda.Stream(device=self.device,priority=-1)
            self.stream.wait_stream(torch.cuda.current_stream(self.device))
            with torch.cuda.stream(self.stream):
                model=deepcopy(base).eval()
            self.model=model
    def __call__(self, queries):
        import torch
        self.prepare()
        with torch.cuda.stream(self.stream),torch.inference_mode():
            result=self.model.encode(queries,normalize_embeddings=True,show_progress_bar=False,
                                     convert_to_tensor=True)
            return result.float().cpu().tolist()

_LOCK=Lock()
_BATCHER=None
_CONFIG=None

def configured_batcher():
    global _BATCHER,_CONFIG
    device=os.getenv('LOCAL_EMBEDDING_DEVICE','cpu')
    if not device.startswith('cuda'):raise ValueError('query_microbatch_requires_cuda')
    config=(device,os.getenv('LOCAL_EMBEDDING_MODEL_PATH',''),int(os.getenv('QUERY_EMBEDDING_BATCH_SIZE','16')),
            float(os.getenv('QUERY_EMBEDDING_BATCH_WAIT_MS','3')),int(os.getenv('QUERY_EMBEDDING_QUEUE_SIZE','32')),
            int(os.getenv('QUERY_EMBEDDING_WORKERS','4')))
    with _LOCK:
        if _BATCHER is not None and config!=_CONFIG:raise ValueError('query_encoder_config_requires_restart')
        if _BATCHER is None:
            _BATCHER=QueryBatcher(encoder_factory=lambda:_GPUEncoder(device),workers=config[5],
                                max_batch=config[2],wait_ms=config[3],max_pending=config[4]);_CONFIG=config
        return _BATCHER

def close_batcher():
    with _LOCK:
        if _BATCHER is not None:_BATCHER.close()

atexit.register(close_batcher)
