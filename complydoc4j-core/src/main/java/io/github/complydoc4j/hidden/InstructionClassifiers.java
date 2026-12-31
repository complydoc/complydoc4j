package io.github.complydoc4j.hidden;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The classifier that scores passages for a hidden-text check, besides the patterns.
 *
 * <p>complydoc4j ships no model of its own here. A caller registers one, a function from a passage to how likely it
 * is to be an injected instruction, from 0 to 1; a passage at or above {@code instructions.classifier_threshold} in
 * {@code hidden.yaml} is reported at the {@code model} tier. Register {@code null} to remove it. A classifier that
 * throws is treated as giving no score, so a service that is down never reads as a document that is clean; the
 * counts of calls and failures let a report tell a run whose every call failed from one that found nothing.
 */
public final class InstructionClassifiers {

    /** Scores a passage: how likely it is to be an injected instruction, from 0 to 1. */
    @FunctionalInterface
    public interface Classifier {
        double score(String passage);
    }

    private static final AtomicReference<Classifier> CLASSIFIER = new AtomicReference<>();
    private static final AtomicInteger CALLS = new AtomicInteger();
    private static final AtomicInteger FAILURES = new AtomicInteger();

    private InstructionClassifiers() {}

    public static void register(Classifier classifier) {
        CLASSIFIER.set(classifier);
    }

    /** Removes the registered classifier only if it is still {@code expected}. */
    public static boolean unregister(Classifier expected) {
        return CLASSIFIER.compareAndSet(expected, null);
    }

    public static Classifier registered() {
        return CLASSIFIER.get();
    }

    /** Calls made and calls that failed since the last read, then reset to zero. */
    public static int[] calls() {
        return new int[] {CALLS.getAndSet(0), FAILURES.getAndSet(0)};
    }

    /** The registered classifier's score for {@code text}, to three places, or null when there is none or it failed. */
    public static Double score(String text) {
        Classifier classifier = CLASSIFIER.get();
        if (classifier == null || text.isBlank()) {
            return null;
        }
        CALLS.incrementAndGet();
        try {
            double value = classifier.score(text);
            double clamped = Math.min(1.0, Math.max(0.0, value));
            return new java.math.BigDecimal(clamped).setScale(3, java.math.RoundingMode.HALF_EVEN).doubleValue();
        } catch (RuntimeException e) {
            FAILURES.incrementAndGet();
            return null;
        }
    }
}
