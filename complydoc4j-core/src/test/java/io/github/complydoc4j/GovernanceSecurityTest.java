package io.github.complydoc4j;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GovernanceSecurityTest {

    @Test
    void auditAndRevealLogsUsePrivatePermissionsAndSha256Streams(@TempDir Path tempDir) throws Exception {
        Path sample = tempDir.resolve("large.bin");
        byte[] data = new byte[25_000];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) (i * 31);
        }
        Files.write(sample, data);

        String expected = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        assertEquals(expected, Governance.sha256(sample));

        Path audit = tempDir.resolve("audit.jsonl");
        Governance.appendPrivateLine(audit, "{\"ok\":true}\n");
        Path reveal = tempDir.resolve("reveal.jsonl");
        Unmask.MaskedSpan span = new Unmask.MaskedSpan(1, "IBAN", 1, "context", true);
        new Unmask.RevealLog(reveal).record(new Unmask.RevealRequest(span, "check", "doc.txt"), "allowed", "tester");

        if (!System.getProperty("os.name", "").toLowerCase().contains("win")) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(audit)));
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(reveal)));
        }
    }
}
