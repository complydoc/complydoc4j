package io.github.complydoc4j.onnx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class VeilMiniTest {

    @Test
    void aWindowLongerThanTheModelTakesIsReadInOverlappingPieces() {
        assertEquals("0-510", spans(VeilMini.pieces(510)));
        assertEquals("0-510 446-511", spans(VeilMini.pieces(511)));
        assertEquals("0-510 446-956", spans(VeilMini.pieces(956)));
        assertEquals("0-510 446-956 892-957", spans(VeilMini.pieces(957)));
    }

    @Test
    void aParagraphWithoutLineBreaksIsReadTwiceAroundTheCut() {
        String page = "word ".repeat(238) + "Maria Santos" + " word".repeat(600);
        int at = page.indexOf("Maria");
        List<int[]> windows = VeilMini.windows(page.codePoints().toArray());
        assertTrue(windows.stream().anyMatch(w -> w[0] <= at && at + "Maria Santos".length() <= w[1]),
                "whole in one window");
        int covered = 0;
        for (int[] w : windows) {
            assertTrue(w[0] <= covered, "text that no window reads");
            assertTrue(w[0] == 0 || page.charAt(w[0] - 1) == ' ', "a window starting inside a word");
            covered = w[1];
        }
        assertEquals(page.length(), covered);
    }

    @Test
    void findsANameThatSitsOnTheCutOfALongParagraph() throws Exception {
        Path folder = TestModels.mini();
        assumeTrue(folder != null && Files.isRegularFile(folder.resolve("model.onnx")),
                "COMPLYDOC_VM_DIR names no exported model");
        String filler = "The parties agree that the services described in this schedule will be delivered "
                + "on the dates set out below. ";
        String lead = "The contract was signed by ";
        try (VeilMini model = VeilMini.open(folder)) {
            for (int cut : new int[] {2, 5, 9}) {
                String head = filler.repeat(20).substring(0, 1200 - cut - lead.length());
                head = head.substring(0, head.lastIndexOf(' ') + 1);
                head += " ".repeat(1200 - cut - lead.length() - head.length());
                String page = head + lead + "Maria Santos on behalf of the supplier. " + filler.repeat(3);
                List<String> found = model.entities(page).stream()
                        .map(e -> e.label() + " " + page.substring(e.start(), e.end()))
                        .toList();
                assertTrue(found.contains("PERSON Maria Santos"), cut + ": " + found);
            }
        }
    }

    @Test
    void whatTwoPiecesBothSawIsKeptOnce() {
        VeilMini.Entity name = new VeilMini.Entity("PERSON", 10, 21, 0.91);
        VeilMini.Entity cut = new VeilMini.Entity("PERSON", 16, 24, 0.97);
        VeilMini.Entity org = new VeilMini.Entity("ORG", 12, 18, 0.8);
        VeilMini.Entity next = new VeilMini.Entity("PERSON", 24, 30, 0.9);
        assertEquals(List.of(new VeilMini.Entity("PERSON", 10, 24, 0.97), org, next),
                VeilMini.mergeSplit(List.of(name, next, cut, org, name)));
    }

    /** A page of figures is over 512 tokens well before the 1200 characters of a window. */
    @Test
    void findsTheNamesAtTheEndOfAPageOfFigures() throws Exception {
        Path folder = TestModels.mini();
        assumeTrue(folder != null && Files.isRegularFile(folder.resolve("model.onnx")),
                "COMPLYDOC_VM_DIR names no exported model");
        String end = "Account manager: Maria Santos, Ribeira Software Lda.\n";
        StringBuilder page = new StringBuilder();
        for (int i = 0; page.length() + end.length() < 1150; i++) {
            page.append(String.format("%03d 12.50 8,75 1;00 (4) %%9\n", i));
        }
        page.append(end);
        try (VeilMini model = VeilMini.open(folder)) {
            List<String> found = model.entities(page.toString()).stream()
                    .map(e -> e.label() + " " + page.substring(e.start(), e.end()))
                    .toList();
            assertTrue(found.contains("PERSON Maria Santos"), found.toString());
            assertTrue(found.stream().anyMatch(f -> f.startsWith("ORG Ribeira Software")), found.toString());
        }
    }

    private static String spans(List<int[]> pieces) {
        return pieces.stream().map(p -> p[0] + "-" + p[1]).collect(java.util.stream.Collectors.joining(" "));
    }

    @Test
    void findsTheEntitiesThatThePythonModelFinds() throws Exception {
        Path folder = TestModels.mini();
        assumeTrue(folder != null && Files.isRegularFile(folder.resolve("model.onnx")),
                "COMPLYDOC_VM_DIR names no exported model");
        JsonNode cases;
        try (InputStream in = getClass().getResourceAsStream("/veil-mini-entities-golden.json")) {
            cases = new ObjectMapper().readTree(in);
        }
        try (VeilMini model = VeilMini.open(folder)) {
            for (JsonNode c : cases) {
                String text = c.get("text").asText();
                List<VeilMini.Entity> got = model.entities(text);
                String where = text.substring(0, Math.min(40, text.length())).replace("\n", "\\n");
                StringBuilder gotText = new StringBuilder();
                for (VeilMini.Entity e : got) {
                    gotText.append("\n  ").append(e.label()).append(' ').append(e.start()).append('-').append(e.end())
                            .append(' ').append(String.format("%.4f", e.score()));
                }
                if (TestModels.isInt8(folder)) {
                    // Its scores move with the processor: every person and organisation must still be found.
                    for (JsonNode want : c.get("entities")) {
                        String label = want.get(0).asText();
                        if (label.equals("PERSON") || label.equals("ORG")) {
                            assertTrue(got.stream().anyMatch(e -> e.label().equals(label)
                                            && e.start() == want.get(1).asInt() && e.end() == want.get(2).asInt()),
                                    where + " misses " + want + ", got:" + gotText);
                        }
                    }
                    continue;
                }
                assertEquals(c.get("entities").size(), got.size(), where + " entities, got:" + gotText + "\nwant: "
                        + c.get("entities"));
                for (int i = 0; i < got.size(); i++) {
                    JsonNode want = c.get("entities").get(i);
                    assertEquals(want.get(0).asText(), got.get(i).label(), where + " label " + i);
                    assertEquals(want.get(1).asInt(), got.get(i).start(), where + " start " + i);
                    assertEquals(want.get(2).asInt(), got.get(i).end(), where + " end " + i);
                    assertEquals(want.get(3).asDouble(), got.get(i).score(), 5e-3, where + " score " + i);
                }
            }
        }
    }
}
