package io.github.complydoc4j.langchain4j;

import dev.langchain4j.data.document.Document;
import io.github.complydoc4j.Gateway;
import java.util.ArrayList;
import java.util.List;

/**
 * {@code cd.load} for what a LangChain4j loader returned: the same list, each document cleaned (identifiers
 * masked, hidden instructions taken out), keeping its metadata. A document the gateway left as it was is
 * returned as it was.
 */
public final class Load {

    private Load() {}

    public static List<Document> documents(List<Document> documents) {
        return documents(documents, Gateway.create());
    }

    public static List<Document> documents(List<Document> documents, Gateway gateway) {
        List<Document> cleaned = new ArrayList<>();
        for (Document document : documents) {
            String text = document.text();
            String clean = gateway.filter(text).text();
            cleaned.add(clean.equals(text) ? document : Document.from(clean, document.metadata()));
        }
        return cleaned;
    }
}
