package io.bankingevents.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.bankingevents.delivery.NotificationChannel.Page;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PagerDutyChannelTest {
    private final ObjectMapper json = new ObjectMapper();
    private final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    private final AtomicInteger status = new AtomicInteger(202);
    private final String key = "x".repeat(32);
    private final Page trigger = new Page("SIT-76", "trigger", "Transfer failures", "high");
    private HttpServer mock;
    private PagerDutyChannel channel;

    @BeforeEach
    void startLoopback() throws IOException {
        mock = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mock.createContext("/v2/enqueue", exchange -> {
            try (exchange) {
                requests.add(json.readTree(exchange.getRequestBody()));
                exchange.sendResponseHeaders(status.get(), -1);
            }
        });
        mock.start();
        URI endpoint = URI.create("http://127.0.0.1:" + mock.getAddress().getPort() + "/v2/enqueue");
        channel = new PagerDutyChannel(json, key, endpoint);
    }

    @AfterEach
    void stopLoopback() {
        mock.stop(0);
    }

    @Test
    void allCommandsReuseTheTriggerKeyAndOnlyTheTriggerSendsAPayload() throws Exception {
        assertThat(channel.send(trigger).status()).isEqualTo("delivered");
        channel.send(new Page("SIT-76", "acknowledge", "Transfer failures", "high"));
        channel.send(new Page("SIT-76", "resolve", "Transfer failures", "high"));
        assertThat(requests).extracting(r -> r.get("event_action").asText())
                .containsExactly("trigger", "acknowledge", "resolve");
        for (JsonNode request : requests) {
            assertThat(request.get("routing_key").asText()).isEqualTo(key);
            assertThat(request.get("dedup_key").asText()).isEqualTo("banking-event-processing-platform:SIT-76");
        }
        var payload = requests.get(0).get("payload");
        assertThat(payload.get("summary").asText()).isEqualTo("SIT-76 | Transfer failures");
        assertThat(payload.get("severity").asText()).isEqualTo("error");
        assertThat(requests.get(1).has("payload")).isFalse();
        assertThat(requests.get(2).has("payload")).isFalse();
    }

    @Test
    void permanentFailuresStopAndTransientFailuresWait() throws Exception {
        status.set(400);
        assertThat(channel.send(trigger).status()).isEqualTo("failed");
        status.set(429);
        assertThat(channel.send(trigger).minDelayMs()).isGreaterThanOrEqualTo(120_000);
        status.set(503);
        assertThat(channel.send(trigger).status()).isEqualTo("pending");
    }

    @Test
    void defaultModeMakesNoHttpRequestsAndRealModeRequiresConfiguration() throws Exception {
        var app = new AlertDeliveryApplication();
        assertThat(app.notificationChannel(json, "log", "").send(trigger).status()).isEqualTo("simulated");
        assertThatThrownBy(() -> app.notificationChannel(json, "pagerduty", ""))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(requests).isEmpty();
    }
}
