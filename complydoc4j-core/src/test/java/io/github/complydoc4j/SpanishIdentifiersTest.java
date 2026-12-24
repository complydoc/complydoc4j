package io.github.complydoc4j;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.complydoc4j.sensitive.Validators;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class SpanishIdentifiersTest {
    @Test
    void checksPrefixesAndControlCharacters() {
        assertTrue(Validators.esNie("Y-1234567-X"));
        assertFalse(Validators.esNie("12345678Z"));
        assertFalse(Validators.esNie("X1234567A"));
        assertTrue(Validators.esCif("B12345674"));
        assertFalse(Validators.esCif("B1234567D"));
        assertTrue(Validators.esCif("P 2800000 H"));
        assertFalse(Validators.esCif("P28000008"));
        assertTrue(Validators.esCif("C1234567D"));
        assertTrue(Validators.esCif("C12345674"));
        assertFalse(Validators.esCif("I12345674"));
    }

    @Test
    @Tag("packaged-rules")
    void separatesNieFromDniAndRequiresCifContext() {
        var found = Complydoc4j.scanText("NIE: X1234567L");
        assertTrue(found.stream().anyMatch(m -> m.category().equals("es_nie")));
        assertTrue(found.stream().noneMatch(m -> m.category().equals("es_dni")));
        assertTrue(Complydoc4j.scanText("CIF: B12345674").stream()
                .anyMatch(m -> m.category().equals("es_cif")));
        assertTrue(Complydoc4j.scanText("Order B12345674").stream()
                .noneMatch(m -> m.category().equals("es_cif")));
    }
}
