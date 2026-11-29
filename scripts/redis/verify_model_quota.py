"""Run an isolated persistence/backup/restore drill. Does not touch existing Redis services."""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import socket
import secrets
import subprocess
import time

import redis
from model_quota_backup import backup, command, restore, verify

ROOT = Path(__file__).resolve().parents[2]


def free_port():
    with socket.socket() as server:
        server.bind(("127.0.0.1", 0))
        return server.getsockname()[1]


def ready(port):
    client = redis.Redis(host="127.0.0.1", port=port, password=os.environ["MODEL_QUOTA_REDIS_PASSWORD"], decode_responses=True, socket_timeout=2)
    for _ in range(100):
        try:
            if client.ping():
                return client
        except redis.RedisError:
            pass
        time.sleep(0.1)
    raise RuntimeError("Isolated Redis startup timeout")


def await_background(client, field):
    for _ in range(100):
        if not client.info("persistence")[field]:
            return
        time.sleep(0.1)
    raise RuntimeError("Background Redis operation did not finish")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--private-backup", type=Path, required=True)
    args = parser.parse_args()
    out = args.output.resolve(); out.mkdir(parents=True, exist_ok=False)
    if not args.private_backup.resolve().is_relative_to(ROOT / ".cache"):
        raise ValueError("Use a private .cache backup location, not a committed/evidence archive directory")
    name = "javaqa-quota-drill-" + datetime.now(timezone.utc).strftime("%Y%m%d%H%M%S")
    source = name + "-quota-redis-1"; restored = name + "-restored"
    if command("inspect", source, check=False).returncode == 0:
        raise ValueError("Drill names must be new")
    port = free_port(); restore_port = free_port()
    os.environ["MODEL_QUOTA_REDIS_PASSWORD"] = secrets.token_hex(32)
    env = {**os.environ, "MODEL_QUOTA_REDIS_PORT": str(port)}
    compose = ["docker", "compose", "-p", name, "-f", str(ROOT / "deploy/compose/model-quota-redis.yml")]
    steps = []
    def record(step, **values):
        steps.append({"step": step, **values})
        (out / "steps.json").write_text(json.dumps(steps, indent=2) + "\n", encoding="utf-8")
    try:
        result = subprocess.run(compose + ["up", "-d"], env=env, capture_output=True, text=True, timeout=60)
        (out / "compose.log").write_text(result.stdout + result.stderr, encoding="utf-8")
        result.check_returncode()
        client = ready(port)
        cfg = client.config_get("*")
        assert cfg["appendonly"] == "yes" and cfg["appendfsync"] == "everysec" and cfg["maxmemory-policy"] == "noeviction"
        client.set("verify:reservation", json.dumps({"state": "UNKNOWN", "tokens": 1250}))
        client.set("verify:dedup", "SETTLED", ex=3600)
        client.zadd("verify:weighted-window", {"attempt-1": time.time() * 1000})
        client.hset("verify:weights", "attempt-1", 1250)
        client.bgsave(); await_background(client, "rdb_bgsave_in_progress")
        assert client.info("persistence")["rdb_last_bgsave_status"] == "ok"
        record("aof_rdb_volume_config", passed=True)
        command("restart", source); client = ready(port)
        assert json.loads(client.get("verify:reservation"))["tokens"] == 1250
        record("normal_restart", passed=True)
        # Last-second writes can be lost with everysec; no zero-loss assertion is made.
        time.sleep(1.2)
        client.set("verify:last-second", "uncertain-last-write")
        client.bgrewriteaof()
        rewriting = bool(client.info("persistence")["aof_rewrite_in_progress"])
        command("kill", "--signal", "KILL", source); command("start", source); client = ready(port)
        assert json.loads(client.get("verify:reservation"))["state"] == "UNKNOWN"
        record("crash_restart", passed=True, rewrite_active_when_kill_requested=rewriting,
               last_second_write_present=client.get("verify:last-second") is not None, zero_loss_claim=False)
        client.config_set("maxmemory", 1)
        try:
            client.set("verify:must-fail-oom", "new-write")
            raise AssertionError("Expected noeviction OOM")
        except redis.exceptions.OutOfMemoryError:
            assert client.exists("verify:reservation")
        finally:
            client.config_set("maxmemory", 256 * 1024 * 1024)
        record("noeviction_oom", passed=True, existing_reservation_retained=True)
        command("exec", "--user", "root", source, "chmod", "555", "/data")
        try:
            client.bgsave(); await_background(client, "rdb_bgsave_in_progress")
            failed = client.info("persistence")["rdb_last_bgsave_status"] == "err"
            assert failed
            try:
                client.set("verify:must-fail-disk", "new-write")
                raise AssertionError("Expected stop-writes-on-bgsave-error")
            except redis.exceptions.ResponseError:
                pass
            record("persistence_write_failure", passed=True, rdb_last_bgsave_status="err", writes_rejected=True)
        finally:
            command("exec", "--user", "root", source, "chmod", "755", "/data")
            client.bgsave(); await_background(client, "rdb_bgsave_in_progress")
        data = backup(source, args.private_backup, quiesced=True)
        assert verify(args.private_backup)["files"]
        record("consistent_backup", passed=True, **data)
        data = restore(args.private_backup, restored, restore_port)
        recovered = ready(restore_port)
        assert recovered.get("verify:reservation") == client.get("verify:reservation")
        assert recovered.get("verify:dedup") == "SETTLED"
        assert recovered.hget("verify:weights", "attempt-1") == "1250"
        assert recovered.zcard("verify:weighted-window") == 1
        record("new_volume_restore", passed=True, **data)
        (out / "result.json").write_text(json.dumps({"passed": True, "steps": len(steps), "source": source,
            "restored": restored, "scope": "isolated durability drill, not capacity acceptance", "volumes_retained": True}, indent=2) + "\n", encoding="utf-8")
    finally:
        # Stop only containers created by this drill; retain volumes and backup for inspection.
        for container in (restored, source):
            if command("inspect", container, check=False).returncode == 0:
                command("stop", "--time", "30", container, check=False)


if __name__ == "__main__":
    main()
