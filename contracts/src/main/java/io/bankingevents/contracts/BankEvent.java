package io.bankingevents.contracts;

import java.time.Instant;

/** Normalized observation. The registration boundary replaces untrusted free text. */
public record BankEvent(String eventId, String bank, String service, String environment,
                        String region, String kind, String policyId, Double value,
                        String message, Instant timestamp) {
    public String correlationKey() {
        return String.join("|", bank, environment, region, service, policyId);
    }
}
