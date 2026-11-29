"""Explicit process-wide Torch budget, configured before embedding/model load."""
import os


def precision_config():
    dtype=os.getenv('RERANK_DTYPE','fp32')
    tf32=os.getenv('RERANK_TF32','false').lower()
    if dtype not in {'fp32','fp16'} or tf32 not in {'true','false'}:
        raise ValueError('invalid_reranker_precision')
    if dtype=='fp16' and not os.getenv('RERANK_DEVICE','cpu').startswith('cuda'):
        raise ValueError('fp16_requires_cuda')
    return dict(dtype=dtype,tf32=tf32=='true',attention='sdpa',matmul_precision='high' if tf32=='true' else 'highest')


def configure_compute_runtime():
    # Preserve legacy startup when unset. New CPU/GPU experiments always set it.
    value=os.getenv('TORCH_CPU_THREADS')
    if value is None:return
    threads=int(value)
    if not 1<=threads<=32:raise ValueError('invalid_torch_cpu_threads')
    import torch
    torch.set_num_threads(threads)
    config=precision_config()
    torch.set_float32_matmul_precision(config['matmul_precision'])
    torch.backends.cuda.matmul.allow_tf32=config['tf32']
    torch.backends.cudnn.allow_tf32=config['tf32']
