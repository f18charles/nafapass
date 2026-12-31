# Load Test Baseline

Recorded locally on the project dev laptop (4-core i5 / 8 GB RAM target).

## Setup

- PostgreSQL 16, Redis 7, RabbitMQ 3 from `infra/compose.yaml`.
- All six services and the fake payment provider run as local processes.
- `NOTIFICATIONS_BULK_RATE_PER_SECOND=200` for the automated storm check (service
  default is 10).
- No other load tests or builds running during measurement.

## Results

| Scenario | Requests | Result | p50 (ms) | p90 (ms) | p99 (ms) | Max (ms) | Duration |
|---|---:|---|---:|---:|---:|---:|---:|
| `booking500` | 500 | 50/500 holds succeeded, 0 oversold | 96.67 | 121.49 | 210.40 | 275.05 | 1.12 s |
| `ticket20` | 20 | 1/20 admitted, 19 already used | 218.56 | 248.94 | 254.65 | 254.87 | 0.28 s |
| `notif_storm` | 1050 | 50/50 OTPs sent, 1000/1000 bulk sent | 1591.02 | 3228.68 | 3628.38 | 3628.38 | 8.26 s |

Notification storm priority check:

- OTP p99: `292.5 ms`
- Bulk cancellation p99: `3628.4 ms`
- Result: PASS (`OTP p99 < cancellation p99`)

## Process memory observed

Service process working set (Identity, Billing, Events, Booking, Ticketing,
Notifications, fake provider) was about `1.36 GB` before load and `1.40 GB` after all
three scenarios. Docker Desktop/PostgreSQL/Redis/RabbitMQ memory is additional; total
local stack stays comfortably within 8 GB when only these services run.

## Reproduce

```bash
docker compose -f infra/compose.yaml up -d postgres redis rabbitmq
python -m pytest tests/test_load_scenarios.py -q
# or with services already running:
cd tools && python -m load_tests --scenario all
```
