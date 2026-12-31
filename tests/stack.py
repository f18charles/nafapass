"""Manage a local Notifications/Platform stack for E2E tests."""

from __future__ import annotations

import os
import shutil
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from typing import IO

from tests.harness import NotificationStack, RabbitAdmin, http_request, psql, redis_flushall

ROOT = Path(__file__).resolve().parent.parent
EXE = ".exe" if os.name == "nt" else ""

URLS = {
    "identity": "http://127.0.0.1:8082",
    "billing": "http://127.0.0.1:8083",
    "events": "http://127.0.0.1:8084",
    "booking": "http://127.0.0.1:8081",
    "ticketing": "http://127.0.0.1:8085",
    "notifications": "http://127.0.0.1:8086",
    "fake": "http://127.0.0.1:8091",
}


def _run(command: list[str], cwd: Path | None = None, env: dict[str, str] | None = None, check: bool = True) -> None:
    result = subprocess.run(command, cwd=cwd, env=env, capture_output=True, text=True)
    if check and result.returncode != 0:
        raise RuntimeError(f"command failed: {' '.join(command)}\n{result.stdout}\n{result.stderr}")


class Stack:
    def __init__(self) -> None:
        self.root = ROOT
        self.urls = URLS
        self.rabbit = RabbitAdmin()
        self.client = NotificationStack(URLS, self.rabbit)
        self.log_dir = Path(tempfile.gettempdir()) / "nafapass-e2e-logs"
        self.log_dir.mkdir(parents=True, exist_ok=True)
        self.processes: list[tuple[str, subprocess.Popen[bytes], IO[bytes]]] = []
        self.specs: dict[str, tuple[list[str], Path, dict[str, str]]] = {}

    def start(self) -> None:
        if os.environ.get("E2E_USE_RUNNING") == "1":
            self._wait_services()
            return
        try:
            self._start_infra()
            self._prepare_database()
            self._ensure_binaries()
            self._start_fake_provider()
            self._start_service("identity", [self._java(), "-jar", "target/identity-0.1.0.jar"], ROOT / "services/identity", self._identity_env())
            self._start_service("billing", [self._java(), "-jar", "target/billing-0.1.0.jar"], ROOT / "services/billing", self._billing_env())
            self._start_service("events", [str(self._binary("events"))], ROOT / "services/events", self._events_env())
            self._start_service("booking", [str(self._binary("booking"))], ROOT / "services/booking", self._booking_env())
            self._start_service("ticketing", [str(self._binary("ticketing"))], ROOT / "services/ticketing", self._ticketing_env())
            self._start_service("notifications", [str(self._binary("notifications"))], ROOT / "services/notifications", self._notifications_env())
            self._wait_services()
        except Exception:
            self.stop()
            raise

    def stop(self) -> None:
        for name, process, log in reversed(self.processes):
            if process.poll() is None:
                try:
                    process.terminate()
                except OSError:
                    pass
                try:
                    process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    process.kill()
            log.close()
        self.processes.clear()

    def reset(self) -> None:
        psql(
            """
            DO $$
            DECLARE r record;
            BEGIN
              FOR r IN
                SELECT schemaname, tablename FROM pg_tables
                WHERE schemaname IN ('identity','events','booking','billing','ticketing','notifications')
                  AND tablename NOT IN ('schema_migrations','flyway_schema_history','_sqlx_migrations')
              LOOP
                EXECUTE format('TRUNCATE TABLE %I.%I RESTART IDENTITY CASCADE', r.schemaname, r.tablename);
              END LOOP;
            END $$;
            """
        )
        redis_flushall()
        self.rabbit.purge_known()
        self.client.configure_fake(mode="success", delay_ms=0, duplicate_count=1, reset=True)

    def restart_service(self, name: str) -> None:
        spec = self.specs[name]
        for index, (proc_name, process, log) in enumerate(self.processes):
            if proc_name != name:
                continue
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    process.kill()
            log.close()
            self.processes.pop(index)
            break
        self._start_service(name, spec[0], spec[1], spec[2])
        self._wait_service(name, "/health/ready")

    def _start_infra(self) -> None:
        _run(["docker", "compose", "-f", "infra/compose.yaml", "up", "-d", "postgres", "redis", "rabbitmq"])
        for container in ("nafapass-postgres", "nafapass-redis", "nafapass-rabbitmq"):
            deadline = time.monotonic() + 60
            while time.monotonic() < deadline:
                result = subprocess.run(
                    ["docker", "inspect", "--format", "{{.State.Health.Status}}", container],
                    capture_output=True,
                    text=True,
                )
                if result.stdout.strip() == "healthy":
                    break
                time.sleep(1)
            else:
                raise RuntimeError(f"{container} did not become healthy")

    def _prepare_database(self) -> None:
        psql(
            """
            DO $$
            DECLARE s text;
            BEGIN
              FOREACH s IN ARRAY ARRAY['identity','events','booking','billing','ticketing','notifications'] LOOP
                EXECUTE format('DROP SCHEMA IF EXISTS %I CASCADE', s);
                EXECUTE format('CREATE SCHEMA %I', s);
                EXECUTE format('GRANT USAGE, CREATE ON SCHEMA %I TO %I', s, s || '_user');
                EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA %I TO %I', s, s || '_user');
                EXECUTE format('GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA %I TO %I', s, s || '_user');
                EXECUTE format('ALTER DEFAULT PRIVILEGES IN SCHEMA %I GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO %I', s, s || '_user');
                EXECUTE format('ALTER DEFAULT PRIVILEGES IN SCHEMA %I GRANT USAGE, SELECT ON SEQUENCES TO %I', s, s || '_user');
              END LOOP;
            END $$;
            """
        )

    def _ensure_binaries(self) -> None:
        rebuild = os.environ.get("E2E_REBUILD") == "1"
        mvnw = ROOT / ("services/identity/mvnw.cmd" if os.name == "nt" else "services/identity/mvnw")
        if rebuild or not (ROOT / "services/identity/target/identity-0.1.0.jar").exists():
            _run([str(mvnw), "-q", "-DskipTests", "package"], ROOT / "services/identity")
        mvnw = ROOT / ("services/billing/mvnw.cmd" if os.name == "nt" else "services/billing/mvnw")
        if rebuild or not (ROOT / "services/billing/target/billing-0.1.0.jar").exists():
            _run([str(mvnw), "-q", "-DskipTests", "package"], ROOT / "services/billing")
        for service, binary in (("booking", "booking"), ("ticketing", "ticketing")):
            path = ROOT / f"services/{service}/target/debug/{binary}{EXE}"
            if rebuild or not path.exists():
                _run(["cargo", "build", "--bin", binary], ROOT / f"services/{service}")
        for service, package, binary in (
            ("events", "./cmd/server", "events"),
            ("notifications", "./cmd/worker", "notifications"),
        ):
            path = ROOT / f"services/{service}/bin/{binary}{EXE}"
            if rebuild or not path.exists():
                path.parent.mkdir(parents=True, exist_ok=True)
                _run(["go", "build", "-o", str(path), package], ROOT / f"services/{service}")

    @staticmethod
    def _binary(service: str) -> Path:
        if service in ("booking", "ticketing"):
            return ROOT / f"services/{service}/target/debug/{service}{EXE}"
        return ROOT / f"services/{service}/bin/{service}{EXE}"

    @staticmethod
    def _java() -> str:
        java = shutil.which("java")
        if not java:
            raise RuntimeError("java executable not found")
        return java

    def _start_fake_provider(self) -> None:
        log = open(self.log_dir / "fake.log", "wb")
        process = subprocess.Popen(
            [
                sys.executable,
                "-m",
                "fake_payment_provider",
                "--port",
                "8091",
                "--secret",
                "fake-secret",
                "--callback-url",
                "http://127.0.0.1:8083/api/v1/billing/callbacks/fake",
            ],
            cwd=ROOT / "tools",
            stdout=log,
            stderr=subprocess.STDOUT,
        )
        self.processes.append(("fake", process, log))

    def _start_service(self, name: str, command: list[str], cwd: Path, env: dict[str, str]) -> None:
        self.specs[name] = (command, cwd, env)
        log = open(self.log_dir / f"{name}.log", "wb")
        full_env = os.environ.copy()
        full_env.update(env)
        process = subprocess.Popen(command, cwd=cwd, env=full_env, stdout=log, stderr=subprocess.STDOUT)
        self.processes.append((name, process, log))

    def _base_env(self) -> dict[str, str]:
        return {
            "RABBITMQ_URL": "amqp://guest:guest@localhost:5672/%2f",
            "RABBITMQ_EXCHANGE": ".events",
            "AUTH_JWKS_URL": "http://127.0.0.1:8082/api/v1/identity/.well-known/jwks.json",
            "AUTH_ISSUER": "nafapass-identity",
            "OUTBOX_POLL_MS": "200",
        }

    def _identity_env(self) -> dict[str, str]:
        env = self._base_env()
        env.update(
            {
                "IDENTITY_HTTP_PORT": "8082",
                "DATABASE_URL": "jdbc:postgresql://localhost:5432/nafapass?currentSchema=identity",
                "DATABASE_USER": "identity_user",
                "DATABASE_PASSWORD": "identity_user_pw",
                "MIGRATIONS_DIR": "migrations",
                "REDIS_HOST": "localhost",
                "REDIS_PORT": "6379",
                "IDENTITY_BCRYPT_STRENGTH": "4",
                "IDENTITY_OTP_PHONE_LIMIT": "1000",
                "IDENTITY_OTP_IP_LIMIT": "10000",
                "IDENTITY_OTP_SPEND_CAP": "10000",
            }
        )
        return env

    def _billing_env(self) -> dict[str, str]:
        env = self._base_env()
        env.update(
            {
                "BILLING_HTTP_PORT": "8083",
                "DATABASE_URL": "jdbc:postgresql://localhost:5432/nafapass?currentSchema=billing",
                "DATABASE_USER": "billing_user",
                "DATABASE_PASSWORD": "billing_user_pw",
                "MIGRATIONS_DIR": "migrations",
                "FAKE_PROVIDER_URL": "http://127.0.0.1:8091",
                "FAKE_PROVIDER_WEBHOOK_SECRET": "fake-secret",
                "BILLING_INVOICE_LINK_HMAC_SECRET": "test-invoice-link-secret",
                "BILLING_CALLBACK_URL": "http://127.0.0.1:8083/api/v1/billing/callbacks/fake",
                "RECONCILE_DELAY": "PT1S",
                "RECONCILE_MIN_AGE": "PT1S",
                "REFUND_RETRY_POLL_MS": "500",
                "REFUND_RETRY_BASE_DELAY": "PT1S",
                "REFUND_MAX_ATTEMPTS": "2",
            }
        )
        return env

    def _events_env(self) -> dict[str, str]:
        env = self._base_env()
        env.update(
            {
                "EVENTS_HTTP_ADDR": "127.0.0.1:8084",
                "DATABASE_URL": "postgres://events_user:events_user_pw@localhost:5432/nafapass",
                "IDENTITY_RPC_URL": "http://127.0.0.1:8082",
                "BOOKING_RPC_URL": "http://127.0.0.1:8081",
                "BILLING_RPC_URL": "http://127.0.0.1:8083",
                "COMPLETION_POLL_MS": "500",
            }
        )
        return env

    def _booking_env(self) -> dict[str, str]:
        env = self._base_env()
        env.update(
            {
                "BOOKING_HTTP_ADDR": "127.0.0.1:8081",
                "DATABASE_URL": "postgres://booking_user:booking_user_pw@localhost:5432/nafapass",
                "REDIS_URL": "redis://localhost:6379",
                "RABBITMQ_BOOKING_QUEUE": "booking.inbox",
                "RABBITMQ_CONSUMER_TAG": "booking-e2e",
                "EXPIRY_POLL_MS": "500",
                "HOLDER_ID_ENCRYPTION_KEY": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
            }
        )
        return env

    def _ticketing_env(self) -> dict[str, str]:
        env = self._base_env()
        env.update(
            {
                "TICKETING_HTTP_ADDR": "127.0.0.1:8085",
                "DATABASE_URL": "postgres://ticketing_user:ticketing_user_pw@localhost:5432/nafapass",
                "RABBITMQ_TICKETING_QUEUE": "ticketing.inbox",
                "RABBITMQ_CONSUMER_TAG": "ticketing-e2e",
                "TICKET_LINK_HMAC_SECRET": "test-ticket-link-secret",
            }
        )
        return env

    def _notifications_env(self) -> dict[str, str]:
        env = self._base_env()
        env.update(
            {
                "NOTIFICATIONS_HTTP_ADDR": "127.0.0.1:8086",
                "DATABASE_URL": "postgres://notifications_user:notifications_user_pw@localhost:5432/nafapass",
                "NOTIFICATIONS_TICKET_LINK_BASE_URL": "http://127.0.0.1:8085/api/v1/ticketing/tickets",
                "NOTIFICATIONS_DISPATCH_POLL_MS": "200",
                "NOTIFICATIONS_BULK_RATE_PER_SECOND": "200",
            }
        )
        return env

    def _wait_services(self) -> None:
        checks = {
            "identity": "/health/ready",
            "billing": "/health/ready",
            "events": "/health/ready",
            "booking": "/health/ready",
            "ticketing": "/health/ready",
            "notifications": "/health/ready",
            "fake": "/health",
        }
        for name, path in checks.items():
            self._wait_service(name, path)

    def _wait_service(self, name: str, path: str, timeout: float = 120.0) -> None:
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            response = http_request("GET", self.urls[name] + path, timeout=2)
            if response.status == 200:
                return
            time.sleep(0.5)
        log_path = self.log_dir / f"{name}.log"
        tail = log_path.read_text(errors="replace")[-2000:] if log_path.exists() else ""
        raise RuntimeError(f"{name} did not become ready\n{tail}")

    def health_summary(self) -> str:
        return ", ".join(f"{name}={url}" for name, url in self.urls.items())
