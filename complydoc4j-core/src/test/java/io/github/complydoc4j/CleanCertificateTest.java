package io.github.complydoc4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.complydoc4j.clean.Certificate;
import io.github.complydoc4j.clean.CleanResult;
import io.github.complydoc4j.clean.Cleaner;
import io.github.complydoc4j.config.ConfigLoader;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CleanCertificateTest {

    private static final String IBAN = "GB29 NWBK 6016 1331 9268 19";

    private static Path pdf(Path file) throws IOException {
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream out = new PDPageContentStream(document, page)) {
                out.beginText();
                out.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 14);
                out.newLineAtOffset(72, 700);
                out.showText("Pay to IBAN " + IBAN + " today.");
                out.endText();
            }
            document.save(file.toFile());
        }
        return file;
    }

    @Test
    void redactPaintsOverTheIdentifierAndDropsTheTextLayer(@TempDir Path dir) throws IOException {
        Path source = pdf(dir.resolve("invoice.pdf"));
        CleanResult result = Cleaner.clean(source, dir.resolve("out"), ConfigLoader.shipped(), false, true);
        assertTrue(result.written(), String.valueOf(result.skipped));
        assertTrue(result.masked >= 1);
        assertEquals("IBAN", result.changes.get(0).label());
        try (PDDocument out = Loader.loadPDF(result.output.toFile())) {
            assertTrue(new PDFTextStripper().getText(out).isBlank());
            BufferedImage page = new PDFRenderer(out).renderImageWithDPI(0, 150);
            int black = 0;
            for (int y = 0; y < page.getHeight(); y++) {
                for (int x = 0; x < page.getWidth(); x++) {
                    black += (page.getRGB(x, y) & 0xffffff) == 0 ? 1 : 0;
                }
            }
            assertTrue(black > 2000, "expected a solid box, got " + black + " black pixels");
        }
    }

    @Test
    void theCertificateRecordsHashesAndCountsButNeverTheValues(@TempDir Path dir) throws IOException {
        Path text = dir.resolve("note.txt");
        Files.writeString(text, "IBAN " + IBAN + "\n", StandardCharsets.UTF_8);
        CleanResult result = Cleaner.clean(text, dir.resolve("out"), ConfigLoader.shipped(), false);
        Path json = Certificate.write(List.of(result), dir.resolve("cert.json"), "mask", true, "0.1.1");
        String body = Files.readString(json);
        assertTrue(body.contains("\"source_sha256\": \""));
        var data = (Map<?, ?>) new org.yaml.snakeyaml.Yaml().load(body);
        var document = (Map<?, ?>) ((List<?>) data.get("documents")).get(0);
        assertEquals(Map.of("iban", 1), document.get("categories"));
        assertFalse(body.contains("6016"));
        Path html = Certificate.write(List.of(result), dir.resolve("cert.html"), "mask", true, "0.1.1");
        assertTrue(Files.readString(html).contains("ComplyDoc Sanitization Certificate"));
    }
}
