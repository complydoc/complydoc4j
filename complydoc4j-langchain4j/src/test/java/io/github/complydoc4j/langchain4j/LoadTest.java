package io.github.complydoc4j.langchain4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;

import dev.langchain4j.data.document.Document;
import dev.langchain4j.data.document.Metadata;
import java.util.List;
import org.junit.jupiter.api.Test;

class LoadTest {

    @Test
    void eachDocumentIsCleanedAndKeepsItsMetadata() {
        Document dirty = Document.from("Pay IBAN GB29 NWBK 6016 1331 9268 19 today.", Metadata.from("source", "a.pdf"));
        Document clean = Document.from("The meeting is on Tuesday.", Metadata.from("source", "b.pdf"));
        List<Document> out = Load.documents(List.of(dirty, clean));
        assertEquals(2, out.size());
        assertFalse(out.get(0).text().contains("6016"));
        assertEquals("a.pdf", out.get(0).metadata().getString("source"));
        assertSame(clean, out.get(1));
    }
}
