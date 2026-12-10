# Node reference

| Node | What it does | Main parameters | Output |
|---|---|---|---|
| `trigger` | Starts the workflow | `path`, `cron`, `listen`, `sample`, `signatureSecretVar` | trigger data |
| `set` | Add / change fields | `values`, `keepInput` (default true) | input + values |
| `if` | Branch true/false | `condition` | input, branch `true`/`false` |
| `switch` | Branch by value, one output per case | `value`, `cases`, `ignoreCase` (default false) | input, branch = the matching case or `default` |
| `respond` | Define the webhook HTTP response | `status` (default 200), `headers`, `body` (text → `text/plain`, otherwise JSON, unless `Content-Type` is set) | `status`, `headers`, `body` |
| `loop` | Run the `item` branch once per list element | `items`, `maxItems` (default 100) | `done`: `items` (last output of each iteration), `count` |
| `aggregate` | Summarise a list | `items`, `mode` (collect, count, sum, avg, min, max, groupBy, join, unique), `field` (dotted path), `separator` | `result`, `count` (+`counts` for groupBy) |
| `dedupe` | Branch new/seen | `key` | input, branch `new`/`seen` |
| `wait` | Pause | `seconds` (0–300) | input |
| `waitUntil` | Pause until a date and time or for a duration, including across restarts | `at`, `plus` | input |
| `approval` | Wait for an Approve or Reject click in Slack | `credential`, `text`, `approvers`, `timeoutHours` (default 24) | input + `decision`, `decidedBy`, `decidedAt` on `approved`, `rejected`, or `timeout` |
| `http` | HTTP request | `method`, `url`, `headers`, `body`, `credential` (http-header), `failOnError`, `pagination` | `status`, `ok`, `body`, `items` with pagination, `error` for connection failures with `failOnError: false` |
| `log` | Write to application log | `message` | input + `logged` |
| `metric` | Write a Prometheus metric | `metric` (counter, gauge, histogram), `name` (`miniflow_` is prepended), `labels`, `value` (counter: default 1), `buckets` (histogram), `description` | input + `metric` (`type`, `name`, `labels`, `value`) |
| `slack` | Post to a channel | `credential`, `text` | `sent`, `status` |
| `email` | Send via SMTP | `credential`, `to`, `cc`, `subject`, `text`, `html` (bool), `attachments` | `sent` |
| `database` | Run SQL | `credential`, `query`, `params`, `maxRows` | SELECT: `rows`, `count`, `first`; other: `updated` |
| `spreadsheet` | Build CSV / XLSX | `rows`, `format` (xlsx/csv), `fileName`, `columns`, `sheetName`, `delimiter` | `file`, `rowCount`, `columns` |
| `file` | List / read local documents | `operation` (list/read), `path`, `pattern`, `recursive`, `pages` (PDF), `maxChars` | list: `files`, `count`; read: `text`, `pages`, `chars`, `truncated` |
| `rss` | Read RSS/Atom | `url`, `limit` | `title`, `items`, `latest` |
| `ai` | Ask an LLM | `credential`, `prompt`, `system`, `maxTokens`, `temperature`, `json` | `text`, `data` (when `json:true`), `usage` |
| `github` | Issues and gists | `credential`, `operation` (createIssue, comment, addLabels, close, createGist), `repo`, `title`, `body`, `labels`, `issueNumber`; gist: `fileName`, `content`, `description`, `public` | `number`, `url`; gist: `id`, `url`, `rawUrl` |
| `googleSheets` | Append / read rows | `credential`, `operation` (append/read), `spreadsheetId`, `range`, `values`, `columns` | append: `updatedRange`; read: `rows` |
| `redis` | Queue / pub-sub / keys | `credential`, `operation` (rpush, lpush, publish, set, get, incr, del), `key`/`channel`, `message`, `ttlSeconds` | depends on operation (`length`, `value`, …) |
| `rabbitmq` | Publish (with confirms) | `credential`, `exchange`, `routingKey`, `message`, `declareQueue` | `messageId` |
| `kafka` | Produce | `credential`, `topic`, `key`, `message` | `partition`, `offset` |

Notes:
- **SQL:** never paste values into the query — use named parameters: `"query": "… WHERE email = :email", "params": {"email": "{{ input.email }}"}`. Column names come back lower case (`{{ input.first.order_no }}`). H2, PostgreSQL and MySQL drivers are included.
- **Files:** `spreadsheet` returns `file` (`name`, `mimeType`, `size`, base64 `data`). Pass it to email: `"attachments": "{{ input.file }}"` (or a list). For CSV in Excel with a non-English locale, `"delimiter": ";"` helps; a UTF-8 BOM is added.
- **Local documents:** `file` only works inside the folder set by `MINIFLOW_FILES_DIR` (paths are relative to it; `..` and links out of it are rejected). `read` supports PDF, Word `.docx` and text files (txt, md, csv, json, html, xml, yml, log). Text longer than `maxChars` is cut and `truncated` is true; for long PDFs read a page range with `"pages": "1-5"`. Hidden files are skipped by `list`.
- **Gists:** `content` can be text or a list of rows. Rows become a Markdown table for `.md`, CSV for `.csv`, pretty JSON otherwise — so `"content": "{{ nodes['query'].rows }}"` with `"fileName": "report.md"` just works. Gists are secret unless `"public": true` (secret gists are unlisted, not private: anyone with the link can read them).
- **AI with `json: true`:** describe the exact JSON shape in `system`; the parsed object is in `data`.
- **HTTP monitoring:** use `"failOnError": false` so 4xx/5xx *and* connection errors don't stop the flow; check `{{ !input.ok }}`.
- **Metrics:** the `metric` node feeds business numbers into Prometheus, scraped from `/actuator/prometheus` (the only actuator endpoint exposed). `counter` adds `value`, `gauge` sets it, `histogram` records one observation (`_count`, `_sum`, `_max`, plus `_bucket` series when `buckets` is set, e.g. `[10, 50, 100]`). Example: `{ "id": "count-order", "type": "metric", "params": { "metric": "counter", "name": "orders_total", "labels": { "status": "{{ input.status }}" }, "value": 1 } }` → `miniflow_orders_total{status="paid"}`. Names and label names may contain only letters, digits and `_`; a name must always be used with the same type and label names; at most 10 labels, values up to 200 characters.
- ⚠️ **High-cardinality labels:** every distinct combination of label values is a separate time series kept in memory and in Prometheus. Use labels with a small, fixed set of values (`status`, `region`, `channel`) — never user IDs, order numbers, e-mails, URLs, timestamps or amounts (put amounts in `value`). MiniFlow stops creating new series after `MINIFLOW_METRIC_MAX_SERIES` (default 1000) and the node fails with an error; existing series keep working.
- Error messages never include URLs, so webhook URLs and tokens don't leak into history.

## Wait until

Set `at` to an ISO-8601 date and time such as `2027-01-15T09:00:00Z`. A date and time without an offset uses the server's time zone. Set `plus` on its own to wait from when the node runs, for example `PT2H` or `P3D`. Specify both to add the duration to the given time.

```json
{ "type": "waitUntil", "params": { "at": "{{ trigger.createdAt }}", "plus": "P3D" } }
```

Durations use fixed days of 24 hours. A time that has already arrived continues immediately. A suspended execution shows `WAITING` and resumes under the same execution ID using the saved workflow definition and progress. If MiniFlow was offline when the wait ended, it resumes after startup.

## Slack approvals

1. Enable **Incoming Webhooks** and **Interactivity** in the same Slack app. Set its Interactivity Request URL to `https://YOUR-MINIFLOW-HOST/api/approvals/slack` and make that HTTPS endpoint reachable by Slack. [Slack interactivity](https://docs.slack.dev/interactivity/handling-user-interaction/)
2. In MiniFlow, create a Slack credential with the channel’s `webhookUrl` and the app’s `signingSecret` from **Basic Information**. Add comma-separated Slack member IDs to the credential’s **Default approvers** field, or set `approvers` on the node to override that list.
3. Connect the `approved`, `rejected`, and `timeout` outputs to the corresponding steps.

```json
{ "id": "approve", "type": "approval", "params": { "credential": "slack", "text": "Refund {{ input.amount }} TL?", "timeoutHours": 24 } }
```

The execution stays in `WAITING` until the first valid decision or the deadline. It resumes the saved workflow even after a server restart. MiniFlow verifies Slack’s request signature and the signed button value. The execution history records the outcome, the Slack member ID in `decidedBy` (`null` for a timeout), and a UTC timestamp in `decidedAt`. [Slack request signatures](https://docs.slack.dev/authentication/verifying-requests-from-slack/)

## HTTP pagination

Set the optional `pagination` object to combine items from successive responses.

```json
{
  "url": "https://api.github.com/repos/owner/repo/issues",
  "pagination": {"mode": "link-header", "maxPages": 10, "itemsPath": "body"}
}
```

- `link-header` follows the URL with `rel="next"` in the response's `Link` header.
- `next-url` evaluates `nextUrl` after each response. For example, use `"nextUrl": "{{ response?.body?.nextUrl }}"`. A null or blank result ends pagination.
- `page` sets the query parameter named by `pageParam` (default `page`) to 1 on the first request and increments it until a page returns zero items.

`maxPages` defaults to 10 and counts the first request. Use `itemsPath` to select the JSON array from each response, for example `body.data.items` for a nested list. The default `body` selects an array returned directly in the body.

The output contains the combined array in `items`, in request order. `status`, `ok` and `body` describe the final response. With `failOnError: false`, a failed request ends pagination and returns the items already collected. Pagination reuses the configured headers, credentials and request body for continuation URLs on the original origin.
