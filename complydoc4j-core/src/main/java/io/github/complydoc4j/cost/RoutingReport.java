package io.github.complydoc4j.cost;

import io.github.complydoc4j.report.Report;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What the routed mix costs, beside sending everything one way: each page by the route it needs, against the text
 * layer only, the text path with scans recognised, and every page as an image, all for the model the report quotes.
 */
final class RoutingReport {

    private static final List<String> ROUTES = List.of("text", "ocr", "vision");

    private RoutingReport() {}

    @SuppressWarnings("unchecked")
    static Map<String, Object> summarise(List<Report.Document> documents, List<Estimator.Document> estimates,
            Object section, Pricing.Config pricing) {
        List<Report.Document> routed = documents.stream().filter(d -> d.routing() instanceof Map).toList();
        if (routed.isEmpty()) {
            return null;
        }
        Map<String, Integer> pages = new LinkedHashMap<>();
        Map<String, Integer> docs = new LinkedHashMap<>();
        for (String route : ROUTES) {
            pages.put(route, 0);
            docs.put(route, 0);
        }
        int without = 0;
        for (Report.Document d : routed) {
            List<Map<String, Object>> rows = (List<Map<String, Object>>) ((Map<String, Object>) d.routing())
                    .get("pages");
            if (rows.isEmpty()) {
                without++;
            }
            for (Map<String, Object> row : rows) {
                pages.merge((String) row.get("route"), 1, Integer::sum);
            }
            for (int i = ROUTES.size() - 1; i >= 0; i--) {
                String route = ROUTES.get(i);
                if (rows.stream().anyMatch(r -> route.equals(r.get("route")))) {
                    docs.merge(route, 1, Integer::sum);
                    break;
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("pages", pages);
        out.put("documents", docs);
        out.put("documents_routed", routed.size());
        out.put("documents_without_pages", without);
        String modelId = null;
        String modelName = null;
        Double textLayer = null;
        Double textOcr = null;
        Double vision = null;
        if (estimates.isEmpty()) {
            out.put("model_id", null);
            out.put("model_name", null);
            out.put("resolution", null);
            out.put("routed_usd", null);
            out.put("text_layer_usd", null);
            out.put("text_ocr_usd", null);
            out.put("vision_usd", null);
            out.put("basis", "Routes come from what each page carries. No cost component ran, so the mix is not"
                    + " priced.");
            return out;
        }
        Map<String, Object> folder = (Map<String, Object>) section;
        String resolution = (String) folder.get("headline_resolution");
        List<Object> models = (List<Object>) folder.get("models");
        if (!models.isEmpty()) {
            Map<String, Object> headline = (Map<String, Object>) models.get(models.size() - 1);
            for (Object m : models) {
                String id = (String) ((Map<String, Object>) m).get("model_id");
                if (id.substring(id.lastIndexOf('/') + 1).equals(Pricing.HEADLINE_MODEL)) {
                    headline = (Map<String, Object>) m;
                    break;
                }
            }
            modelId = (String) headline.get("model_id");
            modelName = (String) headline.get("display_name");
            for (Object a : (List<Object>) headline.get("architectures")) {
                Map<String, Object> row = (Map<String, Object>) a;
                Double usd = (Double) row.get("folder_usd");
                switch ((String) row.get("key")) {
                    case "text_layer" -> textLayer = usd;
                    case "text_ocr" -> textOcr = usd;
                    case "vision" -> vision = usd;
                    default -> { }
                }
            }
        }
        Map<String, Estimator.Document> byPath = new LinkedHashMap<>();
        estimates.forEach(e -> byPath.put(e.path(), e));
        double total = 0.0;
        int priced = 0;
        for (Report.Document d : routed) {
            Estimator.Document estimate = byPath.get(d.relativePath());
            if (estimate == null) {
                continue;
            }
            Double usd = documentUsd((Map<String, Object>) d.routing(), estimate, pricing, resolution);
            if (usd == null) {
                continue;
            }
            total += usd;
            priced++;
        }
        String covered = priced == routed.size() ? "every document" : priced + " of " + routed.size() + " documents";
        String empty = without > 0
                ? " " + without + (without == 1 ? " document" : " documents") + " hold no pages and take no route."
                : "";
        out.put("model_id", modelId);
        out.put("model_name", modelName);
        out.put("resolution", resolution);
        out.put("routed_usd", priced > 0 ? round(total, 6) : null);
        out.put("text_layer_usd", textLayer);
        out.put("text_ocr_usd", textOcr);
        out.put("vision_usd", vision);
        out.put("basis", "Each page priced by the route it needs, for "
                + (modelName != null ? modelName : "the headline model") + " at " + resolution
                + " resolution, covering " + covered + ". Text and OCR pages are priced on the document's text"
                + " tokens shared out by characters per page; vision pages are priced as rendered images." + empty);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Double documentUsd(Map<String, Object> routing, Estimator.Document estimate,
            Pricing.Config pricing, String resolution) {
        if (estimate.models().isEmpty()) {
            return null;
        }
        Estimator.ModelEstimate model = estimate.models().get(estimate.models().size() - 1);
        for (Estimator.ModelEstimate m : estimate.models()) {
            String id = m.modelId();
            if (id.substring(id.lastIndexOf('/') + 1).equals(Pricing.HEADLINE_MODEL)) {
                model = m;
                break;
            }
        }
        double price = model.inputPerMtok();
        if (price == 0) {
            return null;
        }
        Pricing.Formula formula = model.visionFormula() == null ? null : pricing.formulas().get(model.visionFormula());
        List<Map<String, Object>> rows = (List<Map<String, Object>>) routing.get("pages");
        long characters = rows.stream().mapToLong(r -> ((Number) r.get("characters")).longValue()).sum();
        double total = 0.0;
        for (Map<String, Object> row : rows) {
            if ("vision".equals(row.get("route"))) {
                Map<String, Estimator.Size> rendered = estimate.rendered().get(Integer.toString(
                        ((Number) row.get("number")).intValue()));
                if (formula == null || rendered == null || !rendered.containsKey(resolution)) {
                    return null;
                }
                total += Vision.tokens(rendered.get(resolution), formula) / 1_000_000.0 * price;
            } else {
                double share = characters > 0 ? ((Number) row.get("characters")).doubleValue() / characters : 0.0;
                total += model.textTokens() * share / 1_000_000.0 * price;
            }
        }
        return total;
    }

    private static double round(double value, int digits) {
        return new BigDecimal(value).setScale(digits, RoundingMode.HALF_EVEN).doubleValue();
    }
}
