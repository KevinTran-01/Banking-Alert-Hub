package io.bankingevents.delivery;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

final class PagerDutyChannel implements NotificationChannel {
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    private final ObjectMapper json;
    private final String routingKey;
    private final URI endpoint;

    PagerDutyChannel(ObjectMapper json, String routingKey, URI endpoint) {
        if (routingKey == null || routingKey.length() != 32 || routingKey.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("Set a valid PAGERDUTY_ROUTING_KEY before enabling PagerDuty");
        }
        this.json = json;
        this.routingKey = routingKey;
        this.endpoint = endpoint;
    }

    @Override
    public Attempt send(Page page) throws InterruptedException {
        Map<String, Object> event = new HashMap<>();
        event.put("routing_key", routingKey);
        event.put("event_action", page.action());
        event.put("dedup_key", "banking-event-processing-platform:" + page.situationId());
        if ("trigger".equals(page.action())) {
            String severity = switch (page.severity()) {
                case "critical" -> "critical";
                case "high" -> "error";
                case "medium" -> "warning";
                default -> "info";
            };
            event.put("payload", Map.of(
                    "summary", page.situationId() + " | " + page.title(),
                    "source", "banking-event-processing-platform",
                    "severity", severity));
        }
        try {
            HttpRequest request = HttpRequest.newBuilder(endpoint)
                    .timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(event)))
                    .build();
            var response = http.send(request, HttpResponse.BodyHandlers.discarding());
            int code = response.statusCode();
            if (code == 202) return Attempt.delivered();
            if (code == 429) return Attempt.retry("http_429", 120_000);
            if (code == 408 || code >= 500) return Attempt.retry("http_" + code, 0);
            return Attempt.failed("http_" + code);
        } catch (IOException error) {
            // The provider may already have accepted a timed-out request. Reuse its dedup key.
            return Attempt.retry("transport_error", 0);
        }
    }
}
