package io.bankingevents.contracts;

import java.time.Instant;

public record DeliveryResult(String commandId, String situationId, long sequence,
                             String status, int attempts, Instant timestamp) {}
