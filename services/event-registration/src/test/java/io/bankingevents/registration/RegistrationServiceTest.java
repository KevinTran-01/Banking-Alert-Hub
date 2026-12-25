package io.bankingevents.registration;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.bankingevents.contracts.BankEvent;
import io.bankingevents.contracts.Topics;
import io.bankingevents.registration.ReceiptStore.Outcome;
import io.bankingevents.registration.ReceiptStore.Receipt;
import io.bankingevents.registration.ReceiptStore.Reservation;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(MockitoExtension.class)
class RegistrationServiceTest {
    private static final String BODY = """
            {"eventId":"evt-7","bank":"meridian","service":"cards","environment":"production",
             "region":"us-east-1","kind":"telemetry","policyId":"auth-latency","value":1080,
             "message":"sensitive free text","extraneous":"private","timestamp":"2026-01-01T00:00:00Z"}
            """;
    private static final String URL = "/api/v1/events";
    private static final Reservation ACCEPTED = new Reservation(Outcome.ACCEPTED, new Receipt("evt-7", "accepted", 0));
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-01-02T00:00:00Z"), ZoneOffset.UTC);

    // Drive the worker and Kafka callback independently of the HTTP thread.
    private final ArrayDeque<Runnable> queued = new ArrayDeque<>();
    private final ThreadPoolTaskExecutor workers = new ThreadPoolTaskExecutor() {
        @Override public void execute(Runnable task) { queued.add(task); }
    };
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    @Mock ReceiptStore receipts;
    @Mock KafkaTemplate<String, String> kafka;
    @Mock RetryOutbox outbox;
    private RegistrationService service;
    private MockMvc http;

    @BeforeEach
    void setup() {
        service = new RegistrationService(workers, receipts, mapper, kafka, outbox, CLOCK);
        http = MockMvcBuilders.standaloneSetup(new RegistrationController(mapper, service, receipts)).build();
    }

    @Test
    void returnsAcceptedBeforeValidationAndPublishesOnlyNormalizedData() throws Exception {
        var ack = new CompletableFuture<SendResult<String, String>>();
        when(kafka.send(anyString(), anyString(), anyString())).thenReturn(ack);
        when(receipts.reserve("meridian", "evt-7")).thenReturn(ACCEPTED);
        http.perform(post(URL).principal(() -> "agent-meridian").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isAccepted()).andExpect(header().string("Location", URL + "/evt-7"))
                .andExpect(jsonPath("$.state").value("accepted"));
        verifyNoInteractions(kafka, outbox);

        queued.remove().run();
        var payload = ArgumentCaptor.forClass(String.class);
        verify(kafka).send(eq(Topics.RAW), eq("meridian|production|us-east-1|cards|auth-latency"), payload.capture());
        assertThat(payload.getValue()).doesNotContain("sensitive", "private", "extraneous");
        var sent = mapper.readValue(payload.getValue(), BankEvent.class);
        assertThat(sent.eventId()).isEqualTo("evt-7");
        assertThat(sent.value()).isEqualTo(1080);
        verify(receipts, never()).record(any(), any(), any(), anyInt());

        ack.complete(null);
        queued.remove().run();
        verify(receipts).record("meridian", "evt-7", "published", 1);
        verifyNoInteractions(outbox);
    }

    @Test
    void malformedEnvelopesAndCrossBankAccessNeverReserveAnId() throws Exception {
        http.perform(post(URL).principal(() -> "agent-crest").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden());
        http.perform(post(URL).principal(() -> "agent-meridian").contentType(MediaType.APPLICATION_JSON).content("x".repeat(32769)))
                .andExpect(status().isPayloadTooLarge());
        for (String invalid : new String[] {"{", "null", BODY + BODY, BODY.replace("evt-7", "evt/7")}) {
            http.perform(post(URL).principal(() -> "agent-meridian").contentType(MediaType.APPLICATION_JSON).content(invalid))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(receipts);
        http.perform(get(URL + "/evt-7").principal(() -> "agent-crest")).andExpect(status().isNotFound());
        verify(receipts).find("crest", "evt-7");
    }

    @Test
    void badPolicyKindIsRejectedAfterHandoffWithoutRetry() throws Exception {
        when(receipts.reserve("meridian", "evt-7")).thenReturn(ACCEPTED);
        http.perform(post(URL).principal(() -> "agent-meridian").contentType(MediaType.APPLICATION_JSON)
                .content(BODY.replace("telemetry", "error"))).andExpect(status().isAccepted());
        queued.remove().run();
        verify(receipts).record("meridian", "evt-7", "rejected", 0);
        verifyNoInteractions(outbox, kafka);
    }

    @Test
    void duplicateAndRateLimitedSubmissionsDoNotPublish() throws Exception {
        when(receipts.reserve("meridian", "evt-7"))
                .thenReturn(new Reservation(Outcome.DUPLICATE, new Receipt("evt-7", "published", 1)))
                .thenReturn(new Reservation(Outcome.RATE_LIMITED, null));
        http.perform(post(URL).principal(() -> "agent-meridian").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("published"));
        http.perform(post(URL).principal(() -> "agent-meridian").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isTooManyRequests()).andExpect(header().string("Retry-After", "1"));
        assertThat(queued).isEmpty();
    }

    @Test
    void failedSendEntersOutboxAndRetryReusesExactPayload() throws Exception {
        when(receipts.reserve("meridian", "evt-7")).thenReturn(ACCEPTED);
        when(kafka.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("offline")))
                .thenReturn(CompletableFuture.completedFuture(null));
        service.submit("meridian", "evt-7", mapper.readTree(BODY));
        queued.remove().run();
        queued.remove().run();

        var captured = ArgumentCaptor.forClass(RetryOutbox.Publication.class);
        verify(outbox).store(captured.capture(), eq(CLOCK.millis()));
        verify(receipts).record("meridian", "evt-7", "retrying", 1);
        var original = captured.getValue();
        var lease = new RetryOutbox.Lease(original, 2, "lease-2");
        when(outbox.claim(CLOCK.millis())).thenReturn(java.util.List.of(lease));
        when(outbox.finish(lease, true, CLOCK.millis())).thenReturn(true);
        service.relay();
        queued.remove().run();
        verify(kafka, times(2)).send(Topics.RAW, original.key(), original.payload());
        verify(receipts).record("meridian", "evt-7", "published", 2);
    }

    @Test
    void workerRejectionReleasesTheReservation() throws Exception {
        var stopped = mock(ThreadPoolTaskExecutor.class);
        doThrow(new RejectedExecutionException()).when(stopped).execute(any());
        when(receipts.reserve("meridian", "evt-7")).thenReturn(ACCEPTED);
        var unavailable = new RegistrationService(stopped, receipts, mapper, kafka, outbox, CLOCK);
        assertThat(unavailable.submit("meridian", "evt-7", mapper.readTree(BODY))).isNull();
        verify(receipts).release("meridian", "evt-7");
    }

    @Test
    void pendingKafkaAcknowledgementsCountTowardCapacity() throws Exception {
        var ack = new CompletableFuture<SendResult<String, String>>();
        when(kafka.send(anyString(), anyString(), anyString())).thenReturn(ack);
        when(receipts.reserve(anyString(), anyString())).thenReturn(ACCEPTED);
        for (int i = 0; i < RegistrationService.IN_FLIGHT; i++) {
            String id = "event-" + i;
            service.submit("meridian", id, mapper.readTree(BODY.replace("evt-7", id)));
            queued.remove().run();
        }
        http.perform(post(URL).principal(() -> "agent-meridian").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isServiceUnavailable());
        ack.complete(null);
        queued.remove().run();
        assertThat(service.submit("meridian", "evt-7", mapper.readTree(BODY))).isEqualTo(ACCEPTED);
    }
}
