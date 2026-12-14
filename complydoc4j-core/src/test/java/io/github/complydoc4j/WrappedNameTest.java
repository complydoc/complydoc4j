package io.github.complydoc4j;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.complydoc4j.sensitive.EntityFilters;
import org.junit.jupiter.api.Test;

class WrappedNameTest {

    @Test
    void aNameBrokenInTheMiddleOfAParagraphLineIsOneName() {
        String text = "The agreement was signed on the first of March by the managing director Maria\nSantos in Lisbon.";
        int start = text.indexOf("Maria");
        int end = text.indexOf("Santos") + "Santos".length();
        assertTrue(EntityFilters.wrapsALine(text, start, end));
    }

    @Test
    void aLabelRunIntoTheNextLineIsNot() {
        String text = "Name\nMaria Santos";
        assertFalse(EntityFilters.wrapsALine(text, 0, text.length()));
        String twice = "one two three four five six seven eight\nnine\nten";
        assertFalse(EntityFilters.wrapsALine(twice, 0, twice.length()));
    }
}
