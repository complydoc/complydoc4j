package io.github.complydoc4j.readiness;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** {@code readiness.yaml}: how each signal is rated, weighted and combined. */
public final class ReadinessConfig {

    /** One comparison; exactly one operator is set. */
    public record Threshold(Double gte, Double gt, Double lte, Double lt, Object eq) {
        boolean matches(Object value) {
            if (value == null) {
                return false;
            }
            if (eq != null) {
                if (eq instanceof Boolean b) {
                    return value instanceof Boolean v ? v.equals(b) : value instanceof Number n
                            && n.doubleValue() == (b ? 1.0 : 0.0);
                }
                if (eq instanceof Number e && value instanceof Number n) {
                    return n.doubleValue() == e.doubleValue();
                }
                if (eq instanceof Number e && value instanceof Boolean v) {
                    return (v ? 1.0 : 0.0) == e.doubleValue();
                }
                return eq.equals(value);
            }
            if (value instanceof String) {
                return false;
            }
            double numeric = value instanceof Boolean v ? (v ? 1.0 : 0.0) : ((Number) value).doubleValue();
            if (gte != null) {
                return numeric >= gte;
            }
            if (gt != null) {
                return numeric > gt;
            }
            if (lte != null) {
                return numeric <= lte;
            }
            if (lt != null) {
                return numeric < lt;
            }
            return false;
        }
    }

    public record SignalConfig(boolean enabled, double weight, String direction, Map<String, Threshold> thresholds,
            String why) {

        /** First matching rating wins, checked good then fair then poor. */
        public String rate(Object value) {
            for (String rating : new String[] {"good", "fair", "poor"}) {
                Threshold threshold = thresholds.get(rating);
                if (threshold != null && threshold.matches(value)) {
                    return rating;
                }
            }
            return null;
        }
    }

    public record Scoring(boolean enabled, String method, Map<String, Double> ratingPoints) {}

    public record Overall(boolean enabled, double contentWeight, double costWeight, double exposureWeight,
            double recognisedPageScore, double pointsPerExposure) {}

    private final Map<String, SignalConfig> signals;
    private final Scoring scoring;
    private final Overall overall;
    private final Map<String, Object> routing;
    private static volatile ReadinessConfig shipped;

    private ReadinessConfig(Map<String, SignalConfig> signals, Scoring scoring, Overall overall,
            Map<String, Object> routing) {
        this.signals = signals;
        this.scoring = scoring;
        this.overall = overall;
        this.routing = routing;
    }

    public static ReadinessConfig shipped() {
        ReadinessConfig config = shipped;
        if (config == null) {
            synchronized (ReadinessConfig.class) {
                if (shipped == null) {
                    shipped = parse(resource());
                }
                config = shipped;
            }
        }
        return config;
    }

    public SignalConfig signal(String id) {
        return signals.get(id);
    }

    public Map<String, SignalConfig> signals() {
        return signals;
    }

    public Scoring scoring() {
        return scoring;
    }

    public Overall overall() {
        return overall;
    }

    public Map<String, Object> routing() {
        return routing;
    }

    @SuppressWarnings("unchecked")
    static ReadinessConfig parse(String raw) {
        Map<String, Object> root = (Map<String, Object>) new Yaml(new SafeConstructor(new LoaderOptions())).load(raw);
        Map<String, SignalConfig> signals = new LinkedHashMap<>();
        map(root.get("signals")).forEach((id, value) -> {
            Map<String, Object> s = map(value);
            Map<String, Threshold> thresholds = new LinkedHashMap<>();
            map(s.get("thresholds")).forEach((rating, t) -> {
                Map<String, Object> m = map(t);
                thresholds.put(rating, new Threshold(num(m.get("gte")), num(m.get("gt")), num(m.get("lte")),
                        num(m.get("lt")), m.get("eq")));
            });
            signals.put(id, new SignalConfig(!Boolean.FALSE.equals(s.get("enabled")),
                    num(s.get("weight")) == null ? 0.0 : num(s.get("weight")),
                    s.get("direction") == null ? "higher_is_better" : s.get("direction").toString(), thresholds,
                    s.get("why") instanceof String why ? why : null));
        });
        Map<String, Object> sc = map(root.get("scoring"));
        Map<String, Double> points = new LinkedHashMap<>();
        Map<String, Object> rp = map(sc.get("rating_points"));
        if (rp.isEmpty()) {
            points.put("good", 1.0);
            points.put("fair", 0.5);
            points.put("poor", 0.0);
        } else {
            rp.forEach((k, v) -> points.put(k, num(v)));
        }
        Scoring scoring = new Scoring(!Boolean.FALSE.equals(sc.get("enabled")),
                sc.get("method") == null ? "weighted_sum" : sc.get("method").toString(), points);
        Map<String, Object> o = map(root.get("overall"));
        Overall overall = new Overall(!Boolean.FALSE.equals(o.get("enabled")), d(o.get("content_weight"), 0.5),
                d(o.get("cost_weight"), 0.25), d(o.get("exposure_weight"), 0.25),
                d(o.get("recognised_page_score"), 60), d(o.get("points_per_exposure"), 4));
        return new ReadinessConfig(signals, scoring, overall, map(root.get("routing")));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private static Double num(Object value) {
        return value instanceof Number n ? n.doubleValue() : null;
    }

    private static double d(Object value, double fallback) {
        return value instanceof Number n ? n.doubleValue() : fallback;
    }

    private static String resource() {
        try (InputStream in = ReadinessConfig.class.getResourceAsStream(
                "/io/github/complydoc4j/config/readiness.yaml")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
