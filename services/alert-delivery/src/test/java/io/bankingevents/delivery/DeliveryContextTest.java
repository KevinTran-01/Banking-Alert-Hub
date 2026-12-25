package io.bankingevents.delivery;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.bankingevents.contracts.Topics;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** Exercise the actual Flyway migration and both scheduled workers without a broker or external page. */
@SpringBootTest(properties = {
        "banking.events.auth.mode=local", "delivery.mode=log",
        "spring.datasource.url=jdbc:h2:mem:delivery-context;MODE=MySQL",
        "spring.kafka.listener.auto-startup=false", "spring.kafka.admin.auto-create=false"
})
class DeliveryContextTest {
    @MockitoBean KafkaTemplate<String, String> kafka;
    @Autowired DeliveryQueue queue;
    @Autowired JdbcTemplate db;

    @Test
    void acceptedCommandReachesTheResultTopicThroughBothWorkers() throws Exception {
        when(kafka.send(anyString(), anyString(), anyString())).thenReturn(CompletableFuture.completedFuture(null));
        queue.accept("""
                {"commandId":"SIT-13:1","situationId":"SIT-13","action":"trigger","sequence":1,
                 "severity":"high","title":"Connection saturation","timestamp":"2026-01-01T12:00:00Z",
                 "bank":"meridian","service":"core-ledger","region":"us-east-1","environment":"test"}
                """);
        await().atMost(10, SECONDS).untilAsserted(() ->
                assertThat(db.queryForObject("SELECT COUNT(*) FROM delivery_jobs WHERE reported=TRUE AND outcome='simulated'",
                        Integer.class)).isEqualTo(1));
        verify(kafka).send(eq(Topics.DELIVERY_RESULTS), eq("SIT-13"), anyString());
    }
}
