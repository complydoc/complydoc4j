package io.github.complydoc4j.conformance;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.complydoc4j.Complydoc4j;
import io.github.complydoc4j.report.Json;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/** {@code cd.find_value} against {@code Complydoc4j.findValue}, over the same folder of reports. */
class LedgerConformanceTest {

    @TestFactory
    @SuppressWarnings("unchecked")
    Stream<DynamicTest> eachQueryMatchesPython() throws IOException {
        Map<String, Object> python = (Map<String, Object>) Golden.read(Golden.ROOT.resolve("ledger/ledger.json"));
        Path reports = Golden.ROOT.resolve("ledger/reports");
        List<DynamicTest> tests = new ArrayList<>();
        for (Map.Entry<String, Object> entry : python.entrySet()) {
            Map<String, Object> expected = ordered((Map<String, Object>) entry.getValue());
            Map<String, Object> actual = ordered((Map<String, Object>) Json.normalise(
                    Complydoc4j.findValue(entry.getKey(), reports)));
            tests.add(DynamicTest.dynamicTest(entry.getKey(), () -> assertEquals(expected, actual)));
        }
        return tests.stream();
    }

    /** Runs that started together are ordered by the files' times in Python; here, by name. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> ordered(Map<String, Object> trail) {
        List<Map<String, Object>> runs = new ArrayList<>((List<Map<String, Object>>) trail.get("runs"));
        runs.sort(Comparator.comparing((Map<String, Object> r) -> (String) r.get("started_at")).reversed()
                .thenComparing(r -> (String) r.get("report")));
        Map<String, Object> out = new LinkedHashMap<>(trail);
        // Taken from the report found first, and reports are ordered by the time their files were written, which a
        // checkout does not keep: so the masked form of a value is not compared.
        out.remove("masked");
        out.put("runs", runs);
        return out;
    }
}
