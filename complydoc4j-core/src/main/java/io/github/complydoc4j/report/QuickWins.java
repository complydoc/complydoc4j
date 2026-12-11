package io.github.complydoc4j.report;

import io.github.complydoc4j.hidden.ContentFinding;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What to do next, ranked, with what it would buy. Each entry names the documents it applies to and who acts
 * ({@code complydoc4j} where the tool could do it, {@code you} where it cannot). Entries do not predict a score.
 * The ones that depend on a second reader, a vision model or OCR confidence do not arise here: complydoc4j makes
 * none of those readings.
 */
public final class QuickWins {

    private QuickWins() {}

    /** A file the run did not audit, as {@code skipped} keeps it. */
    public record Skipped(String path, String reason, String detail) {}

    @SuppressWarnings("unchecked")
    public static List<Object> of(List<Report.Document> documents, List<Skipped> skipped, Object costSection) {
        List<Map<String, Object>> wins = new ArrayList<>();
        hiddenContent(documents, wins);
        noTextLayer(documents, costSection, wins);
        skippedDocuments(skipped, wins);
        highSeverity(documents, wins);
        identifyingMetadata(documents, wins);
        wins.sort(Comparator.<Map<String, Object>>comparingInt(w -> -((List<Object>) w.get("documents")).size())
                .thenComparing(w -> (String) w.get("title")));
        return new ArrayList<>(wins);
    }

    private static void add(List<Map<String, Object>> wins, String id, String title, String detail,
            List<String> documents, String actor, String effect, Double saving) {
        if (documents.isEmpty()) {
            return;
        }
        Map<String, Object> win = new LinkedHashMap<>();
        win.put("id", id);
        win.put("title", title);
        win.put("detail", detail);
        win.put("documents", documents);
        win.put("actor", actor);
        win.put("effect", effect);
        win.put("saving_usd_per_1000", saving);
        wins.add(win);
    }

    private static void hiddenContent(List<Report.Document> documents, List<Map<String, Object>> wins) {
        List<String> instructed = new ArrayList<>();
        for (Report.Document d : documents) {
            if (d.contentFindings().stream().anyMatch(f -> "high".equals(f.severity()))) {
                instructed.add(d.relativePath());
            }
        }
        add(wins, "hidden_instructions", "Remove hidden instructions before these reach a model",
                "These contain text a reader does not see that reads as instructions to a model. Each passage is on"
                        + " the Security page. Remove it from the file, or drop the flagged passages from the"
                        + " extracted text before it is sent.",
                instructed, "you", "a model no longer receives instructions a reviewer cannot see", null);
        List<String> hidden = new ArrayList<>();
        for (Report.Document d : documents) {
            if (!instructed.contains(d.relativePath()) && d.contentFindings().stream()
                    .anyMatch((ContentFinding f) -> "suspected".equals(f.visibility())
                            || "confirmed".equals(f.visibility()))) {
                hidden.add(d.relativePath());
            }
        }
        add(wins, "hidden_text", "Check the hidden text in these",
                "These contain text a reader does not see, such as white or hidden-formatted text, that ends up in"
                        + " the extracted text. It may be harmless leftovers; it is still part of what a model is"
                        + " given.",
                hidden, "you", "the text a model receives matches what a reviewer sees", null);
    }

    @SuppressWarnings("unchecked")
    private static void noTextLayer(List<Report.Document> documents, Object costSection,
            List<Map<String, Object>> wins) {
        List<String> blank = new ArrayList<>();
        for (Report.Document d : documents) {
            if (d.cost() instanceof Map<?, ?> m && m.get("pages") instanceof List<?> pages && !pages.isEmpty()
                    && pages.stream().anyMatch(p -> "none".equals(((Map<?, ?>) p).get("text_source")))) {
                blank.add(d.relativePath());
            }
        }
        if (blank.isEmpty()) {
            return;
        }
        Double saving = visionSaving(costSection);
        double share = documents.isEmpty() ? 0 : (double) blank.size() / documents.size();
        add(wins, "ocr_blank_pages", "Read the pages nothing came off",
                "These carry pages with no text layer and nothing recognised from them. As they stand every such"
                        + " page has to be sent to a model as an image, which is the expensive path. Running with"
                        + " --ocr, or with a second engine via --compare-ocr-engine, may get text off them.",
                blank, "complydoc", blank.size() + (blank.size() == 1 ? " document" : " documents")
                        + " would move onto the text path",
                saving == null ? null : round(saving * share, 4));
    }

    /** What one document costs on the image path over the text path, on the headline model. */
    @SuppressWarnings("unchecked")
    private static Double visionSaving(Object costSection) {
        if (!(costSection instanceof Map<?, ?> section) || !(section.get("models") instanceof List<?> models)
                || models.isEmpty()) {
            return null;
        }
        Map<String, Object> headline = (Map<String, Object>) models.get(models.size() - 1);
        for (Object model : models) {
            String id = (String) ((Map<String, Object>) model).get("model_id");
            if (id.substring(id.lastIndexOf('/') + 1).equals("claude-sonnet-5")) {
                headline = (Map<String, Object>) model;
                break;
            }
        }
        Double text = null;
        Double vision = null;
        for (Object row : (List<Object>) headline.get("architectures")) {
            Map<String, Object> r = (Map<String, Object>) row;
            if ("text_ocr".equals(r.get("key"))) {
                text = (Double) r.get("per_1000_usd");
            } else if ("vision".equals(r.get("key"))) {
                vision = (Double) r.get("per_1000_usd");
            }
        }
        return text == null || vision == null ? null : round(vision - text, 4);
    }

    private static void skippedDocuments(List<Skipped> skipped, List<Map<String, Object>> wins) {
        List<String> encrypted = new ArrayList<>();
        List<String> unsupported = new ArrayList<>();
        List<String> broken = new ArrayList<>();
        for (Skipped s : skipped) {
            String name = s.path().substring(s.path().lastIndexOf('/') + 1);
            String text = (s.reason() + " " + (s.detail() == null ? "" : s.detail())).toLowerCase();
            if (text.contains("password")) {
                encrypted.add(name);
            } else if (text.contains("unsupported")) {
                unsupported.add(name);
            } else {
                broken.add(name);
            }
        }
        add(wins, "supply_password", "Supply a password for the encrypted files",
                "These were skipped and are absent from every figure in this report. Pass --password to include"
                        + " them.",
                encrypted, "you", "they would be audited", null);
        add(wins, "unsupported_types", "Decide what to do with the files that are not documents",
                "These are not a format complydoc reads. Usually that is correct and they belong in the folder"
                        + " anyway. If they hold content a pipeline would be expected to process, converting them"
                        + " is the fix.",
                unsupported, "you", "they were not looked at, so nothing here describes them", null);
        add(wins, "unreadable_files", "Replace the files that could not be opened",
                "Nothing could be read from these at all. They are usually truncated or not the format their"
                        + " extension claims, and no setting here will recover them — the file itself has to be"
                        + " replaced.",
                broken, "you", "they are missing from every figure in this report", null);
    }

    private static void highSeverity(List<Report.Document> documents, List<Map<String, Object>> wins) {
        List<String> exposed = new ArrayList<>();
        for (Report.Document d : documents) {
            if (d.sensitive() != null && d.sensitive().matches().stream()
                    .anyMatch(m -> "high".equals(m.severity()) && "confirmed".equals(m.evidence()))) {
                exposed.add(d.relativePath());
            }
        }
        add(wins, "high_severity", "Deal with the confirmed high-severity identifiers",
                "These carry identifiers that passed a checksum. Anything sent to a hosted model takes them with"
                        + " it.",
                exposed, "you", "the strongest findings in the folder, by evidence and severity", null);
    }

    private static void identifyingMetadata(List<Report.Document> documents, List<Map<String, Object>> wins) {
        List<String> exposed = new ArrayList<>();
        for (Report.Document d : documents) {
            if (d.metadataFindings().stream().anyMatch(f -> !("low".equals(f.severity())
                    && "model".equals(f.evidence()))) || !d.pathExposures().isEmpty()) {
                exposed.add(d.relativePath());
            }
        }
        add(wins, "strip_metadata", "Strip identifying metadata before indexing",
                "The loader returned metadata carrying identifiers or absolute file paths. Metadata is attached to"
                        + " every document a loader returns and is usually stored beside each chunk, so it goes"
                        + " wherever the text goes. Drop or rewrite those keys before the documents are embedded.",
                exposed, "you", "identifiers and account names are no longer stored with every chunk", null);
    }

    private static double round(double value, int digits) {
        return new BigDecimal(value).setScale(digits, RoundingMode.HALF_EVEN).doubleValue();
    }
}
