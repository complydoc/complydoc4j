package io.github.complydoc4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.complydoc4j.config.ConfigLoader;
import io.github.complydoc4j.report.Item;
import io.github.complydoc4j.report.Report;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReaderCompareTest {

    @Test
    void comparePopulatesPerPageReadingsAndExtractions() {
        Map<String, List<Item>> readings = new LinkedHashMap<>();
        readings.put("pdfbox", List.of(
                new Item("Invoice IBAN GB29 NWBK 6016 1331 9268 19", Map.of("source", "invoice.pdf", "page_number", 1)),
                new Item("Total due: 420 EUR", Map.of("source", "invoice.pdf", "page_number", 2))));
        readings.put("tika", List.of(
                new Item("Invoice IBAN GB29 NWBK 6016 1331 9268 19 (header)", Map.of("source", "invoice.pdf", "page_number", 1)),
                new Item("Total due: 420.00 EUR", Map.of("source", "invoice.pdf", "page_number", 2))));

        Report report = Complydoc4j.compare(readings);

        assertEquals("pdfbox", report.run().extractor());
        assertEquals(List.of("pdfbox", "tika"), report.run().compareExtractors());
        assertEquals(1, report.documents().size());

        Report.Document doc = report.documents().get(0);
        assertEquals(2, doc.extractedText().size());
        assertEquals(2, doc.extractions().size());

        Report.PageText p1 = doc.extractedText().get(0);
        assertEquals("pdfbox", p1.kept());
        assertTrue(p1.readings().containsKey("pdfbox"));
        assertTrue(p1.readings().containsKey("tika"));
        assertFalse(p1.readings().get("pdfbox").contains("6016"));
        assertFalse(p1.readings().get("tika").contains("6016"));
        assertTrue(p1.tokens().containsKey("tika"));
    }

    @Test
    void readingsFromReportRoundTripsAndComparesAgainstAnotherReader(@TempDir Path dir) throws IOException {
        Path reportPath = dir.resolve("python-style.json");
        Report initial = Complydoc4j.audit(List.of(
                new Item("Line one from python.", Map.of("source", "doc.pdf", "page_number", 1))), "complydoc");
        Complydoc4j.write(initial, reportPath);

        Map<String, List<Item>> fromReport = Complydoc4j.readingsFromReport(reportPath);
        assertTrue(fromReport.containsKey("complydoc"));

        Map<String, List<Item>> combined = new LinkedHashMap<>();
        combined.put("complydoc4j", List.of(
                new Item("Line one from java.", Map.of("source", "doc.pdf", "page_number", 1))));
        combined.putAll(fromReport);

        Report diffReport = Complydoc4j.compare(combined, ConfigLoader.shipped(), true);
        Report.PageText page = diffReport.documents().get(0).extractedText().get(0);
        assertEquals("complydoc4j", page.kept());
        assertEquals("Line one from java.", page.readings().get("complydoc4j"));
        assertEquals("Line one from python.", page.readings().get("complydoc"));
        assertNotNull(page.maskedReadings());
    }
}
