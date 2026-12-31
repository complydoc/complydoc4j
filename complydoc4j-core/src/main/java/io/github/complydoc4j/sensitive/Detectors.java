package io.github.complydoc4j.sensitive;

import io.github.complydoc4j.config.CategoryConfig;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Detectors a caller adds to the scanner: a name model, a document-specific parser, a call to a service. A category
 * in {@code sensitive.yaml} uses one when its {@code detector} is the detector's {@link Detector#id() id}; the
 * category's patterns still run beside it, as they do beside a model.
 *
 * <p>The scanner runs a detector on a page's text and judges what it returns as it judges a pattern's findings: the
 * category's validators, its confidence floor, and the overlap rules between categories. A finding is a span of the
 * text, as UTF-16 offsets, and carries no value.
 */
public final class Detectors {

    /** A candidate span within one page's text. {@code confidence} is the detector's own score, or null. */
    public record Finding(int start, int end, Double confidence, String contextTerm) {
        public Finding(int start, int end) {
            this(start, end, 1.0, null);
        }
    }

    /** Everything a detector is given about the category it is running for. */
    public record Context(String categoryId, CategoryConfig category) {}

    /** Finds spans of one kind in a page's text. */
    public interface Detector {
        String id();

        List<Finding> find(String text, Context context);
    }

    /**
     * Thrown by a detector that cannot run, usually an optional model that is not there. The scan reports the
     * category as unscanned, with this message as the reason.
     */
    public static final class Unavailable extends RuntimeException {
        public Unavailable(String reason) {
            super(reason);
        }
    }

    private static final Map<String, Detector> REGISTERED = new ConcurrentHashMap<>();

    private Detectors() {}

    /** Add a detector to this process, replacing one registered under the same id. {@code regex} is the scanner's. */
    public static void register(Detector detector) {
        if ("regex".equals(detector.id())) {
            throw new IllegalArgumentException("'regex' is the scanner's own detector");
        }
        REGISTERED.put(detector.id(), detector);
    }

    public static void unregister(String id) {
        REGISTERED.remove(id);
    }

    /** Removes the detector under {@code id} only if it is still {@code expected}. */
    public static boolean unregister(String id, Detector expected) {
        return REGISTERED.remove(id, expected);
    }

    /** Whether a detector is registered under {@code id}. */
    public static boolean isRegistered(String id) {
        return REGISTERED.containsKey(id);
    }

    static Detector get(String id) {
        return REGISTERED.get(id);
    }
}
