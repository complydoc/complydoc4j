package io.github.complydoc4j;

import io.github.complydoc4j.config.Config;
import io.github.complydoc4j.config.ConfigLoader;
import io.github.complydoc4j.evals.Evals;
import io.github.complydoc4j.hidden.ContentFinding;
import io.github.complydoc4j.hidden.HiddenCheck;
import io.github.complydoc4j.read.DocumentReader;
import io.github.complydoc4j.read.Ocr;
import io.github.complydoc4j.report.Aggregates;
import io.github.complydoc4j.report.DocumentAudit;
import io.github.complydoc4j.report.Item;
import io.github.complydoc4j.report.Json;
import io.github.complydoc4j.report.Limitations;
import io.github.complydoc4j.report.ReaderCompare;
import io.github.complydoc4j.report.Report;
import io.github.complydoc4j.sensitive.Scanner;
import io.github.complydoc4j.sensitive.SensitiveMatch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * complydoc for Java, with no framework attached.
 *
 * <pre>{@code
 * Complydoc4j.scanText("IBAN: GB29 NWBK 6016 1331 9268 19")   // the identifiers, masked
 * Complydoc4j.maskText(prompt)                                 // the text with them masked
 * Complydoc4j.findHidden(retrievedChunk)                       // invisible text, planted instructions
 * Complydoc4j.audit(items, "my-loader")                        // a report complydoc ui opens
 * }</pre>
 *
 * <p>The same rules as the Python package, read from the same configuration files, and the
 * same report. Integrations, such as the one for LangChain4j, build on these.
 */
public final class Complydoc4j {

    /** The version included in {@code run.tool_version}. */
    public static final String VERSION = "0.1.2";

    public static final String TOOL = "complydoc4j " + VERSION;

    private Complydoc4j() {}

    /**
     * One call that gives a document's text safe to hand to a model, as {@code cd.load} does: identifiers
     * masked and hidden instructions taken out, read page by page. Same answer as
     * {@code Gateway.create().read(path)}.
     */
    public static Gateway.Result load(Path path) throws IOException {
        return load(path, Gateway.create());
    }

    /** As {@link #load(Path)}, read with {@code gateway}. */
    public static Gateway.Result load(Path path, Gateway gateway) throws IOException {
        Path file = expandHome(path);
        if (!Files.isRegularFile(file)) {
            throw new java.io.FileNotFoundException("no such file: " + file);
        }
        return gateway.read(file);
    }

    /**
     * A string is text to clean unless it names a file, as in {@code cd.load}. A string that reads like a file
     * name but is not a file throws {@link java.io.FileNotFoundException}, so a typo is not read as text.
     */
    public static Gateway.Result load(String source) throws IOException {
        return load(source, Gateway.create());
    }

    /** As {@link #load(String)}, read with {@code gateway}. */
    public static Gateway.Result load(String source, Gateway gateway) throws IOException {
        if (namesAFile(source)) {
            return load(Path.of(source), gateway);
        }
        return gateway.filter(source);
    }

    private static Path expandHome(Path path) {
        if (!path.startsWith("~")) {
            return path;
        }
        Path home = Path.of(System.getProperty("user.home"));
        return path.getNameCount() == 1 ? home : home.resolve(path.subpath(1, path.getNameCount()));
    }

    private static boolean namesAFile(String text) {
        if (text.length() > 1024 || text.contains("\n")) {
            return false;
        }
        try {
            if (Files.isRegularFile(expandHome(Path.of(text)))) {
                return true;
            }
        } catch (RuntimeException e) {
            return false;
        }
        boolean space = text.strip().chars().anyMatch(Character::isWhitespace);
        if (space && !text.contains("/")) {
            return false;
        }
        return !io.github.complydoc4j.report.DocumentAudit.formatOf(text).equals("other");
    }

    /** Personal and financial identifiers in {@code text}, masked. */
    public static List<SensitiveMatch> scanText(String text) {
        return Scanner.scanText(text, ConfigLoader.shipped().sensitive()).matches();
    }

    /** {@code text} with each identifier masked, strongest evidence first. */
    public static String maskText(String text) {
        return Scanner.maskText(text, ConfigLoader.shipped()).text();
    }

    /** Invisible characters and instruction-like passages in {@code text}. */
    public static List<ContentFinding> findHidden(String text) {
        return HiddenCheck.findHidden(text, ConfigLoader.shipped(), false);
    }

    /**
     * Audit documents already read, by whatever reader: grouped by the file each names in its
     * metadata ({@code source}, {@code file_path}, {@code filename} or {@code file_name}), and
     * scanned for identifiers and hidden text.
     */
    public static Report audit(List<Item> documents, String reader) {
        return audit(documents, reader, ConfigLoader.shipped());
    }

    public static Report audit(List<Item> documents, String reader, Config config) {
        OffsetDateTime started = OffsetDateTime.now(ZoneOffset.UTC);
        long began = System.nanoTime();
        List<Report.Document> audited = DocumentAudit.audit(documents, reader, config, false, true);
        double seconds = (System.nanoTime() - began) / 1e9;
        return assemble(started, seconds, reader, config, false, audited, List.of(), Aggregates.of(audited), null);
    }

    /** Formats the Python package reads and complydoc4j does not yet: listed as skipped, never left out silently. */
    private static final List<String> NOT_YET = List.of("image");

    /** Options for {@link #audit(Path, AuditOptions)}. OCR stays opt-in so default audits stay fast and native-free. */
    public record AuditOptions(Config config, boolean reveal, boolean ocr, Ocr ocrEngine) {

        public static AuditOptions defaults() {
            return new AuditOptions(ConfigLoader.shipped(), false, false, null);
        }

        public AuditOptions withConfig(Config value) {
            return new AuditOptions(value, reveal, ocr, ocrEngine);
        }

        public AuditOptions withReveal(boolean value) {
            return new AuditOptions(config, value, ocr, ocrEngine);
        }

        public AuditOptions withOcr(boolean value) {
            return new AuditOptions(config, reveal, value, ocrEngine);
        }

        public AuditOptions withOcrEngine(Ocr value) {
            return new AuditOptions(config, reveal, true, value);
        }

        Config effectiveConfig() {
            return config != null ? config : ConfigLoader.shipped();
        }
    }

    /**
     * Audit a folder, or one file, as {@code complydoc audit} does with {@code --security}:
     * every PDF, Word, Excel, PowerPoint, HTML, email, text and Markdown file in it, its subfolders included, read by
     * complydoc4j's own readers and checked for identifiers and hidden text.
     */
    public static Report audit(Path target) throws IOException {
        return audit(target, AuditOptions.defaults());
    }

    public static Report audit(Path target, Config config, boolean reveal) throws IOException {
        return audit(target, new AuditOptions(config, reveal, false, null));
    }

    public static Report audit(Path target, AuditOptions options) throws IOException {
        AuditOptions opts = options != null ? options : AuditOptions.defaults();
        Config config = opts.effectiveConfig();
        boolean reveal = opts.reveal();
        boolean ocrRequested = opts.ocr();
        Ocr ocrEngine = ocrRequested ? (opts.ocrEngine() != null ? opts.ocrEngine() : Ocr.tesseract()) : null;
        boolean ocrAvailable = ocrEngine != null && ocrEngine.available();
        Ocr activeOcr = ocrAvailable ? ocrEngine : null;

        OffsetDateTime started = OffsetDateTime.now(ZoneOffset.UTC);
        long began = System.nanoTime();
        Path root = Files.isDirectory(target) ? target : target.toAbsolutePath().getParent();
        List<Path> files;
        if (Files.isDirectory(target)) {
            try (Stream<Path> walk = Files.walk(target)) {
                files = walk.filter(Files::isRegularFile)
                        .sorted(Comparator.comparing(p -> root.relativize(p).toString())).toList();
            }
        } else {
            files = List.of(target.toAbsolutePath());
        }
        List<Report.Document> documents = new ArrayList<>();
        List<Object> skipped = new ArrayList<>();
        for (Path file : files) {
            String relative = root.relativize(file).toString().replace('\\', '/');
            String format = DocumentAudit.formatOf(file.toString());
            if (!DocumentReader.supported(file, ocrAvailable)) {
                if (NOT_YET.contains(format)) {
                    String detail = ocrRequested
                            ? "OCR was requested, but " + ocrEngine.engineName() + " is not available on PATH"
                            : "complydoc4j does not read " + format
                                    + " files unless OCR is enabled (AuditOptions.withOcr(true))";
                    skipped.add(new Skip(relative, "unsupported", detail));
                }
                continue;
            }
            try {
                documents.add(DocumentAudit.auditFile(file, root, config, reveal, true, activeOcr));
            } catch (IOException | RuntimeException e) {
                skipped.add(new Skip(relative, "unreadable", e.getClass().getSimpleName() + ": " + e.getMessage()));
            }
        }
        double seconds = (System.nanoTime() - began) / 1e9;
        Map<String, Object> aggregate = new java.util.LinkedHashMap<>(Aggregates.of(documents));
        aggregate.put("documents_skipped", skipped.size());
        Path evalsFile = Evals.find(target);
        Evals.Summary evals = evalsFile == null ? null : Evals.score(evalsFile, DocumentReader.NAME, documents);
        return assemble(started, seconds, target.toString(), config, reveal, documents, skipped, aggregate, evals,
                ocrRequested, ocrAvailable, List.of());
    }

    /**
     * Compare two or more readers' extractions of the same documents (for example two Java parsers,
     * or a Java reader and a Python report loaded via {@link #readingsFromReport(Path)}) so
     * {@code complydoc ui} opens every shared page in its side-by-side diff view.
     */
    public static Report compare(Map<String, List<Item>> readings) {
        return compare(readings, ConfigLoader.shipped(), false);
    }

    public static Report compare(Map<String, List<Item>> readings, Config config, boolean reveal) {
        if (readings == null || readings.isEmpty()) {
            throw new IllegalArgumentException("readings must contain at least one reader");
        }
        OffsetDateTime started = OffsetDateTime.now(ZoneOffset.UTC);
        long began = System.nanoTime();
        Map.Entry<String, List<Item>> first = readings.entrySet().iterator().next();
        String baseline = first.getKey();
        List<Report.Document> baseDocs = DocumentAudit.audit(first.getValue(), baseline, config, reveal, true);
        List<Report.Document> compared = ReaderCompare.attachReadings(baseline, baseDocs, readings, config, reveal);
        double seconds = (System.nanoTime() - began) / 1e9;
        List<String> names = new ArrayList<>(readings.keySet());
        return assemble(started, seconds, baseline, config, reveal, compared, List.of(),
                Aggregates.of(compared), null, false, false, names);
    }

    /** Extract per-page {@link Item}s from an existing complydoc (Python) or complydoc4j report JSON. */
    public static Map<String, List<Item>> readingsFromReport(Path reportJson) throws IOException {
        return ReaderCompare.readingsFromReport(reportJson);
    }

    private static Report assemble(OffsetDateTime started, double seconds, String reader, Config config,
            boolean reveal, List<Report.Document> documents, List<Object> skipped, Map<String, Object> aggregate,
            Evals.Summary evals) {
        return assemble(started, seconds, reader, config, reveal, documents, skipped, aggregate, evals,
                false, false, List.of());
    }

    private static Report assemble(OffsetDateTime started, double seconds, String reader, Config config,
            boolean reveal, List<Report.Document> documents, List<Object> skipped, Map<String, Object> aggregate,
            Evals.Summary evals, boolean ocrRequested, boolean ocrAvailable, List<String> compareExtractors) {
        DateTimeFormatter format = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssxxx");
        Config.Masking masking = config.sensitive().masking();
        List<String> components = List.of("cost", "readiness", "sensitive");
        var skippedFiles = skips(skipped);
        Report.Run run = Report.Run.of(started.format(format), started.plusNanos((long) (seconds * 1e9)).format(format),
                seconds, reader, config, reveal, true, List.of())
                .withComponents(components)
                .withOcr(ocrRequested, ocrAvailable);
        if (!compareExtractors.isEmpty()) {
            run = run.withCompareExtractors(reader, compareExtractors);
        }
        io.github.complydoc4j.cost.CostReport.Costed costed = io.github.complydoc4j.cost.CostReport.attach(documents);
        List<Report.Limitation> lims = new ArrayList<>(Limitations.of(components, reveal, documents, skippedFiles));
        if (ocrRequested && !ocrAvailable) {
            lims.add(new Report.Limitation("OCR",
                    "OCR was requested, but tesseract is not installed on PATH; images and scanned PDF pages were not read.",
                    List.of(), "important"));
        }
        lims.add(Report.Limitation.java(ocrRequested && ocrAvailable));
        return new Report(run, costed.documents(), skipped, costed.section(), aggregate, lims,
                Limitations.staleness(io.github.complydoc4j.cost.Pricing.shipped(), java.time.LocalDate.now()),
                io.github.complydoc4j.readiness.Readiness.signalWeights(),
                new Report.Masking(masking.revealTailChars(), masking.maskChar(), masking.neverReveal()),
                io.github.complydoc4j.report.Overall.of(costed.documents()),
                io.github.complydoc4j.report.QuickWins.of(costed.documents(), skippedFiles, costed.section()),
                null, null, costed.routing(), null, null, null, null, evals, null, null,
                Report.Thresholds.shipped());
    }

    /** A file the audit did not read, and why. */
    public record Skip(String path, String reason, String detail) {}

    /**
     * Write a safe copy of {@code path} into {@code outDir} and say what was done to it: identifiers masked and
     * metadata removed. A PDF has its metadata stripped, and with {@code rasterise} each page is rendered to an
     * image and the file rebuilt from those, which removes the text layer.
     */
    public static io.github.complydoc4j.clean.CleanResult cleanDocument(Path path, Path outDir, Config config,
            boolean rasterise) throws IOException {
        return io.github.complydoc4j.clean.Cleaner.clean(path, outDir, config, rasterise);
    }

    public static io.github.complydoc4j.clean.CleanResult cleanDocument(Path path, Path outDir) throws IOException {
        return cleanDocument(path, outDir, io.github.complydoc4j.config.ConfigLoader.shipped(), false);
    }

    /**
     * Everywhere {@code value} was found in the reports under {@code sources} ({@code .complydoc} when none is
     * given): each document, pipeline step and host it reached, and for a vector store the IDs of the items holding
     * it. The map is the one complydoc's {@code Trail.to_dict()} returns.
     */
    public static Map<String, Object> findValue(String value, Path... sources) throws IOException {
        return Ledger.findValue(value, io.github.complydoc4j.config.ConfigLoader.shipped(), sources);
    }

    /** Write a report where {@code complydoc ui} finds it, or anywhere else. */
    public static Path write(Report report, Path path) {
        return Json.write(report, path);
    }

    private static List<io.github.complydoc4j.report.QuickWins.Skipped> skips(List<Object> skipped) {
        List<io.github.complydoc4j.report.QuickWins.Skipped> out = new ArrayList<>();
        for (Object item : skipped) {
            if (item instanceof Skip s) {
                out.add(new io.github.complydoc4j.report.QuickWins.Skipped(s.path(), s.reason(), s.detail()));
            }
        }
        return out;
    }
}
