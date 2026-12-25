package io.bankingevents.policy;

import io.bankingevents.contracts.BankEvent;
import io.bankingevents.contracts.EvaluatedEvent;
import io.bankingevents.contracts.Signals;
import java.time.Instant;
import java.util.List;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

@Document("policies")
public record Policy(@Id String id, String title, String kind, String service, double threshold,
                     String unit, String severity, boolean enabled, long version,
                     String updatedBy, Instant updatedAt) {
    EvaluatedEvent evaluate(BankEvent e) {
        if (!id.equals(e.policyId()) || !kind.equals(e.kind()) || e.value() == null ||
                !Double.isFinite(e.value()) || e.value() < 0) {
            throw new IllegalArgumentException("Incompatible signal");
        }
        return new EvaluatedEvent(e, enabled && e.value() >= threshold, title, severity, threshold, version);
    }

    private static Policy initial(String id, String title, String service, double threshold,
                                  String unit, String severity) {
        return new Policy(id, title, Signals.kinds().get(id), service, threshold, unit,
                severity, true, 1, "bootstrap", Instant.EPOCH);
    }

    static List<Policy> defaults() {
        return List.of(
            initial("auth-latency", "Card authorization latency", "card-auth", 800, "ms", "critical"),
            initial("transfer-errors", "Elevated transfer failure rate", "transfers-api", 5, "%", "critical"),
            initial("db-connections", "Database connection saturation", "core-ledger", 90, "%", "high"),
            initial("atm-timeouts", "ATM gateway timeouts", "atm-gateway", 10, "/min", "high"),
            initial("queue-depth", "Settlement queue backlog", "settlement", 500, "jobs", "medium"),
            initial("disk-usage", "High disk utilization", "reporting-db", 85, "%", "medium"),
            initial("sign-in", "Sign-in service errors", "online-banking", 8, "/min", "high"),
            initial("network", "Interbank network latency", "wire-gateway", 350, "ms", "medium"));
    }
}
