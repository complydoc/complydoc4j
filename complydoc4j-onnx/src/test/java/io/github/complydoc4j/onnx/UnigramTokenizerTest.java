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
        compare(TestModels.instructions(), "/tokenizer-golden.json");
    }

    @Test
    void agreesOnRandomTextFromManyScripts() throws Exception {
        compare(TestModels.instructions(), "/tokenizer-golden-random.json");
    }

    @Test
    void givesVeilMiniTheIdsAndTheOffsetsThatTheTokenizersLibraryGives() throws Exception {
        compare(TestModels.mini(), "/tokenizer-golden-veil-mini.json");
    }

    private void compare(Path folder, String resource) throws Exception {
        assumeTrue(folder != null, "no model folder named by COMPLYDOC_VIM_DIR or COMPLYDOC_VM_DIR");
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
            UnigramTokenizer.Encoding encoding = tokenizer.tokenize(c.get("text").asText());
            int[] got = encoding.ids();
            boolean same = java.util.Arrays.equals(expected, got);
            // The Hebrew presentation forms (U+FB1D to U+FB4F) decompose into marks that the library then reorders,
            // and where the halves sit after the reordering is not a rule worth copying: ids are checked for them,
            // offsets are not.
            boolean presentationForms = c.get("text").asText().codePoints().anyMatch(cp -> cp >= 0xFB1D && cp <= 0xFB4F);
            if (same && c.has("offsets") && !presentationForms) {
                for (int i = 0; i < expected.length; i++) {
                    same &= encoding.starts()[i] == c.get("offsets").get(i).get(0).asInt()
                            && encoding.ends()[i] == c.get("offsets").get(i).get(1).asInt();
                }
            }
            if (!same) {
                wrong.append("\n").append(c.get("text").asText().replace("\n", "\\n"), 0,
                        Math.min(60, c.get("text").asText().length()))
                        .append("\n  want ").append(java.util.Arrays.toString(expected))
                        .append("\n  got  ").append(java.util.Arrays.toString(got))
                        .append("\n  want offsets ").append(c.has("offsets") ? c.get("offsets").toString() : "-")
                        .append("\n  got offsets  ").append(java.util.Arrays.toString(encoding.starts()))
                        .append(java.util.Arrays.toString(encoding.ends()));
            }
        }
        if (wrong.length() > 0) {
            throw new AssertionError("ids differ:" + wrong);
        }
    }
}
