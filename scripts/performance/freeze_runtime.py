"""Freeze credential-free runtime source in a new .cache directory for reproducible local evaluation.

Does not copy Git state, environments, documents, model weights, databases or runtime identities.
"""
from __future__ import annotations
import argparse
import hashlib
import json
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts/performance/jmeter"))
from run import source_files, source_identity


def freeze(output):
    output = Path(output).resolve()
    if not output.is_relative_to(ROOT / ".cache"):
        raise ValueError("A frozen runtime must be in a NEW project-private .cache directory")
    output.mkdir(parents=True, exist_ok=False)
    selected = set(source_files())
    for folder in (ROOT / "agent/agent", ROOT / "scripts/performance/jmeter"):
        selected.update(p for p in folder.rglob("*") if p.is_file() and p.suffix in {".txt", ".md", ".json", ".j2"})
    selected = sorted(selected)
    identity = source_identity()
    hashes = {}
    for path in selected:
        if path.is_symlink() or not path.resolve().is_relative_to(ROOT):
            raise ValueError("Source snapshot may not follow external links")
        relative = path.relative_to(ROOT)
        data = path.read_bytes()
        destination = output / relative
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_bytes(data)
        hashes[relative.as_posix()] = hashlib.sha256(data).hexdigest()
    if source_identity()["source_sha256"] != identity["source_sha256"] or any(
        hashlib.sha256((ROOT / name).read_bytes()).hexdigest() != digest for name, digest in hashes.items()
    ):
        raise RuntimeError("Source changed during freeze; retain this attempt and use a new output directory")
    manifest = {"schema": "javaqa-frozen-runtime-v1", "source": identity, "files": hashes,
                "secrets_data_models_copied": False, "mutable_runtime_requires_separate_paths": True}
    (output / "frozen-runtime.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    return {"runtime": str(output), "source": identity, "files": len(hashes)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    print(json.dumps(freeze(args.output)))


if __name__ == "__main__":
    main()
