# Optional Node.js sandbox API

For the four-service Spring Boot application, see the [service API](api.md).

Send synthetic observations through the same policy engine as the standalone demo. This sandbox starts empty and keeps data in memory. Use fictional signals only. It has no authentication or external integrations.

## Run a seven-event replay

From the repository root with Node.js 20 or newer, start the server.

```sh
node server/index.js
```

Open the [API dashboard](http://127.0.0.1:3000/?source=api). In a second terminal run the client.

```sh
node server/replay.js
```

On a fresh server, one normal reading passes through without an alert. Six readings breach thresholds and produce three situations. The third event takes two publish attempts. Run the client again within five minutes to see new observations join unresolved situations. Set `PORT` in both terminals to use a different port.

## Send one event

Each request carries one JSON object. For PowerShell, use the following commands.

```powershell
$api = 'http://127.0.0.1:3000/api/v1'
$event = @{
  eventId = 'evt-demo-1'
  bank = 'meridian'
  service = 'card-auth'
  environment = 'production'
  region = 'us-east-1'
  kind = 'telemetry'
  policyId = 'auth-latency'
  value = 1840
  message = 'Card authorization p95 exceeded 800 ms'
  timestamp = [DateTime]::UtcNow.ToString('o')
}
Invoke-RestMethod -Method Post -Uri "$api/events" -ContentType 'application/json' -Body (ConvertTo-Json $event)
Invoke-RestMethod -Uri "$api/events/evt-demo-1"
```

For a POSIX shell with curl, send the same observation.

```sh
api=http://127.0.0.1:3000/api/v1
curl -i -H 'Content-Type: application/json' "$api/events" --data-binary @- <<JSON
{
  "eventId": "evt-demo-1",
  "bank": "meridian",
  "service": "card-auth",
  "environment": "production",
  "region": "us-east-1",
  "kind": "telemetry",
  "policyId": "auth-latency",
  "value": 1840,
  "message": "Card authorization p95 exceeded 800 ms",
  "timestamp": "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
}
JSON
curl -sS "$api/events/evt-demo-1"
```

All ten fields are required. Choose a bank from `meridian`, `apex`, `crest`, `atlas` or `harbor`. Check `GET /api/v1/policies` for each rule's kind, unit and threshold. The timestamp needs an ISO 8601 time zone. Use a new event ID for each observation, and reuse it only to retry that observation.

## Follow an event

1. Registration checks the JSON envelope, the 32 KiB request limit and the event ID. IDs accept 1–128 ASCII letters, digits, hyphens or underscores. Up to 64 jobs can be in flight, including retries. A full worker returns `503` with `Retry-After: 1`.
2. A successful handoff returns `202 Accepted` with the receipt URL in `Location`. The background task validates the other fields. Invalid observations receive a `rejected` receipt and never reach the publisher.
3. To exercise a failed send, add the HTTP header `X-Simulate-Failure: once` to a fresh event. A failed publish puts that event in the retry outbox for one second. The retry uses the original ID. Poll the receipt while its state is `accepted` or `retrying`.
4. A `processed` receipt reports `filtered`, `opened`, `grouped` or `duplicate`. A consumer exception produces a `failed` receipt. The dashboard shows accepted observations that reached the engine.

An example receipt after a successful retry on a fresh server looks like this.

```json
{"eventId":"evt-demo-1","state":"processed","attempts":2,"outcome":"opened","situationId":"SIT-1042"}
```

Registration retains all active receipts and the last 500 completed receipts. Resubmitting a retained ID returns its existing receipt with `200`, even if the payload has changed. The engine separately remembers the last 20,000 processed IDs. The worker, retry outbox and engine are all in memory. A process exit can lose an event after `202` and clears all history.

## Routes

All routes use the prefix `/api/v1`. Browser writes must originate from the local server.

| Method | Path | Result |
| --- | --- | --- |
| POST | `/events` | Hand off one observation |
| GET | `/events/:eventId` | Read the registration receipt |
| GET | `/events` | List recent observations, newest arrival first |
| GET | `/situations` | List situations by last activity |
| GET | `/situations/:id` | Read one situation with its recent evidence |
| POST | `/situations/:id/acknowledge` | Acknowledge an open situation |
| POST | `/situations/:id/resolve` | Close an open or acknowledged situation |
| GET | `/situations/statistics` | Read totals and mean response times in seconds |
| GET | `/policies` | List the current rules |
| PATCH | `/policies/:id` | Change future evaluations with `{"threshold":950,"enabled":true}`. Either field can be omitted |
| GET | `/snapshot` | Read events, situations, policies and stats together |

Situation actions take no body and return the updated situation. Unknown IDs return `404` and invalid status changes return `409`. Errors use a JSON object with an `error` message.
