package io.github.complydoc4j.routing;

import io.github.complydoc4j.readiness.Readiness;
import io.github.complydoc4j.readiness.ReadinessConfig;
import io.github.complydoc4j.text.Py;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Which extraction path each page needs: its text layer, OCR, or a vision model. Reading the text layer costs
 * nothing and returns nothing for a scan; sending everything to a vision model reads anything and costs the most.
 * Most folders are a mix, and the mix is decided page by page, with the reason for each page's route kept so a
 * plan can be argued with. The thresholds are the ones in {@code readiness.yaml}, under {@code routing}.
 *
 * <p>This is the rules path of complydoc's router. Ruled-table detection and the invisible-text share are not
 * measured by complydoc4j's PDF reader, so those two rules never fire here.
 */
public final class Routing {

    /** Cheapest first. */
    public static final List<String> ROUTES = List.of("text", "ocr", "vision");

    private static final Pattern NUMBER = Pattern.compile("[\\d][\\d.,:/%\\-]*");
    private static final String EDGE = ".,;:!?()[]\"'";

    private Routing() {}

    /** The settings routing reads, with the preset of a {@code tier} filled in. */
    public record Settings(boolean vision, int minCharacters, double minTextCoveragePct, double pictureSharePct,
            int maxCaptionChars, double maxControlCharPct, double minWordlikePct, double minOcrDpi,
            double minOcrConfidence, String textOrVision, String visionForTables) {

        public static Settings shipped() {
            return of(ReadinessConfig.shipped().routing());
        }

        public static Settings of(Map<String, Object> raw) {
            String tier = raw.get("tier") instanceof String s && !s.isEmpty() ? s : null;
            boolean vision = !Boolean.FALSE.equals(raw.get("vision"));
            String textOrVision = raw.get("text_or_vision") instanceof String s ? s : "rules";
            if (tier != null) {
                switch (tier) {
                    case "free" -> vision = false;
                    case "economy" -> { vision = true; textOrVision = "rules"; }
                    case "vision" -> { vision = true; textOrVision = "vision"; }
                    default -> throw new UnsupportedOperationException("routing tier '" + tier
                            + "' needs the learned page model, which complydoc4j does not carry yet");
                }
            }
            if ("model".equals(textOrVision)) {
                throw new UnsupportedOperationException(
                        "routing text_or_vision 'model' needs the learned page model, which complydoc4j does not"
                                + " carry yet");
            }
            return new Settings(vision, i(raw.get("min_characters"), 40), d(raw.get("min_text_coverage_pct"), 30),
                    d(raw.get("picture_share_pct"), 50), i(raw.get("max_caption_chars"), 500),
                    d(raw.get("max_control_char_pct"), 2), d(raw.get("min_wordlike_pct"), 50),
                    d(raw.get("min_ocr_dpi"), 200), d(raw.get("min_ocr_confidence"), 75), textOrVision,
                    raw.get("vision_for_tables") instanceof String s ? s : "complex");
        }

        private static int i(Object v, int d) {
            return v instanceof Number n ? n.intValue() : d;
        }

        private static double d(Object v, double d) {
            return v instanceof Number n ? n.doubleValue() : d;
        }
    }

    public record PageRoute(int number, String route, String reason, int characters, String reader) {
        public Map<String, Object> asMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("number", number);
            out.put("route", route);
            out.put("reason", reason);
            out.put("characters", characters);
            out.put("reader", reader);
            return out;
        }
    }

    /** The route of every page of one document. */
    public record Plan(List<PageRoute> pages) {
        public Map<String, Integer> counts() {
            Map<String, Integer> out = new LinkedHashMap<>();
            for (String route : ROUTES) {
                out.put(route, (int) pages.stream().filter(p -> p.route().equals(route)).count());
            }
            return out;
        }

        /** The most expensive route any page needs, which the document as a whole needs. */
        public String route() {
            for (int i = ROUTES.size() - 1; i >= 0; i--) {
                String route = ROUTES.get(i);
                if (pages.stream().anyMatch(p -> p.route().equals(route))) {
                    return route;
                }
            }
            return null;
        }

        public Map<String, Object> asMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            List<Object> rows = new ArrayList<>();
            pages.forEach(p -> rows.add(p.asMap()));
            out.put("pages", rows);
            return out;
        }
    }

    public static Plan plan(List<Readiness.Page> pages, Settings settings) {
        List<PageRoute> routes = new ArrayList<>();
        for (Readiness.Page page : pages) {
            String[] chosen = pageRoute(page, settings);
            routes.add(new PageRoute(page.number(), chosen[0], chosen[1], Py.len(page.text()), null));
        }
        return new Plan(routes);
    }

    private static double imageShare(Readiness.Page page) {
        return page.area() <= 0 || page.imageCoveragePct() == null ? 0.0 : page.imageCoveragePct() / 100.0;
    }

    private static double textShare(Readiness.Page page) {
        return page.area() <= 0 || page.textCoveragePct() == null ? 0.0 : page.textCoveragePct() / 100.0;
    }

    /** {@code f"{share * 100:.0f}"}: the exact binary value, halves to even. */
    private static String pct(double share) {
        return new BigDecimal(share * 100).setScale(0, RoundingMode.HALF_EVEN).toPlainString();
    }

    private static String g(double v) {
        return v == Math.rint(v) && Math.abs(v) < 1e16 ? Long.toString((long) v) : Double.toString(v);
    }

    private static boolean readable(Readiness.Page page, Settings s) {
        return ("native".equals(page.textSource()) || "loader".equals(page.textSource()))
                && Py.len(Py.strip(page.text())) >= s.minCharacters();
    }

    private static double controlShare(String text) {
        int odd = 0;
        int total = 0;
        for (int i = 0; i < text.length(); ) {
            int c = text.codePointAt(i);
            i += Character.charCount(c);
            total++;
            int type = Character.getType(c);
            boolean other = type == Character.CONTROL || type == Character.PRIVATE_USE
                    || type == Character.UNASSIGNED;
            if ((other && c != '\r' && c != '\n' && c != '\t') || c == 0xFFFD) {
                odd++;
            }
        }
        return (double) odd / Math.max(1, total);
    }

    private static double sensibleShare(String text) {
        int tokens = 0;
        int good = 0;
        for (String raw : text.split("(?U)\\s+")) {
            String token = strip(raw);
            if (token.isEmpty()) {
                continue;
            }
            tokens++;
            if (NUMBER.matcher(token).matches()) {
                good++;
                continue;
            }
            int length = Py.len(token);
            int written = 0;
            for (int i = 0; i < token.length(); ) {
                int c = token.codePointAt(i);
                i += Character.charCount(c);
                if (Character.isLetter(c) || Character.isDigit(c) || isMark(c) || isNumber(c)) {
                    written++;
                }
            }
            if (length >= 2 && (double) written / length >= 0.8) {
                good++;
            }
        }
        return (double) good / Math.max(1, tokens);
    }

    private static boolean isMark(int c) {
        int t = Character.getType(c);
        return t == Character.NON_SPACING_MARK || t == Character.COMBINING_SPACING_MARK
                || t == Character.ENCLOSING_MARK;
    }

    private static boolean isNumber(int c) {
        int t = Character.getType(c);
        return t == Character.LETTER_NUMBER || t == Character.OTHER_NUMBER || t == Character.DECIMAL_DIGIT_NUMBER;
    }

    private static String strip(String token) {
        int start = 0;
        int end = token.length();
        while (start < end && EDGE.indexOf(token.charAt(start)) >= 0) {
            start++;
        }
        while (end > start && EDGE.indexOf(token.charAt(end - 1)) >= 0) {
            end--;
        }
        return token.substring(start, end);
    }

    private static String notText(Readiness.Page page, Settings s) {
        double control = controlShare(page.text()) * 100;
        if (control > s.maxControlCharPct()) {
            return pct0(control) + "% of the text layer is control or unmapped characters, so its font does not map"
                    + " to text";
        }
        double sensible = sensibleShare(page.text()) * 100;
        if (sensible < s.minWordlikePct()) {
            return "only " + pct0(sensible) + "% of the text layer's tokens are words or numbers, so it is not text";
        }
        return null;
    }

    private static String pct0(double v) {
        return new BigDecimal(v).setScale(0, RoundingMode.HALF_EVEN).toPlainString();
    }

    private static String[] pageRoute(Readiness.Page page, Settings s) {
        boolean readable = readable(page, s);
        double image = imageShare(page);
        boolean mostlyPicture = image * 100 >= s.pictureSharePct();
        double text = textShare(page);
        String covering = "a text layer covering " + pct(text) + "% of the page";

        if (readable && !s.vision()) {
            return new String[] {"text", covering};
        }
        if (readable) {
            String broken = notText(page, s);
            if (broken != null) {
                return new String[] {"vision", broken};
            }
            if ("vision".equals(s.textOrVision())) {
                return new String[] {"vision", "every page goes to vision"};
            }
            // Ruled tables are not detected by complydoc4j, so the table rule has nothing to act on. A page that
            // does not say how its text is drawn leaves the picture rule standing.
            if (mostlyPicture && text * 100 < s.minTextCoveragePct()) {
                return new String[] {"vision", "mostly picture (" + pct(image) + "% of the page) with " + pct(text)
                        + "% text, so the text layer is a caption"};
            }
            return new String[] {"text", covering};
        }

        Double dpi = mostlyPicture ? page.dpi() : null;
        String scan = dpi != null ? "a scan at " + pct0(dpi) + " dpi" : mostlyPicture ? "a scan" : null;
        if (s.vision()) {
            return new String[] {"vision", scan != null ? scan + " with no text layer" : "no usable text layer"};
        }
        if (dpi != null && dpi < s.minOcrDpi()) {
            return new String[] {"ocr", scan + ", below the " + g(s.minOcrDpi())
                    + " OCR needs, and a vision model would read it better"};
        }
        if (scan != null) {
            return new String[] {"ocr", scan + " with no text layer"};
        }
        return new String[] {"ocr", "no usable text layer, so the page has to be recognised"};
    }
}
