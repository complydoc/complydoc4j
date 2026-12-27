package io.github.complydoc4j.read;

import io.github.complydoc4j.text.Py;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * OCR through the system {@code tesseract} binary, matching complydoc's zero-native-dependency
 * Tesseract engine.
 */
public final class TesseractOcr implements Ocr {

    private static final long PROBE_TIMEOUT_SECONDS = 5;
    private static final long READ_TIMEOUT_SECONDS = 60;

    private final String binary;
    private final String language;
    private volatile Boolean available;

    public TesseractOcr(String binary, String language) {
        this.binary = (binary == null || binary.isBlank()) ? "tesseract" : binary;
        this.language = (language == null || language.isBlank()) ? null : language.strip();
    }

    @Override
    public String engineName() {
        return "tesseract";
    }

    @Override
    public boolean available() {
        Boolean cached = available;
        if (cached != null) {
            return cached;
        }
        boolean ok = probe();
        available = ok;
        return ok;
    }

    private boolean probe() {
        try {
            Process process = new ProcessBuilder(binary, "--version")
                    .redirectErrorStream(true)
                    .start();
            process.getInputStream().readAllBytes();
            boolean finished = process.waitFor(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return false;
            }
            return process.exitValue() == 0;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Override
    public String readImage(Path imagePath) throws IOException {
        if (!available()) {
            throw new IOException("tesseract binary '" + binary + "' is not available on PATH");
        }
        List<String> command = new ArrayList<>();
        command.add(binary);
        command.add(imagePath.toAbsolutePath().toString());
        command.add("stdout");
        if (language != null) {
            command.add("-l");
            command.add(language);
        }
        Process process = new ProcessBuilder(command).start();
        byte[] stdout = process.getInputStream().readAllBytes();
        byte[] stderr = process.getErrorStream().readAllBytes();
        try {
            if (!process.waitFor(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IOException("tesseract timed out after " + READ_TIMEOUT_SECONDS + "s on " + imagePath);
            }
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("interrupted while running tesseract", e);
        }
        if (process.exitValue() != 0) {
            String message = new String(stderr, StandardCharsets.UTF_8).strip();
            throw new IOException("tesseract exited with " + process.exitValue()
                    + (message.isEmpty() ? "" : ": " + message));
        }
        return Py.rstrip(new String(stdout, StandardCharsets.UTF_8).replace("\r\n", "\n"));
    }
}
