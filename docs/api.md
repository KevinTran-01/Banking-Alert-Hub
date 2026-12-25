# Banking Event Processing Platform service API

All paths below start at `http://127.0.0.1:8180/api/v1`. The local Compose stack uses generated bearer tokens. The dashboard reads the situation snapshot and policies from two separate services.

| Caller | Granted scopes | Routes |
| --- | --- | --- |
| Bank agent, e.g. `MERIDIAN_TOKEN` | `ingest` | POST /events and GET /events/{eventId} for that bank |
| Central operator | `read`, `operate` | GET /snapshot, /policies, /situations, /situations/{id}, /situations/{id}/audit, /situations/statistics and POST /situations/{id}/acknowledge or /resolve |
| Administrator | Operator scopes plus `configure` | Operator routes and PATCH /policies/{id} |

## Register an observation

In PowerShell, read the locally generated credentials without printing them. Run the following from the repository root after starting Compose.

```powershell
$settings = Get-Content -Raw .env | ConvertFrom-StringData
$api = 'http://127.0.0.1:8180/api/v1'
$agent = @{ Authorization = "Bearer $($settings.MERIDIAN_TOKEN)" }
$operator = @{ Authorization = "Bearer $($settings.OPERATOR_TOKEN)" }

$event = @{
  eventId = [guid]::NewGuid().ToString()
  bank = 'meridian'
  service = 'card-auth'
  environment = 'production'
  region = 'us-east-1'
  kind = 'telemetry'
  policyId = 'auth-latency'
  value = 1250
  message = 'Synthetic card authorization observation'
  timestamp = [DateTime]::UtcNow.ToString('o')
}
Invoke-RestMethod -Method Post -Uri "$api/events" -Headers $agent -ContentType 'application/json' -Body (ConvertTo-Json $event)
Invoke-RestMethod -Uri "$api/events/$($event.eventId)" -Headers $agent
```

The event body is a JSON object of up to 32 KiB. IDs accept 1–128 ASCII letters, digits, underscores or hyphens. Bank, service, environment and region must contain operational identifiers only. Service, environment and region start with a lowercase letter or digit, allow dots and hyphens, and have a 63-character limit. A timestamp is an ISO instant between the Unix epoch and 30 seconds ahead of the server clock. Value is a finite number from zero through 10¹². Message is required and cannot exceed 1,024 characters. Registration replaces it with a diagnostic built from the policy ID and numeric value.

| Kind | Example policy | Input to extract |
| --- | --- | --- |
| `telemetry` | `auth-latency` | Card authorization p95 in milliseconds |
| `error` | `transfer-errors` | Percentage of transfers returning an error |
| `system` | `db-connections` | Percentage of ledger database connections in use |

Only send synthetic measurements. Exclude account, customer and payment information from every field, including identifiers.

## Interpret the receipt

- A valid envelope and successful worker handoff return `202` with a receipt URL in `Location`. A retained duplicate returns the existing receipt with `200`.
- A malformed envelope can fail synchronously. Other validation happens after handoff. Poll the receipt while it says `accepted` or `retrying`.
- `published` means Kafka accepted the raw observation. The policy decision follows separately. `rejected` means the worker declined the payload. `failed` indicates an unrecoverable registration error or exhausted retries.
- `429` signals a per-bank rate limit. `503` indicates unavailable admission capacity or Redis. Respect `Retry-After` and reuse the same event ID for a retry.
- A token from a different bank cannot read this receipt. Initial receipts expire after two minutes. Updated receipts expire after 24 hours. Situation Management independently deduplicates observations by bank and ID in MySQL.

## Investigate and respond

After the observation has reached Situation Management, inspect the resulting situation.

```powershell
$snapshot = Invoke-RestMethod "$api/snapshot" -Headers $operator
$row = $snapshot.events | Where-Object { $_.bank -eq $event.bank -and $_.eventId -eq $event.eventId }
$row
if ($row.situationId) {
    $uri = "$api/situations/$($row.situationId)"
    Invoke-RestMethod $uri -Headers $operator
    Invoke-RestMethod "$uri/audit" -Headers $operator
}
```

An event outcome is `filtered`, `opened` or `grouped`. Only the latter two have a situation ID. An open situation can be acknowledged or resolved. Acknowledged situations can be resolved. Invalid transitions return `409`. POST requests for these actions take no body.

`GET /situations/statistics?from=2026-01-01T00:00:00Z&to=2026-02-01T00:00:00Z` includes situations first seen at or after the start and before the end. Means use seconds since first observation and exclude missing completion timestamps. The dashboard snapshot contains up to 5,000 recent events and 500 situations, each with its latest 20 samples.

## Edit a policy

Read `GET /policies`, then send the current version with the new threshold or enabled flag. An example PATCH to `/policies/auth-latency` with an administrator token follows.

```json
{"version":1,"threshold":950,"enabled":true}
```

The MongoDB update compares the version and increments it atomically. Stale edits return `409`. Rules apply to future evaluations across banks. Each retained observation carries the policy version and threshold that produced its decision.
