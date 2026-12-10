# Running in production

Checklist:
- [ ] **Authentication.** Set `MINIFLOW_ADMIN_PASSWORD` from a secret store and terminate HTTPS at MiniFlow or its reverse proxy. Set `MINIFLOW_API_TOKEN` for API clients or other authenticated integrations.
- [ ] Set `MINIFLOW_ENCRYPTION_KEY` from a secret store and back it up.
- [ ] Use PostgreSQL and keep the H2 console disabled (`MINIFLOW_H2_CONSOLE=false`, the default).
- [ ] Set `signatureSecretVar` on public webhooks that support signatures (GitHub), or add a secret token to the path/query and check it with an `if` node.
- [ ] Database credentials used by workflows should have the minimal rights (read-only for reports).
- [ ] Run a single instance: cron schedules and queue listeners run in-process (multiple instances would run schedules twice).
- [ ] Webhooks run synchronously — move slow work behind a queue (see export-request/worker).
- [ ] Use Flyway/Liquibase instead of `ddl-auto=update` if you need controlled schema changes.
- [ ] Scrape `/actuator/prometheus` (JVM, HTTP and `metric` node metrics) using bearer authentication. Avoid high-cardinality labels in `metric` nodes.
- [ ] Watch the logs (`miniflow.log-node` logger for `log` nodes) and the Executions page.

## Metrics

MiniFlow exposes Prometheus metrics at `/actuator/prometheus`. Give the scraper the API token through its
`authorization.credentials_file` setting. Set `MINIFLOW_PROMETHEUS_PUBLIC=true` for anonymous scraping on a trusted network.

| Metric | Type | Labels |
|---|---|---|
| `miniflow_executions_total` | counter | `workflow`, `status` (`success`/`error`), `mode` (`manual`, `webhook`, `schedule`, `queue`, …) |
| `miniflow_execution_duration_seconds` | histogram | `workflow`, `status`, `mode` |
| `miniflow_queue_listener_status` | gauge (1 = listening, 0 = failed) | `workflow`, `type` (`rabbitmq`/`kafka`/`redis`) |

Do not expose `/actuator` publicly; restrict it in your reverse proxy.
