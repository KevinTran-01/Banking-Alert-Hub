# Banking Event Processing Platform

**Four Spring Boot microservices for turning bank telemetry and logs into actionable incidents.**

A card authorization service reports a 1.2-second response time. Its policy trips at 800 ms. The first breach opens a situation and queues a notification. Eleven more matching readings add evidence to the same situation. An operator can inspect the evidence, acknowledge the situation and resolve it. The audit history records each action separately from the notification outcome.

```mermaid
flowchart TD
    A[Bank monitoring agents] -->|HTTP POST| R[1. Event Registration]
    R <-->|Admission and receipts| C[(Redis)]
    R <-->|Failed publications only| X[(MySQL retries)]
    R -->|raw-events| P[2. Policy Evaluation]
    P <-->|Versioned rules| M[(MongoDB)]
    P -->|validated-alert-events| S[3. Situation Management]
    P -->|filtered-events| S
    S <-->|Evidence, audit and outbox| Q[(MySQL situations)]
    S -->|ready-to-page-alerts| D[4. Alert Delivery]
    D <-->|Ordered jobs| J[(MySQL delivery)]
    D -->|delivery-results| S
    D --> N[Local log or PagerDuty]
    UI[Operations dashboard] <-->|Queries and actions| S
    UI <-->|Policy edits| P
```

## Read the Java implementation

Each row points to the class that makes the main decision. Each service builds into its own executable JAR and runs in its own container.

| Service | Code to start with | Responsibility |
| --- | --- | --- |
| Event Registration | [RegistrationService.java](services/event-registration/src/main/java/io/bankingevents/registration/RegistrationService.java) | Admit bank-scoped requests, hand off to four workers and retry failed Kafka sends |
| Policy Evaluation | [EvaluationTopology.java](services/policy-evaluation/src/main/java/io/bankingevents/policy/EvaluationTopology.java) | Route each observation with Kafka Streams using a versioned [MongoDB policy](services/policy-evaluation/src/main/java/io/bankingevents/policy/PolicyCatalog.java) |
| Situation Management | [SituationService.java](services/situation-management/src/main/java/io/bankingevents/situations/SituationService.java) | Deduplicate, group by a five-minute window and commit state, audit and notification commands together |
| Alert Delivery | [DeliveryWorker.java](services/alert-delivery/src/main/java/io/bankingevents/delivery/DeliveryWorker.java) | Send lifecycle actions in order, retry failures and report outcomes to Kafka |

[Message contracts](contracts/src/main/java/io/bankingevents/contracts) and [service configuration](service-support/src/main/java/io/bankingevents/support) are shared libraries. Nginx serves the dashboard and routes requests. The four application services own their data separately.

## Start the full stack

Use **Docker Compose** and **Node.js 20+** for the sample client. Docker builds the Java services. Run these commands from the repository root.

```sh
node tools/init-env.js
docker compose up --build -d --wait
node tools/replay.js
```

Open [the local dashboard](http://127.0.0.1:8180/) and enter the value of `OPERATOR_TOKEN` from the newly generated `.env`. Use `ADMIN_TOKEN` for policy changes. Reload to sign out. The initialization script keeps existing credentials. Keep the file private and retain it while using the same database volumes.

On a fresh stack the replay sends **120 observations** across five fictional banks. **96** stay below threshold and **24** trigger alerts across **eight situations**. Select **Card authorization latency** to inspect an event, acknowledge the situation and check its audit history. For a continuous stream, run `node tools/stream.js` and stop it with Ctrl+C. To send ten batches, use `node tools/stream.js 10`.

```sh
docker compose ps
docker compose down
```

Stopping the stack this way preserves its named data volumes. Only the reverse proxy publishes a host port, bound to loopback. The application accepts normalized signals with a numeric reading and a policy ID. Agents must extract these fields from raw logs before sending them. Free-form log text is discarded at registration.

## Dashboard preview

![Operations dashboard with five fictional banks, event volume and active situations](docs/overview.png)

The preview uses the larger [offline data set](docs/offline.md). Open `index.html` for that browser-only walkthrough. Its state resets on refresh. The Docker stack above uses Kafka, databases and real HTTP endpoints. The optional [Node.js sandbox](docs/node-api.md) is independent of the Java services.

## Verify the behavior

| Command | What it checks |
| --- | --- |
| `mvn -B verify` | Java 17 service tests, migrations in H2 MySQL mode, Kafka Streams topology and local HTTP adapter |
| `node tools/smoke.js` | Running Compose stack, authenticated ingestion, isolation between banks, duplicate handling, grouping, operator actions and delivery receipts |
| `node --test` | Offline simulator and optional Node.js sandbox |
| `node tools/standalone.js` | Builds the portable offline demo in `dist/Banking-Event-Processing-Platform.html` |

The smoke test uses synthetic identifiers and resolves the test situations it creates. Run it only against the local stack in log delivery mode.

## Design decisions and limits

- **Early acknowledgement.** HTTP 202 confirms a worker accepted the request. Validation and Kafka publication follow. A crash before the first successful publish or failed-send insert can lose the event. The [retry table](services/event-registration/src/main/java/io/bankingevents/registration/RetryOutbox.java) stores only failed sends. Redis stores short-lived receipt metadata.
- **Isolation.** A monitoring agent can submit events and read receipts only for its own bank. The central operations team can review all five banks. The MySQL uniqueness constraint covers both bank and event ID.
- **Delivery.** A situation and its outbound command commit together. Each action carries a sequence number and stable identity. A repeated external request remains possible if a worker stops between provider acceptance and recording the outcome.
- **Local deployment.** Compose uses one Kafka broker, local tokens and a shared MySQL instance with separate schemas and users. It sends notifications to logs. The [PagerDuty adapter](services/alert-delivery/README.md) requires explicit configuration.
- **Production review.** This is a runnable reference implementation with fictional data. A bank deployment would require its own identity integration, encrypted connections, Kafka authorization, retention policies, redundancy, recovery drills, capacity testing and security review.

See the [API examples](docs/api.md) and [failure and recovery guide](docs/operations.md).
