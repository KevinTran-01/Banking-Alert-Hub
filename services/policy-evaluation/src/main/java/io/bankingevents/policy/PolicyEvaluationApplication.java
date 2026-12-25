package io.bankingevents.policy;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.kafka.annotation.EnableKafkaStreams;

@SpringBootApplication
@EnableKafkaStreams
public class PolicyEvaluationApplication {
    public static void main(String[] args) {
        SpringApplication.run(PolicyEvaluationApplication.class, args);
    }
}
