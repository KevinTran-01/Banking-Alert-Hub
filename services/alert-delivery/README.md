# Alert Delivery

This service consumes `ready-to-page-alerts`, stores each lifecycle command in its own MySQL schema, and publishes terminal results to `delivery-results`. A result describes delivery of **one action**. An operator's acknowledgement is a separate decision in Situation Management.

## Follow a notification through the code

1. [DeliveryQueue.accept](src/main/java/io/bankingevents/delivery/DeliveryQueue.java) persists the command before returning to the Kafka container. A unique command ID and a unique pair of situation ID and sequence identify a replay. A conflicting duplicate raises an error.
2. [DeliveryWorker.deliver](src/main/java/io/bankingevents/delivery/DeliveryWorker.java) claims a due row with a time-limited token. Sequence 2 waits for sequence 1 to finish, including its retries. Another situation can proceed during this wait. The worker releases its database connection before calling the provider.
3. [PagerDutyChannel](src/main/java/io/bankingevents/delivery/PagerDutyChannel.java) sends an action. For `SIT-76`, the trigger, acknowledgement and resolution all use the key `banking-event-processing-platform:SIT-76`. A trigger includes a policy title, severity and the constant source `banking-event-processing-platform`. Raw observations and agent credentials stay out of the provider payload.
4. A single database update records the outcome, attempt count and completion time. That same row serves as a durable result outbox. A separate scheduled task publishes the result and marks it reported only after receiving the Kafka acknowledgement. A Kafka outage delays the result without repeating a completed notification.

## Delivery modes

The default `DELIVERY_MODE=log` records only the situation ID and action in application logs, and emits `simulated`. No PagerDuty account is required.

Real delivery requires `DELIVERY_MODE=pagerduty` and an Events API v2 service integration key supplied through `PAGERDUTY_ROUTING_KEY`. Enabling this mode can page people. Use an isolated test service for integration work. Keep the routing key stable across a situation's lifetime, and use a separate integration per environment so database IDs from different installations cannot collide. See [PagerDuty alert event fields and lifecycle](https://docs.pagerduty.com/developer/send-alert-event).

The adapter treats HTTP 202 as `delivered`, meaning that PagerDuty accepted the request. An on-call responder may still need to act. The adapter retries timeouts, I/O failures, 429 and 5xx responses. Retry delays increase exponentially with jitter. A 429 waits at least two minutes. After six attempts or a permanent rejection, the row becomes `failed`. See [PagerDuty response codes and retry guidance](https://docs.pagerduty.com/developer/events-api-v2-overview).

## Operational checks

Inspect terminal failures and unreported results without reading event bodies or credentials.

```sql
SELECT situation_id, sequence_no, event_action, attempts, outcome, last_error, reported
FROM delivery_jobs
WHERE outcome = 'failed' OR (reported = FALSE AND completed_ms IS NOT NULL)
ORDER BY completed_ms DESC
LIMIT 50;
```

The worker retries result publication indefinitely. Expired claims can be reclaimed after 60 seconds. A process failure after provider acceptance and before the database update can cause a repeated request with the same deduplication key. A missing predecessor blocks later actions for that situation. Check the upstream outbox and `ready-to-page-alerts.DLT` before intervening. This sample retains job history indefinitely. Any retention policy must keep the predecessor rows needed by open situations and cover the Kafka replay horizon.

Run `mvn -pl services/alert-delivery -am test` at the repository root. Tests use H2 in MySQL mode, a mocked Kafka producer and a loopback HTTP server.
