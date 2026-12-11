package io.github.complydoc4j.onnx;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
