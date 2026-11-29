import pytest
from agent.chat.benchmark_profile import relaxed_local_llm_benchmark


def test_default_is_strict(monkeypatch):
    monkeypatch.delenv('LOCAL_LLM_PERF_RELAXED',raising=False)
    assert not relaxed_local_llm_benchmark()


def test_flag_cannot_relax_daily_or_remote_model(monkeypatch):
    values={'LOCAL_LLM_PERF_RELAXED':'true','BACKEND_BASE_URL':'http://127.0.0.1:28110',
            'LLM_API_BASE':'http://127.0.0.1:11435/v1','LLM_MODEL':'llama3.1:latest',
            'BACKEND_DATABASE_URL':'jdbc:mysql://127.0.0.1:13306/javaqa_llama_test','PERFORMANCE_TEST_ENABLED':'false'}
    for key,value in values.items():monkeypatch.setenv(key,value)
    assert relaxed_local_llm_benchmark()
    for key,value in [('BACKEND_DATABASE_URL','jdbc:mysql://127.0.0.1:13306/javaqa'),
                      ('LLM_API_BASE','https://provider.example/v1'),('BACKEND_BASE_URL','http://127.0.0.1:8080'),
                      ('PERFORMANCE_TEST_ENABLED','true')]:
        monkeypatch.setenv(key,value)
        with pytest.raises(ValueError):relaxed_local_llm_benchmark()
        monkeypatch.setenv(key,values[key])
