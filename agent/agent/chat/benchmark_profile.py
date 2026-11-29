"""Server-owned opt-in for isolated local-model performance measurements only."""
import os
from urllib.parse import urlsplit


def relaxed_local_llm_benchmark(environ=None):
    env=os.environ if environ is None else environ
    if env.get('LOCAL_LLM_PERF_RELAXED','false').lower()!='true':
        return False
    backend=urlsplit(env.get('BACKEND_BASE_URL',''))
    model=urlsplit(env.get('LLM_API_BASE',''))
    database=env.get('BACKEND_DATABASE_URL','').split('?',1)[0].rsplit('/',1)[-1]
    if (backend.scheme!='http' or backend.hostname!='127.0.0.1' or backend.port!=28110
            or model.scheme!='http' or model.hostname!='127.0.0.1' or model.port!=11435
            or not database.startswith('javaqa_llama_')
            or env.get('LLM_MODEL')!='llama3.1:latest'
            or env.get('PERFORMANCE_TEST_ENABLED','false').lower()!='false'):
        raise ValueError('relaxed_local_llm_requires_isolated_real_model_profile')
    return True
