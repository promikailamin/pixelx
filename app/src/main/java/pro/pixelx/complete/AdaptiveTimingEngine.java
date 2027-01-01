package pro.pixelx.complete;

/**
 * Dynamically tunes when the AI suggestion engine fires by measuring the user's typing cadence,
 * trigger character value, recent model latency, and consecutive ignored suggestions.
 */
public final class AdaptiveTimingEngine {
    private static final int MIN_DELAY_MS = 60;
    private static final int MAX_DELAY_MS = 1400;

    private long lastEditMs;
    private float avgKeyIntervalMs = 240f;
    private float avgLatencyMs = 120f;
    private int consecutiveDismissals;
    private boolean lastWasDelete;

    public void recordEdit(boolean deleting) {
        long now = System.currentTimeMillis();
        if (lastEditMs > 0) {
            long delta = now - lastEditMs;
            if (delta >= 25 && delta <= 1500) {
                avgKeyIntervalMs = avgKeyIntervalMs * 0.75f + delta * 0.25f;
            }
        }
        lastEditMs = now;
        lastWasDelete = deleting;
    }

    public void recordLatency(long elapsedMs) {
        if (elapsedMs > 0 && elapsedMs < 5000) {
            avgLatencyMs = avgLatencyMs * 0.7f + elapsedMs * 0.3f;
        }
    }

    public void recordAccepted() {
        consecutiveDismissals = 0;
    }

    public void recordDismissed() {
        if (consecutiveDismissals < 8) consecutiveDismissals++;
    }

    /** Computes the optimal debounce delay before triggering AI inference. */
    public int nextDelayMs(int baseDelayMs, String head, String prevLine) {
        int base = Math.max(80, Math.min(2000, baseDelayMs));
        float factor = 1.0f;

        String trimmed = head == null ? "" : head.trim();
        char last = trimmed.isEmpty() ? 0 : trimmed.charAt(trimmed.length() - 1);

        if (last == '.' || last == '(' || last == '=') {
            // High-signal continuation points: trigger quickly.
            factor *= 0.45f;
        } else if (last == ',' || last == '{') {
            factor *= 0.6f;
        } else if (trimmed.isEmpty() && prevLine != null && !prevLine.trim().isEmpty()) {
            // Fresh line after a statement/block opener.
            factor *= 0.7f;
        } else if (last == ';' || last == '}') {
            factor *= 0.9f;
        } else if (Character.isJavaIdentifierPart(last)) {
            // Mid-word: adapt to typing speed so fast typing isn't interrupted.
            if (avgKeyIntervalMs < 130f) factor *= 1.35f;
            else if (avgKeyIntervalMs < 200f) factor *= 1.15f;
        }

        if (lastWasDelete) factor *= 1.3f;

        // Gentle backoff when user keeps ignoring suggestions.
        if (consecutiveDismissals >= 3) {
            factor *= 1.0f + Math.min(0.8f, (consecutiveDismissals - 2) * 0.15f);
        }

        // Slight cushion when the model is running slow on low-end devices.
        float latencyFloor = avgLatencyMs > 250f ? avgLatencyMs * 0.45f : 0f;
        int delay = Math.round(Math.max(base * factor, latencyFloor));
        return Math.max(MIN_DELAY_MS, Math.min(MAX_DELAY_MS, delay));
    }

    public float avgLatencyMs() {
        return avgLatencyMs;
    }

    public int consecutiveDismissals() {
        return consecutiveDismissals;
    }
}
