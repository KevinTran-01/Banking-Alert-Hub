package io.bankingevents.policy;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.bankingevents.contracts.BankEvent;
import io.bankingevents.contracts.EvaluatedEvent;
import io.bankingevents.contracts.Signals;
import io.bankingevents.contracts.Topics;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.TopologyTestDriver;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.kafka.core.KafkaTemplate;

class EvaluationTopologyTest {
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules()
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private final Map<String, Policy> policies = Policy.defaults().stream()
            .collect(Collectors.toMap(Policy::id, Function.identity()));

    private BankEvent sample(Policy p, double value) {
        return new BankEvent("sample", "meridian", p.service(), "production", "us-east-1",
                p.kind(), p.id(), value, "Synthetic signal", Instant.EPOCH);
    }

    @Test
    void everyRegisteredSignalHasAMatchingRule() {
        assertEquals(Signals.kinds().keySet(), policies.keySet());
        for (var policy : policies.values()) {
            assertTrue(policy.evaluate(sample(policy, policy.threshold())).matched());
            assertFalse(policy.evaluate(sample(policy, policy.threshold() - 0.01)).matched());
        }
    }

    @Test
    void routesOneOutputPerInputWithOriginalKeyAndPolicyEvidence() throws Exception {
        var builder = new StreamsBuilder();
        EvaluationTopology.build(builder, json, policies::get);
        var strings = Serdes.String();
        try (var driver = new TopologyTestDriver(builder.build())) {
            var input = driver.createInputTopic(Topics.RAW, strings.serializer(), strings.serializer());
            var raised = driver.createOutputTopic(Topics.VALIDATED, strings.deserializer(), strings.deserializer());
            var filtered = driver.createOutputTopic(Topics.FILTERED, strings.deserializer(), strings.deserializer());
            var bad = driver.createOutputTopic(Topics.RAW + ".DLT", strings.deserializer(), strings.deserializer());
            var p = policies.get("auth-latency");
            var event = sample(p, 810);
            input.pipeInput(event.correlationKey(), json.writeValueAsString(event));
            input.pipeInput(event.correlationKey(), json.writeValueAsString(sample(p, 290)));
            input.pipeInput("malformed", "private text");
            var message = raised.readKeyValue();
            assertEquals(event.correlationKey(), message.key);
            assertEquals(p.evaluate(event), json.readValue(message.value, EvaluatedEvent.class));
            assertFalse(json.readValue(filtered.readValue(), EvaluatedEvent.class).matched());
            assertFalse(bad.readValue().contains("private text"));
            assertTrue(raised.isEmpty() && filtered.isEmpty() && bad.isEmpty());
        }
    }

    @Test
    void invalidationDropsStalePolicyAndDisabledRulesCannotTrigger() {
        var first = policies.get("auth-latency");
        var disabled = new Policy(first.id(), first.title(), first.kind(), first.service(), first.threshold(),
                first.unit(), first.severity(), false, 2, "operator", Instant.EPOCH);
        var mongo = mock(MongoTemplate.class);
        when(mongo.findById(first.id(), Policy.class)).thenReturn(first, disabled);
        var catalog = new PolicyCatalog(mongo, mock(KafkaTemplate.class), Clock.systemUTC());
        assertSame(first, catalog.get(first.id()));
        assertSame(first, catalog.get(first.id()));
        catalog.invalidate(first.id());
        var result = catalog.get(first.id()).evaluate(sample(first, 1200));
        assertEquals(2, result.policyVersion());
        assertFalse(result.matched());
        verify(mongo, times(2)).findById(first.id(), Policy.class);
    }
}
