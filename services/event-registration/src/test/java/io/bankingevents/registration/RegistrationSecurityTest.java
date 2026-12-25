package io.bankingevents.registration;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "banking.events.auth.mode=local",
        "spring.datasource.url=jdbc:h2:mem:ingress;MODE=MySQL;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
class RegistrationSecurityTest {
    private static final String AGENT = UUID.randomUUID().toString();
    private static final String OPERATOR = UUID.randomUUID().toString();

    @DynamicPropertySource
    static void tokens(DynamicPropertyRegistry properties) {
        properties.add("banking.events.tokens.agent-meridian", () -> AGENT);
        properties.add("banking.events.tokens.operator", () -> OPERATOR);
    }

    @MockitoBean KafkaAdmin kafkaAdmin;
    @MockitoBean ReceiptStore receipts;
    @Autowired MockMvc http;

    @Test
    void onlyBankAgentsCanQueryTheirOwnReceipts() throws Exception {
        String uri = "/api/v1/events/evt-7";
        when(receipts.find("meridian", "evt-7")).thenReturn(new ReceiptStore.Receipt("evt-7", "published", 1));
        http.perform(get(uri)).andExpect(status().isUnauthorized());
        http.perform(get(uri).header("Authorization", "Bearer " + OPERATOR)).andExpect(status().isForbidden());
        http.perform(get(uri).header("Authorization", "Bearer " + AGENT))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("published"));
    }
}
