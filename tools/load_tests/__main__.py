"""CLI entry point for the load testing harness.

Usage:
    python -m load_tests --scenario booking500 --base-url http://localhost:8080
    python -m load_tests --scenario all --base-url http://localhost:8080
"""

import argparse
import json
import sys

from load_tests.harness import print_report
from load_tests.scenarios import run_all, SCENARIOS


def main() -> None:
    parser = argparse.ArgumentParser(description="Run load test scenarios")
    parser.add_argument(
        "--scenario",
        choices=list(SCENARIOS.keys()) + ["all"],
        default="all",
        help="Which scenario(s) to run (default: all)",
    )
    parser.add_argument(
        "--base-url",
        default="http://localhost:8080",
        help="Base URL of the API gateway (default: http://localhost:8080)",
    )
    parser.add_argument(
        "--json",
        action="store_true",
        help="Output results as JSON (for CI reporting)",
    )
    args = parser.parse_args()

    results = run_all(base_url=args.base_url, scenario=args.scenario)

    if args.json:
        output = []
        for r in results:
            output.append({
                "name": r.name,
                "total_requests": r.total_requests,
                "success_count": r.success_count,
                "failure_count": r.failure_count,
                "error_distribution": r.error_distribution,
                "latency_ms_p50": round(r.latency_ms_p50, 2),
                "latency_ms_p90": round(r.latency_ms_p90, 2),
                "latency_ms_p99": round(r.latency_ms_p99, 2),
                "latency_ms_min": round(r.latency_ms_min, 2),
                "latency_ms_max": round(r.latency_ms_max, 2),
                "assertions_passed": r.assertions_passed,
                "assertion_messages": r.assertion_messages,
                "duration_seconds": round(r.duration_seconds, 3),
            })
        print(json.dumps(output, indent=2))
    else:
        for r in results:
            print_report(r)

    # Exit non-zero if any assertion failed
    any_failed = not all(r.assertions_passed for r in results)
    sys.exit(1 if any_failed else 0)


if __name__ == "__main__":
    main()
