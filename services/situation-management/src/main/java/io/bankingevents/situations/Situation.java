package io.bankingevents.situations;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;

public record Situation(
        @JsonIgnore long rowId,
        String bank,
        String service,
        String environment,
        String region,
        String policyId,
        String title,
        String severity,
        String status,
        String deliveryStatus,
        Instant firstSeen,
        Instant lastSeen,
        Instant acknowledgedAt,
        Instant resolvedAt,
        long eventCount,
        long actionSequence) {

    @JsonProperty("id")
    public String id() {
        return externalId(rowId);
    }

    static String externalId(long rowId) {
        return "SIT-" + rowId;
    }
}
