package io.github.complydoc4j;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.complydoc4j.sensitive.Validators;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class AustralianIdentifiersTest {
    @Test
    void abnRequiresTheWeightedCheckAndANonzeroFirstDigit() {
        assertTrue(Validators.auAbn("51 824 753 556"));
        assertFalse(Validators.auAbn("51 824 753 557"));
        assertFalse(Validators.auAbn("01 824 753 556"));
    }

    @Test
    void medicareRequiresValidCheckIssueAndOptionalReferenceDigits() {
        assertTrue(Validators.auMedicare("2123 45670 1"));
        assertTrue(Validators.auMedicare("2123456701/1"));
        assertFalse(Validators.auMedicare("2123456711"));
        assertFalse(Validators.auMedicare("2123456700"));
        assertFalse(Validators.auMedicare("2123456700/1"));
        assertFalse(Validators.auMedicare("2123456701/0"));
    }

    @Test
    @Tag("packaged-rules")
    void onlyLabelledNumbersMatch() {
        assertTrue(Complydoc4j.scanText("ABN 51 824 753 556").stream()
                .anyMatch(m -> m.category().equals("au_abn")));
        assertTrue(Complydoc4j.scanText("Medicare number: 2123 45670 1").stream()
                .anyMatch(m -> m.category().equals("au_medicare")));
        assertTrue(Complydoc4j.scanText("Order 51824753556 or 2123456701").stream()
                .noneMatch(m -> m.category().equals("au_abn") || m.category().equals("au_medicare")));
    }
}
