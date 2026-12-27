package io.github.complydoc4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.complydoc4j.read.OfficeXml;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ZipGuardTest {

    @Test
    void hiddenColumnRangesStopAtTheSheetBoundary(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("columns.xlsx");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            var parts = Map.of(
                    "xl/workbook.xml", "<workbook><sheets><sheet name='A' id='s'/></sheets></workbook>",
                    "xl/_rels/workbook.xml.rels", "<Relationships><Relationship Id='s' Target='s.xml'/></Relationships>",
                    "xl/s.xml", "<worksheet><cols><col hidden='1' min='16384' max='16386'/></cols></worksheet>");
            for (var entry : parts.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        }
        try (OfficeXml xml = OfficeXml.open(file)) {
            assertEquals(java.util.List.of(16384), xml.workbook().sheets().get(0).hiddenColumns());
        }
    }

    private static Path zip(Path path, Map<String, Integer> sizes) throws IOException {
        try (OutputStream out = Files.newOutputStream(path); ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, Integer> entry : sizes.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(new byte[entry.getValue()]);
                zip.closeEntry();
            }
        }
        return path;
    }

    @Test
    void anOversizedPartIsRefusedBeforeItIsRead(@TempDir Path dir) throws IOException {
        Path file = zip(dir.resolve("big.docx"), Map.of("word/document.xml", 4096));
        IOException e = assertThrows(IOException.class, () -> OfficeXml.open(file, 10, 1024, 1 << 20));
        assertTrue(e.getMessage().contains("part limit"));
    }

    @Test
    void anOversizedTotalIsRefused(@TempDir Path dir) throws IOException {
        Path file = zip(dir.resolve("total.xlsx"), Map.of("a.xml", 800, "b.xml", 800, "c.xml", 800));
        IOException e = assertThrows(IOException.class, () -> OfficeXml.open(file, 10, 1024, 2000));
        assertTrue(e.getMessage().contains("total limit"));
    }

    @Test
    void tooManyEntriesAreRefused(@TempDir Path dir) throws IOException {
        Map<String, Integer> many = new java.util.TreeMap<>();
        for (int i = 0; i < 12; i++) {
            many.put("p" + i + ".xml", 1);
        }
        Path file = zip(dir.resolve("many.pptx"), many);
        IOException e = assertThrows(IOException.class, () -> OfficeXml.open(file, 10, 1024, 1 << 20));
        assertTrue(e.getMessage().contains("entries"));
    }
}
