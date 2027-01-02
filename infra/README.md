# Local Stack (Docker Compose)

The repository root `Makefile` runs the full stack from local images. The stack includes PostgreSQL, Redis, RabbitMQ, the nginx gateway, fake payment provider, six backend services, and the web app.

## Makefile commands

```bash
make help                       # list all targets
make up                         # start full stack from local latest images
make status                     # show state, health, and ports for every service
make logs                       # follow logs for all services
make logs SERVICE=booking       # follow logs for one service
make restart                    # restart all services
make restart SERVICE=booking    # restart one service
make down                       # stop and remove all containers (keeps volumes)
make reset                      # stop, remove containers, and remove volumes
make pull                       # pull published/public images used by the stack
make build                      # build only missing or out-of-date local NafaPass images
make push                       # push only Docker Hub images whose source hash differs from local
```

`make up` uses local images only. It checks every image referenced by the full stack first and exits with the missing image list without starting any container if one is absent. It warns when an existing local image is older than its source. Run `make build` to create or refresh only out-of-date local NafaPass images, and `make pull` to fetch published and public images. Fake payment provider is built locally, is not pulled, and is not pushed.

`make push` checks the `nafapass.source-hash` label on local images and Docker Hub images, then pushes only images whose source hash differs. Run `make build` first; it refuses to push missing or stale local images.

Local image names default to `fco1000/nafapass-<service>:latest`, with fake payment provider at `nafapass-fake-payment-provider:latest`. Override with `IMAGE_NAMESPACE=<namespace>` or `IMAGE_TAG=<tag>`.

## Manual infrastructure-only start

```bash
docker compose -f infra/compose.yaml up -d postgres redis rabbitmq
```

The full stack is also defined directly in `infra/compose.yaml`; `docker compose -f infra/compose.yaml up` starts every service.

## Stop and reset manually

```bash
docker compose -f infra/compose.yaml down      # stop and remove all containers
docker compose -f infra/compose.yaml down -v   # also removes volumes (drops data)
```

Infrastructure ports (PostgreSQL, Redis, RabbitMQ) are bound to `127.0.0.1` only.
PostgreSQL uses password authentication; the local development password is `postgres`.

## Ports

| Service | Host port |
|---|---|
| NGINX gateway | 8080 |
| Web | 3000 (`NAFAPASS_WEB_PORT`) |
| PostgreSQL | 5432 |
| Redis | 6379 |
| RabbitMQ | 5672 / 15672 management UI |
| Fake payment provider | 8091 |

## Connection strings (no real secrets)

| Service | Host | Port | Default user | Default DB |
|---|---|---|---|---|
| PostgreSQL | localhost | 5432 | postgres / postgres (scram auth) | nafapass |
| Redis | localhost | 6379 | guest | — |
| RabbitMQ | localhost | 15672 | guest / guest (management UI) | — |
| NGINX gateway | localhost | 8080 | — | — |

## Verification

```bash
# Check all containers and health
make status

# Verify schemas and isolated users (run from the repo root)
docker exec -i -e PGPASSWORD=postgres nafapass-postgres psql -U postgres < infra/initdb.d/01-schemas.sql

# Verify cross-schema read is denied
# (run as postgres superuser):
#   docker exec -e PGPASSWORD=postgres nafapass-postgres psql -U postgres -d nafapass \
#     -c "SET ROLE events_user; SELECT count(*) FROM identity.users;" -- should error with permission denied

# Check RabbitMQ management UI at http://localhost:15672/guest/guest
# Check NGINX gateway health at http://localhost:8080/health
# Check web health at http://localhost:3000/health
```

## Init scripts

- `infra/initdb.d/01-schemas.sql` – creates 6 schemas + 6 isolated users; runs on first fresh PostgreSQL volume.
- `infra/rabbitmq/setup.sh` – declares exchanges, DLQ, priority queues; run once after `up` if queues are not declared by the services.
