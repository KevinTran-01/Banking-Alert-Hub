package io.bankingevents.contracts;

import java.util.Map;
import java.util.Set;

/** Accepted identifiers are part of the wire contract. Thresholds belong to MongoDB. */
public final class Signals {
    private Signals() {}

    private static final Set<String> BANKS = Set.of("meridian", "apex", "crest", "atlas", "harbor");
    private static final Map<String, String> KINDS = Map.of(
            "auth-latency", "telemetry", "transfer-errors", "error",
            "db-connections", "system", "atm-timeouts", "error",
            "queue-depth", "telemetry", "disk-usage", "system",
            "sign-in", "error", "network", "telemetry");

    public static Map<String, String> kinds() { return KINDS; }
    public static Set<String> banks() { return BANKS; }
}
