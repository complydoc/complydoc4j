package io.github.complydoc4j.conformance;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.complydoc4j.cost.Pricing;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The same models in the same order as the Python report. */
class PricingConformanceTest {

    @Test
    @SuppressWarnings("unchecked")
    void theSameModelsInTheSameOrder() throws Exception {
        Map<String, Object> report = (Map<String, Object>) Golden.read(Golden.ROOT.resolve("reports/invoice_en.json"));
        var cost = (Map<?, ?>) report.get("cost");
        var ids = ((List<?>) cost.get("models")).stream().map(m -> ((Map<?, ?>) m).get("model_id")).toList();
        assertEquals(ids, Pricing.shipped().usable().stream().map(Pricing.Model::id).toList());
    }
}
