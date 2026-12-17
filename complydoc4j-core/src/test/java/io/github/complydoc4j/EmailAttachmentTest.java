package io.github.complydoc4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.complydoc4j.read.DocumentReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EmailAttachmentTest {

    private static String attachment(String name, String type, String content) {
        String body = Base64.getMimeEncoder().encodeToString(content.getBytes(StandardCharsets.UTF_8));
        return "--B\nContent-Type: " + type + "; name=\"" + name + "\"\nContent-Transfer-Encoding: base64\n"
                + "Content-Disposition: attachment; filename=\"" + name + "\"\n\n" + body + "\n";
    }

    private static String forwarded(String inner) {
        return "--B\nContent-Type: message/rfc822\nContent-Disposition: attachment; filename=\"inner.eml\"\n\n"
                + inner + "\n";
    }

    private static String mail(String subject, String text, String... parts) {
        return "From: a@example.com\nTo: b@example.com\nSubject: " + subject
                + "\nMIME-Version: 1.0\nContent-Type: multipart/mixed; boundary=B\n\n--B\n"
                + "Content-Type: text/plain; charset=utf-8\n\n" + text + "\n" + String.join("", parts) + "--B--\n";
    }

    @Test
    void aReadableAttachmentBecomesAnotherPageAndAnUnreadableOneIsReported(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("message.eml");
        Files.writeString(file, mail("Terms", "See attached.",
                attachment("terms.txt", "text/plain", "Payment within fifteen days."),
                attachment("photo.png", "image/png", "not really a picture")), StandardCharsets.UTF_8);
        DocumentReader.Read read = DocumentReader.read(file);
        assertEquals(2, read.pages().size());
        assertTrue(read.pages().get(1).contains("Payment within fifteen days."));
        assertEquals(1, read.warnings().size());
        assertEquals("1 attachment (image/png) was not read. Save attachments and audit them separately.",
                read.warnings().get(0));
    }

    @Test
    void aForwardedEmailIsReadInsideItsParent(@TempDir Path dir) throws IOException {
        String inner = mail("Inner", "Inner body.", attachment("deep.txt", "text/plain", "Deep text."))
                .replace("--B", "--C").replace("boundary=B", "boundary=C");
        Path file = dir.resolve("outer.eml");
        Files.writeString(file, mail("Outer", "Outer body.", forwarded(inner)),
                StandardCharsets.UTF_8);
        DocumentReader.Read read = DocumentReader.read(file);
        assertEquals(3, read.pages().size());
        assertTrue(read.pages().get(1).contains("Inner body."));
        assertTrue(read.pages().get(2).contains("Deep text."));
        assertTrue(read.warnings().isEmpty());
    }
}
