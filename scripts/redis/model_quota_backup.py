"""Consistent offline quota backups and restore into a NEW, isolated Redis volume.

No shell interpolation, overwrites, volume deletion, credential export or automatic Java restart.
The caller must first stop model dispatch and drain/mark in-flight attempts UNKNOWN.
"""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import time


def command(*args, check=True):
    env = dict(os.environ)
    if args and args[0] == "exec" and "redis-cli" in args and env.get("MODEL_QUOTA_REDIS_PASSWORD"):
        env["REDISCLI_AUTH"] = env["MODEL_QUOTA_REDIS_PASSWORD"]
        args = ("exec", "-e", "REDISCLI_AUTH", *args[1:])
    result = subprocess.run(["docker", *args], env=env, capture_output=True, text=True, timeout=60)
    if check and result.returncode:
        raise RuntimeError("docker command failed: " + result.stderr.strip()[:1000])
    return result


def inspect(container):
    data = json.loads(command("inspect", container).stdout)[0]
    if data.get("Config", {}).get("Labels", {}).get("io.javaqa.model-quota") != "true":
        raise ValueError("Refusing a container not explicitly labelled io.javaqa.model-quota=true")
    return data


def fingerprint(path):
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def data_hashes(directory):
    result = {}
    for path in sorted(directory.rglob("*")):
        if path.is_symlink() or not path.resolve().is_relative_to(directory.resolve()):
            raise ValueError("Backup may not contain symlinks or external paths")
        if path.is_file():
            result[path.relative_to(directory).as_posix()] = fingerprint(path)
    return result


def backup(container, output, *, quiesced=False, leave_stopped=False):
    if not quiesced:
        raise ValueError("Stop Java model dispatch and drain first; pass --quiesced after doing so")
    info = inspect(container)
    running = bool(info["State"]["Running"])
    # A running server is required to record its actual configuration and write status.
    if not running:
        raise ValueError("Start the quota Redis in isolation before a verified backup")
    raw = command("exec", container, "redis-cli", "--json", "CONFIG", "GET", "appendonly", "appendfsync",
        "maxmemory-policy", "maxmemory", "save", "dir", "aof-load-truncated", "stop-writes-on-bgsave-error").stdout
    config = json.loads(raw)
    if isinstance(config, list):
        config = dict(zip(config[::2], config[1::2]))
    if config.get("dir") != "/data" or config.get("appendonly") != "yes" or config.get("maxmemory-policy") != "noeviction":
        raise ValueError("Not the expected durable /data quota configuration")
    output = Path(output).resolve()
    output.mkdir(parents=True, exist_ok=False)
    metadata = {"schema": "javaqa-model-quota-backup-v1", "created_at_utc": datetime.now(timezone.utc).isoformat(),
                "source_container": container, "image": info["Config"]["Image"], "config": config,
                "method": "dispatch-quiesced-graceful-stop-full-data-directory", "credentials_included": False}
    command("stop", "--time", "30", container)
    try:
        data = output / "data"
        data.mkdir()
        command("cp", container + ":/data/.", str(data))
        metadata["files"] = data_hashes(data)
        if not metadata["files"]:
            raise ValueError("Empty Redis backup")
        (output / "manifest.json").write_text(json.dumps(metadata, indent=2) + "\n", encoding="utf-8")
    finally:
        if not leave_stopped:
            command("start", container)
    return {"backup": str(output), "files": len(metadata["files"]), "manifest_sha256": fingerprint(output / "manifest.json")}


def verify(backup_directory):
    backup_directory = Path(backup_directory).resolve()
    metadata = json.loads((backup_directory / "manifest.json").read_text(encoding="utf-8"))
    if metadata.get("schema") != "javaqa-model-quota-backup-v1" or data_hashes(backup_directory / "data") != metadata["files"]:
        raise ValueError("Backup hash/content mismatch")
    return metadata


def restore(backup_directory, name, port):
    metadata = verify(backup_directory)
    if not re.fullmatch(r"javaqa-[a-z0-9][a-z0-9-]{1,60}", name) or not 1024 <= port <= 65535:
        raise ValueError("Choose a NEW javaqa-* container name and explicit loopback port")
    volume = name + "-data"
    password = os.getenv("MODEL_QUOTA_REDIS_PASSWORD", "")
    if len(password) < 32:
        raise ValueError("Provide a new private MODEL_QUOTA_REDIS_PASSWORD (32+ characters) for the restored instance")
    if command("inspect", name, check=False).returncode == 0 or command("volume", "inspect", volume, check=False).returncode == 0:
        raise ValueError("Restore targets must not already exist; no existing data may be overwritten")
    command("volume", "create", "--label", "io.javaqa.model-quota=true", volume)
    config = metadata["config"]
    redis_args = ["redis-server", "--dir", "/data", "--appendonly", "yes", "--maxmemory-policy", "noeviction", "--requirepass", password]
    for key in ("appendfsync", "maxmemory", "save", "aof-load-truncated", "stop-writes-on-bgsave-error"):
        if key in config:
            redis_args += ["--" + key, config[key]]
    # Credentials are intentionally configured separately; loopback-only restoration remains isolated from Java.
    command("create", "--name", name, "--label", "io.javaqa.model-quota=true", "-p", f"127.0.0.1:{port}:6379",
        "--mount", f"type=volume,source={volume},target=/data", metadata["image"], *redis_args)
    command("cp", str(Path(backup_directory).resolve() / "data" / ".") + "/.", name + ":/data")
    command("start", name)
    for _ in range(60):
        if command("exec", name, "redis-cli", "ping", check=False).stdout.strip() == "PONG":
            return {"restored_container": name, "volume": volume, "port": port, "java_dispatch_enabled": False}
        time.sleep(0.2)
    raise RuntimeError("Restored Redis did not become healthy; container and volume retained for inspection")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="action", required=True)
    b = sub.add_parser("backup")
    b.add_argument("--container", required=True); b.add_argument("--output", type=Path, required=True)
    b.add_argument("--quiesced", action="store_true"); b.add_argument("--leave-stopped", action="store_true")
    v = sub.add_parser("verify"); v.add_argument("--backup", type=Path, required=True)
    r = sub.add_parser("restore"); r.add_argument("--backup", type=Path, required=True)
    r.add_argument("--name", required=True); r.add_argument("--port", type=int, required=True)
    args = parser.parse_args()
    if args.action == "backup":
        result = backup(args.container, args.output, quiesced=args.quiesced, leave_stopped=args.leave_stopped)
    elif args.action == "restore":
        result = restore(args.backup, args.name, args.port)
    else:
        result = {"verified": True, "files": len(verify(args.backup)["files"])}
    print(json.dumps(result))


if __name__ == "__main__":
    main()
