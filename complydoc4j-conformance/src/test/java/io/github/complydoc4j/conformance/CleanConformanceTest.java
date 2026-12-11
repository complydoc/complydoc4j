package io.github.complydoc4j.conformance;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.complydoc4j.Complydoc4j;
import io.github.complydoc4j.clean.CleanResult;
import io.github.complydoc4j.config.ConfigLoader;
import io.github.complydoc4j.read.DocumentReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code cd.clean_document} against complydoc4j's own copy of each fixture: what it masked, which metadata it took
 * out, what it said of the copy, and the text the copy reads back as.
 */
class CleanConformanceTest {

    @TempDir
    static Path scratch;

    @TestFactory
    @SuppressWarnings("unchecked")
    Stream<DynamicTest> eachCopyMatchesPython() throws IOException {
        Map<String, Object> python = (Map<String, Object>) Golden.read(Golden.ROOT.resolve("clean/clean.json"));
        List<DynamicTest> tests = new ArrayList<>();
        for (Map.Entry<String, Object> entry : python.entrySet()) {
            boolean rasterise = entry.getKey().endsWith(":rasterised");
            String name = rasterise ? entry.getKey().substring(0, entry.getKey().indexOf(':')) : entry.getKey();
            Path source = name.equals("identifiers_eu.txt") ? Golden.ROOT.resolve("texts").resolve(name)
                    : Golden.ROOT.resolve("files").resolve(name);
            Path out = Files.createTempDirectory(scratch, "clean");
            CleanResult result = Complydoc4j.cleanDocument(source, out, ConfigLoader.shipped(), rasterise);
            Map<String, Object> expected = (Map<String, Object>) entry.getValue();
            tests.add(DynamicTest.dynamicTest(entry.getKey() + ": what it did", () -> assertEquals(
                    summary(expected), summary(result))));
            tests.add(DynamicTest.dynamicTest(entry.getKey() + ": what the copy reads as", () -> assertEquals(
                    escaped(expected.get("text")), escaped(text(result)))));
        }
        return tests.stream();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> summary(Map<String, Object> record) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String key : List.of("format", "masked", "masked_confirmed", "metadata_removed",
                "unscanned_categories", "changes", "notes", "skipped", "written")) {
            out.put(key, record.get(key));
        }
        // The reason a category was not scanned is Python's (the spaCy extra); the categories are what is compared.
        out.put("unscanned_categories", new java.util.TreeSet<>(((Map<String, Object>) record
                .get("unscanned_categories")).keySet()));
        return out;
    }

    /**
     * The readers differ where neither is wrong: pdfium and PDFBox end lines differently, a mail body keeps its
     * CRLF, and Python repeats a merged Word cell for each column it spans. Compared as lines, once each.
     */
    private static String escaped(Object text) {
        if (text == null) {
            return "null";
        }
        List<String> lines = new ArrayList<>();
        for (String line : String.valueOf(text).replace("\r\n", "\n").split("\n", -1)) {
            if (lines.isEmpty() || !lines.get(lines.size() - 1).equals(line)) {
                lines.add(line);
            }
        }
        return String.join("\n", lines).replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t")
                .chars().mapToObj(c -> c > 126 ? String.format("\\u%04x", c) : String.valueOf((char) c))
                .collect(java.util.stream.Collectors.joining());
    }

    private static Map<String, Object> summary(CleanResult result) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("format", result.format);
        out.put("masked", result.masked);
        out.put("masked_confirmed", result.maskedConfirmed);
        out.put("metadata_removed", result.metadataRemoved);
        out.put("unscanned_categories", new java.util.TreeSet<>(result.unscannedCategories.keySet()));
        List<Object> changes = new ArrayList<>();
        for (CleanResult.Change c : result.changes) {
            Map<String, Object> change = new LinkedHashMap<>();
            change.put("category", c.category());
            change.put("label", c.label());
            change.put("masked", c.masked());
            change.put("where", c.where());
            changes.add(change);
        }
        out.put("changes", changes);
        out.put("notes", result.notes);
        out.put("skipped", result.skipped);
        out.put("written", result.written());
        return out;
    }

    private static List<String> text(CleanResult result) throws IOException {
        if (!result.written()) {
            return null;
        }
        List<String> pages = new ArrayList<>();
        for (String page : DocumentReader.read(result.output).pages()) {
            if (!page.isBlank()) {
                pages.add(page);
            }
        }
        return pages;
    }
}
