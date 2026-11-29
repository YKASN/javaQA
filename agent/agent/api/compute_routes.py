"""Stateless file computation and evidence validation for the Java backend."""
from __future__ import annotations

import asyncio
import base64
from io import BytesIO
from pathlib import Path
import re
from tempfile import TemporaryDirectory
from typing import Annotated

from fastapi import APIRouter, Depends, Header, HTTPException, Request, Response
from pydantic import BaseModel, ConfigDict, Field
from agent.api.chat_routes import get_agent
from agent.api.internal_memory_routes import require_agent_internal_token
from agent.api.model_actor import request_model_actor
from agent.auth import verify_agent_key
from agent.schemas.chat import SourceDependency

router = APIRouter(dependencies=[Depends(verify_agent_key), Depends(require_agent_internal_token), Depends(request_model_actor)])


class CheckRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    user_id: str = Field(min_length=1, max_length=200)
    chat_id: str = Field(min_length=1, max_length=200)
    dependencies: list[SourceDependency] = Field(max_length=500)


@router.post("/evidence/check")
def check_evidence(body: CheckRequest, user_id: Annotated[str, Header(alias="X-User-ID")]):
    raise HTTPException(410,"evidence_authorization_moved_to_java")


@router.get("/model-info")
def model_info():
    from agent.config.settings import settings
    return {"llm_model": settings.LLM_MODEL, "fast_model": settings.ANSWER_FAST_MODEL,
            "fast_supports_images": settings.FAST_MODEL_SUPPORTS_IMAGES}


async def uploaded(request, filename_header, attachment_id):
    if not re.fullmatch(r"att_[a-f0-9]{32}", attachment_id):
        raise HTTPException(422, "invalid_attachment_id")
    try:
        filename = base64.urlsafe_b64decode(filename_header + "=" * (-len(filename_header) % 4)).decode("utf-8")
    except (ValueError, UnicodeError) as exc:
        raise HTTPException(422, "invalid_filename") from exc
    if Path(filename).name != filename or "\\" in filename or len(filename) > 255:
        raise HTTPException(422, "invalid_filename")
    raw = bytearray()
    async for chunk in request.stream():
        raw.extend(chunk)
        if len(raw) > 50 * 1024 * 1024:
            raise HTTPException(413, "file_too_large")
    return filename, bytes(raw)


def validate(path, filename, request, raw):
    from pipeline.files.validation import validate_file, AttachmentValidationError
    try:
        validate_file(path, filename, request.headers.get("content-type", "application/octet-stream"), len(raw),
                      max_image_bytes=20 * 1024 * 1024, max_document_bytes=50 * 1024 * 1024,
                      max_pdf_pages=300, max_image_pixels=40_000_000)
    except AttachmentValidationError as exc:
        raise HTTPException(422, exc.code) from exc


@router.post("/files/parse")
async def parse(request: Request, x_filename_b64: str = Header(), x_attachment_id: str = Header()):
    from pipeline.files.parsing import parse_context
    filename, raw = await uploaded(request, x_filename_b64, x_attachment_id)
    with TemporaryDirectory(prefix="javaqa-parser-") as directory:
        path = Path(directory) / filename
        path.write_bytes(raw)
        validate(path, filename, request, raw)
        result = await asyncio.to_thread(parse_context, path, x_attachment_id)
        return {"items": result["items"]}


@router.post("/files/preview")
async def preview(request: Request, page: int = 1, x_filename_b64: str = Header(), x_attachment_id: str = Header()):
    if not 1 <= page <= 300:
        raise HTTPException(422, "invalid_page")
    filename, raw = await uploaded(request, x_filename_b64, x_attachment_id)
    with TemporaryDirectory(prefix="javaqa-preview-") as directory:
        path = Path(directory) / filename
        path.write_bytes(raw)
        validate(path, filename, request, raw)
        def render():
            from PIL import Image, ImageOps
            suffix = path.suffix.lower()
            if suffix in {".png", ".jpg", ".jpeg", ".webp", ".bmp", ".tif", ".tiff"}:
                with Image.open(path) as image:
                    output = BytesIO(); ImageOps.exif_transpose(image).convert("RGB").save(output, format="PNG")
                    return output.getvalue()
            if suffix in {".doc", ".docx", ".ppt", ".pptx"}:
                from pipeline.files.previews import _convert_office_to_pdf
                converted = _convert_office_to_pdf(path, Path(directory))
                if not converted:
                    raise HTTPException(503, "office_preview_unavailable")
                source = converted[0]
            else:
                source = path
            if source.suffix.lower() != ".pdf":
                raise HTTPException(422, "preview_not_supported")
            import fitz
            with fitz.open(source) as document:
                if page > len(document):
                    raise HTTPException(404, "page_not_found")
                return document[page - 1].get_pixmap(matrix=fitz.Matrix(1.25, 1.25), alpha=False).tobytes("png")
        return Response(await asyncio.to_thread(render), media_type="image/png", headers={"Cache-Control": "no-store"})
