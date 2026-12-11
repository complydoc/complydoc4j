package io.github.complydoc4j.readiness;

import com.optimaize.langdetect.LanguageDetector;
import com.optimaize.langdetect.LanguageDetectorBuilder;
import com.optimaize.langdetect.ngram.NgramExtractors;
import com.optimaize.langdetect.profiles.LanguageProfileReader;
import com.optimaize.langdetect.text.CommonTextObjectFactories;
import io.github.complydoc4j.report.Json;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extraction readiness: each signal measures one nameable property of a document, is rated by
 * {@code readiness.yaml}, and the ratings are combined into a weighted score, as complydoc does.
 *
 * <p>Signals that need what complydoc4j does not read (table structure, OCR confidence, a rasterised page
 * for skew) say so, as complydoc says it of an extractor that does not provide them: they are not applicable,
 * and left out of the score.
 */
public final class Readiness {

    /** A page as the signals see it. */
    public record Page(int number, String text, String textSource, double widthPt, double heightPt, int rotation,
            Set<String> fonts, Boolean embeddedFonts, Double textCoveragePct, Double imageCoveragePct, Double dpi,
            Integer columns) {
        public double area() {
            return Math.max(0, widthPt) * Math.max(0, heightPt);
        }
    }

    /** A document as the signals see it. */
    public record Subject(String path, String format, List<Page> pages, boolean encrypted, int acroformFields) {
        String fullText() {
            return String.join("\n", pages.stream().map(Page::text).toList());
        }
    }

    /** What a signal returns: a value, how it reads, and the numbers behind it, or why it does not apply. */
    record Measurement(Object value, String display, Map<String, Object> detail, String notApplicable) {
        static Measurement na(String reason) {
            return new Measurement(null, "not applicable", Map.of(), reason);
        }

        static Measurement of(Object value, String display, Map<String, Object> detail) {
            return new Measurement(value, display, detail, null);
        }
    }

    private interface Signal {
        String id();

        String name();

        String unit();

        String why();

        Set<String> appliesTo();

        Measurement measure(Subject subject);
    }

    private record Def(String id, String name, String unit, String why, Set<String> appliesTo,
            java.util.function.Function<Subject, Measurement> measure) implements Signal {
        @Override
        public Measurement measure(Subject subject) {
            return measure.apply(subject);
        }
    }

    private static final Set<String> ALL = Set.of("pdf", "image", "docx", "xlsx", "pptx", "html", "markdown", "text",
            "email", "other");
    private static final Set<String> PDF = Set.of("pdf");
    private static final Set<String> PDF_IMAGE = Set.of("pdf", "image");
    private static final Set<String> PDF_DOCX = Set.of("pdf", "docx");
    private static final String NO_TABLES =
            "the extractor this run used does not read table structure, so nothing looked for tables on this document";

    private static final List<Signal> SIGNALS = signals();

    private Readiness() {}

    // ---- analysis -----------------------------------------------------------------------------------------

    /** The readiness of one document, as the report writes it. */
    public static Map<String, Object> analyse(Subject subject) {
        ReadinessConfig config = ReadinessConfig.shipped();
        List<Result> results = new ArrayList<>();
        List<String> unconfigured = new ArrayList<>();
        for (Signal signal : SIGNALS.stream().sorted(Comparator.comparing(Signal::id)).toList()) {
            ReadinessConfig.SignalConfig settings = config.signal(signal.id());
            if (settings == null) {
                unconfigured.add(signal.id());
            } else if (!settings.enabled()) {
                continue;
            }
            if (!signal.appliesTo().contains(subject.format())) {
                String formats = String.join(", ", new TreeSet<>(signal.appliesTo()));
                String article = "aeiou".indexOf(Character.toLowerCase(subject.format().charAt(0))) >= 0 ? "an" : "a";
                results.add(result(signal, settings, "not_applicable", Measurement.na("this signal is only meaningful for "
                        + formats + " files, and this is " + article + " " + subject.format() + " file"), null));
                continue;
            }
            Measurement measurement;
            try {
                measurement = signal.measure(subject);
            } catch (RuntimeException e) {
                results.add(result(signal, settings, "error", new Measurement(null, "could not be measured", Map.of(),
                        null), e.getClass().getSimpleName() + ": " + e.getMessage()));
                continue;
            }
            results.add(result(signal, settings, measurement.notApplicable() != null ? "not_applicable" : "measured",
                    measurement, null));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("path", subject.path());
        out.put("format", subject.format());
        out.put("signals", results.stream().map(Result::json).toList());
        out.put("score", score(results, config.scoring()));
        out.put("unconfigured_signals", unconfigured);
        return out;
    }

    /** Each signal's weight, as the report prints it beside the score. */
    public static Map<String, Double> signalWeights() {
        Map<String, Double> weights = new TreeMap<>();
        ReadinessConfig.shipped().signals().forEach((id, signal) -> {
            if (signal.enabled()) {
                weights.put(id, signal.weight());
            }
        });
        return weights;
    }

    /** The score, for the overall figure. */
    public static Double scoreOf(Map<String, Object> readiness) {
        return readiness.get("score") instanceof Map<?, ?> m && m.get("value") instanceof Number n ? n.doubleValue()
                : null;
    }

    private record Result(String id, String name, String status, Object value, String display, String unit,
            String why, String rating, double weight, Map<String, Object> detail, String reason) {

        boolean counts() {
            return status.equals("measured") && rating != null;
        }

        Map<String, Object> json() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", id);
            out.put("name", name);
            out.put("status", status);
            out.put("value", value);
            out.put("display", display);
            out.put("unit", unit);
            out.put("why", why);
            out.put("rating", rating);
            out.put("weight", weight);
            out.put("detail", detail);
            out.put("reason", reason);
            return out;
        }
    }

    private static Result result(Signal signal, ReadinessConfig.SignalConfig settings, String status,
            Measurement measurement, String reason) {
        String rating = status.equals("measured") && settings != null ? settings.rate(measurement.value()) : null;
        return new Result(signal.id(), signal.name(), status, measurement.value(),
                measurement.display().isEmpty() ? "-" : measurement.display(), signal.unit(),
                settings != null && settings.why() != null ? settings.why() : signal.why(), rating,
                settings == null ? 0.0 : settings.weight(), measurement.detail(),
                reason != null ? reason : measurement.notApplicable());
    }

    // ---- the score ----------------------------------------------------------------------------------------

    private static final Map<String, Integer> BANDS = new LinkedHashMap<>();

    static {
        BANDS.put("ready", 75);
        BANDS.put("workable", 50);
        BANDS.put("needs work", 25);
        BANDS.put("not ready", 0);
    }

    /** The band a score falls in, worded so it reads the same way round as the number. */
    public static String band(double value) {
        for (Map.Entry<String, Integer> band : BANDS.entrySet()) {
            if (value >= band.getValue()) {
                return band.getKey();
            }
        }
        return "not ready";
    }

    private static Map<String, Object> score(List<Result> results, ReadinessConfig.Scoring config) {
        if (!config.enabled()) {
            return null;
        }
        List<Result> counted = results.stream().filter(r -> r.counts() && r.weight() > 0).toList();
        int excluded = results.size() - counted.size();
        if (counted.isEmpty()) {
            return null;
        }
        double total = counted.stream().mapToDouble(Result::weight).sum();
        if (total <= 0) {
            return null;
        }
        List<Object> components = new ArrayList<>();
        double accumulated = 0.0;
        for (Result result : counted) {
            double normalised = result.weight() / total;
            double points = result.rating() == null ? 0.0 : config.ratingPoints().getOrDefault(result.rating(), 0.0);
            double contribution = normalised * points;
            accumulated += contribution;
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("signal_id", result.id());
            c.put("name", result.name());
            c.put("rating", result.rating());
            c.put("raw_weight", round(result.weight(), 4));
            c.put("normalised_weight", round(normalised, 4));
            c.put("points", points);
            c.put("contribution", round(contribution * 100, 2));
            components.add(c);
        }
        double value = round(accumulated * 100, 1);
        int totalSignals = counted.size() + excluded;
        boolean low = totalSignals > 0 && counted.size() < totalSignals / 2.0;
        StringBuilder points = new StringBuilder();
        boolean first = true;
        for (Map.Entry<String, Double> e : config.ratingPoints().entrySet()) {
            points.append(first ? "" : ", ").append(e.getKey()).append('=').append(Json.pyFloat(e.getValue()));
            first = false;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("value", value);
        out.put("label", band(value));
        out.put("components", components);
        out.put("signals_counted", counted.size());
        out.put("signals_excluded", excluded);
        out.put("method", config.method() + ": each signal's rating scores " + points
                + "; weights renormalised across the " + count(counted.size(), "signal")
                + " that produced a rating for this document, then expressed out of 100.");
        out.put("low_confidence", low);
        out.put("confidence_note", low ? "Only " + counted.size() + " of " + totalSignals
                + " signals could be measured for this document, so this score rests on few signals. See the"
                + " breakdown." : null);
        return out;
    }

    // ---- the signals --------------------------------------------------------------------------------------

    private static List<Signal> signals() {
        List<Signal> list = new ArrayList<>();
        list.add(new Def("acroform_fields", "PDF form fields", "fields",
                "Named form fields give labelled values, with no layout guesswork.", PDF, s -> {
                    if (s.pages().isEmpty() && s.encrypted()) {
                        return Measurement.na("the document is encrypted and could not be inspected");
                    }
                    int n = s.acroformFields();
                    return Measurement.of(n, n > 0 ? n + " named fields" : "none", Map.of("field_count", n));
                }));
        list.add(new Def("column_count", "Column layout", "columns",
                "Extractors follow file order, which can interleave columns.", PDF, s -> {
                    List<Integer> counts = s.pages().stream().map(Page::columns).filter(c -> c != null).toList();
                    if (counts.isEmpty()) {
                        return Measurement.na("no page carried enough positioned words for a column layout to be"
                                + " inferred");
                    }
                    int worst = counts.stream().mapToInt(Integer::intValue).max().getAsInt();
                    Map<String, Object> detail = new LinkedHashMap<>();
                    detail.put("per_page", counts);
                    detail.put("pages_measured", counts.size());
                    detail.put("multi_column_pages", counts.stream().filter(c -> c > 1).count());
                    return Measurement.of(worst, worst + " columns", detail);
                }));
        list.add(new Def("date_format_consistency", "Date format consistency", "%",
                "Mixed formats force a parser to guess, and the guess changes the date.", ALL, Readiness::dates));
        list.add(new Def("encrypted", "Encryption or password protection", null,
                "A password protected file cannot be opened by a pipeline at all.", PDF, s -> {
                    if (!s.encrypted()) {
                        return Measurement.of(false, "not encrypted", Map.of());
                    }
                    return Measurement.of(true, "encrypted, empty password", Map.of("opened", true,
                            "empty_password", true));
                }));
        list.add(new Def("font_count", "Distinct fonts", "fonts",
                "Rules that find a field by how it looks break across many fonts.", PDF_DOCX, s -> {
                    Set<String> fonts = new TreeSet<>();
                    s.pages().forEach(p -> fonts.addAll(p.fonts()));
                    if (fonts.isEmpty()) {
                        return Measurement.na("no font information was recorded, which is expected on a scanned"
                                + " document where the page carries no text objects");
                    }
                    return Measurement.of(fonts.size(), fonts.size() + " fonts", Map.of("fonts", new ArrayList<>(fonts)));
                }));
        list.add(new Def("fonts_embedded", "Fonts embedded", null,
                "A font neither embedded nor standard is substituted, shifting the layout.", PDF, s -> {
                    List<Boolean> known = s.pages().stream().map(Page::embeddedFonts).filter(b -> b != null).toList();
                    if (known.isEmpty()) {
                        return Measurement.na("no page declared any fonts, so there is nothing to embed. This is"
                                + " normal for a scanned document");
                    }
                    boolean all = known.stream().allMatch(b -> b);
                    long missing = known.stream().filter(b -> !b).count();
                    Map<String, Object> detail = new LinkedHashMap<>();
                    detail.put("pages_checked", known.size());
                    detail.put("pages_with_missing_fonts", missing);
                    return Measurement.of(all, all ? "all fonts embedded or standard"
                            : missing + " pages use a non-standard font", detail);
                }));
        list.add(new Def("garbled_char_rate", "Garbled character rate", "per 1,000 characters",
                "Replacement characters and lost spaces mean the text is not what is on the page.", ALL,
                Readiness::garbled));
        list.add(new Def("hyphenated_line_breaks", "Hyphenated line breaks", "per 1,000 words",
                "Words split at line ends are indexed and embedded as two fragments.", ALL, Readiness::hyphenated));
        list.add(new Def("image_area_ratio_pct", "Page area that is image", "%",
                "Images of text cannot be read directly; they need OCR or a vision model.", PDF_IMAGE, s -> {
                    List<Page> usable = s.pages().stream().filter(p -> p.area() > 0).toList();
                    if (usable.isEmpty()) {
                        return Measurement.na("page dimensions were not available, so image coverage could not be"
                                + " computed");
                    }
                    List<Double> per = usable.stream().map(p -> p.imageCoveragePct() == null ? 0.0
                            : p.imageCoveragePct()).toList();
                    double mean = per.stream().mapToDouble(Double::doubleValue).sum() / per.size();
                    Map<String, Object> detail = new LinkedHashMap<>();
                    detail.put("per_page_pct", per.stream().map(v -> round(v, 2)).toList());
                    detail.put("pages_over_half_image", per.stream().filter(v -> v > 50).count());
                    return Measurement.of(round(mean, 2), fmt(mean, 0) + "% of page", detail);
                }));
        list.add(new Def("language_count", "Languages detected", "languages",
                "A pipeline tuned for one language handles a second one poorly.", ALL, Readiness::languages));
        list.add(new Def("ocr_confidence", "OCR confidence", "%",
                "Recognised text is a guess, and a low-confidence guess is wrong in the details.", PDF_IMAGE,
                s -> Measurement.na("OCR did not run on this document, so there is no recognition confidence to"
                        + " report. It runs where a page has no text layer")));
        list.add(new Def("page_rotation", "Page rotation flag", "degrees",
                "A page stored sideways reads in the wrong order unless the tool corrects it.", PDF_IMAGE, s -> {
                    if (s.pages().isEmpty()) {
                        return Measurement.na("the document could not be opened");
                    }
                    List<Integer> rotations = s.pages().stream().map(p -> Math.abs(p.rotation()) % 360).toList();
                    int worst = rotations.stream().mapToInt(Integer::intValue).max().getAsInt();
                    Map<String, Object> detail = new LinkedHashMap<>();
                    detail.put("per_page", rotations);
                    detail.put("rotated_pages", rotations.stream().filter(r -> r != 0).count());
                    return Measurement.of(worst, worst != 0 ? worst + "°" : "upright", detail);
                }));
        list.add(new Def("page_size_variance", "Distinct page sizes", "sizes",
                "Mixed page sizes break any rule that finds a value by its position.", PDF, s -> {
                    Map<String, Integer> counts = new LinkedHashMap<>();
                    int measured = 0;
                    for (Page p : s.pages()) {
                        if (p.area() > 0) {
                            counts.merge(Math.round(p.widthPt()) + " x " + Math.round(p.heightPt()), 1, Integer::sum);
                            measured++;
                        }
                    }
                    if (measured == 0) {
                        return Measurement.na("no page dimensions were available");
                    }
                    Map<String, Object> detail = new LinkedHashMap<>();
                    detail.put("sizes_pt", new LinkedHashMap<String, Object>(counts));
                    detail.put("pages_measured", measured);
                    return Measurement.of(counts.size(), counts.size() == 1 ? "all pages the same size"
                            : counts.size() + " sizes", detail);
                }));
        list.add(new Def("repeated_page_lines", "Repeated page lines", "% of text",
                "Headers and footers repeated on every page put the same text into many chunks.", ALL,
                Readiness::repeated));
        list.add(new Def("scan_dpi", "Scan resolution", "DPI",
                "Below about 200 DPI, OCR starts confusing digits in amounts and accounts.", PDF_IMAGE, s -> {
                    List<Page> measured = s.pages().stream().filter(p -> p.area() > 0
                            && p.imageCoveragePct() != null && p.imageCoveragePct() / 100.0 >= 0.5
                            && p.dpi() != null).toList();
                    if (measured.isEmpty()) {
                        return Measurement.na("no page is mostly a scanned image, so there is no scan resolution to"
                                + " measure. Resolution is only meaningful where the page really is a picture");
                    }
                    double lowest = measured.stream().mapToDouble(Page::dpi).min().getAsDouble();
                    Map<String, Object> perPage = new LinkedHashMap<>();
                    measured.forEach(p -> perPage.put(Integer.toString(p.number()), round(p.dpi(), 1)));
                    Map<String, Object> detail = new LinkedHashMap<>();
                    detail.put("pages_measured", measured.stream().map(Page::number).toList());
                    detail.put("per_page_dpi", perPage);
                    detail.put("note", "derived from embedded image pixel size against placed page size");
                    return Measurement.of(round(lowest, 1), fmt(lowest, 0) + " DPI, lowest page", detail);
                }));
        list.add(new Def("skew_angle", "Estimated scan skew", "degrees",
                "OCR accuracy drops quickly with skew, and table rows stop lining up.", PDF_IMAGE,
                s -> Measurement.na("no page was rasterised for this document, which happens when every page has a"
                        + " usable text layer and so is not a scan")));
        list.add(new Def("table_count", "Tables detected", "tables",
                "Every table is another structure to teach a pipeline about.", ALL, s -> tables(s)));
        list.add(new Def("table_fidelity", "Table rows that survived", "% of rows",
                "A row split across lines no longer says which value belongs to which column.", ALL, s -> tables(s)));
        list.add(new Def("table_max_header_depth", "Deepest table header", "rows",
                "A header stacked several rows deep spreads one column's meaning across cells.", ALL,
                s -> tables(s)));
        list.add(new Def("table_merged_cells", "Merged table cells", "cells",
                "A merged cell breaks the grid, so values land in the wrong row or column.", ALL, s -> tables(s)));
        list.add(new Def("text_layer_coverage_pct", "Text layer coverage", "%",
                "A page with almost no text layer is an image of its content.", PDF_IMAGE, s -> {
                    List<Page> usable = s.pages().stream().filter(p -> p.area() > 0).toList();
                    if (usable.isEmpty()) {
                        return Measurement.na("page dimensions were not available, so coverage could not be"
                                + " computed");
                    }
                    List<Double> per = usable.stream().map(p -> p.textCoveragePct() == null ? 0.0
                            : p.textCoveragePct()).toList();
                    double mean = per.stream().mapToDouble(Double::doubleValue).sum() / per.size();
                    Map<String, Object> detail = new LinkedHashMap<>();
                    detail.put("per_page_pct", per.stream().map(v -> round(v, 2)).toList());
                    detail.put("lowest_page_pct", round(per.stream().mapToDouble(Double::doubleValue).min()
                            .getAsDouble(), 2));
                    detail.put("highest_page_pct", round(per.stream().mapToDouble(Double::doubleValue).max()
                            .getAsDouble(), 2));
                    return Measurement.of(round(mean, 2), fmt(mean, 1) + "% of page", detail);
                }));
        list.add(new Def("text_layer_present", "Text layer present", null,
                "With no text layer every character must be recognised from an image.", ALL, s -> {
                    if (s.pages().isEmpty()) {
                        return Measurement.na("the document could not be opened, so nothing was read");
                    }
                    if (s.pages().stream().anyMatch(p -> p.textSource().equals("loader"))) {
                        return Measurement.na("the text was supplied by an external loader, so whether the file"
                                + " carries a text layer was not determined");
                    }
                    long nativePages = s.pages().stream().filter(p -> p.textSource().equals("native")
                            && !p.text().isBlank()).count();
                    long ocr = s.pages().stream().filter(p -> p.textSource().equals("ocr")
                            && !p.text().isBlank()).count();
                    long none = s.pages().size() - nativePages - ocr;
                    boolean present = nativePages > 0;
                    String display = present ? "yes, " + nativePages + " of " + s.pages().size() + " pages"
                            : ocr > 0 ? "none; " + ocr + " via OCR" : "no";
                    Map<String, Object> detail = new LinkedHashMap<>();
                    detail.put("native_pages", nativePages);
                    detail.put("ocr_pages", ocr);
                    detail.put("unread_pages", none);
                    return Measurement.of(present, display, detail);
                }));
        list.add(new Def("unmapped_glyphs", "Unmapped glyphs", "per 1,000 characters",
                "Glyph codes and private-use characters are text that was not mapped to letters.", ALL,
                Readiness::unmapped));
        return list;
    }

    private static Measurement tables(Subject subject) {
        if (subject.pages().isEmpty()) {
            return Measurement.na("the document could not be opened, so it has no pages to look for tables in");
        }
        return Measurement.na(NO_TABLES);
    }

    // ---- text signals -------------------------------------------------------------------------------------

    private static final Pattern CID = Pattern.compile("\\(cid:\\d+\\)");
    private static final Pattern PRIVATE_USE = Pattern.compile("[\\ue000-\\uf8ff]");
    private static final Pattern CONTROL = Pattern.compile("[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f]");
    private static final String LIGATURES = "ﬀﬁﬂﬃﬄﬅﬆ";
    private static final Pattern TOKEN = Pattern.compile("\\S+");
    private static final Pattern CAMEL = Pattern.compile("[a-z][A-Z]");
    private static final Pattern SPLIT = Pattern.compile("[a-z]{2,}-[ \\t]*\\n[ \\t]*[a-z]{2,}");
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}_]+");

    private static int len(String text) {
        return text.codePointCount(0, text.length());
    }

    private static int count(Pattern pattern, String text) {
        Matcher m = pattern.matcher(text);
        int n = 0;
        while (m.find()) {
            n++;
        }
        return n;
    }

    private static Measurement unmapped(Subject s) {
        String text = s.fullText();
        if (len(text) < 200) {
            return Measurement.na("only " + len(text) + " characters of text were available, too few for a rate per"
                    + " 1,000 characters");
        }
        int cid = count(CID, text);
        int pua = count(PRIVATE_USE, text);
        int control = count(CONTROL, text);
        double rate = (double) (cid + pua + control) / len(text) * 1000;
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("characters_examined", len(text));
        detail.put("cid_codes", cid);
        detail.put("private_use_characters", pua);
        detail.put("control_characters", control);
        return Measurement.of(round(rate, 2), fmt(rate, 1) + " per 1,000 chars", detail);
    }

    private static int runTogether(String text) {
        int count = 0;
        Matcher m = TOKEN.matcher(text);
        while (m.find()) {
            String token = m.group();
            if (len(token) < 15 || token.codePoints().noneMatch(Character::isLetter)) {
                continue;
            }
            boolean alpha = token.codePoints().allMatch(Character::isLetter);
            if (count(CAMEL, token) >= 2 || (len(token) >= 25 && alpha)) {
                count++;
            }
        }
        return count;
    }

    private static Measurement garbled(Subject s) {
        String text = s.fullText();
        if (len(text) < 200) {
            return Measurement.na("only " + len(text) + " characters of text were available, which is too few for a"
                    + " rate per 1,000 characters to mean anything");
        }
        int replacements = (int) text.chars().filter(c -> c == '�').count();
        int together = runTogether(text);
        int ligatures = (int) text.chars().filter(c -> LIGATURES.indexOf(c) >= 0).count();
        int total = replacements + ligatures + together;
        double rate = (double) total / len(text) * 1000;
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("characters_examined", len(text));
        detail.put("replacement_characters", replacements);
        detail.put("undecomposed_ligatures", ligatures);
        detail.put("ligature_source", "extracted text");
        detail.put("run_together_words", together);
        detail.put("total_indicators", total);
        return Measurement.of(round(rate, 2), fmt(rate, 1) + " per 1,000 chars", detail);
    }

    private static Measurement hyphenated(Subject s) {
        String text = s.fullText();
        int words = count(WORD, text);
        if (words < 100) {
            return Measurement.na("only " + words + " words of text were available, too few for a rate per 1,000"
                    + " words");
        }
        int splits = count(SPLIT, text);
        double rate = (double) splits / words * 1000;
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("words_examined", words);
        detail.put("split_words", splits);
        return Measurement.of(round(rate, 2), fmt(rate, 1) + " per 1,000 words", detail);
    }

    private static final String MONTH = "(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[a-z]*";
    private static final Map<String, Pattern> DATE_FAMILIES = new LinkedHashMap<>();

    static {
        DATE_FAMILIES.put("ISO yyyy-mm-dd", Pattern.compile("\\b(?:19|20)\\d{2}-\\d{1,2}-\\d{1,2}\\b"));
        DATE_FAMILIES.put("slash d/m/yyyy", Pattern.compile("\\b\\d{1,2}/\\d{1,2}/(?:19|20)?\\d{2}\\b"));
        DATE_FAMILIES.put("dotted d.m.yyyy", Pattern.compile("\\b\\d{1,2}\\.\\d{1,2}\\.(?:19|20)?\\d{2}\\b"));
        DATE_FAMILIES.put("dashed d-m-yyyy", Pattern.compile("\\b\\d{1,2}-\\d{1,2}-(?:19|20)?\\d{2}\\b"));
        DATE_FAMILIES.put("long 1 January 2026", Pattern.compile("\\b\\d{1,2}\\s+" + MONTH + "\\s+(?:19|20)\\d{2}\\b"));
        DATE_FAMILIES.put("long January 1, 2026", Pattern.compile("\\b" + MONTH + "\\s+\\d{1,2},?\\s+(?:19|20)\\d{2}\\b"));
    }

    private static Measurement dates(Subject s) {
        String text = s.fullText();
        Map<String, Integer> counts = new LinkedHashMap<>();
        DATE_FAMILIES.forEach((name, pattern) -> {
            int found = count(pattern, text);
            if (found > 0) {
                counts.put(name, found);
            }
        });
        int total = counts.values().stream().mapToInt(Integer::intValue).sum();
        if (total < 3) {
            return Measurement.na("only " + count(total, "date") + " were found, which is too few to say anything"
                    + " about consistency");
        }
        Map.Entry<String, Integer> dominant = null;
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            if (dominant == null || e.getValue() > dominant.getValue()) {
                dominant = e;
            }
        }
        double consistency = (double) dominant.getValue() / total * 100;
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("dates_found", total);
        detail.put("formats_seen", new LinkedHashMap<String, Object>(counts));
        detail.put("dominant_format", dominant.getKey());
        return Measurement.of(round(consistency, 2), counts.size() > 1 ? fmt(consistency, 0) + "% consistent"
                : "consistent", detail);
    }

    private static final Pattern DIGITS = Pattern.compile("\\d+");

    private static String key(String line) {
        return DIGITS.matcher(String.join(" ", line.trim().split("\\s+"))).replaceAll("#").toLowerCase();
    }

    private static Measurement repeated(Subject s) {
        List<Page> pages = s.pages().stream().filter(p -> !p.text().isBlank()).toList();
        if (pages.size() < 3) {
            return Measurement.na("only " + pages.size() + " pages carried text; repeated lines need at least 3");
        }
        List<List<String>> pageLines = new ArrayList<>();
        for (Page page : pages) {
            List<String> lines = new ArrayList<>();
            for (String line : page.text().split("\\R", -1)) {
                if (len(line.trim()) >= 3) {
                    lines.add(line);
                }
            }
            pageLines.add(lines);
        }
        Map<String, Integer> occurrences = new HashMap2();
        for (List<String> lines : pageLines) {
            Set<String> seen = new HashSet<>();
            lines.forEach(l -> seen.add(key(l)));
            seen.forEach(k -> occurrences.merge(k, 1, Integer::sum));
        }
        int threshold = Math.max(2, (int) Math.ceil(0.5 * pages.size()));
        Set<String> repeated = new HashSet<>();
        occurrences.forEach((k, n) -> {
            if (n >= threshold) {
                repeated.add(k);
            }
        });
        long total = 0;
        long repeatedChars = 0;
        for (List<String> lines : pageLines) {
            for (String line : lines) {
                int size = len(String.join(" ", line.trim().split("\\s+")));
                total += size;
                if (repeated.contains(key(line))) {
                    repeatedChars += size;
                }
            }
        }
        double share = total > 0 ? (double) repeatedChars / total * 100 : 0.0;
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("pages_examined", pages.size());
        detail.put("repeated_lines", repeated.size());
        detail.put("pages_needed_to_count_as_repeated", threshold);
        return Measurement.of(round(share, 2), fmt(share, 1) + "% of text", detail);
    }

    private static final class HashMap2 extends java.util.HashMap<String, Integer> {
        private static final long serialVersionUID = 1L;
    }

    private static volatile LanguageDetector detector;

    private static Optional<String> detect(String text) {
        try {
            LanguageDetector d = detector;
            if (d == null) {
                synchronized (Readiness.class) {
                    if (detector == null) {
                        detector = LanguageDetectorBuilder.create(NgramExtractors.standard())
                                .withProfiles(new LanguageProfileReader().readAllBuiltIn()).build();
                    }
                    d = detector;
                }
            }
            return d.getProbabilities(CommonTextObjectFactories.forDetectingOnLargeText().forText(text)).stream()
                    .findFirst().map(l -> l.getLocale().getLanguage());
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    private static Measurement languages(Subject s) {
        Map<String, String> perPage = new LinkedHashMap<>();
        int skipped = 0;
        for (Page page : s.pages()) {
            String text = page.text().strip();
            long letters = text.codePoints().filter(Character::isLetter).count();
            if (letters < 60 || text.isEmpty() || (double) letters / len(text) < 0.5) {
                skipped++;
                continue;
            }
            detect(text).ifPresent(l -> perPage.put(Integer.toString(page.number()), l));
        }
        if (perPage.isEmpty()) {
            return Measurement.na("no page carried at least 60 letters of prose that were also at least 50% of the"
                    + " page's characters, so any language verdict would be noise");
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        perPage.values().forEach(l -> counts.merge(l, 1, Integer::sum));
        String main = null;
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            if (main == null || e.getValue() > counts.get(main)) {
                main = e.getKey();
            }
        }
        TreeSet<String> counted = new TreeSet<>();
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            if (e.getKey().equals(main) || e.getValue() >= 2 || (double) e.getValue() / perPage.size() >= 0.02) {
                counted.add(e.getKey());
            }
        }
        TreeSet<String> notCounted = new TreeSet<>(counts.keySet());
        notCounted.removeAll(counted);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("per_page", new LinkedHashMap<String, Object>(perPage));
        detail.put("counts", new LinkedHashMap<String, Object>(counts));
        detail.put("not_counted", new ArrayList<>(notCounted));
        detail.put("pages_measured", perPage.size());
        detail.put("pages_skipped_as_not_prose", skipped);
        detail.put("model", "py3langid, run locally");
        return Measurement.of(counted.size(), counted.size() == 1 ? counted.first()
                : counted.size() + " languages: " + String.join(", ", counted), detail);
    }

    // ---- numbers ------------------------------------------------------------------------------------------

    static double round(double value, int digits) {
        return new BigDecimal(value).setScale(digits, RoundingMode.HALF_EVEN).doubleValue();
    }

    static String fmt(double value, int digits) {
        return new BigDecimal(value).setScale(digits, RoundingMode.HALF_EVEN).toPlainString();
    }

    private static String count(int quantity, String word) {
        return String.format("%,d %s", quantity, quantity == 1 ? word : word + "s");
    }

    @SuppressWarnings("unused")
    private static Map<String, Object> sorted(Map<String, Object> map) {
        return new TreeMap<>(map);
    }
}
