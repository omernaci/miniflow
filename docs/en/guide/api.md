# HTTP API reference

| Method | Path | Description |
|---|---|---|
| GET | `/api/workflows` | All workflows |
| GET / PUT / DELETE | `/api/workflows/{id}` | Read / create-or-update / delete |
| POST | `/api/workflows/import?overwrite=true` | Import one workflow or an array |
| POST | `/api/workflows/{id}/run` | Manual run; body = trigger data (works when inactive) |
| GET | `/api/executions`, `/api/executions/{id}` | Last 50 executions / one execution |
| GET | `/api/node-types` | Registered node types |
| GET / POST | `/webhook/{path}` | Webhook trigger (workflow must be active). Returns `{ executionId, status, data }` with the last node output, or the response of the last `respond` node when one ran and the execution succeeded |
| POST | `/api/approvals/slack` | Receives signed Slack button callbacks for the `approval` node |
| GET | `/workflows/{id}/export`, `/workflows/export` | Download JSON |

API error messages follow the selected language (`miniflow-lang` cookie or `?lang=`).

A webhook execution paused at an approval node returns HTTP `202` with `status: "WAITING"`. Use its `executionId` to retrieve the final result.
