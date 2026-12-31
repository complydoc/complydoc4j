package io.github.complydoc4j.read;

import io.github.complydoc4j.text.Py;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * OCR through the system {@code tesseract} binary, matching complydoc's zero-native-dependency
 * Tesseract engine.
 */
public final class TesseractOcr implements Ocr {

    private static final long PROBE_TIMEOUT_MILLIS = TimeUnit.SECONDS.toMillis(5);
    private static final long READ_TIMEOUT_MILLIS = TimeUnit.SECONDS.toMillis(60);
    private static final int MAX_STDOUT_BYTES = 32 * 1024 * 1024;
    private static final int MAX_STDERR_BYTES = 1024 * 1024;

    private final String binary;
    private final String language;
    private final long probeTimeoutMillis;
    private final long readTimeoutMillis;
    private volatile Boolean available;

    public TesseractOcr(String binary, String language) {
        this(binary, language, PROBE_TIMEOUT_MILLIS, READ_TIMEOUT_MILLIS);
    }

    TesseractOcr(String binary, String language, long probeTimeoutMillis, long readTimeoutMillis) {
        this.binary = (binary == null || binary.isBlank()) ? "tesseract" : binary;
        this.language = (language == null || language.isBlank()) ? null : language.strip();
        this.probeTimeoutMillis = probeTimeoutMillis;
        this.readTimeoutMillis = readTimeoutMillis;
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
            ProcessResult result = runProcess(
                    new ProcessBuilder(binary, "--version").redirectErrorStream(true),
                    probeTimeoutMillis,
                    true);
            return !result.timedOut && result.exitCode == 0;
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
        ProcessResult result;
        try {
            result = runProcess(new ProcessBuilder(command), readTimeoutMillis, false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted while running tesseract", e);
        }
        if (result.timedOut) {
            throw new IOException("tesseract timed out after " + readTimeoutMillis + "ms on " + imagePath);
        }
        if (result.exitCode != 0) {
            String message = new String(result.stderr, StandardCharsets.UTF_8).strip();
            throw new IOException("tesseract exited with " + result.exitCode
                    + (message.isEmpty() ? "" : ": " + message));
        }
        return Py.rstrip(new String(result.stdout, StandardCharsets.UTF_8).replace("\r\n", "\n"));
    }

    private record ProcessResult(boolean timedOut, int exitCode, byte[] stdout, byte[] stderr) {}

    private static ProcessResult runProcess(ProcessBuilder builder, long timeoutMillis, boolean mergedStderr)
            throws IOException, InterruptedException {
        Process process = builder.start();
        AtomicReference<byte[]> outRef = new AtomicReference<>(new byte[0]);
        AtomicReference<byte[]> errRef = new AtomicReference<>(new byte[0]);
        Thread outThread = startDrainThread(process.getInputStream(), MAX_STDOUT_BYTES, outRef);
        Thread errThread = mergedStderr
                ? null
                : startDrainThread(process.getErrorStream(), MAX_STDERR_BYTES, errRef);
        try {
            boolean finished = process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS);
            if (!finished) {
                destroyAndWait(process);
                joinQuietly(outThread);
                joinQuietly(errThread);
                return new ProcessResult(true, -1, outRef.get(), errRef.get());
            }
            joinQuietly(outThread);
            joinQuietly(errThread);
            return new ProcessResult(false, process.exitValue(), outRef.get(), errRef.get());
        } catch (InterruptedException e) {
            destroyAndWait(process);
            joinQuietly(outThread);
            joinQuietly(errThread);
            throw e;
        }
    }

    private static Thread startDrainThread(InputStream stream, int maxBytes, AtomicReference<byte[]> target) {
        Thread thread = new Thread(() -> target.set(readBounded(stream, maxBytes)), "tesseract-drain");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static byte[] readBounded(InputStream stream, int maxBytes) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int kept = 0;
        try (InputStream in = stream) {
            int n;
            while ((n = in.read(buf)) != -1) {
                if (kept < maxBytes) {
                    int toWrite = Math.min(n, maxBytes - kept);
                    out.write(buf, 0, toWrite);
                    kept += toWrite;
                }
            }
        } catch (IOException ignored) {
            // Stream closed after forcible process termination.
        }
        return out.toByteArray();
    }

    private static void destroyAndWait(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
        try {
            process.waitFor(2, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private static void joinQuietly(Thread thread) {
        if (thread == null) {
            return;
        }
        try {
            thread.join(2000);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
}
