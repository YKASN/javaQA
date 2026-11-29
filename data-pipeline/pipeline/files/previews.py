from __future__ import annotations

import subprocess
from pathlib import Path
from typing import Any
from uuid import uuid4

from PIL import Image, ImageOps

from parsers.office_runtime import remove_office_tree, resolve_libreoffice


IMAGE_EXTENSIONS = {".png", ".jpg", ".jpeg", ".webp", ".bmp", ".tif", ".tiff"}
OFFICE_EXTENSIONS = {".doc", ".docx", ".ppt", ".pptx"}


def _convert_office_to_pdf(source: Path, temporary_dir: Path) -> tuple[Path, Path] | None:
    executable = resolve_libreoffice()
    if not executable:
        return None
    workdir = temporary_dir / f"office_preview_{uuid4().hex}"
    output_dir = workdir / "output"
    profile_dir = workdir / "profile"
    output_dir.mkdir(parents=True)
    profile_dir.mkdir()
    try:
        result = subprocess.run(
            [
                executable,
                "--headless", "--nologo", "--nodefault", "--nofirststartwizard",
                "--nolockcheck", "--norestore",
                f"-env:UserInstallation={profile_dir.resolve().as_uri()}",
                "--convert-to", "pdf", "--outdir", str(output_dir), str(source),
            ],
            capture_output=True,
            check=False,
            timeout=120,
        )
        converted = output_dir / f"{source.stem}.pdf"
        if result.returncode != 0 or not converted.is_file():
            remove_office_tree(workdir)
            return None
        return converted, workdir
    except (OSError, subprocess.TimeoutExpired):
        remove_office_tree(workdir)
        return None
