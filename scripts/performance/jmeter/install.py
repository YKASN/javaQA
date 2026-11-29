"""Install the pinned Apache JMeter distribution in ignored project cache, verifying official SHA-512."""
from __future__ import annotations
import hashlib
from pathlib import Path
import re
import shutil
import stat
import tempfile
from urllib.request import urlopen
import zipfile

ROOT = Path(__file__).resolve().parents[3]
VERSION = "5.6.3"
HOME = ROOT / ".cache/tools" / ("apache-jmeter-" + VERSION)
ARCHIVE = "apache-jmeter-" + VERSION + ".zip"


def ensure_installed() -> Path:
    if (HOME / "bin/ApacheJMeter.jar").is_file():
        return HOME
    HOME.parent.mkdir(parents=True, exist_ok=True)
    base = "https://downloads.apache.org/jmeter/binaries/"
    with urlopen(base + ARCHIVE + ".sha512", timeout=30) as response:
        checksum = response.read(4096).decode("ascii")
    digest = re.search(r"\b[a-fA-F0-9]{128}\b", checksum)
    if not digest:
        raise RuntimeError("Official Apache SHA-512 file is invalid")
    with tempfile.TemporaryDirectory(prefix="jmeter-download-", dir=HOME.parent) as directory:
        download = Path(directory) / ARCHIVE
        with urlopen(base + ARCHIVE, timeout=120) as source, download.open("wb") as target:
            shutil.copyfileobj(source, target)
        with download.open("rb") as verified:
            actual = hashlib.file_digest(verified, "sha512").hexdigest()
        if actual.lower() != digest.group().lower():
            raise RuntimeError("JMeter SHA-512 mismatch")
        extracted = Path(directory) / "extracted"
        with zipfile.ZipFile(download) as archive:
            for member in archive.infolist():
                target = (extracted / member.filename).resolve()
                if extracted.resolve() not in target.parents or stat.S_ISLNK(member.external_attr >> 16):
                    raise RuntimeError("Unsafe JMeter archive path")
            archive.extractall(extracted)
        candidate = extracted / ("apache-jmeter-" + VERSION)
        if not (candidate / "bin/ApacheJMeter.jar").is_file():
            raise RuntimeError("Incomplete JMeter distribution")
        shutil.move(str(candidate), str(HOME))
    return HOME


if __name__ == "__main__":
    print(ensure_installed())
