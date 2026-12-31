"""CLI entry point for the load testing harness.

Usage:
    python -m load_tests --scenario all
    python -m load_tests --scenario booking500 --base-url http://localhost:8080
"""

from __future__ import annotations

import argparse
import json
import sys

from load_tests.fixtures import prepare_booking_fixture, prepare_ticketing_fixture
from load_tests.harness import print_report
from load_tests.scenarios import (
    SCENARIOS,
    scenario_booking_500_for_50,
    scenario_notifications_storm,
    scenario_ticketing_20_gates,
)
from tests.harness import NotificationStack, RabbitAdmin

DEFAULT_URLS = {
    "identity": "http://127.0.0.1:8082",
    "billing": "http://127.0.0.1:8083",
    "events": "http://127.0.0.1:8084",
    "booking": "http://127.0.0.1:8081",
    "ticketing": "http://127.0.0.1:8085",
    "notifications": "http://127.0.0.1:8086",
    "fake": "http://127.0.0.1:8091",
}


def main() -> None:
    parser = argparse.ArgumentParser(description="Run load test scenarios")
    parser.add_argument(
        "--scenario",
        choices=list(SCENARIOS.keys()) + ["all"],
        default="all",
        help="Which scenario(s) to run (default: all)",
    )
    parser.add_argument("--base-url", help="Use one gateway URL for all services")
    for service in ("identity", "events", "booking", "billing", "ticketing", "notifications"):
        parser.add_argument(f"--{service}-url", default=None, help=f"{service} service URL")
    parser.add_argument("--json", action="store_true", help="Output results as JSON")
    args = parser.parse_args()

    urls = dict(DEFAULT_URLS)
    if args.base_url:
        for service in ("identity", "events", "booking", "billing", "ticketing", "notifications"):
            urls[service] = args.base_url
    for service in ("identity", "events", "booking", "billing", "ticketing", "notifications"):
        override = getattr(args, f"{service}_url")
        if override:
            urls[service] = override

    client = NotificationStack(urls, RabbitAdmin())
    results = []
    if args.scenario in ("all", "booking500"):
        fixture = prepare_booking_fixture(client)
        results.append(
            scenario_booking_500_for_50(
                urls["booking"],
                fixture["event_id"],
                fixture["ticket_type_id"],
                auth_tokens=fixture["auth_tokens"],
            )
        )
    if args.scenario in ("all", "ticket20"):
        fixture = prepare_ticketing_fixture(client)
        results.append(
            scenario_ticketing_20_gates(
                urls["ticketing"],
                fixture["event_id"],
                fixture["ticket_code"],
                staff_token=fixture["staff_token"],
            )
        )
    if args.scenario in ("all", "notif_storm"):
        results.append(scenario_notifications_storm())

    if args.json:
        output = []
        for result in results:
            output.append(
                {
                    "name": result.name,
                    "total_requests": result.total_requests,
                    "success_count": result.success_count,
                    "failure_count": result.failure_count,
                    "error_distribution": result.error_distribution,
                    "latency_ms_p50": round(result.latency_ms_p50, 2),
                    "latency_ms_p90": round(result.latency_ms_p90, 2),
                    "latency_ms_p99": round(result.latency_ms_p99, 2),
                    "latency_ms_min": round(result.latency_ms_min, 2),
                    "latency_ms_max": round(result.latency_ms_max, 2),
                    "assertions_passed": result.assertions_passed,
                    "assertion_messages": result.assertion_messages,
                    "duration_seconds": round(result.duration_seconds, 3),
                }
            )
        print(json.dumps(output, indent=2))
    else:
        for result in results:
            print_report(result)

    any_failed = not all(result.assertions_passed for result in results)
    sys.exit(1 if any_failed else 0)


if __name__ == "__main__":
    main()
