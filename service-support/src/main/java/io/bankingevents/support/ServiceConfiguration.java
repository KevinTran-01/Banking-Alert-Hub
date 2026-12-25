package io.bankingevents.support;

import io.bankingevents.contracts.Topics;
import java.time.Clock;
import java.util.stream.Stream;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.util.backoff.FixedBackOff;

@AutoConfiguration
public class ServiceConfiguration {
    @Bean @ConditionalOnMissingBean
    Clock clock() {
        return Clock.systemUTC();
    }

    // Broker defaults determine the replication factor. Each DLT preserves the source partition.
    @Bean
    KafkaAdmin.NewTopics alertTopics() {
        NewTopic[] topics = Stream.of(Topics.RAW, Topics.VALIDATED, Topics.FILTERED, Topics.READY,
                        Topics.DELIVERY_RESULTS, Topics.POLICY_CHANGES)
                .flatMap(name -> Stream.of(
                        TopicBuilder.name(name).partitions(partitions(name)).build(),
                        TopicBuilder.name(name + ".DLT").partitions(partitions(name)).build()))
                .toArray(NewTopic[]::new);
        return new KafkaAdmin.NewTopics(topics);
    }

    private int partitions(String name) {
        return name.equals(Topics.RAW) ? 8 : name.equals(Topics.POLICY_CHANGES) ? 1 : 4;
    }

    @Bean
    DefaultErrorHandler listenerErrors(KafkaTemplate<String, String> kafka) {
        var recoverer = new DeadLetterPublishingRecoverer(kafka, (record, ex) ->
                new org.apache.kafka.common.TopicPartition(record.topic() + ".DLT", record.partition()));
        recoverer.setFailIfSendResultIsError(true);
        return new DefaultErrorHandler(recoverer, new FixedBackOff(1500, 4));
    }
}
