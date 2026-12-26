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
    void anInvoiceOnOneLineHasTaxAndBankIdentifiersAndNoCard() {
        assertEquals(Set.of("in_gstin", "in_pan", "in_bank_account", "in_ifsc"), found(
                "TAX INVOICE GSTIN: 27AAPFU0939F1ZV PAN: AAPFU0939F TOTAL DUE INR 1,41,600.00 "
                + "Remit to: HDFC Bank A/c 50100123456789 IFSC HDFC0001234"));
    }

    @Test
    void aCardBesideACardWordIsStillACard() {
        assertEquals(Set.of("card_number"), found("PAN 4111111111111111"));
        assertEquals(Set.of("card_number"), found("Visa card account number 4111111111111111"));
    }

    @Test
    void aDomesticMobileNeedsALabelAndTenDigits() {
        Gateway gateway = Gateway.create();
        for (String value : new String[]{"9876543210", "61234 56789", "78901-23456"}) {
            String input = "Mobile No. " + value;
            assertEquals(Set.of("in_mobile"), found(input));
            String output = gateway.filter(input).text();
            assertTrue(output.startsWith("Mobile No. "));
            assertFalse(output.contains(value));
        }
        for (String input : new String[]{"Order 9876543210", "Mobile No. 98765432101", "Mobile No. 5123456789"}) {
            assertEquals(input, gateway.filter(input).text());
        }
    }

    private static Set<String> found(String text) {
        return Complydoc4j.scanText(text).stream().map(SensitiveMatch::category).collect(Collectors.toSet());
    }
}
