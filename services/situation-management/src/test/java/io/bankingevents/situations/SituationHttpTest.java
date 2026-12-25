package io.bankingevents.situations;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.bankingevents.contracts.BankEvent;
import io.bankingevents.contracts.EvaluatedEvent;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:http;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
        "spring.kafka.listener.auto-startup=false",
        "banking.events.auth.mode=local",
        "banking.events.tokens.operator=operator-for-the-http-integration-test-only",
        "banking.events.tokens.agent-crest=agent-for-the-http-integration-test-only"
})
@AutoConfigureMockMvc
class SituationHttpTest {
    private static final String OPERATOR = "Bearer operator-for-the-http-integration-test-only";
    private static final String AGENT = "Bearer agent-for-the-http-integration-test-only";
    @MockitoBean KafkaAdmin kafkaAdmin;
    @MockitoBean NotificationRelay relay;
    @Autowired MockMvc mvc;
    @Autowired SituationService service;

    @Test
    void operatorsCanReadAndActButIngestionCredentialsCannot() throws Exception {
        var sample = new BankEvent("evt-1", "crest", "card-auth", "production", "us-east-1",
                "telemetry", "auth-latency", 980d, "Authorization latency", Instant.now());
        service.record(new EvaluatedEvent(sample, true, "Authorization latency", "critical", 800, 1));

        mvc.perform(get("/api/v1/snapshot")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/snapshot").header(HttpHeaders.AUTHORIZATION, AGENT))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/snapshot").header(HttpHeaders.AUTHORIZATION, OPERATOR))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.events[0].eventId").value("evt-1"))
                .andExpect(jsonPath("$.situations[0].id").value("SIT-1"))
                .andExpect(jsonPath("$.situations[0].firstSeen").isString());

        String endpoint = "/api/v1/situations/SIT-1/acknowledge";
        mvc.perform(post(endpoint).header(HttpHeaders.AUTHORIZATION, AGENT))
                .andExpect(status().isForbidden());
        mvc.perform(post(endpoint).header(HttpHeaders.AUTHORIZATION, OPERATOR))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("acknowledged"));
        mvc.perform(post(endpoint).header(HttpHeaders.AUTHORIZATION, OPERATOR))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/v1/situations/SIT-1/audit").header(HttpHeaders.AUTHORIZATION, OPERATOR))
                .andExpect(status().isOk()).andExpect(jsonPath("$[1].actor").value("operator"));
        mvc.perform(get("/api/v1/situations/statistics").header(HttpHeaders.AUTHORIZATION, OPERATOR))
                .andExpect(status().isOk()).andExpect(jsonPath("$.acknowledged").value(1));
    }
}
