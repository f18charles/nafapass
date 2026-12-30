# Tools

Python developer and testing tooling for the event-booking-ms platform.

## CI Scripts (`tools/ci/`)

### Change Detection (`tools/ci/detect_changes.py`)

Computes changed paths vs. `main` (or base branch) and emits a JSON matrix of affected components.

**Usage:**
```bash
# Compare against main (default)
python tools/ci/detect_changes.py

# Compare against a specific base ref
python tools/ci/detect_changes.py --base v1.0 --head HEAD

# Output:
# {
#   "services": ["booking", "ticketing"],
#   "contracts": true,
#   "infra": false,
#   "tools": false
# }
```

**How it's used in CI:** The `detect-changes` job in `.github/workflows/ci.yml` runs this script to decide which language jobs to trigger.

---

### Contract Validation (`tools/ci/validate_contracts.py`)

Validates OpenAPI specs, Protobuf files, and JSON event schemas.

**Usage:**
```bash
python tools/ci/validate_contracts.py
```

**What it checks:**
- OpenAPI YAML specs (basic structure; full linting via `spectral` if available)
- Protobuf files (via `buf lint` if `buf.yaml` exists)
- JSON Schemas (via `ajv` if available)

**Exit code:** 0 if all valid, non-zero on any failure.

---

### Hygiene Checks (`tools/ci/check_hygiene.py`)

Scans for committed secrets and verifies required service files exist.

**Usage:**
```bash
python tools/ci/check_hygiene.py
```

**What it checks:**
- No committed `.env`, `*.key`, `*.pem`, `id_rsa*` files
- Each service has `README.md`, `.env.example`, `Dockerfile`, `migrations/`
- Skips `.env.example`, `.env.sample`, `.env.template` (allowed files)

**Exit code:** 0 if all checks pass, non-zero on any failure.

---

## Python Dependencies

```
ruff==0.4.0
pytest==8.2.0
```

Install:
```bash
pip install -r tools/requirements.txt
```

---

## Running Tests

```bash
# Run all CI script tests
pytest tools/ci/ -v

# Lint
ruff check tools/ci/
```
