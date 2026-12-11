package io.github.complydoc4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.complydoc4j.config.Config;
import io.github.complydoc4j.config.ConfigLoader;
import io.github.complydoc4j.sensitive.Detectors;
import io.github.complydoc4j.sensitive.Scanner;
import io.github.complydoc4j.sensitive.SensitiveMatch;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A detector the caller registers is run for the category that names it, and judged as the others are. */
class DetectorSpiTest {

    @TempDir
    Path folder;

    @AfterEach
    void unregister() {
        Detectors.unregister("tickets");
    }

    private Config configWithTicketCategory() throws IOException {
        String shipped;
        try (InputStream in = ConfigLoader.class.getResourceAsStream("/io/github/complydoc4j/config/sensitive.yaml")) {
            shipped = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Files.writeString(folder.resolve("sensitive.yaml"), shipped + "\n  ticket:\n    enabled: true\n"
                + "    label: Support ticket\n    detector: tickets\n    severity: low\n");
        return ConfigLoader.load(folder);
    }

    @Test
    void aRegisteredDetectorFindsWhatItIsAskedFor() throws IOException {
        Detectors.register(new Detectors.Detector() {
            public String id() {
                return "tickets";
            }

            public List<Detectors.Finding> find(String text, Detectors.Context context) {
                int at = text.indexOf("OPS-21674");
                return at < 0 ? List.of() : List.of(new Detectors.Finding(at, at + 9));
            }
        });
        Config config = configWithTicketCategory();
        List<SensitiveMatch> matches = Scanner.scanText("See ticket OPS-21674 for the refund.", config.sensitive())
                .matches();
        assertEquals(1, matches.size());
        assertEquals("ticket", matches.get(0).category());
        assertEquals(9, matches.get(0).length());
    }

    @Test
    void aDetectorThatCannotRunLeavesItsCategoryUnscannedWithItsReason() throws IOException {
        Detectors.register(new Detectors.Detector() {
            public String id() {
                return "tickets";
            }

            public List<Detectors.Finding> find(String text, Detectors.Context context) {
                throw new Detectors.Unavailable("the ticket service is not reachable");
            }
        });
        Config config = configWithTicketCategory();
        Scanner.TextScan scan = Scanner.scanText("See ticket OPS-21674 for the refund.", config.sensitive());
        assertEquals("the ticket service is not reachable", scan.unscanned().get("ticket"));
    }

    @Test
    void aCategoryNamingNoRegisteredDetectorIsUnscanned() throws IOException {
        Config config = configWithTicketCategory();
        Scanner.TextScan scan = Scanner.scanText("See ticket OPS-21674 for the refund.", config.sensitive());
        assertTrue(scan.unscanned().get("ticket").contains("no detector named 'tickets'"));
    }
}
