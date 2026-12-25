package io.bankingevents.delivery;

/** The external integration receives a small projection of the command, never the original observation. */
@FunctionalInterface
interface NotificationChannel {
    Attempt send(Page page) throws InterruptedException;

    record Page(String situationId, String action, String title, String severity) {}

    record Attempt(String status, String reason, long minDelayMs) {
        static Attempt simulated() { return new Attempt("simulated", null, 0); }
        static Attempt delivered() { return new Attempt("delivered", null, 0); }
        static Attempt failed(String reason) { return new Attempt("failed", reason, 0); }
        static Attempt retry(String reason, long delayMs) { return new Attempt("pending", reason, delayMs); }
    }
}
