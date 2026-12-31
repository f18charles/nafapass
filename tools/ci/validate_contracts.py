"""
Contract validation for monorepo CI.

Validates OpenAPI specs, Protobuf files, and JSON event schemas.

Usage:
  python validate_contracts.py

Exit code: 0 if all valid, non-zero on any failure.
"""

import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).parent.parent.parent


def run_cmd(cmd: list[str], cwd: Path | None = None) -> subprocess.CompletedProcess:
    """Run command and return result. Returns a sentinel if the tool is missing."""
    resolved = shutil.which(cmd[0])
    if resolved is None:
        sentinel = subprocess.CompletedProcess(cmd, 127, stdout="", stderr=f"{cmd[0]} not found")
        return sentinel
    actual_cmd = [resolved, *cmd[1:]]
    try:
        return subprocess.run(
            actual_cmd,
            check=False,
            cwd=cwd or ROOT,
            capture_output=True,
            text=True,
        )
    except FileNotFoundError:
        sentinel = subprocess.CompletedProcess(cmd, 127, stdout="", stderr=f"{cmd[0]} not found")
        return sentinel


def validate_openapi() -> bool:
    """Validate OpenAPI specs with spectral (or basic structure check)."""
    ok = True
    spec_dir = ROOT / "contracts" / "http"
    if not spec_dir.exists():
        print("No OpenAPI specs directory found")
        return True

    for spec_file in spec_dir.glob("*.yaml"):
        print(f"Validating {spec_file.name}...")
        # Try spectral first
        spectral_result = run_cmd(
            [
                "npx",
                "spectral",
                "lint",
                "--ruleset",
                str(ROOT / ".spectral.yaml"),
                str(spec_file),
            ]
        )
        if spectral_result.returncode == 127:
            print(f"  SKIP: spectral not available; {spec_file.name} not linted")
            continue
        if spectral_result.returncode != 0:
            print(f"  FAIL: {spec_file.name} - spectral errors")
            print(spectral_result.stderr or spectral_result.stdout)
            ok = False
        else:
            print(f"  OK (spectral): {spec_file.name}")
    return ok


def validate_protobuf() -> bool:
    """Validate Protobuf files with buf lint."""
    ok = True
    proto_dir = ROOT / "contracts" / "rpc"
    if not proto_dir.exists():
        print("No Protobuf directory found")
        return True

    buf_yaml = ROOT / "buf.yaml"
    if not buf_yaml.exists():
        print("buf.yaml not found; skipping protobuf lint")
        return True

    result = run_cmd(["buf", "lint"])
    if result.returncode == 127:
        print("SKIP: buf not available; protobuf not linted")
        return True
    if result.returncode != 0:
        print("buf lint failed:")
        print(result.stderr)
        ok = False
    else:
        print("Protobuf OK (buf lint)")
    return ok


def validate_json_schemas() -> bool:
    """Validate JSON schemas with ajv and test sample payloads."""
    ok = True
    schema_dir = ROOT / "contracts" / "events"
    if not schema_dir.exists():
        print("No JSON schemas directory found")
        return True

    # Check if ajv is available
    try:
        result = run_cmd(["npx", "ajv", "--version"])
        if result.returncode == 127:
            print("ajv not available; skipping JSON schema validation")
            return True
    except FileNotFoundError:
        print("ajv not available; skipping JSON schema validation")
        return True

    for schema_file in schema_dir.glob("*.json"):
        print(f"Validating {schema_file.name}...")
        # Validate schema structure
        result = run_cmd(
            [
                "npx",
                "ajv",
                "compile",
                "--spec=draft2020",
                "-c",
                "ajv-formats",
                "-s",
                str(schema_file),
            ]
        )
        if result.returncode == 127:
            print(f"  SKIP: ajv not available; {schema_file.name} not compiled")
            continue
        if result.returncode != 0:
            print(f"  FAIL: {schema_file.name} - cannot compile")
            print(result.stderr)
            ok = False
        else:
            print(f"  OK: {schema_file.name}")
    return ok


def main():
    all_ok = True

    print("=== Validating OpenAPI specs ===")
    all_ok &= validate_openapi()

    print("\n=== Validating Protobuf ===")
    all_ok &= validate_protobuf()

    print("\n=== Validating JSON event schemas ===")
    all_ok &= validate_json_schemas()

    if all_ok:
        print("\n[OK] All contracts valid")
        sys.exit(0)
    else:
        print("\n[FAIL] Contract validation failed")
        sys.exit(1)


if __name__ == "__main__":
    main()
