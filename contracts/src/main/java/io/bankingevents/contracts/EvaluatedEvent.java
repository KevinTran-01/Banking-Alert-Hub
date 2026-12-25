package io.bankingevents.contracts;

public record EvaluatedEvent(BankEvent event, boolean matched, String title, String severity,
                             double threshold, long policyVersion) {}
