package io.github.complydoc4j;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.complydoc4j.sensitive.Validators;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class BicSwiftTest {
    @Test
    void bicRequiresTheIsoShapeAndACountryCode() {
        assertTrue(Validators.bicSwift("DEUTDEFF"));
        assertTrue(Validators.bicSwift("DEUTDEFF500"));
        assertFalse(Validators.bicSwift("DEUTZZFF"));
        assertFalse(Validators.bicSwift("DEUTDEF"));
        assertFalse(Validators.bicSwift("deutdeff"));
    }

    @Test
    @Tag("packaged-rules")
    void onlyLabelledCodesMatch() {
        assertTrue(Complydoc4j.scanText("SWIFT: DEUTDEFF").stream()
                .anyMatch(m -> m.category().equals("bic_swift")));
        assertTrue(Complydoc4j.scanText("BANK DEPOSITS").stream()
                .noneMatch(m -> m.category().equals("bic_swift")));
    }
}
