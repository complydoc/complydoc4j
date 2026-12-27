package io.github.complydoc4j.report;

import io.github.complydoc4j.chunks.ChunkInspector.ChunkReport;
import io.github.complydoc4j.hidden.ContentFinding;
import io.github.complydoc4j.sensitive.Scanner.UnscannedCategory;
import io.github.complydoc4j.sensitive.SensitiveMatch;
import java.util.List;
import java.util.Map;

/**
 * A complydoc report, in the shape of report schema 28: what {@code complydoc ui} opens and
 * {@code complydoc check} reads.
 *
 * <p>{@code run.tool_version} starts with
 * {@code complydoc4j}, so a reader can tell which version wrote a report.
 */
public record Report(
        Run run,
        List<Document> documents,
        List<Object> skipped,
        Object cost,
        Map<String, Object> aggregate,
        List<Limitation> limitations,
        List<String> stalenessWarnings,
        Map<String, Double> signalWeights,
        Masking configMasking,
        Object overall,
        List<Object> quickWins,
        Loader loader,
        Object loaderComparison,
        Object routing,
        Object verification,
        Object ignores,
        Object concepts,
        Object categories,
        Object evals,
        List<ChunkReport> chunks,
        Trace trace,
        Thresholds thresholds) {

    public static final int SCHEMA_VERSION = 28;

    public record Run(
            String toolVersion,
            int schemaVersion,
            String startedAt,
            String finishedAt,
            double durationSeconds,
            String target,
            List<String> componentsRun,
            String configDir,
            String configDigest,
            String offlineGuard,
            boolean revealUsed,
            boolean pageImagesUsed,
            boolean extractedTextUsed,
            boolean ocrCompareUsed,
            boolean ocrRequested,
            boolean ocrAvailable,
            boolean nerAvailable,
            String pythonVersion,
            Object monthlyVolume,
            String extractor,
            List<String> compareExtractors,
            List<String> compareEngines,
            int jobs,
            Object timeoutSeconds,
            Object sampledFrom,
            Object sampleSize,
            boolean passwordUsed,
            String reportDetail,
            int documentsReadAfterWorkerFailure,
            Object context,
            List<String> contentSentTo,
            int classifierMissedWorkers,
            int classifierCalls,
            Object verifyModel,
            Object verifyScope,
            int classifierFailures) {

        /** A run's record as complydoc4j writes it: one job, no network guard, no OCR, no names. */
        public static Run of(String startedAt, String finishedAt, double seconds, String target,
                io.github.complydoc4j.config.Config config, boolean reveal, boolean extractedText,
                List<String> contentSentTo) {
            return new Run(io.github.complydoc4j.Complydoc4j.TOOL, SCHEMA_VERSION, startedAt, finishedAt,
                    Math.round(seconds * 1000) / 1000.0, target, List.of("sensitive"), config.sourceDir(),
                    config.digest(), "not_armed", reveal, false, extractedText, false, false, false, false,
                    "Java " + System.getProperty("java.version"), null, target, List.of(), List.of(), 1, null, null,
                    null, false, "summary", 0, null, contentSentTo, 0, 0, null, null, 0);
        }

        /** This run, saying a different set of components ran. */
        public Run withComponents(List<String> components) {
            return new Run(toolVersion, schemaVersion, startedAt, finishedAt, durationSeconds, target, components,
                    configDir, configDigest, offlineGuard, revealUsed, pageImagesUsed, extractedTextUsed,
                    ocrCompareUsed, ocrRequested, ocrAvailable, nerAvailable, pythonVersion, monthlyVolume, extractor,
                    compareExtractors, compareEngines, jobs, timeoutSeconds, sampledFrom, sampleSize, passwordUsed,
                    reportDetail, documentsReadAfterWorkerFailure, context, contentSentTo, classifierMissedWorkers,
                    classifierCalls, verifyModel, verifyScope, classifierFailures);
        }

        /** This run, with OCR availability and request flags updated. */
        public Run withOcr(boolean requested, boolean available) {
            return new Run(toolVersion, schemaVersion, startedAt, finishedAt, durationSeconds, target, componentsRun,
                    configDir, configDigest, offlineGuard, revealUsed, pageImagesUsed, extractedTextUsed,
                    ocrCompareUsed, requested, available, nerAvailable, pythonVersion, monthlyVolume, extractor,
                    compareExtractors, compareEngines, jobs, timeoutSeconds, sampledFrom, sampleSize, passwordUsed,
                    reportDetail, documentsReadAfterWorkerFailure, context, contentSentTo, classifierMissedWorkers,
                    classifierCalls, verifyModel, verifyScope, classifierFailures);
        }

        /** This run, comparing {@code extractors} with {@code primary} as the baseline extractor. */
        public Run withCompareExtractors(String primary, List<String> extractors) {
            return new Run(toolVersion, schemaVersion, startedAt, finishedAt, durationSeconds, target, componentsRun,
                    configDir, configDigest, offlineGuard, revealUsed, pageImagesUsed, extractedTextUsed,
                    ocrCompareUsed, ocrRequested, ocrAvailable, nerAvailable, pythonVersion, monthlyVolume, primary,
                    extractors, compareEngines, jobs, timeoutSeconds, sampledFrom, sampleSize, passwordUsed,
                    reportDetail, documentsReadAfterWorkerFailure, context, contentSentTo, classifierMissedWorkers,
                    classifierCalls, verifyModel, verifyScope, classifierFailures);
        }
    }

    public record Masking(int revealTailChars, String maskChar, List<String> neverReveal) {}

    public record Thresholds(Map<String, Integer> bands, double similarEnough) {
        /** The readiness bands the Python package ships, so the viewer draws its scales the same. */
        public static Thresholds shipped() {
            return new Thresholds(Map.of("needs work", 25, "not ready", 0, "ready", 75, "workable", 50), 0.95);
        }
    }

    public record Limitation(String area, String statement, List<String> affected, String severity) {

        /** What a complydoc4j report leaves out, said once in every report it writes. */
        public static Limitation java() {
            return java(false);
        }

        public static Limitation java(boolean ocrEnabled) {
            boolean names = io.github.complydoc4j.sensitive.Detectors.isRegistered("token_classifier");
            String nameNote = names
                    ? "names are read with Veil 1 Mini in 32-bit precision, where the Python package reads in the precision the model was saved in, so scores can differ in the second decimal"
                    : "names are not looked for (add complydoc4j-onnx and call Veil.register() to enable Veil 1 Mini)";
            String ocrNote = ocrEnabled
                    ? "images and scanned PDF pages were read through OCR"
                    : "images are not read unless OCR is enabled via AuditOptions.withOcr(true)";
            return new Limitation("Pipeline", "Written by " + io.github.complydoc4j.Complydoc4j.TOOL
                    + ": " + nameNote + "; " + ocrNote
                    + "; routing uses the shipped rules and learned page model (without ruled-table detection).",
                    List.of(), "info");
        }
    }

    public record Loader(String name, int documentsReturned, Double seconds, List<Object> networkAttempts,
            String error, List<String> metadataKeys, Map<String, Object> failures, int cachedFiles,
            boolean networkAllowed, List<String> tags, List<Object> skipped, Object formats) {}

    public record Document(
            String path,
            String relativePath,
            String sha256,
            String format,
            int pageCount,
            boolean pageCountKnown,
            List<String> loadWarnings,
            Object cost,
            Object readiness,
            Sensitive sensitive,
            Object routing,
            Timing timing,
            List<PageText> extractedText,
            List<Extraction> extractions,
            List<MetadataFinding> metadataFindings,
            List<ContentFinding> contentFindings,
            List<Object> conceptFindings,
            int conceptsUnjudged,
            Object verification,
            boolean visibilityChecked,
            String visibilityNote,
            List<Object> ignored,
            List<String> pathExposures) {

        /** The same document with {@code value} as its cost. */
        public Document withCost(Object value) {
            return new Document(path, relativePath, sha256, format, pageCount, pageCountKnown, loadWarnings, value,
                    readiness, sensitive, routing, timing, extractedText, extractions, metadataFindings,
                    contentFindings, conceptFindings, conceptsUnjudged, verification, visibilityChecked,
                    visibilityNote, ignored, pathExposures);
        }
    }

    public record Sensitive(String path, List<SensitiveMatch> matches, List<SensitiveMatch> silent,
            List<UnscannedCategory> unscannedCategories, List<Integer> unreadablePages, int pagesScanned,
            boolean revealUsed, List<String> revealBlockedCategories, Map<String, String> modelsUsed) {}

    public record Timing(double readSeconds, double analyseSeconds, double scanSeconds, double totalSeconds,
            double secondsPerPage, String startedAt) {}

    public record PageText(int number, String source, int characters, String text, String ocrText, boolean truncated,
            Map<String, String> readings, String kept, Map<String, Object> costs, Map<String, Double> seconds,
            Map<String, Map<String, Integer>> tokens, Map<String, Object> imageTokens, Object visionEstimate,
            String maskedText, String maskedOcrText, Object maskedReadings) {}

    public record Extraction(String extractor, int characters, Double meanCoveragePct, double seconds,
            String granularity, boolean readsTables, Double similarity, boolean reordered) {}

    public record MetadataFinding(String key, String category, String label, String severity, String evidence,
            String masked, String revealed, Integer page) {}

    public record Trace(String name, String scan, double seconds, double overheadSeconds, List<Stage> stages,
            String kind, List<String> connectionsOutside, Map<String, String> libraries, String error,
            Map<String, String> unscanned) {}

    public record Stage(
            int index,
            String kind,
            String component,
            String module,
            String method,
            double seconds,
            List<String> tags,
            Map<String, Object> parameters,
            Integer documentsIn,
            Integer documentsOut,
            Integer charactersIn,
            Integer charactersOut,
            List<String> sources,
            String scanned,
            List<StageIdentifier> identifiers,
            Integer hidden,
            List<String> metadataKeys,
            List<String> metadataKeysAdded,
            List<String> pathKeys,
            List<String> connections,
            List<String> hosts,
            List<String> ids,
            Integer vectors,
            Integer dimensions,
            Integer chunks,
            Integer parent,
            double started,
            Integer tokensIn,
            Integer tokensOut,
            Double usd,
            String usdBasis,
            List<StagePreview> previews,
            boolean finished,
            String error,
            String traceback,
            List<StageDocument> documents,
            List<StageWarning> warnings) {}

    public record StageIdentifier(String fingerprint, String label, String masked, String severity, int occurrences,
            String evidence, List<Integer> items) {}

    public record StageDocument(String source, int items, int characters, int empty, List<String> identifiers) {}

    public record StagePreview(String source, Integer page, int characters, int tokens, String text,
            Map<String, String> metadata) {}

    public record StageWarning(String code, String message, List<String> sources) {}
}
