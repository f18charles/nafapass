"""Check local NafaPass images against their source contexts.

Each built image carries a ``nafapass.source-hash`` label. ``make build``
rebuilds only images whose label is missing or differs from the current
source hash. ``make up`` warns when existing local images are stale.
"""

from __future__ import annotations

import fnmatch
import hashlib
import json
import os
import subprocess
import sys
from dataclasses import dataclass
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
LABEL = "nafapass.source-hash"
ALWAYS_SKIP_DIRS = {
    ".git",
    "__pycache__",
    "node_modules",
    "target",
    "dist",
    "coverage",
    "test-results",
    "playwright-report",
    "bin",
    ".venv",
    "venv",
}
ALWAYS_SKIP_FILES = {
    ".DS_Store",
}
ALWAYS_SKIP_SUFFIXES = (".tsbuildinfo",)


@dataclass(frozen=True)
class ImageSpec:
    name: str
    image: str
    context: str
    dockerfile: str
    hash_root: str


def image_specs() -> list[ImageSpec]:
    namespace = os.environ.get("NAFAPASS_IMAGE_NAMESPACE", "fco1000")
    tag = os.environ.get("NAFAPASS_IMAGE_TAG", "latest")
    return [
        ImageSpec("booking", f"{namespace}/nafapass-booking:{tag}", "services/booking", "services/booking/Dockerfile", "services/booking"),
        ImageSpec("ticketing", f"{namespace}/nafapass-ticketing:{tag}", "services/ticketing", "services/ticketing/Dockerfile", "services/ticketing"),
        ImageSpec("events", f"{namespace}/nafapass-events:{tag}", "services/events", "services/events/Dockerfile", "services/events"),
        ImageSpec("notifications", f"{namespace}/nafapass-notifications:{tag}", "services/notifications", "services/notifications/Dockerfile", "services/notifications"),
        ImageSpec("identity", f"{namespace}/nafapass-identity:{tag}", "services/identity", "services/identity/Dockerfile", "services/identity"),
        ImageSpec("billing", f"{namespace}/nafapass-billing:{tag}", "services/billing", "services/billing/Dockerfile", "services/billing"),
        ImageSpec("web", f"{namespace}/nafapass-web:{tag}", "web", "web/Dockerfile", "web"),
        ImageSpec("fake-payment-provider", f"nafapass-fake-payment-provider:{tag}", ".", "tools/fake_payment_provider/Dockerfile", "tools/fake_payment_provider"),
    ]


def _load_dockerignore(context: Path) -> list[str]:
    ignore_file = context / ".dockerignore"
    if not ignore_file.is_file():
        return []
    patterns: list[str] = []
    for line in ignore_file.read_text(encoding="utf-8").splitlines():
        stripped = line.strip()
        if stripped and not stripped.startswith("#"):
            patterns.append(stripped)
    return patterns


def _matches_pattern(rel: str, pattern: str) -> bool:
    pattern = pattern.lstrip("/")
    if pattern.endswith("/"):
        prefix = pattern.rstrip("/")
        return rel == prefix or rel.startswith(prefix + "/") or f"/{prefix}/" in f"/{rel}/"
    if "/" not in pattern:
        return fnmatch.fnmatch(Path(rel).name, pattern)
    if fnmatch.fnmatch(rel, pattern):
        return True
    if pattern.startswith("**/") and fnmatch.fnmatch(rel, pattern[3:]):
        return True
    return False


def _is_ignored(rel: str, patterns: list[str]) -> bool:
    ignored = False
    for raw in patterns:
        negated = raw.startswith("!")
        pattern = raw[1:] if negated else raw
        if _matches_pattern(rel, pattern):
            ignored = not negated
    return ignored


def source_hash(hash_root: str, base: Path = ROOT) -> str:
    """Return a stable content hash for files under ``hash_root``."""
    root = base / hash_root
    patterns = _load_dockerignore(root)
    digest = hashlib.sha256()

    for current, dirs, files in os.walk(root):
        rel_dir = Path(current).relative_to(root).as_posix()
        kept_dirs = []
        for name in sorted(dirs):
            rel = name if rel_dir == "." else f"{rel_dir}/{name}"
            if name in ALWAYS_SKIP_DIRS or _is_ignored(rel, patterns):
                continue
            kept_dirs.append(name)
        dirs[:] = kept_dirs

        for name in sorted(files):
            rel = name if rel_dir == "." else f"{rel_dir}/{name}"
            if name in ALWAYS_SKIP_FILES or name.endswith(ALWAYS_SKIP_SUFFIXES):
                continue
            if name != "Dockerfile" and _is_ignored(rel, patterns):
                continue
            path = Path(current) / name
            if not path.is_file():
                continue
            digest.update(rel.encode("utf-8"))
            digest.update(b"\0")
            digest.update(path.read_bytes())
            digest.update(b"\0")

    return digest.hexdigest()


def _run_docker(args: list[str], check: bool = False) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        ["docker", *args],
        check=check,
        cwd=ROOT,
        capture_output=True,
        text=True,
    )


def _image_label(image: str) -> tuple[bool, str | None]:
    """Return (exists, label). Missing label is returned as None."""
    resolved = _run_docker(["image", "inspect", image])
    if resolved.returncode != 0:
        return False, None
    inspected = _run_docker(
        ["image", "inspect", "--format", f'{{{{ index .Config.Labels "{LABEL}" }}}}', image]
    )
    if inspected.returncode != 0:
        return True, None
    label = inspected.stdout.strip()
    if not label or label == "<no value>":
        return True, None
    return True, label


def _git_last_change_ts(hash_root: str) -> float | None:
    result = subprocess.run(
        ["git", "log", "--no-merges", "-1", "--format=%ct", "--", hash_root],
        cwd=ROOT,
        capture_output=True,
        text=True,
    )
    if result.returncode != 0 or not result.stdout.strip():
        return None
    return float(result.stdout.strip())


def _git_dirty(hash_root: str) -> bool:
    result = subprocess.run(
        ["git", "status", "--porcelain", "--", hash_root],
        cwd=ROOT,
        capture_output=True,
        text=True,
    )
    return result.returncode == 0 and bool(result.stdout.strip())


def _image_created_ts(image: str) -> float | None:
    from datetime import datetime, timezone

    result = _run_docker(["image", "inspect", "--format", "{{.Created}}", image])
    if result.returncode != 0:
        return None
    value = result.stdout.strip()
    if len(value) < 19:
        return None
    try:
        stamp = datetime.strptime(value[:19], "%Y-%m-%dT%H:%M:%S")
    except ValueError:
        return None
    return stamp.replace(tzinfo=timezone.utc).timestamp()


def _legacy_stale(spec: ImageSpec) -> bool:
    """Legacy images built before source-hash labels existed."""
    if _git_dirty(spec.hash_root):
        return True
    last_change = _git_last_change_ts(spec.hash_root)
    created = _image_created_ts(spec.image)
    if last_change is None or created is None:
        return True
    return last_change > created


def _is_stale(spec: ImageSpec) -> tuple[bool, bool]:
    """Return (stale, exists)."""
    exists, label = _image_label(spec.image)
    if not exists:
        return True, False
    if label is not None:
        return label != source_hash(spec.hash_root), True
    return _legacy_stale(spec), True


def build() -> int:
    specs = image_specs()
    stale = [spec for spec in specs if _is_stale(spec)[0]]
    if not stale:
        print("All local NafaPass images are up to date.")
        return 0

    for spec in stale:
        exists = _image_label(spec.image)[0]
        action = "Rebuilding" if exists else "Building"
        print(f"{action} {spec.image} from {spec.context} ...")
        digest = source_hash(spec.hash_root)
        cmd = [
            "build",
            "-t",
            spec.image,
            "--label",
            f"{LABEL}={digest}",
            "-f",
            spec.dockerfile,
            spec.context,
        ]
        result = _run_docker(cmd)
        if result.returncode != 0:
            sys.stderr.write(result.stdout)
            sys.stderr.write(result.stderr)
            return result.returncode
    print(f"Built {len(stale)} out-of-date image{'s' if len(stale) != 1 else ''}.")
    return 0


def warn_stale() -> int:
    stale: list[ImageSpec] = []
    for spec in image_specs():
        is_stale, exists = _is_stale(spec)
        if exists and is_stale:
            stale.append(spec)
    if not stale:
        return 0
    print("Warning: local images are older than their source:")
    for spec in stale:
        print(f"  - {spec.image}")
    print("Run 'make build' to rebuild only the out-of-date images.")
    return 0


def _remote_label(image: str) -> str | None:
    result = _run_docker(
        [
            "buildx",
            "imagetools",
            "inspect",
            "--format",
            "{{ json .Image.Config.Labels }}",
            image,
        ]
    )
    if result.returncode != 0:
        return None
    try:
        labels = json.loads(result.stdout.strip() or "null")
    except (json.JSONDecodeError, ValueError):
        return None
    if not isinstance(labels, dict):
        return None
    value = labels.get(LABEL)
    return value if isinstance(value, str) and value else None


def _push_image(image: str) -> int:
    print(f"Pushing {image} ...")
    return subprocess.run(["docker", "push", image], cwd=ROOT, check=False).returncode


def push() -> int:
    specs = [spec for spec in image_specs() if spec.name != "fake-payment-provider"]
    problems: list[str] = []
    for spec in specs:
        exists, local_label = _image_label(spec.image)
        if not exists:
            problems.append(f"{spec.image} is missing; run 'make build' first")
            continue
        if local_label is None or local_label != source_hash(spec.hash_root):
            problems.append(f"{spec.image} is out of date; run 'make build' first")

    if problems:
        print("Cannot push yet:")
        for problem in problems:
            print(f"  - {problem}")
        return 1

    to_push = []
    for spec in specs:
        _exists, local_label = _image_label(spec.image)
        remote_label = _remote_label(spec.image)
        if remote_label == local_label:
            print(f"Up to date: {spec.image}")
            continue
        to_push.append(spec)

    if not to_push:
        print("All Docker Hub images are up to date.")
        return 0

    for spec in to_push:
        code = _push_image(spec.image)
        if code != 0:
            return code
    print(f"Pushed {len(to_push)} image{'s' if len(to_push) != 1 else ''}.")
    return 0


def main(argv: list[str]) -> int:
    if len(argv) != 2 or argv[1] not in {"build", "warn-stale", "push"}:
        print(
            "Usage: python tools/ci/image_state.py <build|warn-stale|push>",
            file=sys.stderr,
        )
        return 2
    if argv[1] == "build":
        return build()
    if argv[1] == "push":
        return push()
    return warn_stale()


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
