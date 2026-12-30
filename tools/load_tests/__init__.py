"""Load testing harness for concurrency verification.

Scenarios:
- booking500: 500 parallel buyers competing for 50 seats (no overselling)
- ticket20: 20 gates scanning the same code simultaneously (single entry)
- notif_storm: thousands of cancellation notices alongside priority OTPs

Run: python -m load_tests --scenario all --base-url http://localhost:8080
"""
