package io.bankingevents.situations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.bankingevents.contracts.BankEvent;
import io.bankingevents.contracts.DeliveryCommand;
import io.bankingevents.contracts.DeliveryResult;
import io.bankingevents.contracts.EvaluatedEvent;
import io.bankingevents.contracts.Topics;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.server.ResponseStatusException;

@SpringJUnitConfig(SituationServiceTest.Config.class)
class SituationServiceTest {
    static final Instant START = Instant.parse("2026-05-01T01:00:00Z");
    static final Instant NOW = START.plusSeconds(3600);

    @Configuration
    @EnableTransactionManagement
    @Import({SituationService.class, SituationQueries.class, ObservationConsumer.class})
    static class Config {
        @Bean DataSource dataSource() {
            JdbcDataSource db = new JdbcDataSource();
            db.setURL("jdbc:h2:mem:situations;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
            Flyway.configure().dataSource(db).load().migrate();
            return db;
        }

        @Bean DataSourceTransactionManager transactionManager(DataSource db) {
            return new DataSourceTransactionManager(db);
        }

        @Bean JdbcTemplate db(DataSource ds) { return new JdbcTemplate(ds); }
        @Bean Clock clock() { return Clock.fixed(NOW, ZoneOffset.UTC); }
        @Bean ObjectMapper json() {
            return new ObjectMapper().findAndRegisterModules().disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        }
    }

    @Autowired SituationService service;
    @Autowired SituationQueries queries;
    @Autowired ObservationConsumer consumer;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired Clock clock;

    @BeforeEach
    void clear() {
        for (String table : List.of("notification_outbox", "situation_actions", "observations",
                "situations", "correlation_locks")) {
            db.update("DELETE FROM " + table);
        }
    }

    private EvaluatedEvent sample(String id, String bank, long offset, boolean match) {
        var event = new BankEvent(id, bank, "card-auth", "production", "us-east-1", "telemetry",
                "auth-latency", match ? 900d : 250d, "Authorization latency", START.plusSeconds(offset));
        return new EvaluatedEvent(event, match, "Card authorization latency", "critical", 800, 3L);
    }

    @Test
    void consumingARecordTwiceHasNoEffectAndIdsRemainCaseSensitiveAndBankScoped() throws Exception {
        String payload = json.writeValueAsString(sample("alpha", "meridian", 0, true));
        consumer.onEvaluation(payload);
        consumer.onEvaluation(payload);
        service.record(sample("ALPHA", "meridian", 1, true));
        service.record(sample("alpha", "apex", 1, true));
        service.record(sample("filtered", "meridian", 2, false));

        var snapshot = queries.snapshot();
        assertThat(snapshot.situations()).hasSize(2);
        assertThat(snapshot.events()).hasSize(4);
        assertThat(snapshot.events().get(0).outcome()).isEqualTo("filtered");
        assertThat(snapshot.events().get(0).situationId()).isNull();
        assertThat(snapshot.stats().active()).isEqualTo(2);
        var dashboard = json.readTree(json.writeValueAsBytes(snapshot));
        var row = dashboard.path("situations").get(0);
        assertThat(row.path("id").asText()).startsWith("SIT-");
        assertThat(row.has("rowId")).isFalse();
        assertThat(row.path("events").get(0).path("policyVersion").asInt()).isEqualTo(3);
        assertThat(dashboard.path("events").get(0).path("eventId").asText()).isEqualTo("filtered");
    }

    @Test
    void slidingWindowIncludesItsBoundaryAndLateBridgePreservesBothIds() {
        for (int t : new int[] {0, 300, 600, 901, 700}) {
            service.record(sample("t" + t, "meridian", t, true));
        }
        var rows = queries.list();
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).situation().firstSeen()).isEqualTo(START.plusSeconds(700));
        assertThat(rows.get(0).situation().lastSeen()).isEqualTo(START.plusSeconds(901));
        assertThat(rows.get(1).situation().eventCount()).isEqualTo(3);
        assertThat(queries.statistics(START, START.plusSeconds(700)).total()).isEqualTo(1);
    }

    @Test
    void parallelArrivalsOpenOnceAndRetainTheLatestTwentyExamples() throws Exception {
        var pool = Executors.newFixedThreadPool(6);
        var start = new CountDownLatch(1);
        List<Future<Void>> jobs = new ArrayList<>();
        try {
            for (int i = 0; i < 30; i++) {
                var event = sample("job-" + i, "crest", i, true);
                jobs.add(pool.submit(() -> {
                    start.await();
                    service.record(event);
                    return null;
                }));
            }
            start.countDown();
            for (Future<Void> task : jobs) task.get(15, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertThat(queries.list()).hasSize(1);
        var only = queries.list().get(0);
        assertThat(only.situation().eventCount()).isEqualTo(30);
        assertThat(only.events()).hasSize(20);
        assertThat(queries.audit(only.situation().rowId())).hasSize(1);
    }

    @Test
    void actionsAreAuditedAndOldProviderReceiptsCannotOverwriteNewActions() throws Exception {
        service.record(sample("first", "crest", 0, true));
        Situation s = queries.list().get(0).situation();
        service.transition(s.rowId(), "acknowledge", "alice");
        assertThatThrownBy(() -> service.transition(s.rowId(), "acknowledge", "bob"))
                .isInstanceOf(ResponseStatusException.class);
        service.record(sample("second", "crest", 1, true));
        assertThat(queries.detail(s.rowId()).situation().status()).isEqualTo("acknowledged");

        service.transition(s.rowId(), "resolve", "alice");
        consumer.onDelivery(json.writeValueAsString(receipt(s, 3, "delivered")));
        service.recordDelivery(receipt(s, 1, "failed"));
        service.recordDelivery(receipt(s, 3, "failed"));
        Situation resolved = queries.detail(s.rowId()).situation();
        assertThat(resolved.deliveryStatus()).isEqualTo("delivered");
        assertThat(resolved.status()).isEqualTo("resolved");
        assertThat(queries.audit(s.rowId())).extracting(SituationQueries.Audit::actor)
                .containsExactly("policy-engine", "alice", "alice");
        service.record(sample("third", "crest", 2, true));
        var stats = queries.statistics(null, null);
        assertThat(stats.total()).isEqualTo(2);
        assertThat(stats.active()).isEqualTo(1);
        assertThat(stats.meanAcknowledgementSeconds()).isEqualTo(3600d);
        assertThat(stats.meanResolutionSeconds()).isEqualTo(3600d);
    }

    private DeliveryResult receipt(Situation s, long sequence, String status) {
        return new DeliveryResult(s.id() + ":" + sequence, s.id(), sequence, status, 1, NOW);
    }

    @Test
    void aFailedAuditInsertRollsBackTheActionAndTheNotification() {
        service.record(sample("first", "crest", 0, true));
        Situation s = queries.list().get(0).situation();
        assertThatThrownBy(() -> service.transition(s.rowId(), "resolve", "x".repeat(129)))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(queries.detail(s.rowId()).situation().status()).isEqualTo("open");
        assertThat(queries.audit(s.rowId())).hasSize(1);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM notification_outbox", Long.class)).isEqualTo(1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void failedPublicationBlocksLaterActionsAndRetriesWithOriginalCommandId() throws Exception {
        service.record(sample("first", "crest", 0, true));
        Situation s = queries.list().get(0).situation();
        service.transition(s.rowId(), "resolve", "operator");
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        when(kafka.send(eq(Topics.READY), eq(s.id()), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("offline")))
                .thenReturn(CompletableFuture.completedFuture(null));
        var relay = new NotificationRelay(db, kafka, clock);
        relay.publish();
        relay.publish();
        verify(kafka, times(1)).send(eq(Topics.READY), eq(s.id()), anyString());

        db.update("UPDATE notification_outbox SET next_attempt_ms = 0 WHERE sequence_no = 1");
        relay.publish();
        relay.publish();
        relay.publish();
        var payload = ArgumentCaptor.forClass(String.class);
        verify(kafka, times(3)).send(eq(Topics.READY), eq(s.id()), payload.capture());
        List<String> messages = payload.getAllValues();
        assertThat(messages.get(1)).isEqualTo(messages.get(0));
        assertThat(json.readValue(messages.get(0), DeliveryCommand.class).action()).isEqualTo("trigger");
        assertThat(json.readValue(messages.get(2), DeliveryCommand.class).action()).isEqualTo("resolve");
        assertThat(queries.audit(s.rowId())).allSatisfy(action -> assertThat(action.publishedAt()).isEqualTo(NOW));
    }
}
