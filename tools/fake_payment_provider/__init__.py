"""Fake payment provider for Billing development and testing.

Stdlib-only HTTP server simulating a payment provider (M-Pesa/card-like):
asynchronous webhooks, duplicate/delayed/lost/forged/wrong-amount callbacks,
slow responses, refunds with configurable failure, and a status-query
endpoint for reconciliation.

Run standalone:
    python -m fake_payment_provider --port 8091
"""
