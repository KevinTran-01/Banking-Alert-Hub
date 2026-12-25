package io.bankingevents.delivery;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class AlertDeliveryApplication {
    private static final Logger log = LoggerFactory.getLogger(AlertDeliveryApplication.class);

    public static void main(String[] args) {
        SpringApplication.run(AlertDeliveryApplication.class, args);
    }

    @Bean
    NotificationChannel notificationChannel(ObjectMapper json,
            @Value("${delivery.mode}") String mode,
            @Value("${delivery.routing-key}") String key) {
        return switch (mode) {
            case "log" -> page -> {
                log.info("Simulated notification. situation={} action={}", page.situationId(), page.action());
                return NotificationChannel.Attempt.simulated();
            };
            case "pagerduty" -> new PagerDutyChannel(json, key, URI.create("https://events.pagerduty.com/v2/enqueue"));
            default -> throw new IllegalArgumentException("Expected DELIVERY_MODE=log or pagerduty");
        };
    }
}
