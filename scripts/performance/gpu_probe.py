"""Offline local-weight numeric/latency probe, never an enterprise capacity test."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import sys
import time

ROOT=Path(__file__).resolve().parents[2]
for folder in ('toolset',):
    sys.path.insert(0,str(ROOT/folder))


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--runtime',type=Path,required=True)
    parser.add_argument('--output',type=Path,required=True)
    parser.add_argument('--device',choices=['cpu','cuda:0'],required=True)
    parser.add_argument('--dtype',choices=['fp32','fp16'],default='fp32')
    parser.add_argument('--batch',type=int,choices=[8,16,20],default=8)
    parser.add_argument('--threads',type=int,default=8)
    args=parser.parse_args()
    out=args.output.resolve();out.mkdir(parents=True,exist_ok=False)
    config=json.loads((args.runtime/'runtime.json').read_text(encoding='utf-8'))
    os.environ.update(TORCH_CPU_THREADS=str(args.threads),RERANK_CPU_THREADS=str(args.threads),
        RERANK_DEVICE=args.device,RERANK_DTYPE=args.dtype,RERANK_TF32='false',
        LOCAL_EMBEDDING_DEVICE='cpu',HF_HUB_OFFLINE='1',TRANSFORMERS_OFFLINE='1')
    result=dict(device=args.device,dtype=args.dtype,batch=args.batch,threads=args.threads,
        scope='Offline numeric and latency probe; no retrieval authorization/answer-quality/capacity claim')
    try:
        from retrieval.compute_runtime import configure_compute_runtime
        configure_compute_runtime()
        import torch
        import numpy as np
        from importlib.metadata import distributions,version
        result['runtime']=dict(torch=torch.__version__,torch_file=torch.__file__,cuda_build=torch.version.cuda,
            cuda_available=torch.cuda.is_available(),arch_list=torch.cuda.get_arch_list(),cpu_threads=torch.get_num_threads(),
            tf32=torch.backends.cuda.matmul.allow_tf32,matmul_precision=torch.get_float32_matmul_precision(),
            packages={name:version(name) for name in ('sentence-transformers','transformers','tokenizers','numpy')})
        if args.device.startswith('cuda'):
            assert torch.cuda.is_available()
            result['runtime'].update(gpu_name=torch.cuda.get_device_name(0),capability=torch.cuda.get_device_capability(0))
            x=torch.arange(256,dtype=torch.float32,device=args.device).reshape(16,16)
            y=x@x.T;torch.cuda.synchronize()
            assert torch.isfinite(y).all().item()
            result['cuda_kernel_gate']=dict(finite=True,checksum=float(y.sum().item()))
            del x,y
        questions=(args.runtime/'questions.en.txt').read_text(encoding='utf-8').splitlines()
        assert len(questions)==12
        passages=[]
        for path in sorted(Path(config['RESEARCH_DOCUMENTS_DIR']).glob('*.json')):
            document=json.loads(path.read_text(encoding='utf-8'))
            for chunk in document.get('chunks',[]):
                text=chunk.get('text') or chunk.get('chunk_text') or ''
                if text.strip():passages.append('\n'.join(filter(None,[document.get('title'),text])))
        assert len(passages)>=20
        # Fixed real excerpts for numeric comparison, not retrieval ranking acceptance.
        groups=[[(q,passages[(i*19+j)%len(passages)]) for j in range(20)] for i,q in enumerate(questions)]
        result['input']=dict(groups=len(groups),pairs=sum(map(len,groups)),selection='sorted source files/chunks, cyclic i*19+j',
            sha256=hashlib.sha256(json.dumps(groups,ensure_ascii=False).encode()).hexdigest())
        from retrieval.reranker import _load_model
        model=_load_model(config['RERANK_MODEL_PATH'],args.device)
        parameter=next(model.model.parameters())
        result['actual_model']=dict(device=str(parameter.device),dtype=str(parameter.dtype),contract=model._javaqa_contract,
            fingerprint=model._javaqa_fingerprint)
        for _ in range(2):model.predict(groups[0],batch_size=args.batch,show_progress_bar=False,convert_to_numpy=True)
        elapsed=[];scores=[]
        for pairs in groups:
            started=time.perf_counter()
            values=model.predict(pairs,batch_size=args.batch,show_progress_bar=False,convert_to_numpy=True)
            elapsed.append((time.perf_counter()-started)*1000)
            assert np.isfinite(values).all()
            scores.append([float(v) for v in values])
        result.update(scores=scores,predict_ms=elapsed,top5=[sorted(range(20),key=lambda j:(-v[j],j))[:5] for v in scores])
        if args.device.startswith('cuda'):
            # Sequential calibration only: global sync must not be inserted in the concurrent server.
            pairs=groups[0];started=time.perf_counter()
            tokens=model.tokenizer([p[0] for p in pairs],[p[1] for p in pairs],padding=True,truncation=True,max_length=512,return_tensors='pt')
            token_ms=(time.perf_counter()-started)*1000
            torch.cuda.synchronize();started=time.perf_counter()
            inputs={k:v.to(args.device) for k,v in tokens.items()};torch.cuda.synchronize()
            h2d_ms=(time.perf_counter()-started)*1000
            begin,end=torch.cuda.Event(enable_timing=True),torch.cuda.Event(enable_timing=True)
            with torch.inference_mode():
                begin.record();value=model.model(**inputs).logits;end.record();end.synchronize()
            started=time.perf_counter();value.float().cpu().numpy();torch.cuda.synchronize()
            result['calibration']=dict(tokenizer_ms=token_ms,h2d_wall_ms=h2d_ms,forward_cuda_event_ms=begin.elapsed_time(end),
                d2h_wall_ms=(time.perf_counter()-started)*1000,scope='One sequential batch20; diagnostic only')
            result['cuda_memory']=dict(allocated_peak=torch.cuda.max_memory_allocated(),reserved_peak=torch.cuda.max_memory_reserved())
        (out/'packages.txt').write_text('\n'.join(sorted(f'{d.metadata["Name"]}=={d.version}' for d in distributions())),encoding='utf-8')
        result['status']='passed'
    except Exception as error:
        result.update(status='failed',error_type=type(error).__name__,reason=str(error))
        raise
    finally:
        (out/'probe.json').write_text(json.dumps(result,indent=2),encoding='utf-8')
    print(json.dumps(dict(status=result['status'],output=str(out),actual_model=result['actual_model'],predict_ms=result['predict_ms'])),flush=True)


if __name__=='__main__':main()
