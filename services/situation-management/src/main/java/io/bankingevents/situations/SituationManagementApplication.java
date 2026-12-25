package io.bankingevents.situations;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class SituationManagementApplication {
    public static void main(String[] args) {
        SpringApplication.run(SituationManagementApplication.class, args);
    }
}
