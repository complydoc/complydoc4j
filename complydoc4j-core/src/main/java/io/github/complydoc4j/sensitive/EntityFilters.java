package io.github.complydoc4j.sensitive;

import io.github.complydoc4j.config.CategoryConfig.ModelSpec;
import io.github.complydoc4j.text.Py;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What a name model's entity is checked against before it is reported, as the Python package does: shape rules that
 * a person's or an organisation's name has, and the filters a category's {@code model:} turns on.
 */
public final class EntityFilters {

    private static final int MIN_ALPHA = 2;
    private static final int ACRONYM_MAX = 5;
    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    /** Words a person's name does not start with: the street, clause or form label a model reads as a first name. */
    private static final Pattern NOT_A_FIRST_NAME = Pattern.compile(
            "^(?:rua|avenida|av|largo|travessa|pra[cç]a|estrada|alameda|calle|avenue|via|rue|"
                    + "street|road|strasse|straße|weg|straat|cl[áa]usula|artigo|art|tribunal|entre|contrato|"
                    + "fatura|factura|facture|rechnung|fattura|factuur|refer[êe]ncia|morada|qualquer|section|"
                    + "clause|article|artikel|invoice|total|valor|data|nome|name|nombre|nom|dear|caro|cara|"
                    + "estimado|estimada|exmo|exma)$", FLAGS);
    /** Words that make a run of capitals an organisation rather than a person, wherever they stand in it. */
    private static final Pattern ORGANISATION_WORD = Pattern.compile(
            "^(?:lda|ltd|limited|llc|inc|corp|plc|gmbh|ag|sa|sl|srl|bv|nv|spa|sarl|software|"
                    + "solutions|consulting|group|grupo|holding|bank|banco|banque|tribunal|comarca|"
                    + "universidade|university|associa[cç][ãa]o|cooperativa|seguros|insurance|services|"
                    + "servi[cç]os|retail|technologies|tecnologia)$", FLAGS);
    private static final Set<String> NAME_PARTICLES = Set.of("da", "de", "do", "dos", "das", "e", "van", "von", "der",
            "den", "la", "le", "del", "di", "du", "y", "dei", "ten", "ter", "bin", "al");

    private EntityFilters() {}

    /** A line of at least this many words is a paragraph line, not a label or a table cell. */
    private static final int WRAPPED_LINE_WORDS = 8;

    /**
     * Whether {@code text[start:end]} (UTF-16 offsets) is one name that a paragraph broke across two lines: the
     * line it ends has a sentence's worth of words before the break, which tells it from a label or a table cell
     * run into the line after it.
     */
    public static boolean wrapsALine(String text, int start, int end) {
        String span = text.substring(start, end);
        int breaks = (int) span.chars().filter(c -> c == '\n').count();
        if (breaks != 1 || span.indexOf('\r') >= 0) {
            return false;
        }
        int at = span.indexOf('\n');
        String head = span.substring(0, at);
        String tail = span.substring(at + 1);
        if (Py.split(head).isEmpty() || Py.split(tail).isEmpty()) {
            return false;
        }
        String line = text.substring(text.lastIndexOf('\n', start - 1) + 1, start + head.length());
        return Py.split(line).size() >= WRAPPED_LINE_WORDS;
    }

    /** Whether the model's entity {@code span} is left out, by the filters {@code spec} turns on. */
    public static boolean dropEntity(String span, ModelSpec spec) {
        return dropEntity(span, spec, false);
    }

    /** As above; {@code wrapped} says the span is one name a paragraph broke across two lines. */
    public static boolean dropEntity(String span, ModelSpec spec, boolean wrapped) {
        if (wrapped) {
            span = String.join(" ", Py.split(span));
        }
        if (spec.dropMultiline() && (span.indexOf('\n') >= 0 || span.indexOf('\r') >= 0)) {
            return true;
        }
        if (spec.dropNumberedHeadings() && numberedHeading(span)) {
            return true;
        }
        if (spec.dropNonNames() && notAName(span, spec.minWords())) {
            return true;
        }
        if (spec.dropNonOrganisations() && notAnOrganisation(span)) {
            return true;
        }
        long letters = span.codePoints().filter(Py::isAlpha).count();
        if (letters < MIN_ALPHA) {
            return true;
        }
        return spec.dropShortAcronyms() && Py.len(span) <= ACRONYM_MAX && Py.isUpper(span)
                && span.indexOf(' ') < 0;
    }

    /** Whether {@code span} is capitals ending in a bare number: {@code CONDITIONS 4}, {@code SCHEDULE 2.}. */
    public static boolean numberedHeading(String span) {
        List<String> words = Py.split(span);
        if (words.size() < 2) {
            return false;
        }
        String last = stripDots(words.get(words.size() - 1));
        if (last.isEmpty() || !Py.allDigits(last)) {
            return false;
        }
        boolean any = false;
        for (int c : span.codePoints().toArray()) {
            if (Py.isAlpha(c)) {
                any = true;
                if (!Character.isUpperCase(c)) {
                    return false;
                }
            }
        }
        return any;
    }

    /** Whether a span a model read as a person's name cannot be one by its shape. */
    public static boolean notAName(String span, int minWords) {
        String name = trim(span);
        List<String> words = Py.split(name);
        if (words.size() < Math.max(minWords, 1) || name.codePoints().anyMatch(Py::isDigit)) {
            return true;
        }
        if (NOT_A_FIRST_NAME.matcher(stripTrailingDots(words.get(0))).find()) {
            return true;
        }
        for (String word : words) {
            if (ORGANISATION_WORD.matcher(stripPunctuation(word)).find()) {
                return true;
            }
        }
        if (Py.isUpper(name)) {
            return !(words.size() >= 2 && words.size() <= 4);
        }
        for (String word : words) {
            int first = word.codePointAt(0);
            if (!(Character.isUpperCase(first) || NAME_PARTICLES.contains(Py.lower(word)))) {
                return true;
            }
        }
        return false;
    }

    /** Whether a span a model read as an organisation cannot be one by its shape. */
    public static boolean notAnOrganisation(String span) {
        String name = trim(span);
        List<String> words = Py.split(name);
        if (words.isEmpty() || !Character.isUpperCase(words.get(0).codePointAt(0)) || words.size() > 6) {
            return true;
        }
        for (String word : words) {
            if (word.codePoints().filter(Py::isDigit).count() >= 3) {
                return true;
            }
        }
        if (!Py.isUpper(name)) {
            return false;
        }
        for (String word : words) {
            if (ORGANISATION_WORD.matcher(stripPunctuation(word)).find()) {
                return false;
            }
        }
        return true;
    }

    private static String trim(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && " \t,.;:".indexOf(s.charAt(start)) >= 0) {
            start++;
        }
        while (end > start && " \t,.;:".indexOf(s.charAt(end - 1)) >= 0) {
            end--;
        }
        return s.substring(start, end);
    }

    private static String stripDots(String s) {
        return stripTrailingDots(s);
    }

    private static String stripTrailingDots(String s) {
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '.') {
            end--;
        }
        return s.substring(0, end);
    }

    /** {@code word.strip(".,")}. */
    private static String stripPunctuation(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && ".,".indexOf(s.charAt(start)) >= 0) {
            start++;
        }
        while (end > start && ".,".indexOf(s.charAt(end - 1)) >= 0) {
            end--;
        }
        return s.substring(start, end);
    }
}
