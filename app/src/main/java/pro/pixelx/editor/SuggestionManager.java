package pro.pixelx.editor;

import android.content.Context;

import java.util.function.Consumer;

import pro.pixelx.AiPlugin;
import pro.pixelx.complete.AdaptiveTimingEngine;
import pro.pixelx.complete.ContextTeacher;
import pro.pixelx.complete.SessionLearner;

/**
 * Dynamic management engine that orchestrates timing, context prioritization, online session
 * learning, and output validation around the small, fast {@link AiPlugin} model.
 */
public final class SuggestionManager {
    private final AdaptiveTimingEngine timing = new AdaptiveTimingEngine();
    private final SessionLearner learner = new SessionLearner();
    private int requestSeq;

    public void onEdit(boolean deleting) {
        timing.recordEdit(deleting);
    }

    public int nextDelayMs(int baseDelayMs, String head, String prevLine) {
        return timing.nextDelayMs(baseDelayMs, head, prevLine);
    }

    public void onAccepted(String prevLine, String head, String added) {
        timing.recordAccepted();
        learner.recordAccepted(head, prevLine, added);
    }

    public void onDismissed() {
        timing.recordDismissed();
        learner.recordDismissed();
    }

    public void cancel() {
        requestSeq++;
        AiPlugin.stop();
    }

    /**
     * Resolves a completion by checking the session fast-path first, then dispatching a
     * context-prioritized request to {@link AiPlugin} and validating its output before delivery.
     */
    public void resolve(Context context, String facts, String prefix, String head,
                        String prevLine, String nextLine, String byRules,
                        Consumer<String> onResult) {
        final int seq = ++requestSeq;

        // Fast-path: recall a previously accepted continuation with zero model latency.
        String recalled = learner.recall(prevLine, head);
        if (recalled != null && (byRules == null || recalled.startsWith(byRules))) {
            String valid = ContextTeacher.validateOutput(head, prevLine, nextLine, recalled);
            if (valid != null) {
                learner.recordShown();
                onResult.accept(valid);
                return;
            }
        }

        if (!AiPlugin.installed(context)) return;

        String optimizedFacts = ContextTeacher.prioritizeFacts(facts, prefix, head);
        long startMs = System.currentTimeMillis();

        AiPlugin.complete(context, optimizedFacts, prefix, added -> {
            if (seq != requestSeq) return;
            timing.recordLatency(System.currentTimeMillis() - startMs);

            String valid = ContextTeacher.validateOutput(head, prevLine, nextLine, added);
            if (valid == null) return;

            if (byRules != null && !valid.startsWith(byRules)) return;

            float relevance = ContextTeacher.relevanceScore(optimizedFacts, prefix, valid);
            if (relevance < learner.minRelevanceThreshold()) return;

            learner.recordShown();
            onResult.accept(valid);
        });
    }
}
