import time
from fastapi.testclient import TestClient
from app import app


def test_expired_java_deadline_rejects_before_work_and_context_is_reset():
    from retrieval.reranker import RERANK_DEADLINE
    client = TestClient(app)
    assert client.get('/missing-deadline-test', headers={'X-Request-Deadline-Ms': '1'}).status_code == 504
    assert client.get('/missing-deadline-test', headers={'X-Request-Deadline-Ms': 'bad'}).status_code == 400
    assert client.get('/missing-deadline-test', headers={'X-Request-Deadline-Ms': str(int(time.time()*1000)+1000)}).status_code == 404
    assert RERANK_DEADLINE.get() is None
