package io.github.complydoc4j.report;

import io.github.complydoc4j.cost.Estimator;
import io.github.complydoc4j.cost.Pricing;
import io.github.complydoc4j.sensitive.Scanner;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * What a report leaves out or cannot vouch for, in the order complydoc shows it. The statements are complydoc's,
 * word for word, wherever the same thing is true of a complydoc4j run.
 */
public final class Limitations {

    private Limitations() {}

    private static String count(int n, String singular) {
        return String.format(java.util.Locale.US, "%,d", n) + " " + (n == 1 ? singular : singular + "s");
    }

    private static Report.Limitation of(String area, String statement, List<String> affected, String severity) {
        return new Report.Limitation(area, statement, affected, severity);
    }

    static boolean counted(Report.MetadataFinding f) {
        return !("low".equals(f.severity()) && "model".equals(f.evidence()));
    }

    static List<String> hiddenOnly(List<Report.Document> documents, List<String> high) {
        return documents.stream().filter(d -> !high.contains(d.relativePath())
                && d.contentFindings().stream().anyMatch(f -> "suspected".equals(f.visibility())
                        || "confirmed".equals(f.visibility()))).map(Report.Document::relativePath).toList();
    }

    /** The loader's own limitations: where the text came from, and what its metadata gave away. */
    public static List<Report.Limitation> loader(String name, List<Report.Document> documents) {
        List<Report.Limitation> out = new ArrayList<>();
        List<String> hits = documents.stream().filter(d -> d.metadataFindings().stream()
                .anyMatch(Limitations::counted))
                .map(Report.Document::relativePath).toList();
        if (!hits.isEmpty()) {
            long total = documents.stream().flatMap(d -> d.metadataFindings().stream())
                    .filter(Limitations::counted).count();
            out.add(of("Metadata", total + " identifier(s) were found in metadata " + name
                    + " returned. Metadata is usually stored beside each chunk.", hits, "important"));
        }
        TreeSet<String> keys = new TreeSet<>();
        documents.forEach(d -> keys.addAll(d.pathExposures()));
        if (!keys.isEmpty()) {
            out.add(of("Metadata", "Metadata key(s) " + String.join(", ", keys)
                    + " hold absolute file paths, which include the account name and directory layout they came"
                    + " from.", documents.stream().filter(d -> !d.pathExposures().isEmpty())
                    .map(Report.Document::relativePath).toList(), "important"));
        }
        if (!documents.isEmpty()) {
            out.add(of("Loader", "Text came from " + name + ". Signals that need the page itself — text coverage,"
                    + " columns, tables, rotation and scan quality — are reported as not measured, and vision"
                    + " cost is not estimated.", documents.stream().map(Report.Document::relativePath).toList(),
                    "info"));
        }
        return out;
    }

    /**
     * The limitations every run carries. {@code documents} are as the audit made them, their cost still the
     * estimate, so the token counts can be read.
     */
    public static List<Report.Limitation> of(List<String> componentsRun, boolean reveal,
            List<Report.Document> documents, List<QuickWins.Skipped> skipped) {
        List<Report.Limitation> out = new ArrayList<>();
        Pricing.Config pricing = Pricing.shipped();
        hidden(componentsRun, documents, out);
        importedPrices(documents, pricing, out);
        filesNotExamined(skipped, out);
        unreadablePages(documents, out);
        encrypted(documents, out);
        categoriesNotScanned(documents, out);
        withoutPagination(documents, out);
        priceProvenance(componentsRun, pricing, out);
        tokenCounting(documents, pricing, out);
        costScope(componentsRun, pricing, out);
        if (reveal) {
            out.add(of("Masking", "This report was generated with --reveal, so it contains unmasked sensitive"
                    + " values. Treat this file with the same care as the documents it describes.", List.of(),
                    "important"));
        }
        List<String> notRun = new ArrayList<>(new TreeSet<>(List.of("cost", "readiness", "sensitive")));
        notRun.removeAll(componentsRun);
        if (!notRun.isEmpty()) {
            out.add(of("Components not run", "This run covered only "
                    + String.join(", ", new TreeSet<>(componentsRun)) + ". Nothing here says anything about "
                    + String.join(", ", notRun) + ".", List.of(), "important"));
        }
        return out;
    }

    private static void hidden(List<String> components, List<Report.Document> documents,
            List<Report.Limitation> out) {
        if (!components.contains("sensitive")) {
            return;
        }
        List<String> high = new ArrayList<>();
        int passages = 0;
        for (Report.Document d : documents) {
            long n = d.contentFindings().stream().filter(f -> "high".equals(f.severity())).count();
            if (n > 0) {
                high.add(d.relativePath());
                passages += (int) n;
            }
        }
        if (!high.isEmpty()) {
            out.add(of("Hidden content", count(passages, "passage") + " in " + count(high.size(), "document")
                    + " read as instructions to a model and are hidden from a person reading the document. A model"
                    + " given this text reads them.", high, "important"));
        }
        List<String> hiddenOnly = hiddenOnly(documents, high);
        if (!hiddenOnly.isEmpty()) {
            out.add(of("Hidden content", count(hiddenOnly.size(), "document") + " contain text a reader does not see"
                    + " and a model given the extracted text does.", hiddenOnly, "important"));
        }
        List<Report.Document> unchecked = documents.stream().filter(d -> !d.visibilityChecked()).toList();
        if (!unchecked.isEmpty()) {
            TreeSet<String> reasons = new TreeSet<>();
            unchecked.forEach(d -> {
                if (d.visibilityNote() != null && !d.visibilityNote().isEmpty()) {
                    reasons.add(d.visibilityNote());
                }
            });
            out.add(of("Hidden content", "Hidden text was not checked in " + count(unchecked.size(), "document")
                    + (reasons.isEmpty() ? "." : ": " + String.join("; ", reasons) + ".")
                    + " Instruction-like text in them is reported as not measured.",
                    unchecked.stream().map(Report.Document::relativePath).toList(), "info"));
        }
        if (!documents.isEmpty()) {
            out.add(of("Hidden content", "Hidden-text checks cover the text layer of PDFs and the markup of Word,"
                    + " Excel, PowerPoint, HTML, Markdown and email files. In HTML and Markdown, hidden passages are"
                    + " reported only when they read as instructions. Text inside images, which a vision model"
                    + " reads, is not checked. Instruction patterns cover English and six other European languages;"
                    + " wording outside those is found only by a classifier.", List.of(), "info"));
        }
    }

    private static void importedPrices(List<Report.Document> documents, Pricing.Config pricing,
            List<Report.Limitation> out) {
        boolean costed = documents.stream().anyMatch(d -> d.cost() instanceof Estimator.Document);
        if (!costed) {
            return;
        }
        LocalDate taken = pricing.usable().stream().map(Pricing.Model::importedOn).filter(d -> d != null)
                .findFirst().orElse(null);
        if (taken != null) {
            out.add(of("Price provenance", "Prices are as of " + taken + ", from the price table complydoc carries,"
                    + " refreshed each week from models.dev and litellm. A provider can change a price between"
                    + " refreshes.", List.of(), "info"));
        }
    }

    private static void filesNotExamined(List<QuickWins.Skipped> skipped, List<Report.Limitation> out) {
        Map<String, List<String>> byReason = new TreeMap<>();
        for (QuickWins.Skipped s : skipped) {
            String name = s.path().substring(s.path().lastIndexOf('/') + 1);
            byReason.computeIfAbsent(s.detail() != null ? s.detail() : s.reason(), k -> new ArrayList<>()).add(name);
        }
        byReason.forEach((reason, files) -> {
            files.sort(null);
            out.add(of("Files not examined", count(files.size(), "file") + " were not examined because they could"
                    + " not be opened (" + reason + "). Nothing in this report says anything about them.", files,
                    "important"));
        });
    }

    private static void unreadablePages(List<Report.Document> documents, List<Report.Limitation> out) {
        Map<String, List<Integer>> unreadable = new TreeMap<>();
        for (Report.Document d : documents) {
            if (d.sensitive() != null && !d.sensitive().unreadablePages().isEmpty()) {
                unreadable.put(d.relativePath(), d.sensitive().unreadablePages());
            }
        }
        if (unreadable.isEmpty()) {
            return;
        }
        int total = unreadable.values().stream().mapToInt(List::size).sum();
        List<String> affected = new ArrayList<>();
        unreadable.forEach((path, pages) -> affected.add(path + ": " + (pages.size() == 1 ? "page" : "pages") + " "
                + String.join(", ", pages.stream().map(String::valueOf).toList())));
        out.add(of("Pages that could not be read", count(total, "page") + " carried no readable text because OCR was"
                + " not requested (pass --ocr to read scanned pages). Those pages were not searched for sensitive"
                + " information.", affected, "important"));
    }

    private static void encrypted(List<Report.Document> documents, List<Report.Limitation> out) {
        List<String> encrypted = documents.stream()
                .filter(d -> d.loadWarnings().stream().anyMatch(w -> w.contains("password protected")))
                .map(Report.Document::relativePath).sorted().toList();
        if (!encrypted.isEmpty()) {
            out.add(of("Encrypted documents", count(encrypted.size(), "document") + " are password protected and"
                    + " could not be opened, so nothing was measured for them beyond the fact of encryption.",
                    encrypted, "important"));
        }
    }

    private static void categoriesNotScanned(List<Report.Document> documents, List<Report.Limitation> out) {
        Map<String, String> reasons = new TreeMap<>();
        Map<String, String> labels = new LinkedHashMap<>();
        Map<String, List<String>> affected = new LinkedHashMap<>();
        for (Report.Document d : documents) {
            if (d.sensitive() == null) {
                continue;
            }
            for (Scanner.UnscannedCategory c : d.sensitive().unscannedCategories()) {
                reasons.putIfAbsent(c.category(), c.reason());
                labels.putIfAbsent(c.category(), c.label());
                affected.computeIfAbsent(c.category(), k -> new ArrayList<>()).add(d.relativePath());
            }
        }
        Map<String, List<String>> sameCause = new LinkedHashMap<>();
        Map<String, List<String>> causeAffected = new LinkedHashMap<>();
        Map<String, String> causeReason = new LinkedHashMap<>();
        for (String category : reasons.keySet()) {
            List<String> docs = new ArrayList<>(new TreeSet<>(affected.get(category)));
            String key = reasons.get(category) + "\u0000" + String.join("\u0001", docs);
            sameCause.computeIfAbsent(key, k -> new ArrayList<>()).add(labels.get(category));
            causeAffected.put(key, docs);
            causeReason.put(key, reasons.get(category));
        }
        sameCause.forEach((key, names) -> {
            String joined = names.size() > 1
                    ? String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.get(names.size() - 1)
                    : names.get(0);
            out.add(of("Categories not scanned", joined + (names.size() > 1 ? " were" : " was")
                    + " not scanned for at all, because " + causeReason.get(key) + ". No conclusion about "
                    + (names.size() > 1 ? "these categories" : "this category") + " can be drawn from this report.",
                    causeAffected.get(key), "important"));
        });
    }

    private static void withoutPagination(List<Report.Document> documents, List<Report.Limitation> out) {
        List<String> unpaged = documents.stream().filter(d -> !d.pageCountKnown()).map(Report.Document::relativePath)
                .sorted().toList();
        if (!unpaged.isEmpty()) {
            out.add(of("Page counts", count(unpaged.size(), "document") + " have no fixed pagination until they are"
                    + " rendered, so their page count, page dimensions and any per-page cost figure are not"
                    + " measurements. Vision-path costs are reported as not applicable for them.", unpaged, "info"));
        }
    }

    /** The price-table warnings, one sentence each. */
    public static List<String> staleness(Pricing.Config pricing, LocalDate today) {
        List<String> out = new ArrayList<>();
        int limit = pricing.stalenessWarnDays();
        LocalDate taken = pricing.models().stream().filter(m -> m.enabled() && "imported".equals(m.priceSource()))
                .map(Pricing.Model::importedOn).filter(d -> d != null).findFirst().orElse(null);
        if (taken != null && ChronoUnit.DAYS.between(taken, today) > limit) {
            out.add("The prices are from a table taken on " + taken + ", " + ChronoUnit.DAYS.between(taken, today)
                    + " days ago, past the " + limit + "-day threshold. A newer complydoc carries newer prices.");
        }
        for (Pricing.Model model : pricing.models()) {
            if (!model.enabled() || "imported".equals(model.priceSource())) {
                continue;
            }
            if (model.lastVerified() == null) {
                out.add("model " + model.id() + ": never verified. No last_verified date is set, so this figure has"
                        + " no known provenance. Check it and set the date.");
            } else {
                long age = ChronoUnit.DAYS.between(model.lastVerified(), today);
                if (age > limit) {
                    out.add("model " + model.id() + ": last verified " + model.lastVerified() + " (" + age
                            + " days ago, threshold " + limit + "). Re-check before relying on this figure.");
                }
            }
        }
        return out;
    }

    private static void priceProvenance(List<String> components, Pricing.Config pricing,
            List<Report.Limitation> out) {
        if (components.contains("cost")) {
            for (String warning : staleness(pricing, LocalDate.now())) {
                out.add(of("Price provenance", warning, List.of(), "important"));
            }
        }
        List<String> disabled = pricing.models().stream().filter(m -> !m.enabled()).map(Pricing.Model::id).sorted()
                .toList();
        if (!disabled.isEmpty()) {
            out.add(of("Models not costed", disabled.size() + " model entr(y/ies) in pricing.yaml carry no price and"
                    + " are switched off, so no cost was computed for them. complydoc does not invent prices; fill"
                    + " them in and set last_verified to include them.", disabled, "info"));
        }
    }

    private static void tokenCounting(List<Report.Document> documents, Pricing.Config pricing,
            List<Report.Limitation> out) {
        Map<String, Pricing.Model> byId = new LinkedHashMap<>();
        pricing.models().forEach(m -> byId.put(m.id(), m));
        Map<String, List<String>> notes = new LinkedHashMap<>();
        for (Report.Document d : documents) {
            if (!(d.cost() instanceof Estimator.Document estimate)) {
                continue;
            }
            for (Estimator.ModelEstimate model : estimate.models()) {
                Pricing.Model entry = byId.get(model.modelId());
                if (entry != null && !"exact".equals(entry.tokenizer().fidelity()) && entry.tokenizer().note() != null
                        && !entry.tokenizer().note().isEmpty()) {
                    notes.computeIfAbsent(entry.tokenizer().note(), k -> new ArrayList<>()).add(model.displayName());
                }
            }
        }
        notes.forEach((note, models) -> out.add(of("Token counting", note,
                new ArrayList<>(new TreeSet<>(models)), "info")));
    }

    private static void costScope(List<String> components, Pricing.Config pricing, List<Report.Limitation> out) {
        if (!components.contains("cost")) {
            return;
        }
        out.add(of("Cost scope", "Only input cost is estimated. Output cost depends on the prompt, so the real bill"
                + " will be higher.", List.of(), "info"));
        if (pricing.reportIn().equalsIgnoreCase("USD")) {
            out.add(of("Currency", "Costs are shown in US dollars, the currency the providers publish in. No"
                    + " verified exchange rate is configured, so no conversion to sterling was applied.", List.of(),
                    "info"));
        }
    }
}
