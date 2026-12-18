package io.github.complydoc4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.complydoc4j.sensitive.SensitiveMatch;
import io.github.complydoc4j.sensitive.Validators;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The Pakistani rules, with the answers complydoc's own tests expect. */
class PakistaniIdentifiersTest {

    @Test
    void aCnicHasThirteenDigitsFromAProvince() {
        assertTrue(Validators.pkCnic("35202-1234567-1"));
        assertTrue(Validators.pkCnic("3520-21234567-1"));
        assertFalse(Validators.pkCnic("85202-1234567-1"));
        assertFalse(Validators.pkCnic("35202-123456-1"));
    }

    @Test
    @Tag("packaged-rules")
    void aContractHasItsIdentityTaxAndTravelNumbers() {
        assertTrue(found("SERVICE AGREEMENT\nCNIC: 35202-1234567-1\nPassport No: AB1234567\nNTN: 1234567-8\n"
                + "Address: House No. 12, Street 5, Block C, Gulberg III, Lahore 54660, Pakistan\n")
                .containsAll(Set.of("pk_cnic", "passport_number", "pk_ntn", "street_address")));
    }

    @Test
    void numbersShapedLikeThemAreLeftAlone() {
        for (String text : new String[] {"Order 35202-1234567-1 shipped", "Invoice 3520212345671 total",
                "Part no 1234567-8", "Model AB1234567 spare", "House No. 4, total 12500 units"}) {
            assertEquals(Set.of(), found(text), text);
        }
    }

    private static Set<String> found(String text) {
        return Complydoc4j.scanText(text).stream().map(SensitiveMatch::category).collect(Collectors.toSet());
    }
}
