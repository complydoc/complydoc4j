package io.github.complydoc4j.report;

import io.github.complydoc4j.readiness.Readiness;
import io.github.complydoc4j.readiness.ReadinessConfig;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Global readiness: whether a folder can be processed at all. Three factors, each 0 to 100: the content
 * score already worked out per document, the cost path (text on the page against a scan, or a page that yields
 * nothing), and the exposure (what the documents carry that should not leave, by severity and evidence).
 * A factor that was not measured is dropped and the weights renormalised.
 */
public final class Overall {

    private static final Map<String, Double> EVIDENCE = Map.of("confirmed", 1.0, "corroborated", 0.8, "pattern", 0.5,
            "model", 0.4);
    private static final Map<String, Integer> SEVERITY = Map.of("high", 3, "medium", 2, "low", 1);

    private Overall() {}

    @SuppressWarnings("unchecked")
    public static Map<String, Object> of(List<Report.Document> documents) {
        ReadinessConfig.Overall config = ReadinessConfig.shipped().overall();
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Integer> bands = new LinkedHashMap<>();
        Map<String, Object> byDocument = new LinkedHashMap<>();
        List<Double> scores = new ArrayList<>();
        Map<String, List<Double>> collected = new LinkedHashMap<>();
        collected.put("content", new ArrayList<>());
        collected.put("cost", new ArrayList<>());
        collected.put("exposure", new ArrayList<>());
        Map<String, Double> weights = Map.of("content", config.contentWeight(), "cost", config.costWeight(),
                "exposure", config.exposureWeight());
        for (Report.Document document : documents) {
            Map<String, Double> parts = new LinkedHashMap<>();
            parts.put("content", content(document));
            parts.put("cost", cost(document, config));
            parts.put("exposure", exposure(document, config));
            parts.forEach((key, part) -> {
                if (part != null) {
                    collected.get(key).add(part);
                }
            });
            double divisor = 0;
            double sum = 0;
            for (Map.Entry<String, Double> part : parts.entrySet()) {
                if (part.getValue() != null && weights.get(part.getKey()) > 0) {
                    divisor += weights.get(part.getKey());
                    sum += part.getValue() * weights.get(part.getKey());
                }
            }
            if (divisor == 0) {
                continue;
            }
            double value = round(sum / divisor, 1);
            scores.add(value);
            byDocument.put(document.relativePath(), value);
            bands.merge(Readiness.band(value), 1, Integer::sum);
        }
        Double score = null;
        String label = "";
        if (!scores.isEmpty()) {
            score = round(scores.stream().mapToDouble(Double::doubleValue).sum() / scores.size(), 1);
            label = Readiness.band(score);
        }
        List<Object> factors = new ArrayList<>();
        factors.add(factor("content", "Content", collected, config.contentWeight(),
                "Whether the text can be got off the page at all."));
        factors.add(factor("cost", "Cost path", collected, config.costWeight(),
                "Text already on the page is nearly free to send to a model. A scan has to be recognised first, and a"
                        + " page that yields nothing has to go as an image, which costs far more."));
        factors.add(factor("exposure", "Exposure", collected, config.exposureWeight(),
                "What these documents carry that should not leave, weighted by severity and by how good the evidence"
                        + " for each finding is."));
        out.put("score", score);
        out.put("label", label);
        out.put("factors", factors);
        out.put("bands", bands);
        out.put("by_document", byDocument);
        out.put("scored_documents", scores.size());
        out.put("total_documents", documents.size());
        return out;
    }

    private static Map<String, Object> factor(String key, String name, Map<String, List<Double>> collected,
            double weight, String why) {
        List<Double> values = collected.get(key);
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("key", key);
        f.put("name", name);
        f.put("score", values.isEmpty() ? null
                : round(values.stream().mapToDouble(Double::doubleValue).sum() / values.size(), 1));
        f.put("weight", weight);
        f.put("why", why);
        return f;
    }

    private static Double content(Report.Document document) {
        return document.readiness() instanceof Map<?, ?> m ? Readiness.scoreOf((Map<String, Object>) m) : null;
    }

    private static Double cost(Report.Document document, ReadinessConfig.Overall config) {
        if (!(document.cost() instanceof Map<?, ?> m) || !(m.get("pages") instanceof List<?> pages) || pages.isEmpty()) {
            return null;
        }
        int nativePages = 0;
        int recognised = 0;
        for (Object p : pages) {
            Object source = ((Map<?, ?>) p).get("text_source");
            if ("native".equals(source) || "loader".equals(source)) {
                nativePages++;
            } else if ("ocr".equals(source)) {
                recognised++;
            }
        }
        return round((nativePages * 100.0 + recognised * config.recognisedPageScore()) / pages.size(), 1);
    }

    private static Double exposure(Report.Document document, ReadinessConfig.Overall config) {
        if (document.sensitive() == null) {
            return null;
        }
        double exposure = 0.0;
        for (var match : document.sensitive().matches()) {
            exposure += SEVERITY.getOrDefault(match.severity(), 1) * EVIDENCE.getOrDefault(match.evidence(), 0.5);
        }
        for (var finding : document.metadataFindings()) {
            exposure += SEVERITY.getOrDefault(finding.severity(), 1) * EVIDENCE.getOrDefault(finding.evidence(), 0.5);
        }
        return round(Math.max(0.0, 100.0 - exposure * config.pointsPerExposure()), 1);
    }

    private static double round(double value, int digits) {
        return new BigDecimal(value).setScale(digits, RoundingMode.HALF_EVEN).doubleValue();
    }
}
