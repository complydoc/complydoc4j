package io.github.complydoc4j.cost;

import io.github.complydoc4j.tokens.Tokens;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What a document would cost to put through each model, as complydoc's cost estimator works it out: the
 * text path, with the document's own text, and the vision path, with each page rendered and sent as an
 * image. Only input cost is estimated.
 */
public final class Estimator {

    private Estimator() {}

    /** A page as the cost sees it: its size in points, its resolution where it is a scan, and where its text came from. */
    public record Page(int number, double widthPt, double heightPt, Double dpi, String textSource,
            double textCoveragePct, boolean hasText) {}

    public record Size(int widthPx, int heightPx) {}

    /** One model against one document. */
    public record ModelEstimate(String modelId, String displayName, String provider, double inputPerMtok,
            int textTokens, Double textPathUsd, Map<String, Integer> visionTokens, Map<String, Double> visionUsd,
            Double batchTextPathUsd, String priceSource, String tokenizer, boolean supportsVision,
            String visionFormula, Integer maxInputTokens, boolean acceptsPdf) {}

    public record Document(String path, int pageCount, boolean pageCountKnown, boolean hasTextLayer,
            double meanTextCoveragePct, List<Page> pages, Map<String, Map<String, Size>> rendered,
            List<ModelEstimate> models) {}

    public static Document estimate(String path, List<String> texts, List<Page> pages, boolean pageCountKnown,
            Pricing.Config pricing, List<Pricing.Model> models) {
        Map<String, Map<String, Size>> rendered = new LinkedHashMap<>();
        double sum = 0;
        for (Page page : pages) {
            Map<String, Size> sizes = new LinkedHashMap<>();
            pricing.resolutions().forEach((name, longEdge) ->
                    sizes.put(name, renderedSize(page.widthPt(), page.heightPt(), longEdge)));
            rendered.put(Integer.toString(page.number()), sizes);
            sum += page.textCoveragePct();
        }
        String full = String.join("\n", texts);
        List<ModelEstimate> estimates = new ArrayList<>();
        for (Pricing.Model model : models) {
            estimates.add(model(full, pages, rendered, model, pricing));
        }
        boolean layer = pages.stream().anyMatch(p -> p.textSource().equals("native") && p.hasText());
        return new Document(path, pages.size(), pageCountKnown, layer,
                pages.isEmpty() ? 0.0 : round(sum / pages.size(), 2), pages, rendered, estimates);
    }

    private static ModelEstimate model(String fullText, List<Page> pages, Map<String, Map<String, Size>> rendered,
            Pricing.Model model, Pricing.Config pricing) {
        double price = model.inputPerMtok() == null ? 0.0 : model.inputPerMtok();
        int tokens = count(fullText, model.tokenizer());
        boolean textAvailable = !pages.isEmpty() && !fullText.strip().isEmpty();
        Double textCost = textAvailable ? tokens / 1_000_000.0 * price : null;

        Pricing.Formula formula = model.visionFormula() == null ? null : pricing.formulas().get(model.visionFormula());
        Map<String, Integer> visionTokens = new LinkedHashMap<>();
        Map<String, Double> visionUsd = new LinkedHashMap<>();
        boolean visionPossible = model.supportsVision() && formula != null && !pages.isEmpty()
                && !pages.stream().allMatch(p -> p.widthPt() <= 0 || p.heightPt() <= 0);
        if (visionPossible) {
            for (String name : pricing.resolutions().keySet()) {
                int total = 0;
                for (Page page : pages) {
                    total += Vision.tokens(rendered.get(Integer.toString(page.number())).get(name), formula);
                }
                visionTokens.put(name, total);
                visionUsd.put(name, total / 1_000_000.0 * price);
            }
        }
        Double batch = model.batchInputPerMtok();
        Double batchText = textCost == null || batch == null ? null : tokens / 1e6 * batch;
        return new ModelEstimate(model.id(), model.displayName(), model.provider(), price, tokens, textCost,
                visionTokens, visionUsd, batchText, model.priceSource(), model.tokenizer().key(),
                model.supportsVision() && formula != null, model.visionFormula(), model.maxInputTokens(),
                model.acceptsPdf());
    }

    private static int count(String text, Pricing.Tokenizer spec) {
        if (text.isEmpty()) {
            return 0;
        }
        int raw = Tokens.count(text);
        if (spec.fidelity().equals("exact")) {
            return raw;
        }
        return (int) Math.rint(raw * spec.ratio());
    }

    /** Pixel dimensions a page would be sent at: the long edge rendered to the preset's pixel count. */
    static Size renderedSize(double widthPt, double heightPt, int longEdgePx) {
        if (widthPt <= 0 || heightPt <= 0) {
            return new Size(0, 0);
        }
        double scale = longEdgePx / Math.max(widthPt, heightPt);
        return new Size(Math.max(1, (int) Math.rint(widthPt * scale)), Math.max(1, (int) Math.rint(heightPt * scale)));
    }

    static double round(double value, int digits) {
        double factor = Math.pow(10, digits);
        return Math.rint(value * factor) / factor;
    }

    /** The oldest date among the models compared: how old the prices are. */
    public static LocalDate pricesAsOf(Pricing.Config pricing) {
        LocalDate oldest = null;
        for (Pricing.Model model : pricing.models()) {
            if (!model.enabled()) {
                continue;
            }
            LocalDate date = model.importedOn() != null ? model.importedOn() : model.lastVerified();
            if (date != null && (oldest == null || date.isBefore(oldest))) {
                oldest = date;
            }
        }
        return oldest;
    }
}
