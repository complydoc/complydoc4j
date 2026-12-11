package io.github.complydoc4j.cost;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The cost section of a report, and each document's, as complydoc writes them. */
public final class CostReport {

    private static final List<String[]> ARCHITECTURES = List.of(new String[] {"text_layer", "Text layer"},
            new String[] {"text_ocr", "Text + local OCR"}, new String[] {"vision", "Vision"});

    private static final Map<String, String> NOTES = Map.of("text_layer",
            "Only documents that already carry a text layer.", "text_ocr",
            "Every document. Scans are read locally first, which costs nothing to send.", "vision",
            "Every document, sent as page images.");

    private CostReport() {}

    public record Costed(List<io.github.complydoc4j.report.Report.Document> documents, Object section,
            Object routing) {}

    /** The documents with their cost as the report keeps it, and the folder's cost section. */
    public static Costed attach(List<io.github.complydoc4j.report.Report.Document> documents) {
        List<Estimator.Document> estimates = new ArrayList<>();
        List<io.github.complydoc4j.report.Report.Document> slim = new ArrayList<>();
        for (io.github.complydoc4j.report.Report.Document document : documents) {
            if (document.cost() instanceof Estimator.Document estimate) {
                estimates.add(estimate);
                slim.add(document.withCost(document(estimate)));
            } else {
                slim.add(document);
            }
        }
        Pricing.Config pricing = Pricing.shipped();
        Object section = estimates.isEmpty() ? null : folder(estimates, pricing);
        return new Costed(slim, section, RoutingReport.summarise(slim, estimates, section, pricing));
    }

    /** What one document says of its cost, as the summary report keeps it: no per-model figures. */
    public static Map<String, Object> document(Estimator.Document estimate) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("path", estimate.path());
        out.put("page_count", estimate.pageCount());
        out.put("page_count_known", estimate.pageCountKnown());
        out.put("has_text_layer", estimate.hasTextLayer());
        out.put("mean_text_coverage_pct", estimate.meanTextCoveragePct());
        List<Object> pages = new ArrayList<>();
        for (Estimator.Page page : estimate.pages()) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("number", page.number());
            p.put("width_pt", page.widthPt());
            p.put("height_pt", page.heightPt());
            p.put("dpi", page.dpi());
            p.put("text_source", page.textSource());
            p.put("text_coverage_pct", page.textCoveragePct());
            Map<String, Object> rendered = new LinkedHashMap<>();
            estimate.rendered().get(Integer.toString(page.number())).forEach((name, size) -> {
                Map<String, Object> s = new LinkedHashMap<>();
                s.put("width_px", size.widthPx());
                s.put("height_px", size.heightPx());
                rendered.put(name, s);
            });
            p.put("rendered", rendered);
            pages.add(p);
        }
        out.put("pages", pages);
        return out;
    }

    /** The folder's cost per model and path, headline resolution and price date. */
    public static Map<String, Object> folder(List<Estimator.Document> documents, Pricing.Config pricing) {
        String resolution = pricing.resolutions().containsKey("medium") ? "medium"
                : pricing.resolutions().keySet().stream().findFirst().orElse("medium");
        boolean fx = !pricing.reportIn().equals("USD") && pricing.usdToReport() != null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("currency", fx ? pricing.reportIn() : "USD");
        out.put("usd_to_report_rate", fx ? pricing.usdToReport() : null);
        out.put("headline_resolution", resolution);
        out.put("resolutions", new ArrayList<>(pricing.resolutions().keySet()));
        out.put("volume", null);
        var asOf = Estimator.pricesAsOf(pricing);
        out.put("prices_as_of", asOf == null ? null : asOf.toString());
        out.put("models", models(documents, resolution));
        return out;
    }

    private static List<Object> models(List<Estimator.Document> documents, String resolution) {
        List<Object> rows = new ArrayList<>();
        if (documents.isEmpty()) {
            return rows;
        }
        int total = documents.size();
        List<Estimator.ModelEstimate> first = documents.get(0).models();
        for (int index = 0; index < first.size(); index++) {
            Estimator.ModelEstimate head = first.get(index);
            Map<String, double[]> buckets = new LinkedHashMap<>();
            for (String[] a : ARCHITECTURES) {
                buckets.put(a[0], new double[] {0.0, 0});
            }
            double batchTotal = 0.0;
            int batchServed = 0;
            for (Estimator.Document document : documents) {
                Estimator.ModelEstimate model = document.models().get(index);
                Double text = model.textPathUsd();
                Double vision = model.visionUsd().get(resolution);
                if (model.batchTextPathUsd() != null) {
                    batchTotal += model.batchTextPathUsd();
                    batchServed++;
                }
                if (text != null) {
                    add(buckets.get("text_ocr"), text);
                    if (document.hasTextLayer()) {
                        add(buckets.get("text_layer"), text);
                    }
                }
                if (vision != null) {
                    add(buckets.get("vision"), vision);
                }
            }
            List<Object> architectures = new ArrayList<>();
            for (String[] a : ARCHITECTURES) {
                double[] bucket = buckets.get(a[0]);
                int served = (int) bucket[1];
                Double perDocument = served > 0 ? bucket[0] / served : null;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("key", a[0]);
                row.put("label", a[1]);
                row.put("folder_usd", served > 0 ? bucket[0] : null);
                row.put("per_document_usd", perDocument);
                row.put("per_1000_usd", perDocument != null ? perDocument * 1000 : null);
                row.put("annual_usd", null);
                row.put("documents_served", served);
                row.put("documents_total", total);
                row.put("note", NOTES.get(a[0]));
                architectures.add(row);
            }
            Map<String, Object> model = new LinkedHashMap<>();
            model.put("model_id", head.modelId());
            model.put("display_name", head.displayName());
            model.put("provider", head.provider());
            model.put("architectures", architectures);
            model.put("batch_per_1000_usd", batchServed > 0 ? batchTotal / batchServed * 1000 : null);
            model.put("price_source", head.priceSource());
            model.put("input_per_mtok_usd", head.inputPerMtok());
            model.put("supports_vision", head.supportsVision());
            model.put("vision_formula", head.visionFormula());
            model.put("tokenizer", head.tokenizer());
            model.put("max_input_tokens", head.maxInputTokens());
            model.put("accepts_pdf", head.acceptsPdf());
            rows.add(model);
        }
        return rows;
    }

    private static void add(double[] bucket, double value) {
        bucket[0] += value;
        bucket[1] += 1;
    }
}
