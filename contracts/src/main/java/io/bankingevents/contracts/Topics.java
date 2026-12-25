package io.bankingevents.contracts;

public final class Topics {
    private Topics() {}

    public static final String RAW = "raw-events";
    public static final String VALIDATED = "validated-alert-events";
    public static final String FILTERED = "filtered-events";
    public static final String READY = "ready-to-page-alerts";
    public static final String DELIVERY_RESULTS = "delivery-results";
    public static final String POLICY_CHANGES = "policy-changes";
}
