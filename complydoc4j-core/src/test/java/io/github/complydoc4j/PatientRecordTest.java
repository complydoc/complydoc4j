package io.github.complydoc4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.complydoc4j.sensitive.SensitiveMatch;
import io.github.complydoc4j.sensitive.Validators;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** A US patient record and OCR'd text, with the answers complydoc's own tests expect. */
class PatientRecordTest {

    @Test
    void theSafeHarborIdentifiersOfARecordHeaderAreFound() {
        Set<String> found = found("MRN 79914378 Acct 37086272910 SSN xxx-xx-1660 from 192.168.29.53");
        assertTrue(found.containsAll(Set.of("medical_record_number", "account_number", "us_ssn", "ip_address")));
    }

    @Test
    void anAccountLabelLeavesANumberToItsOwnCategory() {
        assertFalse(found("Visa card account number 4111111111111111").contains("account_number"));
        assertEquals(Set.of("in_bank_account"), found("Account no. 50100123456789"));
    }

    @Test
    void aCardWordGluedToTheDigitsByOcrStillNamesThem() {
        assertTrue(found("Paid tocard4111111111111111 on 3 May").contains("card_number"));
    }

    @Test
    void theNewChecksGivePythonsAnswers() {
        assertTrue(Validators.ipv4("10.0.0.1"));
        assertFalse(Validators.ipv4("10.0.0.256"));
        assertFalse(Validators.ipv4("10.00.0.1"));
        assertTrue(Validators.usSsn("xxx-xx-1660"));
        assertFalse(Validators.usSsn("xxx-xx-0000"));
        assertFalse(Validators.frNir("10496103777 86797"));
        assertFalse(Validators.ibanMod97("RB354XW76J3RW5052"));
        assertTrue(Validators.plausibleDob("14March1981"));
    }

    private static Set<String> found(String text) {
        return Complydoc4j.scanText(text).stream().map(SensitiveMatch::category).collect(Collectors.toSet());
    }
}
