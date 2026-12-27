package io.github.complydoc4j.report;

import static io.github.complydoc4j.text.Py.round;

import io.github.complydoc4j.config.Config;
import io.github.complydoc4j.sensitive.Scanner;
import io.github.complydoc4j.text.Py;
import io.github.complydoc4j.tokens.Tokens;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Combines per-page text from multiple readers (two Java readers, or a Java reader and a Python
 * report) into one schema-28 report whose {@code extracted_text[].readings} opens in
 * {@code complydoc ui}'s side-by-side diff view.
 */
public final class ReaderCompare {

    private static final int MAX_REPORT_CHARS = 64 * 1024 * 1024;

    private ReaderCompare() {}

    /**
     * Attach alternative readings from {@code readings} (baseline first) to the baseline's audited
     * documents so {@code complydoc ui} diffs every shared page side by side.
     */
    public static List<Report.Document> attachReadings(String baselineName, List<Report.Document> baselineDocs,
            Map<String, List<Item>> readings, Config config, boolean reveal) {
        Map<String, Map<String, Map<Integer, String>>> byReaderDocPage = new LinkedHashMap<>();
        for (Map.Entry<String, List<Item>> entry : readings.entrySet()) {
            byReaderDocPage.put(entry.getKey(), indexByDocAndPage(entry.getValue()));
        }

        List<Report.Document> enriched = new ArrayList<>(baselineDocs.size());
        for (Report.Document doc : baselineDocs) {
            String key = doc.relativePath();
            Map<Integer, String> basePages = byReaderDocPage.getOrDefault(baselineName, Map.of())
                    .getOrDefault(key, Map.of());
            int baseChars = totalChars(basePages);

            List<Report.PageText> updatedPages = new ArrayList<>(doc.extractedText().size());
            for (Report.PageText page : doc.extractedText()) {
                Map<String, String> shownReadings = new LinkedHashMap<>();
                Map<String, String> maskedReadings = reveal ? new LinkedHashMap<>() : null;
                Map<String, Map<String, Integer>> tokens = new TreeMap<>(page.tokens());

                for (String reader : readings.keySet()) {
                    Map<Integer, String> readerPages = byReaderDocPage.getOrDefault(reader, Map.of())
                            .getOrDefault(key, Map.of());
                    if (!readerPages.containsKey(page.number())) {
                        continue;
                    }
                    String raw = readerPages.get(page.number());
                    String masked = Scanner.maskText(raw, config).text();
                    shownReadings.put(reader, reveal ? raw : masked);
                    if (maskedReadings != null) {
                        maskedReadings.put(reader, masked);
                    }
                    tokens.put(reader, Map.of(Tokens.ENCODING, Tokens.count(raw)));
                }

                updatedPages.add(new Report.PageText(page.number(), page.source(), page.characters(),
                        page.text(), page.ocrText(), page.truncated(), shownReadings, baselineName,
                        page.costs(), page.seconds(), tokens, page.imageTokens(), page.visionEstimate(),
                        page.maskedText(), page.maskedOcrText(), maskedReadings));
            }

            List<Report.Extraction> extractions = new ArrayList<>();
            for (String reader : readings.keySet()) {
                Map<Integer, String> readerPages = byReaderDocPage.getOrDefault(reader, Map.of())
                        .getOrDefault(key, Map.of());
                int chars = totalChars(readerPages);
                double ratio = baseChars == 0 ? (chars == 0 ? 1.0 : 0.0) : round((double) chars / baseChars, 4);
                extractions.add(new Report.Extraction(reader, chars, null, 0.0, "none", false, ratio, false));
            }

            enriched.add(new Report.Document(doc.path(), doc.relativePath(), doc.sha256(), doc.format(),
                    doc.pageCount(), doc.pageCountKnown(), doc.loadWarnings(), doc.cost(), doc.readiness(),
                    doc.sensitive(), doc.routing(), doc.timing(), updatedPages, extractions,
                    doc.metadataFindings(), doc.contentFindings(), doc.conceptFindings(), doc.conceptsUnjudged(),
                    doc.verification(), doc.visibilityChecked(), doc.visibilityNote(), doc.ignored(),
                    doc.pathExposures()));
        }
        return enriched;
    }

    /**
     * Extract per-page {@link Item}s from an existing complydoc (Python) or complydoc4j (Java) JSON
     * report so its readings can be compared directly against a Java reader.
     */
    @SuppressWarnings("unchecked")
    public static Map<String, List<Item>> readingsFromReport(Path reportJson) throws IOException {
        LoaderOptions opts = new LoaderOptions();
        opts.setCodePointLimit(MAX_REPORT_CHARS);
        Object parsed = new Yaml(new SafeConstructor(opts))
                .load(Files.readString(reportJson, StandardCharsets.UTF_8));
        if (!(parsed instanceof Map<?, ?> root)) {
            throw new IOException("report is not a JSON object: " + reportJson);
        }
        Map<String, Object> run = root.get("run") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        String defaultReader = run.get("extractor") instanceof String s && !s.isBlank()
                ? s
                : (run.get("tool_version") instanceof String tv && !tv.isBlank() ? tv : "report");

        Map<String, List<Item>> out = new LinkedHashMap<>();
        List<Object> documents = root.get("documents") instanceof List<?> l ? (List<Object>) l : List.of();
        for (Object d : documents) {
            if (!(d instanceof Map<?, ?> dm)) {
                continue;
            }
            String rel = dm.get("relative_path") instanceof String s ? s
                    : (dm.get("path") instanceof String p ? p : "document");
            List<Object> pages = dm.get("extracted_text") instanceof List<?> l ? (List<Object>) l : List.of();
            for (Object p : pages) {
                if (!(p instanceof Map<?, ?> pm)) {
                    continue;
                }
                int number = pm.get("number") instanceof Number n ? n.intValue() : 1;
                String kept = pm.get("kept") instanceof String s && !s.isBlank() ? s : defaultReader;
                String text = pm.get("text") instanceof String s ? s : "";
                addItem(out, kept, rel, number, text);
                if (pm.get("readings") instanceof Map<?, ?> rm) {
                    for (Map.Entry<?, ?> re : rm.entrySet()) {
                        String reader = String.valueOf(re.getKey());
                        if (!reader.equals(kept) && re.getValue() instanceof String rt) {
                            addItem(out, reader, rel, number, rt);
                        }
                    }
                }
            }
        }
        return out;
    }

    private static void addItem(Map<String, List<Item>> out, String reader, String source, int page, String text) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("source", source);
        meta.put("page_number", page);
        out.computeIfAbsent(reader, k -> new ArrayList<>()).add(new Item(text, meta));
    }

    private static Map<String, Map<Integer, String>> indexByDocAndPage(List<Item> items) {
        Map<String, Map<Integer, List<String>>> grouped = new LinkedHashMap<>();
        for (Item item : items) {
            String key = item.source() != null ? item.source() : "document";
            Map<Integer, List<String>> pages = grouped.computeIfAbsent(key, k -> new TreeMap<>());
            Integer number = item.page();
            if (number == null) {
                number = (pages.isEmpty() ? 0 : ((TreeMap<Integer, List<String>>) pages).lastKey()) + 1;
            }
            pages.computeIfAbsent(number, n -> new ArrayList<>()).add(item.text());
        }
        Map<String, Map<Integer, String>> out = new LinkedHashMap<>();
        for (Map.Entry<String, Map<Integer, List<String>>> doc : grouped.entrySet()) {
            Map<Integer, String> joined = new TreeMap<>();
            doc.getValue().forEach((page, parts) -> joined.put(page, String.join("\n\n", parts)));
            out.put(doc.getKey(), joined);
        }
        return out;
    }

    private static int totalChars(Map<Integer, String> pages) {
        int sum = 0;
        for (String text : pages.values()) {
            sum += Py.len(Py.strip(text));
        }
        return sum;
    }
}
