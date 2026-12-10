# HTTP API reference

Set `MINIFLOW_API_TOKEN` in the server environment. Send it in the `Authorization` header on requests to `/api/**`.

```bash
curl -H "Authorization: Bearer $MINIFLOW_API_TOKEN" http://localhost:8080/api/workflows
```

The workflow editor uses the signed-in browser session and sends a CSRF token with writes. Webhooks are public by
default. Set `MINIFLOW_WEBHOOK_PUBLIC=false` to require the bearer token on webhook requests too. JSON export links
under `/workflows` require a signed-in browser session.

| Method | Path | Description |
|---|---|---|
| GET | `/api/workflows` | All workflows |
| GET / PUT / DELETE | `/api/workflows/{id}` | Read / create-or-update / delete |
| POST | `/api/workflows/import?overwrite=true` | Import one workflow or an array |
| POST | `/api/workflows/{id}/run` | Manual run; body = trigger data (works when inactive) |
| GET | `/api/executions`, `/api/executions/{id}` | Last 50 executions / one execution |
| GET | `/api/node-types` | Registered node types |
| GET / POST | `/webhook/{path}` | Webhook trigger (workflow must be active). Returns `{ executionId, status, data }` with the last node output, or the response of the last `respond` node when one ran and the execution succeeded |
| GET | `/workflows/{id}/export`, `/workflows/export` | Download JSON |

API error messages follow the selected language (`miniflow-lang` cookie or `?lang=`).
