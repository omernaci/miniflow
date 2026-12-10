# Install and run

## Requirements
- Java 21 (Maven is optional; the project ships the Maven Wrapper, so the commands below use `./mvnw`)
- Internet access from the browser (the editor loads Drawflow from the jsDelivr CDN)
- Optional: Docker and Docker Compose (for PostgreSQL and monitoring, or to run example services)

## Start
```bash
export MINIFLOW_ADMIN_PASSWORD='<choose-a-strong-password>'
./mvnw spring-boot:run        # http://localhost:8080
./mvnw test                  # runs the test suite (no external services needed)
```

Sign in as `admin`, or set `MINIFLOW_ADMIN_USERNAME` before starting to choose another username. Set
`MINIFLOW_API_TOKEN` to a separate secret (for example, the output of `openssl rand -hex 32`) for scripts
and authenticated webhooks or scrapes. Keep these settings in the process environment for JAR, IDE, and Docker launches.

On the first start, the MiniFlow monitoring workflows in src/main/resources/workflows (stats, error alert, weekly summary) 
are loaded; they need PostgreSQL and the miniflow-db / slack credentials. Data is kept in ./data/

## Build a jar
```bash
./mvnw -DskipTests package
java -jar target/miniflow-*.jar
```

## Use PostgreSQL instead of H2
```bash
# Set MINIFLOW_DB_PASSWORD in .env first. You can also set MINIFLOW_ENCRYPTION_KEY.
docker compose up -d          # PostgreSQL 16 on localhost:5432
export $(grep -v '^#' .env | xargs)
./mvnw spring-boot:run -Dspring-boot.run.profiles=postgres
```
In IntelliJ IDEA, set the active profile to `postgres` and add the variables from `.env` to the run configuration.
Tables are created automatically (`ddl-auto=update`).

Run `docker compose --profile app up -d --build` to start MiniFlow and PostgreSQL in Docker.

## Monitor with Prometheus and Grafana

Set `MINIFLOW_DB_PASSWORD` in `.env` and start the full stack:

```bash
docker compose --profile monitoring up
```

- MiniFlow is at [localhost:8080](http://localhost:8080). Set `MINIFLOW_PORT` to change its host port.
- Prometheus scrapes MiniFlow's `/actuator/prometheus` endpoint every 15 seconds. Check that the `miniflow` target is **UP** at [localhost:9090/targets](http://localhost:9090/targets).
- Sign in to Grafana as `admin` and open [MiniFlow Overview](http://localhost:3000/d/miniflow-overview/miniflow-overview). Set `GRAFANA_ADMIN_PASSWORD` in `.env` before the first start to choose the password. The local default is `admin`.

The dashboard shows total runs, failed runs, and estimated p95 duration per workflow since MiniFlow started. Run a workflow and wait for the next scrape to see data. The sample orders panel uses a counter from a Metric node. Import and run the example from the repository root:

```bash
curl -fsS -X POST http://localhost:8080/api/workflows/import \
  -H 'Content-Type: application/json' --data-binary @examples/workflows/monitoring-orders.json
curl -fsS -X POST http://localhost:8080/api/workflows/monitoring-orders/run \
  -H 'Content-Type: application/json' -d '{"status":"paid"}'
```

MiniFlow, Prometheus, and Grafana bind to localhost. Keep the metrics endpoint private if you put MiniFlow behind a reverse proxy. Run `docker compose --profile monitoring down` to stop the stack while keeping its named volumes.

## Configuration
Set environment variables to override the defaults in `src/main/resources/application.properties`.
Docker Compose reads values from your local `.env` file.

| Env variable | Default | Meaning |
|---|---|---|
| `MINIFLOW_PORT` | `8080` | HTTP port |
| `MINIFLOW_ADMIN_USERNAME` | `admin` | Username for the single UI administrator |
| `MINIFLOW_ADMIN_PASSWORD` | required | Password for UI sign-in. MiniFlow requires a non-blank value at startup |
| `MINIFLOW_API_TOKEN` | unset | Bearer token for API clients, protected webhooks, and protected Prometheus scrapes. Set it to enable token access |
| `MINIFLOW_WEBHOOK_PUBLIC` | `true` | Allow anonymous `/webhook/**` requests. Set `false` to require the bearer token |
| `MINIFLOW_PROMETHEUS_PUBLIC` | `false` | Set `true` to allow anonymous `/actuator/prometheus` scrapes |
| `MINIFLOW_DB_URL` | H2 file `./data/miniflow` (PostgreSQL `localhost:5432/miniflow` with the `postgres` profile) | JDBC URL |
| `MINIFLOW_DB_USERNAME` | `sa` / `miniflow` | Database user |
| `MINIFLOW_DB_PASSWORD` | empty for H2, **required** for PostgreSQL | Database password |
| `MINIFLOW_ENCRYPTION_KEY` | generated in `./data/encryption.key` | Key used to encrypt credentials. Always set it outside development |
| `MINIFLOW_DEFAULT_LOCALE` | `en` | Default UI language (`en` / `tr`); also used for errors in scheduled runs |
| `MINIFLOW_EXECUTION_RETENTION_DAYS` | `14` | History kept this many days (cleanup every night at 03:00) |
| `MINIFLOW_SEED_EXAMPLES` | `true` | Load starter workflows into an empty database |
| `MINIFLOW_SEED_LOCATION` | `classpath:workflows/*.json` | Where the starter workflows are read from (e.g. `file:/opt/miniflow/seed/*.json`) |
| `MINIFLOW_FILES_DIR` | — | Folder the File node may list and read. Empty disables the File node |
| `MINIFLOW_H2_CONSOLE` | `false` | Enable the H2 console at `/h2-console` for the signed-in administrator (development only) |
| `MINIFLOW_VARS_<NAME>` | — | Initial variables, e.g. `MINIFLOW_VARS_GITHUBTOKEN` (see [Variables](variables.md)) |

## Running the services the examples talk to (optional)
```bash
docker run -d --name redis    -p 6379:6379 redis:8
docker run -d --name rabbitmq -p 5672:5672 -p 15672:15672 rabbitmq:4-management   # UI: localhost:15672 guest/guest
docker run -d --name kafka    -p 9092:9092 apache/kafka:4.1.0
```
For email testing without a real mailbox, [Mailpit](https://github.com/axllent/mailpit) is handy:
`docker run -d -p 1025:1025 -p 8025:8025 axllent/mailpit` → SMTP `localhost:1025` (starttls `false`), inbox at `localhost:8025`.
