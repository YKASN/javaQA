"""Real parsers behind authenticated stateless computation RPCs."""
import base64
from fastapi import FastAPI
from fastapi.testclient import TestClient
from agent.api.compute_routes import router
from agent.config.settings import settings


def test_text_parse_is_stateless_and_requires_both_service_credentials(monkeypatch,tmp_path):
    monkeypatch.setattr(settings,"AGENT_API_KEY","compute-key")
    monkeypatch.setattr(settings,"AGENT_INTERNAL_TOKEN","compute-internal-token")
    app=FastAPI();app.include_router(router,prefix="/api/internal")
    headers={"Authorization":"Bearer compute-key","X-Agent-Internal-Token":"compute-internal-token",
             "X-Filename-B64":base64.urlsafe_b64encode(b"notes.txt").decode(),
             "X-Attachment-ID":"att_"+"a"*32,"Content-Type":"text/plain"}
    with TestClient(app) as client:
        response=client.post("/api/internal/files/parse",headers=headers,content=b"The review deadline is Friday.")
        assert response.status_code==200,response.text
        assert response.json()["items"][0]["content"]=="The review deadline is Friday."
        assert "owner_id" not in response.json() and "blob_path" not in response.json()
        for key in ("Authorization","X-Agent-Internal-Token"):
            bad={k:v for k,v in headers.items() if k!=key}
            assert client.post("/api/internal/files/parse",headers=bad,content=b"Private text").status_code in (401,403)
        assert client.post("/api/internal/files/parse",headers={**headers,"X-Filename-B64":base64.urlsafe_b64encode(b"../escape.txt").decode()},content=b"No escape").status_code==422
        assert client.get("/private-files/v1/attachments/att_old",headers=headers).status_code==404
