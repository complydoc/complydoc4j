package io.github.complydoc4j.conformance;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.complydoc4j.readiness.Readiness;
import io.github.complydoc4j.routing.Routing;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/** The route and the reason of a page under each routing tier, against Python's, with the learned page model. */
class RoutingTiersConformanceTest {

    @TestFactory
    @SuppressWarnings("unchecked")
    Stream<DynamicTest> eachTierGivesPythonsRoutes() throws Exception {
        Map<String, Object> python = (Map<String, Object>) Golden.read(Golden.ROOT.resolve("routing/tiers.json"));
        List<DynamicTest> tests = new ArrayList<>();
        for (Map.Entry<String, Object> entry : python.entrySet()) {
            if (!(entry.getValue() instanceof List<?> pages)) {
                continue;
            }
            String[] key = entry.getKey().split(":");
            String text = Files.readString(Path.of("src/test/resources/golden/routing/inputs").resolve(key[0]));
            tests.add(DynamicTest.dynamicTest(entry.getKey(), () -> {
                Readiness.Page page = new Readiness.Page(1, text, text.isBlank() ? "none" : "native", 0.0, 0.0, 0,
                        Set.of(), null, null, null, null, null);
                Routing.Plan plan = Routing.plan(List.of(page), Routing.Settings.of(Map.of("tier", key[1])));
                List<Object> got = new ArrayList<>();
                for (Routing.PageRoute p : plan.pages()) {
                    got.add(Map.of("number", p.number(), "route", p.route(), "reason", p.reason(), "characters",
                            p.characters()));
                }
                assertEquals(pages, got);
            }));
        }
        return tests.stream();
    }
}
