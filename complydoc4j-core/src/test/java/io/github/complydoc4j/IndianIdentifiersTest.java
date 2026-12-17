package io.github.complydoc4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.complydoc4j.sensitive.SensitiveMatch;
import io.github.complydoc4j.sensitive.Validators;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** The checks behind the Indian rules, and the card beside them, with the answers complydoc's own tests expect. */
class IndianIdentifiersTest {

    @Test
    void aGstinIsCheckedByItsStateItsPanAndItsCheckCharacter() {
        assertTrue(Validators.inGstin("27AAPFU0939F1ZV"));
        assertTrue(Validators.inGstin("97AAPFU0939F1ZO"));
        assertFalse(Validators.inGstin("27AAPFU0939F1ZW"));
        assertFalse(Validators.inGstin("99AAPFU0939F1ZV"));
        assertFalse(Validators.inGstin("27AAXFU0939F1Z3"));
    }

    @Test
    void anIfscHasAZeroAfterTheBank() {
        assertTrue(Validators.inIfsc("HDFC0001234"));
        assertFalse(Validators.inIfsc("HDFC1001234"));
    }

    @Test
    void aCardBesideACardWordIsStillACard() {
        assertEquals(Set.of("card_number"), found("PAN 4111111111111111"));
        assertEquals(Set.of("card_number"), found("Visa card account number 4111111111111111"));
    }

    private static Set<String> found(String text) {
        return Complydoc4j.scanText(text).stream().map(SensitiveMatch::category).collect(Collectors.toSet());
    }
}
