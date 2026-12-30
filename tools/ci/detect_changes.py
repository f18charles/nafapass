#!/usr/bin/env python3
"""
Change detection for monorepo CI.

Computes changed paths vs. main (or base branch) and emits a JSON matrix of
affected components: services, contracts, infra, tools.

Usage:
  python detect_changes.py [--base main] [--head HEAD]
  python detect_changes.py --pr 123

Outputs JSON to stdout:
{
  "services": ["booking", "ticketing"],
  "contracts": true,
  "infra": false,
  "tools": false
}
"""

import json
import subprocess
import sys
import argparse
from pathlib import Path
from typing import List, Set, Dict


SERVICE_DIRS = {
    "booking": "services/booking",
    "ticketing": "services/ticketing",
    "billing": "services/billing",
    "identity": "services/identity",
    "events": "services/events",
    "notifications": "services/notifications",
}

CONTRACT_DIRS = ["contracts/http", "contracts/rpc", "contracts/events"]
INFRA_DIRS = ["infra", "docs/platform-conventions.md"]
TOOLS_DIRS = ["tools"]


def run_git_diff(base: str, head: str) -> List[str]:
    """Run git diff --name-only and return list of changed files."""
    try:
        result = subprocess.run(
            ["git", "diff", "--name-only", f"{base}..{head}"],
            capture_output=True,
            text=True,
            check=True,
        )
        files = [f.strip() for f in result.stdout.splitlines() if f.strip()]
        return files
    except subprocess.CalledProcessError as e:
        print(f"Error running git diff: {e}", file=sys.stderr)
        return []


def detect_changed_components(changed_files: List[str]) -> Dict:
    """Classify changed files into component categories."""
    services = set()
    contracts = False
    infra = False
    tools = False

    for f in changed_files:
        # Check service directories
        for svc, svc_path in SERVICE_DIRS.items():
            if f.startswith(svc_path + "/"):
                services.add(svc)
                break
        else:
            # Check contract directories
            if any(f.startswith(d + "/") for d in CONTRACT_DIRS):
                contracts = True
            # Check infra
            elif any(f.startswith(d + "/") for d in INFRA_DIRS) or f in INFRA_DIRS:
                infra = True
            # Check tools
            elif any(f.startswith(d + "/") for d in TOOLS_DIRS):
                tools = True

    return {
        "services": sorted(services),
        "contracts": contracts,
        "infra": infra,
        "tools": tools,
    }


def main():
    parser = argparse.ArgumentParser(description="Detect changed components in monorepo")
    parser.add_argument("--base", default="main", help="Base branch/ref (default: main)")
    parser.add_argument("--head", default="HEAD", help="Head ref (default: HEAD)")
    parser.add_argument("--pr", type=int, help="GitHub PR number (uses GitHub API to get base/head)")
    args = parser.parse_args()

    if args.pr:
        # For PR, we need to fetch the PR base/head
        # This would require gh CLI or GitHub API; simplified for now
        print(f"PR mode not fully implemented; use --base and --head", file=sys.stderr)
        sys.exit(1)

    changed_files = run_git_diff(args.base, args.head)
    if not changed_files:
        # No changes (e.g., first commit or empty diff) — run everything
        result = {
            "services": list(SERVICE_DIRS.keys()),
            "contracts": True,
            "infra": True,
            "tools": True,
        }
    else:
        result = detect_changed_components(changed_files)

    print(json.dumps(result))


if __name__ == "__main__":
    main()
