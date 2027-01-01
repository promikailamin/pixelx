package pro.pixelx.complete;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Lightweight online learner that remembers accepted completions and tracks acceptance rate
 * so the small AI model feels sharper and faster over a coding session.
 */
public final class SessionLearner {
    private static final int MAX_ENTRIES = 128;

    private final Map<String, String> acceptedByHead = new LinkedHashMap<String, String>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > MAX_ENTRIES;
        }
    };

    private final Map<String, Integer> patternHits = new LinkedHashMap<String, Integer>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Integer> eldest) {
            return size() > MAX_ENTRIES;
        }
    };

    private float acceptanceRate = 0.5f;
    private int shownCount;

    public void recordShown() {
        shownCount++;
    }

    public void recordAccepted(String head, String prevLine, String added) {
        acceptanceRate = acceptanceRate * 0.85f + 0.15f;
        if (added == null || added.trim().isEmpty()) return;
        String key = makeKey(prevLine, head);
        if (key != null) {
            acceptedByHead.put(key, added);
            int hits = patternHits.containsKey(key) ? patternHits.get(key) : 0;
            patternHits.put(key, hits + 1);
        }
    }

    public void recordDismissed() {
        acceptanceRate = acceptanceRate * 0.9f;
    }

    /** Instant fast-path recall for a continuation already accepted in this session. */
    public String recall(String prevLine, String head) {
        String key = makeKey(prevLine, head);
        if (key == null) return null;
        return acceptedByHead.get(key);
    }

    /** Dynamic minimum relevance score required before showing a fresh AI guess. */
    public float minRelevanceThreshold() {
        if (shownCount < 5) return 0.0f;
        if (acceptanceRate < 0.25f) return 0.35f;
        if (acceptanceRate < 0.4f) return 0.2f;
        return 0.0f;
    }

    public float acceptanceRate() {
        return acceptanceRate;
    }

    private static String makeKey(String prevLine, String head) {
        String h = head == null ? "" : head.trim();
        String p = prevLine == null ? "" : prevLine.trim();
        if (h.length() < 3 && p.length() < 4) return null;
        return p + "\n" + h;
    }
}
