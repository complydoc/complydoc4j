package io.github.complydoc4j;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.complydoc4j.sensitive.Validators;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class FrenchBusinessNumbersTest {
    @Test
    void sirenAndSiretRequireTheirCheckDigits() {
        assertTrue(Validators.frSiren("732 829 320"));
        assertFalse(Validators.frSiren("732 829 321"));
        assertFalse(Validators.frSiren("000 000 000"));
        assertTrue(Validators.frSiret("732 829 320 00074"));
        assertFalse(Validators.frSiret("732 829 320 00075"));
        assertTrue(Validators.frSiret("356 000 000 00048"));
        assertTrue(Validators.frSiret("356 000 000 00010"));
    }

    @Test
    @Tag("packaged-rules")
    void aSiretIsNotAlsoASiren() {
        var found = Complydoc4j.scanText("SIRET: 732 829 320 00074");
        assertTrue(found.stream().anyMatch(m -> m.category().equals("fr_siret")));
        assertTrue(found.stream().noneMatch(m -> m.category().equals("fr_siren")));
        assertTrue(Complydoc4j.scanText("Order 732829320 processed").stream()
                .noneMatch(m -> m.category().equals("fr_siren")));
    }
}
