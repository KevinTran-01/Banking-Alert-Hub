package io.bankingevents.situations;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.bankingevents.contracts.DeliveryResult;
import io.bankingevents.contracts.EvaluatedEvent;
import io.bankingevents.contracts.Topics;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Return to the Kafka container only after the service transaction has committed. */
@Component
public class ObservationConsumer {
    private final ObjectMapper json;
    private final SituationService situations;

    public ObservationConsumer(ObjectMapper json, SituationService situations) {
        this.json = json;
        this.situations = situations;
    }

    @KafkaListener(topics = {Topics.VALIDATED, Topics.FILTERED}, groupId = "situation-management")
    public void onEvaluation(String payload) throws JsonProcessingException {
        situations.record(json.readValue(payload, EvaluatedEvent.class));
    }

    @KafkaListener(topics = Topics.DELIVERY_RESULTS, groupId = "situation-management")
    public void onDelivery(String payload) throws JsonProcessingException {
        situations.recordDelivery(json.readValue(payload, DeliveryResult.class));
    }
}
