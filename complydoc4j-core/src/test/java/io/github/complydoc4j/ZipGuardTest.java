package io.github.complydoc4j;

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
