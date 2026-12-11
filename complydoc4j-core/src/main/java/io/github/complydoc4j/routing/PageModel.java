package io.github.complydoc4j.routing;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Which reader each page should go to, as complydoc's learned page model says: gradient-boosted tree ensembles
 * trained on how readers scored on a public benchmark, stored as plain arrays in {@code reader_router.json}, the
 * Python package's own file. The trees are evaluated here with no library.
 */
public final class PageModel {

    /** One ensemble. A node's child below 0 is leaf {@code ~child}. */
    record Trees(int[] feature, double[] threshold, int[] left, int[] right, double[] leaf, int[] roots,
            int[] leafOffsets) {

        @SuppressWarnings("unchecked")
        static Trees of(Map<String, Object> raw) {
            return new Trees(ints(raw.get("feature")), doubles(raw.get("threshold")), ints(raw.get("left")),
                    ints(raw.get("right")), doubles(raw.get("leaf")), ints(raw.get("roots")),
                    ints(raw.get("leaf_offsets")));
        }

        double predict(float[] x) {
            double total = 0.0;
            for (int tree = 0; tree < roots.length; tree++) {
                int node = roots[tree];
                while (node >= 0) {
                    node = x[feature[node]] <= threshold[node] ? left[node] : right[node];
                }
                total += leaf[leafOffsets[tree] + ~node];
            }
            return total;
        }
    }

    /** The words the text layer keeps (0 to 1), the points a vision reader adds, and their combined score. */
    public record Prediction(double quality, double gain, double score) {}

    /** The measurements the model reads, in its order. */
    static final List<String> MEASURED = List.of("characters", "control", "sensible", "image_share", "text_share",
            "invisible", "images", "text_blocks", "tables", "ruled", "merged", "header_depth", "rows_compared",
            "rows_intact", "fonts", "width", "height", "rotation", "dpi");

    private final Trees quality;
    private final Trees gain;
    private final double[] qualityQuantiles;
    private final double[] gainQuantiles;
    private final double[] scoreQuantiles;

    private PageModel(Map<String, Object> raw) {
        quality = Trees.of(map(raw.get("quality")));
        gain = Trees.of(map(raw.get("gain")));
        qualityQuantiles = doubles(raw.get("quality_quantiles"));
        gainQuantiles = doubles(raw.get("gain_quantiles"));
        scoreQuantiles = doubles(raw.get("score_quantiles"));
    }

    private static volatile PageModel shipped;

    /** The model the package ships. */
    public static PageModel shipped() {
        PageModel model = shipped;
        if (model == null) {
            synchronized (PageModel.class) {
                if (shipped == null) {
                    shipped = new PageModel(map(map(readRaw()).get("text_or_vision")));
                }
                model = shipped;
            }
        }
        return model;
    }

    static Object readRaw() {
        try (InputStream in = PageModel.class.getResourceAsStream("/reader_router.json")) {
            if (in == null) {
                throw new IllegalStateException("the shipped reader_router.json is missing");
            }
            return MiniJson.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The measurements and the rules' route as numbers. A measurement that is absent is -1, as Python has it. */
    public static float[] measuredVector(Map<String, Double> measured, boolean embedded, boolean nativeText,
            String route) {
        float[] values = new float[MEASURED.size() + 3];
        for (int i = 0; i < MEASURED.size(); i++) {
            Double v = measured.get(MEASURED.get(i));
            values[i] = v == null ? -1.0f : (float) (double) v;
        }
        values[MEASURED.size()] = embedded ? 1f : 0f;
        values[MEASURED.size() + 1] = nativeText ? 1f : 0f;
        values[MEASURED.size() + 2] = "vision".equals(route) ? 1f : 0f;
        return values;
    }

    public Prediction predict(float[] vector) {
        double q = quality.predict(vector);
        double g = gain.predict(vector);
        return new Prediction(q, g, score(q, g));
    }

    private double score(double q, double g) {
        double[] qp = linspace(qualityQuantiles.length);
        double[] gp = linspace(gainQuantiles.length);
        return interp(g, gainQuantiles, gp) + 1 - interp(q, qualityQuantiles, qp);
    }

    /** The score above which {@code visionPct} percent of the public pages would go to vision. */
    public double threshold(double visionPct) {
        return interp(1 - visionPct / 100, linspace(scoreQuantiles.length), scoreQuantiles);
    }

    private static double[] linspace(int n) {
        double[] out = new double[n];
        for (int i = 0; i < n; i++) {
            out[i] = n == 1 ? 0 : (double) i / (n - 1);
        }
        return out;
    }

    /** {@code numpy.interp}: linear between points, clamped to the ends. */
    static double interp(double x, double[] xp, double[] fp) {
        int n = xp.length;
        if (x < xp[0]) {
            return fp[0];
        }
        if (x >= xp[n - 1]) {
            return fp[n - 1];
        }
        int lo = 0;
        int hi = n - 1;
        while (hi - lo > 1) {
            int mid = (lo + hi) >>> 1;
            if (xp[mid] <= x) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        double slope = (fp[lo + 1] - fp[lo]) / (xp[lo + 1] - xp[lo]);
        return slope * (x - xp[lo]) + fp[lo];
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object o) {
        return (Map<String, Object>) o;
    }

    @SuppressWarnings("unchecked")
    static double[] doubles(Object o) {
        List<Object> list = (List<Object>) o;
        double[] out = new double[list.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = ((Number) list.get(i)).doubleValue();
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    static int[] ints(Object o) {
        List<Object> list = (List<Object>) o;
        int[] out = new int[list.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = ((Number) list.get(i)).intValue();
        }
        return out;
    }
}
