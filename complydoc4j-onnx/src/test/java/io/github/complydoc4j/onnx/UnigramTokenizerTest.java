package io.github.complydoc4j.onnx;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class UnigramTokenizerTest {

    @Test
    void givesTheIdsThatTheTokenizersLibraryGives() throws Exception {
        compare("/tokenizer-golden.json");
    }

    @Test
    void agreesOnRandomTextFromManyScripts() throws Exception {
        compare("/tokenizer-golden-random.json");
    }

    private void compare(String resource) throws Exception {
        Path folder = TestModels.instructions();
        assumeTrue(folder != null, "COMPLYDOC_VIM_DIR names no model folder");
        UnigramTokenizer tokenizer = UnigramTokenizer.load(folder.resolve("tokenizer.json"));
        JsonNode cases;
        try (InputStream in = getClass().getResourceAsStream(resource)) {
            cases = new ObjectMapper().readTree(in);
        }
        StringBuilder wrong = new StringBuilder();
        for (JsonNode c : cases) {
            int[] expected = new int[c.get("ids").size()];
            for (int i = 0; i < expected.length; i++) {
                expected[i] = c.get("ids").get(i).asInt();
            }
            int[] got = tokenizer.encode(c.get("text").asText());
            if (!java.util.Arrays.equals(expected, got)) {
                wrong.append("\n").append(c.get("text").asText().replace("\n", "\\n"), 0,
                        Math.min(60, c.get("text").asText().length()))
                        .append("\n  want ").append(java.util.Arrays.toString(expected))
                        .append("\n  got  ").append(java.util.Arrays.toString(got));
            }
        }
        if (wrong.length() > 0) {
            throw new AssertionError("ids differ:" + wrong);
        }
    }
}
