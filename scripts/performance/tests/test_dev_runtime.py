from pathlib import Path
from types import SimpleNamespace
import pytest
import scripts.dev as dev

def test_agent_runtime_override_is_explicit_and_missing_path_never_falls_back(tmp_path):
    p=tmp_path/'python.exe';p.write_text('fixture')
    assert dev.agent_python({'AGENT_PYTHON_EXECUTABLE':str(p)})==str(p.resolve())
    assert dev.agent_python({})==dev.sys.executable
    with pytest.raises(SystemExit,match='does not exist'):dev.agent_python({'AGENT_PYTHON_EXECUTABLE':str(tmp_path/'missing')})

def test_cuda_validation_rejects_nonworking_runtime(monkeypatch):
    monkeypatch.setattr(dev.subprocess,'run',lambda *a,**k:SimpleNamespace(returncode=1))
    with pytest.raises(SystemExit,match='working CUDA kernels'):dev.verify_agent_runtime('python',{'LOCAL_EMBEDDING_DEVICE':'cuda:0'})

def test_cpu_mode_does_not_launch_cuda_probe(monkeypatch):
    monkeypatch.setattr(dev.subprocess,'run',lambda *a,**k:pytest.fail('CPU mode must not initialize CUDA'))
    dev.verify_agent_runtime('python',{'LOCAL_EMBEDDING_DEVICE':'cpu','RERANK_DEVICE':'cpu'})
