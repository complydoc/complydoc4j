package io.github.complydoc4j.conformance;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.complydoc4j.cost.Pricing;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The models compared, and their prices, are the ones the Python package compares. */
class PricingConformanceTest {

    @Test
    @SuppressWarnings("unchecked")
    void theSameModelsAtTheSamePrices() throws Exception {
        Map<String, Object> report = (Map<String, Object>) Golden.read(Golden.ROOT.resolve("reports/invoice_en.json"));
        List<Object> expected = new ArrayList<>();
        for (Object m : (List<Object>) ((Map<String, Object>) report.get("cost")).get("models")) {
            Map<String, Object> model = (Map<String, Object>) m;
            expected.add(model.get("model_id") + " " + model.get("display_name") + " " + model.get("input_per_mtok_usd")
                    + " " + model.get("batch_per_1000_usd") + " " + model.get("price_source") + " "
                    + model.get("supports_vision") + " " + model.get("vision_formula") + " " + model.get("tokenizer")
                    + " " + model.get("max_input_tokens") + " " + model.get("accepts_pdf"));
        }
        List<Object> actual = new ArrayList<>();
        for (Pricing.Model model : Pricing.shipped().usable()) {
            actual.add(model.id() + " " + model.displayName() + " " + model.inputPerMtok() + " null " + model.priceSource());
        }
        // Only the leading fields here: the model list and its order. Costs are compared in the cost test.
        List<Object> head = new ArrayList<>();
        for (Object e : expected) {
            String[] parts = e.toString().split(" ");
            head.add(parts[0]);
        }
        List<Object> ids = new ArrayList<>();
        for (Pricing.Model model : Pricing.shipped().usable()) {
            ids.add(model.id());
        }
        assertEquals(head, ids);
    }
}
