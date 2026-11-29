package dev.augur.alert;

import dev.augur.check.Check;
import dev.augur.data.PlayerData;

/** Destination for violations and telemetry. Implementations must be thread-safe. */
public interface AlertSink {

    /**
     * @param detailsJson a JSON object literal describing the evidence
     * @param alert       true once the check's VL has reached its alert threshold
     */
    void violation(PlayerData data, Check check, double vl, boolean alert, String detailsJson);

    /** Diagnostic metrics; only called when telemetry is enabled. */
    void telemetry(PlayerData data, String source, String detailsJson);

    boolean telemetryEnabled();

    /** A guard refused one packet (see {@code dev.augur.guard.Guard}). */
    default void guard(PlayerData data, String guard, String detailsJson) {
    }

    /** Discards everything. */
    AlertSink NOOP = new AlertSink() {
        @Override
        public void violation(PlayerData data, Check check, double vl, boolean alert, String detailsJson) {
        }

        @Override
        public void telemetry(PlayerData data, String source, String detailsJson) {
        }

        @Override
        public boolean telemetryEnabled() {
            return false;
        }
    };
}
