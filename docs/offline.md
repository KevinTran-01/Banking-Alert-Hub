# Banking Event Processing Platform offline demo

**An incident dashboard for banking systems.** Banking Event Processing Platform takes telemetry, error logs and system logs from five fictional banks, checks each event against a policy and groups related alerts into a single incident called a *situation*.

The opening scenario replays one hour of synthetic traffic. **4,567 events** trigger **243 alerts** across **20 situations**. Twelve have already been resolved. The eight that remain appear on the operations dashboard.

![Banking Event Processing Platform overview showing three event streams, five banks and active situations](overview.png)

## Try it in a minute

Download or clone the repository, then open `index.html` in a browser. The simulation runs offline with no installation, credentials or external services.

1. Choose **Simulate event**. Keep **Harbor Trust** and **Card authorization latency** selected.
2. Choose **Burst of 12** and send it. All twelve readings exceed the 800 ms threshold. One critical situation opens.
3. Select a related event to inspect its JSON record. Follow the situation link back, then **Acknowledge** and **Resolve** it.
4. Send another burst with the same settings. It opens a new situation because the previous one is closed.

To see an event get filtered, send a single reading of **400 ms**. To change the result, lower the threshold in **Policies** and send another reading. Reload the page to restore the original scenario.

## How it works

```mermaid
flowchart LR
  Demo[Browser simulator] --> Rules
  API[Local HTTP API] --> Worker[Async validation]
  Worker --> Publish[Simulated publish]
  Publish -->|Success| Rules[Deduplication and policy checks]
  Publish -->|Failure| Retry[Retry outbox]
  Retry -->|Same event ID| Publish
  Rules -->|Below threshold or disabled| Log[Filtered event]
  Rules -->|Threshold met| Group[Find or open a situation]
  Group --> Ops[Acknowledge or resolve]
```

Both entry points run the same [policy engine](../web/engine.js) with independent in-memory state.

- **Deduplication** uses the event ID. Retrying an event with the same ID cannot increase its situation's count while the ID is retained.
- **Correlation** uses the bank, service, environment, region and policy. The first matching event opens a situation immediately. A new match within five minutes of the latest match extends the window. Acknowledged situations still collect evidence.
- **Late arrivals** can extend the start of a situation by up to five minutes. If several situations qualify, the most recently active one receives the event. Existing IDs remain separate.
- **Operator actions** change the situation's status. Severity comes from the policy, and notification delivery is simulated separately.

The time selector controls event counts and charts. Active counts include every unresolved situation for the selected bank. Click a metric to inspect its records, or use the chart legend to isolate an event type.

## Run the optional local API

Use Node.js 20 or later. There are no npm dependencies. Start the loopback server from the repository root.

```sh
node server/index.js
```

Open the [local API dashboard](http://127.0.0.1:3000/?source=api). It starts empty. In a second terminal, send a small batch of observations.

```sh
node server/replay.js
```

The sample sends seven events. Six trigger alerts and group into three situations. One simulated publish fails on its first attempt. The replay prints each receipt so you can see which event took two attempts.

The API returns `202 Accepted` after handing a request to a background task. Validation and simulated publication happen afterward. Only failed publications enter the retry outbox. A process exit can lose accepted events, including pending retries.

See the [API guide](node-api.md) for request examples, receipt states, policy edits and the statistics endpoint.

## Test and package

```sh
node --test
node tools/standalone.js
```

The [tests](../tests) cover the replay, threshold boundaries, duplicate IDs, late events, lifecycle transitions, capacity limits, retries and HTTP behavior. The second command creates a self-contained `dist/Banking-Event-Processing-Platform.html` with the font, icons and scripts embedded.

## Scope

This standalone demo uses fictional institutions and generated data. It has no authentication, durable storage, real message broker or external paging integration. Use synthetic events only. Refreshing the standalone demo or restarting the API resets its state.

The engine retains the latest 5,000 observations, 20,000 event IDs and 500 situations. Each situation keeps its latest 20 event samples and a cumulative count. Dashboard charts use retained observations. API event totals cover the lifetime of the process.

The interface uses vanilla JavaScript, CSS, SVG and a bundled copy of [Inter](../web/fonts/OFL.txt).
