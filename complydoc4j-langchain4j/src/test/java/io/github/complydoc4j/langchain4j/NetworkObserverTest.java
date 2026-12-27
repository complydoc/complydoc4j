package io.github.complydoc4j.langchain4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import io.github.complydoc4j.report.Report;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import org.junit.jupiter.api.Test;

class NetworkObserverTest {

    @Test
    void observesRealOutboundHostEvenWhenComponentHidesEndpoint() throws IOException {
        ProxySelector before = ProxySelector.getDefault();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/embed", exchange -> {
            byte[] body = "ok".getBytes();
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        int port = server.getAddress().getPort();

        try {
            // Component stores only an int port (no URL field), so Settings.endpoints() finds nothing.
            EmbeddingModel opaqueModel = new PortOnlyEmbeddingModel(port);
            Report report;
            try (Observation observation = Observation.start("net-test",
                    Observation.Options.defaults().withOut(null).withPrintSummary(false))) {
                EmbeddingModel observed = observation.embeddingModel(opaqueModel);
                observed.embedAll(List.of(TextSegment.from("IBAN GB29 NWBK 6016 1331 9268 19")));
                observation.close();
                report = observation.report();
            }

            assertEquals(before, ProxySelector.getDefault());
            Report.Stage embedStage = report.trace().stages().stream()
                    .filter(s -> s.kind().equals("embed"))
                    .findFirst()
                    .orElseThrow();
            assertTrue(embedStage.hosts().contains("127.0.0.1"),
                    "Expected 127.0.0.1 in stage hosts, got: " + embedStage.hosts());
            assertTrue(report.run().contentSentTo().contains("127.0.0.1"),
                    "Expected 127.0.0.1 in content_sent_to, got: " + report.run().contentSentTo());
        } finally {
            server.stop(0);
        }
    }

    private static final class PortOnlyEmbeddingModel implements EmbeddingModel {
        private final int port;

        PortOnlyEmbeddingModel(int port) {
            this.port = port;
        }

        @Override
        public Response<List<Embedding>> embedAll(List<TextSegment> textSegments) {
            try {
                HttpClient client = HttpClient.newBuilder()
                        .proxy(ProxySelector.getDefault())
                        .build();
                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create("http://127.0.0.1:" + port + "/embed"))
                        .GET()
                        .build();
                client.send(req, HttpResponse.BodyHandlers.discarding());
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
            List<Embedding> vectors = textSegments.stream()
                    .map(s -> Embedding.from(new float[] {0.1f, 0.2f}))
                    .toList();
            return Response.from(vectors);
        }
    }
}
