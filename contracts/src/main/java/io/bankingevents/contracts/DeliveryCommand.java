package io.bankingevents.contracts;

import java.time.Instant;

public record DeliveryCommand(String commandId, String situationId, long sequence, String action,
                              String bank, String service, String region, String environment,
                              String title, String severity, Instant timestamp) {}
