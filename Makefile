SHELL := sh
COMPOSE_FILE := infra/compose.yaml
COMPOSE := docker compose -f $(COMPOSE_FILE)

IMAGE_NAMESPACE ?= fco1000
IMAGE_TAG ?= latest
WEB_PORT ?= 3000
SERVICE ?=

export NAFAPASS_IMAGE_NAMESPACE := $(IMAGE_NAMESPACE)
export NAFAPASS_IMAGE_TAG := $(IMAGE_TAG)
export NAFAPASS_WEB_PORT := $(WEB_PORT)

SERVICES := postgres redis rabbitmq gateway fake-payment-provider identity events booking billing ticketing notifications web
PULL_SERVICES := postgres redis rabbitmq gateway identity events booking billing ticketing notifications web

.PHONY: help up down reset status logs restart pull build check-images

.DEFAULT_GOAL := help

help:
	@echo "NafaPass local stack commands:"
	@echo "  make help                         Show this help"
	@echo "  make up                           Start full stack from local images (fails if any image is missing)"
	@echo "  make down                         Stop and remove all containers (keeps volumes)"
	@echo "  make reset                        Stop and remove all containers and volumes"
	@echo "  make status                       Show container state, health, and ports for every service"
	@echo "  make logs                         Follow logs for all services"
	@echo "  make logs SERVICE=booking         Follow logs for one service"
	@echo "  make restart                      Restart all services"
	@echo "  make restart SERVICE=booking      Restart one service"
	@echo "  make pull                         Pull published/public images used by the stack"
	@echo "  make build                        Build all local NafaPass images and tag them $(IMAGE_TAG)"
	@echo ""
	@echo "Variables: IMAGE_NAMESPACE=$(IMAGE_NAMESPACE) IMAGE_TAG=$(IMAGE_TAG) WEB_PORT=$(WEB_PORT)"

check-images:
	@missing=""; \
	for image in $$($(COMPOSE) config --images | sort -u); do \
		if ! docker image inspect "$$image" >/dev/null 2>&1; then \
			missing="$$missing $$image"; \
		fi; \
	done; \
	if [ -n "$$missing" ]; then \
		echo "Preflight failed. Missing local images:"; \
		for image in $$missing; do echo "  - $$image"; done; \
		echo "Run 'make build' to build local images or 'make pull' to pull published/public images."; \
		exit 1; \
	fi

up: check-images
	@$(COMPOSE) up -d --no-build --pull never
	@echo "NafaPass stack started."
	@echo "Web:     http://localhost:$(WEB_PORT)"
	@echo "Gateway: http://localhost:8080"

down:
	@$(COMPOSE) down --remove-orphans

reset:
	@$(COMPOSE) down -v --remove-orphans

status:
	@printf "%-26s %-12s %-12s %s\n" "SERVICE" "STATE" "HEALTH" "PORTS"
	@for service in $(SERVICES); do \
		cid=$$($(COMPOSE) ps -aq "$$service" 2>/dev/null | head -n 1); \
		if [ -z "$$cid" ]; then \
			printf "%-26s %-12s %-12s %s\n" "$$service" "missing" "-" "-"; \
		else \
			state=$$(docker inspect --format '{{.State.Status}}' "$$cid"); \
			health=$$(docker inspect --format '{{if .State.Health}}{{.State.Health.Status}}{{else}}-{{end}}' "$$cid"); \
			ports=$$(docker port "$$cid" 2>/dev/null | tr '\n' ' '); \
			printf "%-26s %-12s %-12s %s\n" "$$service" "$$state" "$$health" "$$ports"; \
		fi; \
	done

logs:
	@$(COMPOSE) logs -f $(SERVICE)

restart:
	@$(COMPOSE) restart $(SERVICE)

pull:
	@$(COMPOSE) pull $(PULL_SERVICES)

build:
	@docker build -t $(IMAGE_NAMESPACE)/nafapass-booking:$(IMAGE_TAG) services/booking
	@docker build -t $(IMAGE_NAMESPACE)/nafapass-ticketing:$(IMAGE_TAG) services/ticketing
	@docker build -t $(IMAGE_NAMESPACE)/nafapass-events:$(IMAGE_TAG) services/events
	@docker build -t $(IMAGE_NAMESPACE)/nafapass-notifications:$(IMAGE_TAG) services/notifications
	@docker build -t $(IMAGE_NAMESPACE)/nafapass-identity:$(IMAGE_TAG) services/identity
	@docker build -t $(IMAGE_NAMESPACE)/nafapass-billing:$(IMAGE_TAG) services/billing
	@docker build -t $(IMAGE_NAMESPACE)/nafapass-web:$(IMAGE_TAG) web
	@docker build -t nafapass-fake-payment-provider:$(IMAGE_TAG) -f tools/fake_payment_provider/Dockerfile .
