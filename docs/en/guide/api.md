# HTTP API reference

Set `MINIFLOW_API_TOKEN` in the server environment. Send it in the `Authorization` header on API client requests.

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
| POST | `/api/executions/{id}/resume` | Resume a waiting execution on a node's output branch |
| POST | `/api/approvals/slack` | Receives signed Slack button callbacks for the `approval` node |
| GET | `/api/node-types` | Registered node types |
| GET / POST | `/webhook/{path}` | Webhook trigger (workflow must be active). Returns `{ executionId, status, data }` with the last node output, or the response of the last `respond` node when one ran and the execution succeeded |
| GET | `/workflows/{id}/export`, `/workflows/export` | Download JSON |

API error messages follow the selected language (`miniflow-lang` cookie or `?lang=`).

## Waiting executions

A paused run has status `WAITING`. Its execution record contains `waiting.id`, `waiting.nodeId`,
and `waiting.resumeAt` when a timer is set. Webhooks return HTTP 202 and the execution ID when a
run pauses. The Executions page can filter by Waiting.

Submit the current wait ID to `POST /api/executions/{id}/resume`. The branch defaults to `main`.
Fields in `data` are optional and override matching fields in the paused node's original input.

```json
{ "waitId": "<waiting.id>", "branch": "approved", "data": { "who": "Ada" } }
```

The response contains the execution with the same ID. Each new pause gets a fresh wait ID. The
endpoint returns HTTP 409 if the wait ID is stale, the run has finished, or its timer is already due.
Timers resume on their configured branch, including when they come due while MiniFlow is offline.

[Slack approvals](nodes.md#slack-approvals) resume through a signed Slack callback or when the
approval deadline passes. The Slack callback uses the app's signing secret in place of
`MINIFLOW_API_TOKEN`. The generic resume endpoint returns HTTP 409 for Slack approvals.

Node implementations can return `NodeResult.suspend()` for a callback or
`NodeResult.suspendUntil(instant, branch)` for timed continuation. A callback integration can
reference `ctx.executionId()` and the returned result's `waiting().id()`.

MiniFlow resumes with the workflow definition saved at the pause. If MiniFlow stops partway through
a resumed segment, the persisted pause can be resumed again and nodes in that segment may run again.
