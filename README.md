# complydoc4j

[complydoc](https://github.com/complydoc/complydoc) for Java. It finds the personal and
financial identifiers in your documents, the text a reader doesn't see but a model does,
and the passages written as instructions to a model. It also shows what each step of an
ingestion pipeline did to all of them.

It writes the same report as complydoc, so `complydoc ui` opens it and `complydoc check`
runs your policies on it. The rules come from the same files (`sensitive.yaml`,
`hidden.yaml`), and CI checks the answers against the Python package's own.

## Architecture

![Complydoc4j  /  Java modules. Read each column from top to bottom. Module paths below omit the complydoc4j- prefix.](.github/images/architecture.svg)

## Modules

| Module | What it is |
| --- | --- |
| `complydoc4j-core` | Identifier scanning with checksum validators, masking, fingerprints, hidden-text checks, chunk inspection and the report writer. No framework attached. |
| `complydoc4j-langchain4j` | Observes a LangChain4j ingestion. Each splitter, transformer, embedding call and embedding store becomes a stage of the trace. |
| `complydoc4j-onnx` | The Veil models read with ONNX Runtime: names and other personal data, and passages written as instructions to a model. The model files are not in the jar. |
| `complydoc4j-conformance` | The suite that checks the Java answers against the Python package's, on the same input. |

Java 17 or later.

complydoc4j isn't on Maven Central yet. Until it is, install it from a clone with
`mvn install`, then depend on `io.github.complydoc:complydoc4j-langchain4j` (or
`complydoc4j-core`) at `0.1.2`.

## With no framework

```java
Complydoc4j.scanText("IBAN: GB29 NWBK 6016 1331 9268 19");  // the identifiers, masked
Complydoc4j.maskText(prompt);                               // the text, identifiers masked
Complydoc4j.findHidden(retrievedChunk);                     // invisible text, planted instructions

Report report = Complydoc4j.audit(Path.of("contracts"));  // a folder of documents, checked
                                                          // against its .complydoc-evals.yaml
Report withOcr = Complydoc4j.audit(Path.of("contracts"),
        Complydoc4j.AuditOptions.defaults().withOcr(true)); // opt-in Tesseract OCR for images & scanned PDFs
Report read = Complydoc4j.audit(items, "my-reader");      // documents you have already read
Report diff = Complydoc4j.compare(Map.of("pdfbox", a, "tika", b)); // side-by-side readings for complydoc ui
Complydoc4j.write(report, Path.of(".complydoc/contracts.json"));
```

## Load a document safely

```java
Gateway.Result doc = Complydoc4j.load(Path.of("contracts/acme.pdf"));
doc.text();      // identifiers masked, hidden instructions taken out
doc.verdict();   // READY, CAREFUL, STOP or UNREAD
Load.documents(loader.load());   // LangChain4j documents, each cleaned, metadata kept
```

## The gateway

One object between your documents and any model, agent or tool: identifiers masked, hidden
passages and instructions to a model taken out, the same answer as `cd.Gateway` in Python.

```java
Gateway gateway = Gateway.create();
Gateway.Result safe = gateway.filter(retrievedChunk);    // any text
Gateway.Result file = gateway.read(Path.of("contract.pdf"));
send(safe.text());                                        // safe.verdict(), safe.summary()

gateway.blocking().filter(text);                          // throws Gateway.Blocked on a planted instruction
gateway.unmasked().undetected().read(path);               // read and judge a file without changing its text
```

A citation in the cleaned text can be found again in the original: `result.originalSpan(start, end, page)`
gives the slice of the original page a slice of the cleaned text covers, and `result.removedSpans()` lists what
was taken out, never with its text. `gateway.managedPolicy(policy)` blocks by an organisation's rules even when
the gateway is not `blocking()`, and `gateway.auditLog(path)` appends one JSONL line per call without values or
text (`COMPLYDOC_MANAGED_POLICY` and `COMPLYDOC_AUDIT_LOG` set both for every gateway).

## The Veil models

`complydoc4j-onnx` reads the Veil models with ONNX Runtime, in Java and with no call to Python:

```java
try (Veil veil = Veil.useInstalled()) {          // whichever Veil model is on this machine
    Complydoc4j.scanText("O contrato foi assinado por João Pedro Almeida.");   // names are found
    Complydoc4j.findHidden(passage);              // passages are scored with Veil Instructions Mini
}
```

The weights are not in the jar. Fetch the INT8 ONNX builds, which Java reads as they are:

```bash
complydoc download-model veil-mini --onnx
complydoc download-model veil-instructions-mini --onnx
```

To read a PyTorch download instead, write the ONNX file beside it (`scripts/export_onnx.py`, which needs
`pip install torch transformers onnx`).

Nothing is downloaded by Java and nothing reaches a network. Without a model, names are reported as not looked for.

## LangChain4j

Change `EmbeddingStoreIngestor.builder()` to `observation.ingestor()`:

```java
try (Observation observation = Observation.start("contracts-ingest")) {
    List<Document> documents = observation.load("FileSystemDocumentLoader",
            () -> FileSystemDocumentLoader.loadDocuments(folder, parser));
    observation.ingestor()
            .documentSplitter(DocumentSplitters.recursive(800, 80))
            .embeddingModel(model)
            .embeddingStore(store)
            .build()
            .ingest(documents);
}
```

When the block closes, the report is written to `.complydoc/contracts-ingest-<time>.json`.
Then run `complydoc ui` to open it. Components used outside an ingestor can be wrapped one
at a time: `observation.splitter(...)`, `observation.embeddingModel(...)`,
`observation.embeddingStore(...)`.

Nothing is scanned while the pipeline runs, so the stage timings are the pipeline's own.
Observing never breaks the pipeline. If complydoc4j itself fails, the failure is reported
as a warning. If the pipeline throws, the exception is recorded and thrown on.

`samples/langchain4j-ingest` is a runnable ingestion of three documents, with an in-process
embedding model so nothing leaves the machine.

## What the Java version leaves out

The report has the same shape, and these sections are null or empty:

- **Names and organisations**, unless the Veil models are on the machine and `Veil.useInstalled()` is called
  (module `complydoc4j-onnx`). Python reads these with a statistical model; without one the report lists them as
  not looked for, as Python does when its name model isn't installed.
- **Part of routing.** The rules and the tiers are there, including the learned page model, but ruled tables and the
  share of invisible text are not measured, so the model reads them as absent on a PDF, and choosing a reader for each
  page (`routing.readers`) is not done: its model takes a 224-pixel thumbnail as pdfium draws it, and a page drawn by
  PDFBox would give different numbers, so it throws rather than answer differently from Python.
- **Pictures on pages with text** (`ocr_pictures`), which need OCR alongside an existing text layer.
- **Images and scanned PDFs (opt-in).** By default, images are listed under `skipped` so audits keep zero native
  dependencies. Pass `Complydoc4j.AuditOptions.defaults().withOcr(true)` (with `tesseract` on `PATH`, or a custom
  `Ocr` implementation) to read image files and scanned PDF pages.
- **Outbound network hosts.** `Observation` observes live outbound URIs through a scoped `ProxySelector` wrapper
  (compatible with Java 17, 21 and 25) and merges them with endpoints found in component settings. Calls that bypass
  Java's default `ProxySelector` are not intercepted.

`run.tool_version` starts with `complydoc4j`, so a reader can tell which version wrote a
report.

## Conformance

`complydoc4j-conformance` holds what the Python package answered on the shared fixtures:

- every validator's verdict on about 7,800 values
- a folder of PDF, Word and Excel files, audited by each side's own readers: the same
  identifiers, the same hidden passages with the same reasons, and the same evals, near
  misses scored to the same four decimals
- the scans, masking and hidden-text findings on each fixture and each of its paragraphs
- the full report `cd.observe` wrote for the same pipeline

The Java answers have to be the same, field by field. The only exceptions are fields that
differ on purpose, such as timings, IDs and versions.

To refresh the golden data from a complydoc checkout:

```bash
scripts/update-golden.sh ../complydoc
```

## Contributing

Branches, pull requests and releases work as in complydoc. See [CONTRIBUTING.md](CONTRIBUTING.md),
and [CHANGELOG.md](CHANGELOG.md) for what each release changed.

## Licence

MIT
