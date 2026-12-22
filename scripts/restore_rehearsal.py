#!/usr/bin/env python3
"""Automated local backup and restore rehearsal for Meridian Pay native state (OPS-702)."""
import argparse
import datetime
import hashlib
import json
import os
from pathlib import Path
import shutil
import signal
import subprocess
import sys
import time
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
SQL_CONSTRAINTS = (
    ("meridian", ROOT / "tests/database/ledger_constraints.sql"),
    ("meridian", ROOT / "tests/database/movement_constraints.sql"),
    ("meridian", ROOT / "tests/database/dispute_constraints.sql"),
    ("meridian", ROOT / "tests/database/webhook_constraints.sql"),
    ("meridian_settlements", ROOT / "tests/database/settlement_constraints.sql"),
)


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(65536), b""):
            digest.update(chunk)
    return digest.hexdigest()


def ensure_disjoint_target(source: Path, target: Path, label: str) -> None:
    if target == source or source in target.parents or target in source.parents:
        raise ValueError(f"{label} ({target}) must be disjoint from source state ({source})")
    if target.exists() and any(target.iterdir()):
        raise ValueError(f"{label} ({target}) must be empty or not yet exist")


def validate_source_state(source: Path) -> dict:
    pg_dir = source / "postgres"
    pg_version = pg_dir / "PG_VERSION"
    provider_state = source / "provider-state.json"
    if not pg_version.is_file():
        raise ValueError(f"Source state missing PostgreSQL cluster: {pg_version}")
    if (pg_dir / "postmaster.pid").exists():
        raise ValueError("Source PostgreSQL appears to be running (postmaster.pid exists); stop stack before coordinated backup")
    if not provider_state.is_file():
        raise ValueError(f"Source state missing provider snapshot: {provider_state}")
    # Verify provider-state.json is valid JSON before copying.
    json.loads(provider_state.read_text(encoding="utf-8"))
    return {
        "pgVersion": pg_version.read_text(encoding="utf-8").strip(),
        "providerStateSha256": sha256_file(provider_state),
        "providerStateBytes": provider_state.stat().st_size,
    }


def copy_coordinated_state(src: Path, dst: Path) -> None:
    dst.mkdir(parents=True, exist_ok=True)
    shutil.copytree(src / "postgres", dst / "postgres")
    shutil.copy2(src / "provider-state.json", dst / "provider-state.json")


def perform_backup_and_restore(source: Path, backup: Path, restore: Path) -> dict:
    source = source.resolve()
    backup = backup.resolve()
    restore = restore.resolve()
    ensure_disjoint_target(source, backup, "backup-dir")
    ensure_disjoint_target(source, restore, "restore-state")
    if backup == restore or backup in restore.parents or restore in backup.parents:
        raise ValueError("backup-dir and restore-state must be disjoint")

    before = validate_source_state(source)
    copy_coordinated_state(source, backup)
    manifest = {
        "createdAt": datetime.datetime.now(datetime.timezone.utc).isoformat(),
        "sourceState": str(source),
        **before,
    }
    (backup / "backup-manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")

    copy_coordinated_state(backup, restore)
    restored_sha = sha256_file(restore / "provider-state.json")
    if restored_sha != before["providerStateSha256"]:
        raise RuntimeError("Restored provider-state.json checksum mismatch")

    after = validate_source_state(source)
    if after != before:
        raise RuntimeError("Source state changed during backup/restore copy")
    return manifest


def http_json(url: str, headers: dict | None = None) -> dict:
    req = urllib.request.Request(url, headers=headers or {})
    with urllib.request.urlopen(req, timeout=5) as response:
        if response.status != 200:
            raise RuntimeError(f"Unexpected status {response.status} from {url}")
        return json.load(response)


def await_ready(url: str, process: subprocess.Popen, timeout_s: int = 120) -> None:
    deadline = time.monotonic() + timeout_s
    while time.monotonic() < deadline:
        if process.poll() is not None:
            raise RuntimeError(f"Restored stack exited early with code {process.returncode}")
        try:
            body = http_json(url)
            if body.get("status") == "UP":
                return
        except Exception:
            time.sleep(1)
    raise RuntimeError(f"Timed out waiting for {url}")


def verify_restored_stack(args, restore: Path, manifest: dict) -> dict:
    env = os.environ.copy()
    env.update({
        "MERIDIAN_LOCAL_STATE": str(restore),
        "SKIP_BUILD": "true",
        "LOCAL_DB_PORT": str(args.db_port),
        "CORE_PORT": str(args.core_port),
        "LOCAL_PROVIDER_PORT": str(args.provider_port),
        "LOCAL_REPORTING_PORT": str(args.reporting_port),
        "LOCAL_GATEWAY_PORT": str(args.gateway_port),
        "LOCAL_NOTIFICATION_PORT": str(args.notification_port),
        "LOCAL_MERCHANT_PORT": str(args.merchant_port),
        "LOCAL_RISK_PORT": str(args.risk_port),
        "LOCAL_SETTLEMENT_PORT": str(args.settlement_port),
    })
    ops_headers = {"X-Ops-Secret": env.get("OPS_SECRET", "local-ops-secret")}
    stack = subprocess.Popen([sys.executable, str(ROOT / "scripts/local_stack.py")], cwd=ROOT, env=env)
    try:
        core_url = f"http://127.0.0.1:{args.core_port}"
        merchant_url = f"http://127.0.0.1:{args.merchant_port}"
        provider_url = f"http://127.0.0.1:{args.provider_port}"

        await_ready(f"{core_url}/ready", stack)
        await_ready(f"{merchant_url}/ready", stack)
        await_ready(f"{provider_url}/ready", stack)

        health = http_json(f"{core_url}/ops/v1/operational-health", headers=ops_headers)
        migrations = health.get("migrations", [])
        if not migrations:
            raise RuntimeError("Restored database has empty migration history")

        merchant_checked = None
        if args.merchant_id:
            merchant = http_json(f"{merchant_url}/ops/v1/merchants/{args.merchant_id}", headers=ops_headers)
            if merchant.get("merchantId") != args.merchant_id:
                raise RuntimeError(f"Merchant mismatch after restore: expected {args.merchant_id}")
            merchant_checked = args.merchant_id

        for dbname, sql_file in SQL_CONSTRAINTS:
            subprocess.run(
                [
                    "psql", "-v", "ON_ERROR_STOP=1",
                    "-h", "127.0.0.1", "-p", str(args.db_port),
                    "-U", "meridian", "-d", dbname,
                    "-f", str(sql_file),
                ],
                cwd=ROOT,
                check=True,
                capture_output=True,
                text=True,
            )

        return {
            "status": "VERIFIED",
            "migrationsVerified": len(migrations),
            "providerStateSha256": manifest["providerStateSha256"],
            "merchantVerified": merchant_checked,
            "constraintsVerified": len(SQL_CONSTRAINTS),
            "restoreState": str(restore),
        }
    finally:
        if stack.poll() is None:
            stack.send_signal(signal.SIGTERM)
            try:
                stack.wait(timeout=20)
            except subprocess.TimeoutExpired:
                stack.kill()
                stack.wait()


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source-state", required=True, type=Path, help="Stopped source MERIDIAN_LOCAL_STATE directory")
    parser.add_argument("--backup-dir", required=True, type=Path, help="Empty target directory for coordinated backup")
    parser.add_argument("--restore-state", required=True, type=Path, help="Empty disposable directory for restored state")
    parser.add_argument("--merchant-id", default=None, help="Known merchant ID to verify after restore")
    parser.add_argument("--dry-run", action="store_true", help="Copy and verify coordinated backup/restore artifacts without starting services")
    parser.add_argument("--db-port", type=int, default=15532)
    parser.add_argument("--core-port", type=int, default=18080)
    parser.add_argument("--provider-port", type=int, default=18081)
    parser.add_argument("--reporting-port", type=int, default=18082)
    parser.add_argument("--gateway-port", type=int, default=18083)
    parser.add_argument("--notification-port", type=int, default=18084)
    parser.add_argument("--merchant-port", type=int, default=18085)
    parser.add_argument("--risk-port", type=int, default=18086)
    parser.add_argument("--settlement-port", type=int, default=18087)
    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    manifest = perform_backup_and_restore(args.source_state, args.backup_dir, args.restore_state)
    if args.dry_run:
        summary = {"status": "DRY_RUN_VERIFIED", **manifest, "restoreState": str(args.restore_state.resolve())}
        print(json.dumps(summary, indent=2))
        return 0
    summary = verify_restored_stack(args, args.restore_state.resolve(), manifest)
    print(json.dumps(summary, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
