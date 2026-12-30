#!/usr/bin/env python3
"""
Hygiene checks for monorepo CI.

- Scans for committed secrets (.env, *.key, *.pem, id_rsa*)
- Verifies .env.example exists per service
- Verifies required service files exist (README.md, .env.example, Dockerfile, migrations/)

Usage:
  python check_hygiene.py

Exit code: 0 if all checks pass, non-zero on any failure.
"""

import sys
from pathlib import Path
from typing import List, Tuple


ROOT = Path(__file__).parent.parent.parent


SECRET_PATTERNS = [
    ".env",
    "*.key",
    "*.pem",
    "*.p12",
    "*.pfx",
    "*.keystore",
    "*.jks",
    "id_rsa*",
    "id_ed25519",
    "*.npmrc",
    "*.env.*",
    "*.pfx",
    ".git-credentials",
    "aws/credentials",
    "aws/config",
]


REQUIRED_SERVICE_FILES = [
    "README.md",
    ".env.example",
    "Dockerfile",
    "migrations",
]


def find_secret_files() -> List[Path]:
    """Find files matching secret patterns."""
    found = []
    for pattern in SECRET_PATTERNS:
        for f in ROOT.rglob(pattern):
            if f.is_file() and ".git" not in f.parts:
                # Skip known allowed files
                if f.name in (".env.example", ".env.sample", ".env.template"):
                    continue
                found.append(f)
    return found


def check_service_files() -> List[Tuple[str, str]]:
    """Check each service has required files. Returns list of (service, missing_file)."""
    missing = []
    services_dir = ROOT / "services"
    if not services_dir.exists():
        return missing

    for svc_dir in services_dir.iterdir():
        if not svc_dir.is_dir():
            continue
        svc_name = svc_dir.name
        for req in REQUIRED_SERVICE_FILES:
            path = svc_dir / req
            if not path.exists():
                missing.append((svc_name, req))
    return missing


def main():
    all_ok = True

    # 1. Secret scan
    print("=== Scanning for committed secrets ===")
    secrets = find_secret_files()
    if secrets:
        print("[FAIL] Found potential secret files:")
        for f in secrets:
            print(f"  {f.relative_to(ROOT)}")
        all_ok = False
    else:
        print("[OK] No secret files found")

    # 2. Service required files
    print("\n=== Checking service required files ===")
    missing = check_service_files()
    if missing:
        print("[FAIL] Missing required files:")
        for svc, req in missing:
            print(f"  {svc}: missing {req}")
        all_ok = False
    else:
        print("[OK] All services have required files")

    if all_ok:
        print("\n[OK] All hygiene checks passed")
        sys.exit(0)
    else:
        print("\n[FAIL] Hygiene checks failed")
        sys.exit(1)


if __name__ == "__main__":
    main()
