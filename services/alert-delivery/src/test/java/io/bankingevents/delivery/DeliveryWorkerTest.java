package io.bankingevents.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.bankingevents.contracts.DeliveryCommand;
import io.bankingevents.contracts.DeliveryResult;
import io.bankingevents.contracts.Topics;
import io.bankingevents.delivery.NotificationChannel.Attempt;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.kafka.core.KafkaTemplate;

class DeliveryWorkerTest {
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final Clock clock = mock(Clock.class);
    private final NotificationChannel channel = mock(NotificationChannel.class);
    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private long now = 1_800_000_000_000L;
    private JdbcTemplate db;
    private DeliveryQueue queue;
    private DeliveryWorker worker;

    @BeforeEach
    void setUp() {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__delivery_queue.sql")).execute(source);
        db = new JdbcTemplate(source);
        when(clock.millis()).thenAnswer(args -> now);
        queue = new DeliveryQueue(db, json, clock, "log");
        worker = new DeliveryWorker(queue, channel, kafka, json, "log");
    }

    private void submit(long seq, String action) throws Exception {
        var command = new DeliveryCommand("SIT-9:" + seq, "SIT-9", seq, action,
                "test-bank", "test-service", "test-region", "test-environment",
                "Card latency", "critical", Instant.ofEpochMilli(now));
        queue.accept(json.writeValueAsString(command));
    }

    @Test
    void aDuplicateAndOutOfOrderCommandsProduceOneOrderedLifecycle() throws Exception {
        when(channel.send(any())).thenReturn(Attempt.retry("http_503", 0), Attempt.simulated());
        submit(3, "resolve");
        submit(2, "acknowledge");
        worker.deliver();
        verifyNoInteractions(channel);
        submit(1, "trigger");
        submit(1, "trigger");
        worker.deliver();
        verify(channel, times(1)).send(any());
        now += 4_000;
        worker.deliver();
        var calls = ArgumentCaptor.forClass(NotificationChannel.Page.class);
        verify(channel, times(4)).send(calls.capture());
        assertThat(calls.getAllValues()).extracting(NotificationChannel.Page::action)
                .containsExactly("trigger", "trigger", "acknowledge", "resolve");
        assertThatThrownBy(() -> submit(2, "resolve")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void replayAndLostKafkaAckDoNotReissueTheNotification() throws Exception {
        when(channel.send(any())).thenReturn(Attempt.simulated());
        when(kafka.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("offline")))
                .thenReturn(CompletableFuture.completedFuture(null));
        submit(1, "trigger");
        submit(2, "resolve");
        worker.deliver();
        worker.report();
        submit(1, "trigger");
        var restarted = new DeliveryWorker(new DeliveryQueue(db, json, clock, "log"), channel, kafka, json, "log");
        restarted.deliver();
        restarted.report();
        verify(kafka).send(anyString(), anyString(), anyString());
        now += 6_000;
        restarted.report();
        restarted.report();
        var records = ArgumentCaptor.forClass(String.class);
        verify(kafka, times(3)).send(eq(Topics.DELIVERY_RESULTS), eq("SIT-9"), records.capture());
        var results = records.getAllValues();
        assertThat(results.get(0)).isEqualTo(results.get(1));
        var first = json.readValue(results.get(1), DeliveryResult.class);
        assertThat(first.status()).isEqualTo("simulated");
        assertThat(first.sequence()).isOne();
        assertThat(json.readValue(results.get(2), DeliveryResult.class).sequence()).isEqualTo(2);
        verify(channel, times(2)).send(any());
    }

    @Test
    void exhaustedRetriesMoveToAnInspectableFailure() throws Exception {
        when(channel.send(any())).thenReturn(Attempt.retry("http_429", 120_000));
        submit(1, "trigger");
        worker.deliver();
        now += 100_000;
        worker.deliver();
        verify(channel).send(any());
        for (int i = 0; i < 7; i++) {
            now += 125_000;
            worker.deliver();
        }
        verify(channel, times(6)).send(any());
        assertThat(db.queryForObject("SELECT last_error FROM delivery_jobs WHERE outcome='failed'", String.class))
                .isEqualTo("http_429");
        assertThat(queue.claim(true).orElseThrow().attempts()).isEqualTo(6);
    }

    @Test
    void crashedWorkerCannotOverwriteANewerClaim() throws Exception {
        submit(1, "trigger");
        var old = queue.claim(false).orElseThrow();
        assertThat(queue.claim(false)).isEmpty();
        now += 61_000;
        var current = queue.claim(false).orElseThrow();
        queue.complete(current, Attempt.simulated(), 0);
        queue.complete(old, Attempt.failed("stale"), 0);
        assertThat(queue.claim(true).orElseThrow().status()).isEqualTo("simulated");
    }

    @Test
    void changingModeDoesNotDeliverPendingSandboxJobsExternally() throws Exception {
        submit(1, "trigger");
        new DeliveryWorker(queue, channel, kafka, json, "pagerduty").deliver();
        verifyNoInteractions(channel);
        assertThat(queue.claim(true).orElseThrow().status()).isEqualTo("failed");
    }
}
