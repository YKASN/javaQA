"""Read Java-owned attachments using the current request's live authority."""
from __future__ import annotations

import base64
import hashlib
from io import BytesIO
import re


class BackendFileStore:
    def __init__(self, guard):
        self.guard = guard

    def get_attachment(self, attachment_id):
        return self.guard._authorize_attachment(attachment_id)

    def list_evidence(self, ids):
        items = []
        for attachment_id in ids:
            record = self.get_attachment(attachment_id)
            items.extend({**item, "filename": record["filename"]} for item in record.get("items", []))
        return items

    def search_evidence(self, ids, query, top_k):
        words = set(re.findall(r"\w+", query.lower()))
        items = self.list_evidence(ids)
        ranked = sorted(items, key=lambda item: sum(word in item.get("content", "").lower() for word in words), reverse=True)
        return [item for item in ranked if any(word in item.get("content", "").lower() for word in words)][:top_k]


def fast_context(body, store):
    items, images = [], []
    total = 0
    for attachment_id in body.attachment_ids:
        record = store.get_attachment(attachment_id)
        evidence = [{**item, "score": 1.0} for item in store.list_evidence([attachment_id])[:body.top_k]]
        items.extend(evidence)
        if not record.get("mime_type", "").startswith("image/"):
            if not evidence:
                raise RuntimeError("attachment_parsed_context_unavailable")
            continue
        if len(images) >= 8 or int(record["size_bytes"]) + total > 20 * 1024 * 1024:
            raise RuntimeError("fast_image_budget_exceeded")
        guard = store.guard
        raw = guard.permissions.attachment(guard.user_id, guard.request.session_id, attachment_id, binary=True)
        if hashlib.sha256(raw).hexdigest() != record.get("sha256"):
            raise RuntimeError("attachment_hash_changed")
        # Revalidate after transfer, including evidence version, before model use.
        current = store.get_attachment(attachment_id)
        if current.get("sha256") != record.get("sha256") or current.get("evidence_version") != record.get("evidence_version"):
            raise RuntimeError("attachment_version_changed")
        from PIL import Image, ImageOps
        with Image.open(BytesIO(raw)) as image:
            if image.width * image.height > 40_000_000:
                raise RuntimeError("fast_image_budget_exceeded")
            output = BytesIO()
            ImageOps.exif_transpose(image).convert("RGB").save(output, format="PNG")
        png = output.getvalue(); total += len(png)
        if total > 20 * 1024 * 1024:
            raise RuntimeError("fast_image_budget_exceeded")
        images.append({"attachment_id": attachment_id, "image_url": "data:image/png;base64," + base64.b64encode(png).decode("ascii")})
        version, digest = record["evidence_version"], record["sha256"]
        reference = "ev_" + hashlib.sha256(f"{attachment_id}:original:{version}:{digest}".encode()).hexdigest()[:32]
        items.insert(0, {"attachment_id": attachment_id, "evidence_id": attachment_id + ":original",
            "filename": record["filename"], "content": "Original image: " + record["filename"], "score": 1.0,
            "content_kind": "file", "content_hash": digest, "source_content_hash": digest,
            "source_version": version, "version": version, "read_status": "original_image_loaded",
            "evidence_ref": reference, "locator": {"kind": "original_file"}})
    return {"items": items, "images": images}
