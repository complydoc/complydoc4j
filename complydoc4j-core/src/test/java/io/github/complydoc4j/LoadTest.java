package io.github.complydoc4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.FileNotFoundException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LoadTest {

    @Test
    void aFileIsReadAndCleaned(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("note.txt");
        Files.writeString(file, "Pay IBAN GB29 NWBK 6016 1331 9268 19 today.\n");
        Gateway.Result result = Complydoc4j.load(file);
        assertFalse(result.text().contains("6016"));
        assertEquals(Gateway.Verdict.STOP, result.verdict());
    }

    @Test
    void aStringIsTextUnlessItNamesAFile(@TempDir Path dir) throws Exception {
        assertFalse(Complydoc4j.load("IBAN GB29 NWBK 6016 1331 9268 19").text().contains("6016"));
        Path file = dir.resolve("note.txt");
        Files.writeString(file, "IBAN GB29 NWBK 6016 1331 9268 19");
        assertFalse(Complydoc4j.load(file.toString()).text().contains("6016"));
    }

    @Test
    void aTypoInAFileNameIsNotReadAsText() {
        assertThrows(FileNotFoundException.class, () -> Complydoc4j.load("contracts/acme.pdf"));
        assertThrows(FileNotFoundException.class, () -> Complydoc4j.load("acme.pdf"));
    }
}
