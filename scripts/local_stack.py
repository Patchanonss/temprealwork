#!/usr/bin/env python3
"""Run the native development stack in the foreground with persistent local data."""
import os
from pathlib import Path
import signal
import subprocess
import time
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
STATE = (ROOT / os.getenv("MERIDIAN_LOCAL_STATE", ".local")).resolve()
DATABASE = STATE / "postgres"
DB_PORT = os.getenv("LOCAL_DB_PORT", "15432")
CORE_PORT = os.getenv("CORE_PORT", "8080")
PROVIDER_PORT = os.getenv("LOCAL_PROVIDER_PORT", "8081")
REPORTING_PORT = os.getenv("LOCAL_REPORTING_PORT", "8082")
GATEWAY_PORT = os.getenv("LOCAL_GATEWAY_PORT", "8083")
NOTIFICATION_PORT = os.getenv("LOCAL_NOTIFICATION_PORT", "8084")
MERCHANT_PORT = os.getenv("LOCAL_MERCHANT_PORT", "8085")
RISK_PORT = os.getenv("LOCAL_RISK_PORT", "8086")
SETTLEMENT_PORT = os.getenv("LOCAL_SETTLEMENT_PORT", "8087")


def run(*command, **kwargs):
    return subprocess.run(command, cwd=ROOT, check=True, **kwargs)


def healthy(url, processes):
    for _ in range(60):
        for process in processes:
            if process.poll() is not None:
                raise RuntimeError(f"Service exited with code {process.returncode}")
        try:
            with urllib.request.urlopen(url, timeout=1) as response:
                if response.status == 200:
                    return
        except OSError:
            pass
        time.sleep(1)
    raise RuntimeError(f"Service did not become ready: {url}")


def start_database():
    if not (DATABASE / "PG_VERSION").exists():
        run("initdb", "-D", str(DATABASE), "-U", "meridian", "-A", "trust",
            "--no-locale", "-E", "UTF8")
    status = subprocess.run(("pg_ctl", "-D", str(DATABASE), "status"),
                            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    if status.returncode == 0:
        raise RuntimeError("The local database is already running. Stop that stack first.")
    run("pg_ctl", "-D", str(DATABASE), "-l", str(STATE / "postgres.log"),
        "-o", f"-p {DB_PORT} -h 127.0.0.1 -k /tmp", "-w", "start")


def ensure_databases():
    base = ("psql", "-h", "127.0.0.1", "-p", DB_PORT, "-U", "meridian")
    for dbname in ("meridian", "meridian_merchants", "meridian_risk", "meridian_settlements"):
        result = run(*base, "-d", "postgres", "-Atc",
                     f"SELECT 1 FROM pg_database WHERE datname='{dbname}'", capture_output=True, text=True)
        if result.stdout.strip() != "1":
            run("createdb", "-h", "127.0.0.1", "-p", DB_PORT, "-U", "meridian", dbname)


def launch():
    STATE.mkdir(parents=True, exist_ok=True)
    if os.getenv("SKIP_BUILD") != "true":
        run("make", "build")
    processes = []
    started_database = False
    try:
        start_database()
        started_database = True
        ensure_databases()
        environment = os.environ.copy()
        environment.setdefault("PROVIDER_SECRET", "local-simulation-secret")
        environment.setdefault("OPS_SECRET", "local-ops-secret")
        environment.setdefault("INTERNAL_SECRET", "local-internal-secret")
        environment.setdefault("NOTIFICATION_SECRET", "local-notification-secret")
        environment.setdefault("WEBHOOK_ALLOWED_ORIGINS", f"http://127.0.0.1:{NOTIFICATION_PORT}")
        environment.setdefault("LEGACY_MERCHANT_ACCESS", "true")
        environment.setdefault("ALLOW_LEGACY_OPS_SECRET", "true")
        environment.setdefault("KAFKA_ENABLED", "false")
        environment.setdefault("REDIS_ENABLED", "false")
        environment.setdefault("REDIS_HOST", "127.0.0.1")
        environment.setdefault("REDIS_PORT", "6379")
        environment.update({
            "DATABASE_URL": f"jdbc:postgresql://127.0.0.1:{DB_PORT}/meridian",
            "DATABASE_USER": "meridian",
            "MERCHANT_DATABASE_URL": f"jdbc:postgresql://127.0.0.1:{DB_PORT}/meridian_merchants",
            "MERCHANT_DATABASE_USER": "meridian",
            "RISK_DATABASE_URL": f"jdbc:postgresql://127.0.0.1:{DB_PORT}/meridian_risk",
            "RISK_DATABASE_USER": "meridian",
            "SETTLEMENT_DATABASE_URL": f"jdbc:postgresql://127.0.0.1:{DB_PORT}/meridian_settlements",
            "SETTLEMENT_DATABASE_USER": "meridian",
            "CORE_PORT": CORE_PORT,
            "MERCHANT_PORT": MERCHANT_PORT,
            "RISK_PORT": RISK_PORT,
            "SETTLEMENT_PORT": SETTLEMENT_PORT,
            "MERCHANT_MANAGEMENT_URL": f"http://127.0.0.1:{MERCHANT_PORT}",
            "RISK_ENGINE_URL": f"http://127.0.0.1:{RISK_PORT}",
            "SETTLEMENT_OPERATIONS_URL": f"http://127.0.0.1:{SETTLEMENT_PORT}",
            "PROVIDER_BIND": f"127.0.0.1:{PROVIDER_PORT}",
            "PROVIDER_URL": f"http://127.0.0.1:{PROVIDER_PORT}",
            "CALLBACK_URL": f"http://127.0.0.1:{CORE_PORT}/internal/v1/provider-callbacks",
            "PROVIDER_STATE_FILE": str(STATE / "provider-state.json"),
            "FINANCIAL_CORE_URL": f"http://127.0.0.1:{CORE_PORT}",
            "REPORTING_BIND": f"127.0.0.1:{REPORTING_PORT}",
            "REPORTING_URL": f"http://127.0.0.1:{REPORTING_PORT}",
            "GATEWAY_BIND": f"127.0.0.1:{GATEWAY_PORT}",
            "NOTIFICATION_BIND": f"127.0.0.1:{NOTIFICATION_PORT}",
        })
        processes.append(subprocess.Popen([str(ROOT / ".local" / "provider-gateway")], cwd=ROOT, env=environment))
        processes.append(subprocess.Popen(["java", "-jar", "services/merchant-management/target/merchant-management-0.1.0.jar"],
                                          cwd=ROOT, env=environment))
        processes.append(subprocess.Popen(["java", "-jar", "services/risk-engine/target/risk-engine-0.1.0.jar"],
                                          cwd=ROOT, env=environment))
        processes.append(subprocess.Popen(["java", "-jar", "services/settlement-operations/target/settlement-operations-0.1.0.jar"],
                                          cwd=ROOT, env=environment))
        processes.append(subprocess.Popen(["java", "-jar", "services/financial-core/target/financial-core-0.1.0.jar"],
                                          cwd=ROOT, env=environment))
        processes.append(subprocess.Popen([str(ROOT / ".local" / "reporting-worker")], cwd=ROOT, env=environment))
        processes.append(subprocess.Popen([str(ROOT / ".local" / "notification-service")], cwd=ROOT, env=environment))
        processes.append(subprocess.Popen([str(ROOT / ".local" / "merchant-gateway")], cwd=ROOT, env=environment))
        healthy(f"http://127.0.0.1:{MERCHANT_PORT}/ready", processes)
        healthy(f"http://127.0.0.1:{RISK_PORT}/ready", processes)
        healthy(f"http://127.0.0.1:{SETTLEMENT_PORT}/ready", processes)
        healthy(f"http://127.0.0.1:{CORE_PORT}/ready", processes)
        healthy(f"http://127.0.0.1:{PROVIDER_PORT}/health", processes)
        healthy(f"http://127.0.0.1:{REPORTING_PORT}/health", processes)
        healthy(f"http://127.0.0.1:{NOTIFICATION_PORT}/health", processes)
        healthy(f"http://127.0.0.1:{GATEWAY_PORT}/ready", processes)
        print(f"Merchant portal: http://127.0.0.1:{GATEWAY_PORT}/merchant/")
        print(f"Operations portal: http://127.0.0.1:{GATEWAY_PORT}/operations/")
        print("Meridian Pay is ready. Press Ctrl+C to stop.", flush=True)
        while all(process.poll() is None for process in processes):
            time.sleep(1)
        raise RuntimeError("A service exited unexpectedly")
    finally:
        for process in processes:
            if process.poll() is None:
                process.terminate()
        for process in processes:
            try:
                process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()
        if started_database:
            run("pg_ctl", "-D", str(DATABASE), "-m", "fast", "-w", "stop")


def stop(_signum, _frame):
    raise KeyboardInterrupt


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, stop)
    try:
        launch()
    except KeyboardInterrupt:
        pass
