#!/bin/bash
set -e

# RabbitMQ topology setup for nafapass local dev.
# Run after containers are up:
#   docker exec -i nafapass-rabbitmq bash infra/rabbitmq/setup.sh

# Enable priority queue plugin (already on via RABBITMQ_PRIORITY_QUEUE=on in compose)

# Default exchange (amq.default) – used for routing keys without binding

# Events topic exchange
 declare_exchange .events

# Booking exchange
 declare_exchange .booking

# Notifications priority exchange with DLQ
 declare_exchange .notifications

# DLQ for notifications
 declare_queue .notifications.dlq
 bind_queue .notifications.dlq .notifications

# Priority OTA queue
 declare_queue .notifications.ota
 bind_queue .notifications.ota .notifications routing_key="ota"

print "RabbitMQ topology declared."
