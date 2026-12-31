package io.github.complydoc4j.read;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TesseractOcrTest {

    @Test
    void readImageEnforcesTimeoutWhileProcessHangs(@TempDir Path tempDir) throws Exception {
        Assumptions.assumeFalse(
                System.getProperty("os.name", "").toLowerCase().contains("win"),
                "POSIX shell script test");
        Path script = tempDir.resolve("fake-tesseract.sh");
        Files.writeString(
                script,
                "#!/bin/sh\n"
                        + "if [ \"$1\" = \"--version\" ]; then echo \"tesseract 5.0\"; exit 0; fi\n"
                        + "sleep 10\n",
                StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-xr-x"));
        Path img = tempDir.resolve("sample.png");
        Files.write(img, new byte[] {1, 2, 3});

        TesseractOcr ocr = new TesseractOcr(script.toString(), null, 2000, 300);
        assertTrue(ocr.available());

        long start = System.nanoTime();
        IOException ex = assertThrows(IOException.class, () -> ocr.readImage(img));
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        assertTrue(ex.getMessage().contains("timed out"), ex.getMessage());
        assertTrue(elapsedMs < 4000, "timeout took too long: " + elapsedMs + "ms");
    }

    @Test
    void probeEnforcesTimeoutWhileProcessHangs(@TempDir Path tempDir) throws Exception {
        Assumptions.assumeFalse(
                System.getProperty("os.name", "").toLowerCase().contains("win"),
                "POSIX shell script test");
        Path script = tempDir.resolve("hanging-tesseract.sh");
        Files.writeString(script, "#!/bin/sh\nsleep 10\n", StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-xr-x"));

        TesseractOcr ocr = new TesseractOcr(script.toString(), null, 250, 250);
        long start = System.nanoTime();
        assertFalse(ocr.available());
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        assertTrue(elapsedMs < 4000, "probe timeout took too long: " + elapsedMs + "ms");
    }
}
