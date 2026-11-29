"""Shared local query/passage ranking. Scores are relevance logits, not truth probabilities."""
from __future__ import annotations
from runtime_support.performance import observe, span, count

import logging
import math
import os
import threading
import hashlib
import json
import queue
import time
from contextlib import contextmanager
from contextvars import ContextVar
from functools import lru_cache
from pathlib import Path
from retrieval.compute_runtime import precision_config
from retrieval.gpu_stage_scheduler import GPU_STAGES, scheduling_enabled

LOGGER = logging.getLogger(__name__)
_INFERENCE_LOCK = threading.Lock()
_MODEL_AVAILABLE = threading.Condition()
MODEL_ID = "cross-encoder/ms-marco-MiniLM-L6-v2"
BEFORE_RERANK = ContextVar('before_semantic_rerank', default=None)
RERANK_DEADLINE = ContextVar('rerank_deadline', default=None)

class RerankDeadlineExceeded(TimeoutError):
    source_access_failure = True

def remaining_time():
    deadline = RERANK_DEADLINE.get()
    if deadline is None:
        return None
    remaining = deadline - time.monotonic()
    if remaining <= 0:
        raise RerankDeadlineExceeded('rerank_deadline_exceeded')
    return remaining
_POOL_INIT = threading.Lock()
_MODEL_INIT = threading.Lock()
_MODEL_REGISTRY = {}
_ACTIVE_LOCK=threading.Lock()
_ACTIVE=0
_PEAK=0


def _notify_gpu_stage_available():
    with _MODEL_AVAILABLE:_MODEL_AVAILABLE.notify_all()

GPU_STAGES.set_notifier(_notify_gpu_stage_available)


@contextmanager
def active_inference():
    global _ACTIVE,_PEAK
    with _ACTIVE_LOCK:
        _ACTIVE+=1;_PEAK=max(_PEAK,_ACTIVE)
        count('reranker.active_at_start',_ACTIVE);count('reranker.process_peak',_PEAK)
    try:yield
    finally:
        with _ACTIVE_LOCK:_ACTIVE-=1


def concurrency() -> int:
    value = int(os.getenv('RERANK_CONCURRENCY', '8'))
    if not 1 <= value <= 8:
        raise ValueError('invalid_reranker_concurrency')
    return value


def model_fingerprint(path):
    digest = hashlib.sha256()
    for item in sorted(Path(path).rglob('*')):
        if item.is_file():
            digest.update(item.relative_to(path).as_posix().encode())
            digest.update(hashlib.sha256(item.read_bytes()).digest())
    return digest.hexdigest()


@lru_cache(maxsize=4)
def _pool(path, device, size):
    # lru_cache can evaluate the same miss concurrently: lock creation and cache
    # a separate registry so only one bounded pool exists for an operator config.
    with _POOL_INIT:
        key=(path,device,size)
        if key not in _POOLS:
            models=[_load_model(path,device,i) for i in range(size)]
            if len({getattr(m,'_javaqa_fingerprint',None) for m in models}) != 1:
                raise RuntimeError('reranker_model_changed_during_pool_load')
            available=queue.Queue(maxsize=size)
            for model in models:available.put_nowait(model)
            _POOLS[key]=available
        return _POOLS[key]


_POOLS = {}


@contextmanager
def model_lease(check, candidates, size):
    path,device=str(model_path()),os.getenv('RERANK_DEVICE','cpu')
    if size == 1:
        single=_load_model(path,device)
        def claim():
            return single if _INFERENCE_LOCK.acquire(blocking=False) else None
        def ready():return not _INFERENCE_LOCK.locked()
        def release(model):_INFERENCE_LOCK.release()
    else:
        available=_pool(path,device,size)
        def claim():
            try:return available.get_nowait()
            except queue.Empty:return None
        def ready():return not available.empty()
        def release(model):available.put_nowait(model)
    gpu_staged=scheduling_enabled()
    registered=False
    if gpu_staged:
        model_claim,model_ready,model_release=claim,ready,release
        def claim():
            nonlocal registered
            if not GPU_STAGES.try_rerank():
                count('reranker.gpu_phase_blocked');return None
            try:model=model_claim()
            except BaseException:
                GPU_STAGES.release_rerank();raise
            if model is None:GPU_STAGES.release_rerank()
            else:
                GPU_STAGES.reader_started();registered=False
            return model
        def ready():return model_ready() and GPU_STAGES.can_rerank()
        def release(model):
            try:model_release(model)
            finally:GPU_STAGES.release_rerank()
    try:
        while True:
            remaining_time()
            # No model lease and no condition lock during file/authority I/O.
            # After *any* failed claim/wait, refresh this check rather than carry
            # a positive permission decision across the queue.
            with span('reranker.source_prepare'):
                if check is not None:check(candidates)
            if gpu_staged and not registered:
                GPU_STAGES.register_reader();registered=True
            with _MODEL_AVAILABLE:
                remaining_time()
                model=claim()
            if model is not None:break
            count('reranker.lease_retries')
            with span('reranker.lock_wait'):
                with _MODEL_AVAILABLE:
                    _MODEL_AVAILABLE.wait_for(ready, timeout=remaining_time())
        try:
            with span('reranker.lease_hold'):
                with active_inference():yield model
        finally:
            with _MODEL_AVAILABLE:
                release(model)
                _MODEL_AVAILABLE.notify_all()
    finally:
        if registered:GPU_STAGES.cancel_reader()


def enabled() -> bool:
    return os.getenv("RERANK_ENABLED", "true").lower() in {"1", "true", "yes"}


def candidate_count(top_k: int) -> int:
    return max(top_k, min(100, max(20, int(os.getenv("RERANK_CANDIDATE_K", "20")))))


def inference_config() -> tuple[int, int]:
    threads = int(os.getenv('RERANK_CPU_THREADS', '4'))
    batch = int(os.getenv('RERANK_BATCH_SIZE', '8'))
    if not 1 <= threads <= 32 or not 1 <= batch <= 100:
        raise ValueError('invalid_reranker_inference_config')
    return threads, batch


def model_path() -> Path:
    return Path(os.getenv("RERANK_MODEL_PATH", str(
        Path(__file__).resolve().parents[2] / "local-assets/models/ms-marco-MiniLM-L6-v2"
    )))


def _load_model(path: str, device: str, replica: int = 0):
    with _MODEL_INIT:
        key=(path,device,replica)
        if key not in _MODEL_REGISTRY:_MODEL_REGISTRY[key]=_construct_model(path,device,replica)
        return _MODEL_REGISTRY[key]


def _construct_model(path: str, device: str, replica: int):
    # Request handling never downloads weights or executes remote model code.
    if not Path(path).is_dir():
        raise RuntimeError("reranker_model_not_installed")
    fingerprint=model_fingerprint(path)
    config=precision_config()
    import torch
    if device.startswith('cuda') and not torch.cuda.is_available():
        raise RuntimeError('requested_cuda_unavailable')
    if device == 'cpu' and replica == 0:
        import torch
        # Configure once, not per request. PyTorch's CPU thread limit also
        # applies to other local Torch models in this service process.
        torch.set_num_threads(max(1, min(32, int(os.getenv('TORCH_CPU_THREADS',os.getenv('RERANK_CPU_THREADS', '4'))))))
    from sentence_transformers import CrossEncoder
    model=CrossEncoder(path, device=device, max_length=512, local_files_only=True,
                        model_kwargs={'torch_dtype':torch.float16 if config['dtype']=='fp16' else torch.float32,
                                      'attn_implementation':config['attention']},
                        trust_remote_code=False)
    parameter=next(model.model.parameters())
    if str(parameter.device).split(':')[0]!=device.split(':')[0] or parameter.dtype!=(torch.float16 if config['dtype']=='fp16' else torch.float32):
        raise RuntimeError('reranker_actual_device_or_dtype_mismatch')
    if device.startswith('cuda'):
        model._javaqa_stream=torch.cuda.Stream(device=device)
        model._javaqa_stream.wait_stream(torch.cuda.current_stream(device))
    model._javaqa_contract=config
    if model_fingerprint(path) != fingerprint:raise RuntimeError('reranker_model_changed_during_load')
    from importlib.metadata import version
    runtime={name:version(name) for name in ('sentence-transformers','transformers','torch','tokenizers')}
    model._javaqa_fingerprint=hashlib.sha256(json.dumps(dict(files=fingerprint,runtime=runtime,
        max_length=512,trust_remote_code=False,precision=config),sort_keys=True).encode()).hexdigest()
    return model


def predict_scores(model, pairs, batch):
    """Keep CUDA scores together and transfer the result batch to CPU once."""
    if os.getenv('RERANK_DEVICE', 'cpu').startswith('cuda'):
        import torch
        from contextlib import nullcontext
        stream=getattr(model, '_javaqa_stream', None)
        with torch.cuda.stream(stream) if stream is not None else nullcontext():
            scores = model.predict(pairs, batch_size=batch, show_progress_bar=False,
                                   convert_to_numpy=False, convert_to_tensor=True)
            return scores.detach().float().cpu().tolist()
    return model.predict(pairs, batch_size=batch, show_progress_bar=False, convert_to_numpy=True)


@observe('reranker.total')
def rerank(query: str, rows: list[dict], top_k: int, *, text_key: str = "chunk_text",
           predictor=None) -> list[dict]:
    """Rank already scoped candidates; preserve evidence text, hashes and retrieval scores.

    Duplicate views are suppressed only within the same source location.
    Identical values in different rows/sections keep their distinct ownership.
    """
    if not enabled():
        return rows[:top_k]
    # Configuration mistakes must fail visibly, not become a successful fallback.
    threads, batch = inference_config()
    size=concurrency()
    precision_config()  # Invalid precision is a visible configuration failure.
    unique, seen = [], set()
    for row in rows:
        locator = row.get('locator') or {}
        identity = (row.get("doc_id", row.get("attachment_id")), row.get("version_id"),
                    " ".join(str(row.get(text_key) or "").split()),
                    tuple(row.get('section_path') or locator.get('section_path') or []),
                    tuple(locator.get(key) for key in ('block', 'block_start', 'block_end', 'row_start', 'row_end')))
        if identity in seen:
            continue
        seen.add(identity)
        unique.append(dict(row))
    candidates = unique[:candidate_count(top_k)]
    if not candidates:
        return []
    check = BEFORE_RERANK.get()
    if check is not None:
        # Authorization/version failures must escape, never become a ranking
        # fallback that could continue with revoked source material.
        check(candidates)
    try:
        pairs = [(query, "\n".join(filter(None, [str(row.get("title") or row.get("filename") or ""),
                  " > ".join(row.get("section_path") or []),
                  str(row.get("index_text") or row.get(text_key) or "")]))) for row in candidates]
        if predictor is None:
            # Tokenization belongs to the lease: tokenizer backends carry
            # mutable padding state. Every call computes fresh numeric scores.
            with span('reranker.model_load'):
                if size>1:
                    _pool(str(model_path()),os.getenv('RERANK_DEVICE','cpu'),size)
                else:
                    _load_model(str(model_path()),os.getenv('RERANK_DEVICE','cpu'))
            with model_lease(check,candidates,size) as model:
                remaining_time()
                # Length inspection performs an extra tokenization. It is a
                # diagnostic only; predict still applies the model's max_length.
                if os.getenv('RERANK_TOKEN_DIAGNOSTICS', 'false').lower() in {'1', 'true', 'yes'}:
                    with span('reranker.tokenize'):
                        for row,(question,passage) in zip(candidates,pairs):
                            length=len(model.tokenizer(question,passage,truncation=False)['input_ids'])
                            row['rerank_input_tokens']=length;row['rerank_truncated']=length>512
                    if any(row['rerank_truncated'] for row in candidates):
                        LOGGER.warning('RERANK_INPUT_TRUNCATED candidates=%d',sum(row['rerank_truncated'] for row in candidates))
                count('reranker.candidates',len(candidates))
                count('reranker.concurrency_limit',size)
                actual=getattr(model,'_javaqa_contract',None)
                if actual is not None:
                    if actual!=precision_config():raise RuntimeError('reranker_configuration_requires_restart')
                    count('reranker.device_cuda',int(os.getenv('RERANK_DEVICE','cpu').startswith('cuda')))
                    count('reranker.dtype_fp16',int(actual['dtype']=='fp16'))
                if os.getenv('RERANK_DEVICE','cpu')=='cpu' or actual is not None:
                    import torch
                    count('reranker.effective_cpu_threads',torch.get_num_threads())
                count('reranker.configured_cpu_threads',threads);count('reranker.batch_size',batch)
                remaining_time()
                with span('reranker.predict'):scores=predict_scores(model,pairs,batch)
                if os.getenv('RERANK_DEVICE','cpu').startswith('cuda'):
                    import torch
                    count('reranker.cuda_peak_allocated_bytes',torch.cuda.max_memory_allocated())
                    count('reranker.cuda_peak_reserved_bytes',torch.cuda.max_memory_reserved())
        else:
            scores = predictor(pairs)
        scores = [float(score) for score in scores]
        if len(scores) != len(candidates) or not all(math.isfinite(s) for s in scores):
            raise ValueError("invalid_reranker_scores")
        for rank, (row, score) in enumerate(zip(candidates, scores), 1):
            row.update(retrieval_score=row.get("score"), rerank_score=score,
                       retrieval_rank=rank, rerank_status="completed")
        candidates.sort(key=lambda row: (-row["rerank_score"], row["retrieval_rank"]))
        for rank, row in enumerate(candidates, 1):
            row["rerank_rank"] = rank
        LOGGER.info('RERANK_COMPLETED candidates=%d results=%d model=%s', len(candidates), min(top_k, len(candidates)), MODEL_ID)
        return candidates[:top_k]
    except Exception as exc:
        if os.getenv('RERANK_DEVICE','cpu').startswith('cuda'):
            raise  # GPU runs must never silently degrade into CPU/raw retrieval.
        if isinstance(exc, PermissionError) or getattr(exc, 'source_access_failure', False):
            raise
        LOGGER.warning("RERANK_DEGRADED reason=%s candidates=%d", type(exc).__name__, len(candidates))
        return [{**row, "rerank_status": "degraded", "rerank_error": type(exc).__name__}
                for row in candidates[:top_k]]
