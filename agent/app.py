# app.py
import sys
import asyncio
from pathlib import Path

agent_dir = Path(__file__).resolve().parent
project_root = agent_dir.parent
for folder in [project_root, project_root / "data-pipeline", project_root / "toolset"]:
    if str(folder) not in sys.path:
        sys.path.insert(0, str(folder))

from contextlib import asynccontextmanager

from fastapi import FastAPI, Request, Depends
from fastapi.exceptions import RequestValidationError
from fastapi.exception_handlers import request_validation_exception_handler
from fastapi.responses import JSONResponse

from agent.api.chat_routes import router as chat_router
from agent.api.internal_memory_routes import router as internal_memory_router
from agent.api.access_routes import router as access_router
from agent.api.compute_routes import router as compute_router
from agent.api.performance_routes import router as performance_router
from agent.api.internal_memory_routes import require_agent_internal_token
from agent.service.permission_service import PermissionResolutionError
from agent.config.settings import settings
from agent.logger.logger import get_logger, setup_logger
from agent.runtime.lifecycle import get_application_container


# 初始化日志
setup_logger(level=settings.LOG_LEVEL, log_file=settings.LOG_FILE)
logger = get_logger(__name__)


@asynccontextmanager
async def lifespan(app: FastAPI):
    """应用生命周期管理"""
    logger.info(f"Starting {settings.APP_NAME}")

    container = get_application_container()
    app.state.application_container = container
    app.state.agent = container.startup()
    logger.info("Application-scoped Agent, LLM client, registry and tools initialized")
    warmup_task = asyncio.create_task(asyncio.to_thread(container.warmup_retrieval))
    app.state.retrieval_warmup_task = warmup_task

    try:
        yield
    finally:
        if not warmup_task.done():
            warmup_task.cancel()
        container.shutdown()
        logger.info("Shutting down")



app = FastAPI(
    title=settings.APP_NAME,
    version="0.1.0",
    lifespan=lifespan
)

@app.exception_handler(RequestValidationError)
async def private_validation_error(request: Request, exc: RequestValidationError):
    if request.url.path.startswith("/api/internal/"):
        return JSONResponse(status_code=422, content={"detail": "invalid_memory_context"})
    return await request_validation_exception_handler(request, exc)

@app.get("/health")
def health() -> dict[str, str]:
    return {"status": "ok"}


@app.get("/ready")
def readiness() -> dict[str, str | bool | int]:
    snapshot = get_application_container().snapshot()
    return {
        "status": "ready" if snapshot.retrieval_ready else "degraded",
        "initialized": snapshot.initialized,
        "initialization_count": snapshot.initialization_count,
        "initialization_ms": snapshot.initialization_ms,
        "retrieval_ready": snapshot.retrieval_ready,
        "detail": snapshot.retrieval_error,
    }


app.include_router(chat_router, prefix="/api", dependencies=[Depends(require_agent_internal_token)])
app.include_router(internal_memory_router, prefix="/api/internal")
app.include_router(access_router, prefix="/api", dependencies=[Depends(require_agent_internal_token)])
app.include_router(compute_router, prefix="/api/internal")
app.include_router(performance_router, prefix="/api/internal")


@app.middleware("http")
async def request_deadline(request: Request, call_next):
    import time
    from retrieval.reranker import RERANK_DEADLINE
    raw = request.headers.get("X-Request-Deadline-Ms")
    if raw is None:
        return await call_next(request)
    try:
        remaining = min(180.0, (int(raw) - time.time() * 1000) / 1000)
    except ValueError:
        return JSONResponse(status_code=400, content={"detail": "invalid_request_deadline"})
    if remaining <= 0:
        return JSONResponse(status_code=504, content={"detail": "request_deadline_exceeded"})
    token = RERANK_DEADLINE.set(time.monotonic() + remaining)
    try:
        return await call_next(request)
    finally:
        RERANK_DEADLINE.reset(token)


@app.exception_handler(PermissionResolutionError)
async def access_error(request: Request, exc: PermissionResolutionError):
    return JSONResponse(status_code=exc.status_code, content={"detail": exc.code}, headers={"Cache-Control": "no-store"})


# 添加直接运行的入口
if __name__ == "__main__":
    import uvicorn
    uvicorn.run(
        "app:app",
        host=settings.HOST,
        port=settings.PORT,
        reload=settings.DEBUG
    )
