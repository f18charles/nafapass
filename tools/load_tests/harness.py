"""Load testing harness for concurrency verification.

Provides a small framework and pre-built scenarios for:
- Booking: 500 parallel buyers competing for 50 seats.
- Ticketing/Entry: 20 gates scanning the same ticket code simultaneously.
- Notifications: thousands of cancellation notices alongside priority OTP codes.

Reports pass/fail assertions, latency percentiles, and error distributions.
Run: python -m load_tests --scenario booking500 --base-url http://localhost:8080
"""

import json
import time
import urllib.request
import urllib.error
from concurrent.futures import ThreadPoolExecutor, as_completed
from dataclasses import dataclass, field
from typing import Any, Callable, Dict, List, Optional


# ---------------------------------------------------------------------------
# Result types
# ---------------------------------------------------------------------------

@dataclass
class ScenarioResult:
    """Result of a single load test scenario."""
    name: str
    total_requests: int
    success_count: int
    failure_count: int
    error_distribution: Dict[str, int] = field(default_factory=dict)
    latency_ms_p50: float = 0.0
    latency_ms_p90: float = 0.0
    latency_ms_p99: float = 0.0
    latency_ms_min: float = 0.0
    latency_ms_max: float = 0.0
    assertions_passed: bool = True
    assertion_messages: List[str] = field(default_factory=list)
    duration_seconds: float = 0.0


# ---------------------------------------------------------------------------
# HTTP helpers
# ---------------------------------------------------------------------------

def http_post(url: str, body: Optional[Dict[str, Any]] = None,
              headers: Optional[Dict[str, str]] = None,
              timeout: float = 10.0) -> tuple:
    """POST a JSON request and return (status_code, response_body_dict).

    Any network-level failure returns (0, {"error": ...}) so callers never
    see an exception.
    """
    data = json.dumps(body).encode() if body else None
    req = urllib.request.Request(
        url, data=data,
        headers={"Content-Type": "application/json", **(headers or {})},
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode()
            try:
                parsed = json.loads(raw) if raw else {}
            except json.JSONDecodeError:
                parsed = {"raw": raw}
            return resp.status, parsed
    except urllib.error.HTTPError as e:
        raw = e.read().decode()
        try:
            parsed = json.loads(raw) if raw else {}
        except json.JSONDecodeError:
            parsed = {"raw": raw}
        return e.code, parsed
    except Exception as e:
        # Connection refused, DNS failure, timeout, etc.
        return 0, {"error": str(e)}


def http_get(url: str, timeout: float = 10.0) -> tuple:
    """GET a URL and return (status_code, response_body_dict)."""
    req = urllib.request.Request(url)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode()
            try:
                parsed = json.loads(raw) if raw else {}
            except json.JSONDecodeError:
                parsed = {"raw": raw}
            return resp.status, parsed
    except urllib.error.HTTPError as e:
        return e.code, {"error": str(e)}
    except Exception as e:
        return 0, {"error": str(e)}


# ---------------------------------------------------------------------------
# Scenario runner
# ---------------------------------------------------------------------------

def run_scenario(
    name: str,
    base_url: str,
    worker_fn: Callable[[int], tuple],
    total_requests: int,
    concurrency: int,
) -> ScenarioResult:
    """
    Run a scenario by calling worker_fn(index) for each request in parallel.

    worker_fn should return (success: bool, error_code: str|None, latency_ms: float).
    """
    results = []
    start = time.time()

    with ThreadPoolExecutor(max_workers=concurrency) as pool:
        futures = {pool.submit(worker_fn, i): i for i in range(total_requests)}
        for fut in as_completed(futures):
            results.append(fut.result())

    duration = time.time() - start

    latencies = [r[2] for r in results]
    successes = [r for r in results if r[0]]
    failures = [r for r in results if not r[0]]

    # Error distribution
    error_dist: Dict[str, int] = {}
    for r in failures:
        code = r[1] or "unknown"
        error_dist[code] = error_dist.get(code, 0) + 1

    # Percentiles
    sorted_lats = sorted(latencies)

    def percentile(p: float) -> float:
        if not sorted_lats:
            return 0.0
        k = (len(sorted_lats) - 1) * p
        f = int(k)
        c = min(f + 1, len(sorted_lats) - 1)
        if f == c:
            return sorted_lats[f]
        return sorted_lats[f] + (sorted_lats[c] - sorted_lats[f]) * (k - f)

    result = ScenarioResult(
        name=name,
        total_requests=total_requests,
        success_count=len(successes),
        failure_count=len(failures),
        error_distribution=error_dist,
        latency_ms_p50=percentile(0.50),
        latency_ms_p90=percentile(0.90),
        latency_ms_p99=percentile(0.99),
        latency_ms_min=min(latencies) if latencies else 0.0,
        latency_ms_max=max(latencies) if latencies else 0.0,
        duration_seconds=duration,
    )
    return result


def print_report(result: ScenarioResult) -> None:
    """Print a human-readable report of the scenario result."""
    print(f"\n{'='*60}")
    print(f"  Scenario: {result.name}")
    print(f"{'='*60}")
    print(f"  Total requests:    {result.total_requests}")
    print(f"  Success:           {result.success_count}")
    print(f"  Failure:           {result.failure_count}")
    print(f"  Duration:          {result.duration_seconds:.2f}s")
    print("\n  Latency (ms):")
    print(f"    p50: {result.latency_ms_p50:8.2f}")
    print(f"    p90: {result.latency_ms_p90:8.2f}")
    print(f"    p99: {result.latency_ms_p99:8.2f}")
    print(f"    min: {result.latency_ms_min:8.2f}")
    print(f"    max: {result.latency_ms_max:8.2f}")

    if result.error_distribution:
        print("\n  Error distribution:")
        for code, count in sorted(result.error_distribution.items(), key=lambda x: -x[1]):
            print(f"    {code}: {count}")

    if result.assertion_messages:
        print("\n  Assertions:")
        for msg in result.assertion_messages:
            print(f"    {msg}")

    status = "PASS" if result.assertions_passed else "FAIL"
    print(f"\n  Result: {status}\n")
