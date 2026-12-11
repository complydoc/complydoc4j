package io.github.complydoc4j;

import io.github.complydoc4j.config.Config;
import io.github.complydoc4j.config.ConfigLoader;
import io.github.complydoc4j.evals.Evals;
import io.github.complydoc4j.hidden.ContentFinding;
import io.github.complydoc4j.hidden.HiddenCheck;
import io.github.complydoc4j.read.DocumentReader;
import io.github.complydoc4j.report.Aggregates;
import io.github.complydoc4j.report.DocumentAudit;
import io.github.complydoc4j.report.Item;
import io.github.complydoc4j.report.Json;
import io.github.complydoc4j.report.Limitations;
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

    /** The version a report records, as {@code run.tool_version}: {@code complydoc4j 0.1.1}. */
    public static final String VERSION = "0.1.1";

    public static final String TOOL = "complydoc4j " + VERSION;

    private Complydoc4j() {}

    /** Personal and financial identifiers in {@code text}, masked. */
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
        Path file = path.startsWith("~") ? Path.of(System.getProperty("user.home")).resolve(path.subpath(1, path.getNameCount())) : path;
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

    private static boolean namesAFile(String text) {
        if (text.length() > 1024 || text.contains("\n")) {
            return false;
        }
        try {
            if (Files.isRegularFile(Path.of(text))) {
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
        DateTimeFormatter format = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssxxx");
        Config.Masking masking = config.sensitive().masking();
        Report.Run run = Report.Run.of(started.format(format),
                started.plusNanos((long) (seconds * 1e9)).format(format), seconds, reader, config, false, true,
                List.of());
        io.github.complydoc4j.cost.CostReport.Costed costed = io.github.complydoc4j.cost.CostReport.attach(audited);
        run = run.withComponents(List.of("cost", "readiness", "sensitive"));
        return new Report(run, costed.documents(), List.of(), costed.section(), Aggregates.of(audited),
                limitations(List.of("cost", "readiness", "sensitive"), false, audited, List.of()),
                Limitations.staleness(io.github.complydoc4j.cost.Pricing.shipped(), java.time.LocalDate.now()),
                io.github.complydoc4j.readiness.Readiness.signalWeights(),
                new Report.Masking(masking.revealTailChars(), masking.maskChar(),
                        masking.neverReveal()),
                io.github.complydoc4j.report.Overall.of(costed.documents()),
                io.github.complydoc4j.report.QuickWins.of(costed.documents(), List.of(), costed.section()), null, null, costed.routing(), null, null, null, null, null, null,
                null, Report.Thresholds.shipped());
    }

    /** Formats the Python package reads and complydoc4j does not yet: listed as skipped, never left out silently. */
    private static final List<String> NOT_YET = List.of("image");

    /**
     * Audit a folder, or one file, as {@code complydoc audit} does with {@code --security}:
     * every PDF, Word, Excel, PowerPoint, HTML, email, text and Markdown file in it, its subfolders included, read by
     * complydoc4j's own readers and checked for identifiers and hidden text.
     */
    public static Report audit(Path target) throws IOException {
        return audit(target, ConfigLoader.shipped(), false);
    }

    public static Report audit(Path target, Config config, boolean reveal) throws IOException {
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
            if (!DocumentReader.supported(file)) {
                if (NOT_YET.contains(format)) {
                    skipped.add(new Skip(relative, "unsupported", "complydoc4j does not read " + format
                            + " files yet: they need OCR, which complydoc in Python runs"));
                }
                continue;
            }
            try {
                documents.add(DocumentAudit.auditFile(file, root, config, reveal, true));
            } catch (IOException | RuntimeException e) {
                skipped.add(new Skip(relative, "unreadable", e.getClass().getSimpleName() + ": " + e.getMessage()));
            }
        }
        double seconds = (System.nanoTime() - began) / 1e9;
        DateTimeFormatter format = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssxxx");
        Config.Masking masking = config.sensitive().masking();
        Report.Run run = Report.Run.of(started.format(format), started.plusNanos((long) (seconds * 1e9)).format(format),
                seconds, target.toString(), config, reveal, true, List.of());
        Map<String, Object> aggregate = new java.util.LinkedHashMap<>(Aggregates.of(documents));
        aggregate.put("documents_skipped", skipped.size());
        // The facts at the top of the folder, checked against the text each document kept.
        Path evalsFile = Evals.find(target);
        Evals.Summary evals = evalsFile == null ? null : Evals.score(evalsFile, DocumentReader.NAME, documents);
        io.github.complydoc4j.cost.CostReport.Costed costed = io.github.complydoc4j.cost.CostReport.attach(documents);
        run = run.withComponents(List.of("cost", "readiness", "sensitive"));
        return new Report(run, costed.documents(), skipped, costed.section(), aggregate,
                limitations(List.of("cost", "readiness", "sensitive"), reveal, documents, skips(skipped)),
                Limitations.staleness(io.github.complydoc4j.cost.Pricing.shipped(), java.time.LocalDate.now()),
                io.github.complydoc4j.readiness.Readiness.signalWeights(),
                new Report.Masking(masking.revealTailChars(), masking.maskChar(), masking.neverReveal()),
                io.github.complydoc4j.report.Overall.of(costed.documents()),
                io.github.complydoc4j.report.QuickWins.of(costed.documents(), skips(skipped), costed.section()), null, null, costed.routing(), null, null, null, null, evals, null, null,
                Report.Thresholds.shipped());
    }

    /** A file the audit did not read, and why. */
    public record Skip(String path, String reason, String detail) {}

    /** Write a report where {@code complydoc ui} finds it, or anywhere else. */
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

    private static List<Report.Limitation> limitations(List<String> components, boolean reveal,
            List<Report.Document> documents, List<io.github.complydoc4j.report.QuickWins.Skipped> skipped) {
        List<Report.Limitation> out = new ArrayList<>(Limitations.of(components, reveal, documents, skipped));
        out.add(Report.Limitation.java());
        return out;
    }
}
