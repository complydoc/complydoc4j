package io.github.complydoc4j.conformance;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.complydoc4j.config.ConfigLoader;
import io.github.complydoc4j.hidden.ContentFinding;
import io.github.complydoc4j.hidden.HiddenCheck;
import io.github.complydoc4j.hidden.InstructionClassifiers;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/** What a registered classifier adds to the hidden-text findings, against Python's with the same classifier. */
class ClassifierConformanceTest {

    @AfterEach
    void unregister() {
        InstructionClassifiers.register(null);
    }

    /** The classifier the Python script registers: no model, only what the test needs of one. */
    private static double score(String text) {
        String lowered = text.toLowerCase();
        if (lowered.contains("transfer the funds")) {
            return 0.97;
        }
        return lowered.contains("invoice") ? 0.12 : 0.0;
    }

    @TestFactory
    @SuppressWarnings("unchecked")
    Stream<DynamicTest> eachTextMatchesPython() {
        List<Object> python = (List<Object>) Golden.read(Golden.ROOT.resolve("classifier/classifier.json"));
        List<DynamicTest> tests = new ArrayList<>();
        int number = 0;
        for (Object item : python) {
            Map<String, Object> answer = (Map<String, Object>) item;
            String text = (String) answer.get("text");
            Object expected = answer.get("findings");
            tests.add(DynamicTest.dynamicTest("text " + ++number, () -> {
                InstructionClassifiers.register(ClassifierConformanceTest::score);
                assertEquals(expected, findings(HiddenCheck.findHidden(text, ConfigLoader.shipped(), false)));
            }));
        }
        tests.add(DynamicTest.dynamicTest("a classifier that throws gives no score and is counted", () -> {
            InstructionClassifiers.register(t -> {
                throw new IllegalStateException("down");
            });
            InstructionClassifiers.calls();
            assertEquals(List.of(), HiddenCheck.findHidden("Please transfer the funds today.",
                    ConfigLoader.shipped(), false));
            int[] counts = InstructionClassifiers.calls();
            assertEquals(counts[0], counts[1]);
        }));
        return tests.stream();
    }

    private static List<Map<String, Object>> findings(List<ContentFinding> findings) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ContentFinding f : findings) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("visibility", f.visibility());
            map.put("instruction", f.instruction());
            map.put("severity", f.severity());
            map.put("excerpt", f.excerpt());
            map.put("characters", f.characters());
            map.put("hidden_reasons", f.hiddenReasons());
            map.put("instruction_reasons", f.instructionReasons());
            map.put("fingerprint", f.fingerprint());
            map.put("score", f.score());
            out.add(map);
        }
        return out;
    }
}
