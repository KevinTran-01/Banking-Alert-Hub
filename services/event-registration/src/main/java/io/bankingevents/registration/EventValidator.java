package io.bankingevents.registration;

import com.fasterxml.jackson.databind.JsonNode;
import io.bankingevents.contracts.BankEvent;
import io.bankingevents.contracts.Signals;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.regex.Pattern;

final class EventValidator {
    private static final Pattern SLUG = Pattern.compile("[a-z0-9][a-z0-9.-]{0,62}");

    private EventValidator() {}

    static BankEvent validate(JsonNode body, Instant now) {
        String id = text(body, "eventId");
        String bank = text(body, "bank");
        String policy = text(body, "policyId");
        String kind = text(body, "kind");
        String message = text(body, "message");
        if (!Signals.banks().contains(bank) || !kind.equals(Signals.kinds().get(policy))
                || message.isBlank() || message.length() > 1024) {
            throw new IllegalArgumentException("Invalid signal");
        }
        JsonNode reading = body.path("value");
        double value = reading.doubleValue();
        if (!reading.isNumber() || !Double.isFinite(value) || value < 0 || value > 1e12) {
            throw new IllegalArgumentException("Invalid measurement");
        }
        Instant timestamp;
        try {
            timestamp = Instant.parse(text(body, "timestamp"));
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException("Invalid observation time");
        }
        if (timestamp.isBefore(Instant.EPOCH) || timestamp.isAfter(now.plusSeconds(30))) {
            throw new IllegalArgumentException("Observation time outside accepted range");
        }

        // Do not forward free-form bank logs, unknown JSON fields, or stack traces.
        // Build the displayed message exclusively from the allowlisted policy and reading.
        return new BankEvent(id, bank, slug(body, "service"), slug(body, "environment"),
                slug(body, "region"), kind, policy, value, policy + " = " + value, timestamp);
    }

    private static String text(JsonNode body, String name) {
        if (!body.path(name).isTextual()) throw new IllegalArgumentException("Missing text field");
        return body.path(name).textValue();
    }

    private static String slug(JsonNode body, String field) {
        String value = text(body, field);
        if (!SLUG.matcher(value).matches()) throw new IllegalArgumentException("Invalid identifier");
        return value;
    }
}
