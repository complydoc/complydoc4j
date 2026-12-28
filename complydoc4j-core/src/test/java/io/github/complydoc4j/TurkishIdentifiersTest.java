package io.github.complydoc4j;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.complydoc4j.sensitive.Validators;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class TurkishIdentifiersTest {
    @Test
    void checksTheCheckDigits() {
        assertTrue(Validators.trTckn("10000000146"));
        assertTrue(Validators.trTckn("99999999990"));
        assertFalse(Validators.trTckn("10000000157"));
        assertFalse(Validators.trTckn("00000000000"));
        assertTrue(Validators.trVkn("1234567890"));
        assertTrue(Validators.trVkn("0123456789"));
        assertFalse(Validators.trVkn("1234567891"));
        assertFalse(Validators.trVkn("0000000000"));
    }

    @Test
    @Tag("packaged-rules")
    void aTaxNumberNeedsALabelAndACitizenNumberDoesNot() {
        assertTrue(found("Personel 10000000146", "tr_tckn"));
        assertTrue(found("VERG\u0130 K\u0130ML\u0130K NUMARASI: 1234567890", "tr_vkn"));
        assertTrue(found("VERG\u0130 NUMARASI: 1234567890", "tr_vkn"));
        assertTrue(found("VKNno: 1234567890", "tr_vkn"));
        assertTrue(found("Be\u015fikta\u015f V.D. 1234567890", "tr_vkn"));
        assertFalse(found("Kargo 1234567890 teslim edildi.", "tr_vkn"));
        assertFalse(found("Dhr. J. v.d. Berg, 0612345605", "tr_vkn"));
    }

    private static boolean found(String text, String category) {
        return Complydoc4j.scanText(text).stream().anyMatch(m -> m.category().equals(category));
    }
}
