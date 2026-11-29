from types import SimpleNamespace
import pytest
from retrieval.compute_runtime import precision_config,configure_compute_runtime
import retrieval.reranker as rank


@pytest.mark.parametrize('device',['cpu','cuda:0'])
def test_cpu_budget_is_applied_before_either_device_load(monkeypatch,device):
    import sys
    calls=[]
    fake=SimpleNamespace(set_num_threads=lambda n:calls.append(('threads',n)),set_float32_matmul_precision=lambda p:calls.append(('precision',p)),backends=SimpleNamespace(cuda=SimpleNamespace(matmul=SimpleNamespace(allow_tf32=True)),cudnn=SimpleNamespace(allow_tf32=True)))
    monkeypatch.setitem(sys.modules,'torch',fake);monkeypatch.setenv('TORCH_CPU_THREADS','12');monkeypatch.setenv('RERANK_DEVICE',device);monkeypatch.setenv('RERANK_TF32','false')
    configure_compute_runtime()
    assert calls==[('threads',12),('precision','highest')]
    assert fake.backends.cuda.matmul.allow_tf32 is False


def test_gpu_load_failure_cannot_be_a_successful_raw_ranking(monkeypatch):
    monkeypatch.setenv('RERANK_ENABLED','true');monkeypatch.setenv('RERANK_DEVICE','cuda:0')
    def fail(*a):raise RuntimeError('requested_cuda_unavailable')
    monkeypatch.setattr(rank,'_load_model',fail)
    with pytest.raises(RuntimeError,match='cuda_unavailable'):rank.rerank('Question',[dict(doc_id='one',chunk_text='Text')],1)


def test_cpu_fp16_is_rejected_before_model_load(monkeypatch):
    monkeypatch.setenv('RERANK_DEVICE','cpu');monkeypatch.setenv('RERANK_DTYPE','fp16')
    with pytest.raises(ValueError,match='fp16_requires_cuda'):precision_config()


def test_cuda_scores_use_one_batched_cpu_transfer(monkeypatch):
    from retrieval.reranker import predict_scores
    calls=[]
    class Scores:
        def detach(self):calls.append('detach');return self
        def float(self):calls.append('float');return self
        def cpu(self):calls.append('cpu');return self
        def tolist(self):return [0.25,0.75]
    class Model:
        def predict(self,pairs,**kwargs):
            assert kwargs['convert_to_tensor'] is True and kwargs['convert_to_numpy'] is False
            return Scores()
    monkeypatch.setenv('RERANK_DEVICE','cuda:0')
    assert predict_scores(Model(),[['q','a'],['q','b']],20)==[.25,.75]
    assert calls==['detach','float','cpu']
