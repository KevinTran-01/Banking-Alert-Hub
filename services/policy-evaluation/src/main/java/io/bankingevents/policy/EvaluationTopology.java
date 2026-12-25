package io.bankingevents.policy;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.bankingevents.contracts.BankEvent;
import io.bankingevents.contracts.Signals;
import io.bankingevents.contracts.Topics;
import java.util.function.Function;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.kstream.KStream;
import org.apache.kafka.streams.kstream.Produced;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.StreamsBuilderFactoryBean;

@Configuration
class EvaluationTopology {
    record Decision(String topic, String json) {}

    @Bean
    KStream<String, String> evaluate(StreamsBuilder builder, ObjectMapper json, PolicyCatalog catalog) {
        return build(builder, json, catalog::get);
    }

    static KStream<String, String> build(StreamsBuilder builder, ObjectMapper json, Function<String, Policy> rules) {
        var strings = Serdes.String();
        KStream<String, String> input = builder.stream(Topics.RAW, Consumed.with(strings, strings));
        var decisions = input.mapValues((String value) -> decide(value, json, rules));
        for (String topic : new String[]{Topics.VALIDATED, Topics.FILTERED, Topics.RAW + ".DLT"}) {
            decisions.filter((key, result) -> topic.equals(result.topic()))
                    .mapValues(Decision::json)
                    .to(topic, Produced.with(strings, strings));
        }
        return input;
    }

    private static Decision decide(String raw, ObjectMapper json, Function<String, Policy> rules) {
        try {
            if (raw == null) return invalid();
            BankEvent event = json.readValue(raw, BankEvent.class);
            if (event == null || event.policyId() == null || event.bank() == null ||
                    !Signals.banks().contains(event.bank()) || !Signals.kinds().containsKey(event.policyId())) {
                return invalid();
            }
            Policy policy = rules.apply(event.policyId());
            if (policy == null) throw new IllegalStateException("Configured policy missing from MongoDB");
            var evaluated = policy.evaluate(event);
            return new Decision(evaluated.matched() ? Topics.VALIDATED : Topics.FILTERED,
                    json.writeValueAsString(evaluated));
        } catch (JsonProcessingException | IllegalArgumentException invalid) {
            return invalid();
        }
    }

    private static Decision invalid() {
        // Quarantine a marker without copying potentially sensitive malformed input.
        return new Decision(Topics.RAW + ".DLT", "{\"reason\":\"invalid_bank_event\"}");
    }

    @Bean
    HealthIndicator streamHealth(StreamsBuilderFactoryBean factory) {
        return () -> {
            var streams = factory.getKafkaStreams();
            return streams != null && streams.state().isRunningOrRebalancing()
                    ? Health.up().build() : Health.down().build();
        };
    }
}
