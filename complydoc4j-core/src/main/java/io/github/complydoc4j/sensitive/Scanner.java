package io.github.complydoc4j.sensitive;

import io.github.complydoc4j.config.CategoryConfig;
import io.github.complydoc4j.config.Config;
import io.github.complydoc4j.text.Py;
import io.github.complydoc4j.text.PyRegex;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Find personal and financial identifiers, and report them masked.
 *
 * <p>The Python package's scanner, with one detector: patterns. A category a statistical
 * model reads (names, organisations) cannot run here, and is reported as not looked for, as
 * Python reports it when its name model is not installed. Its patterns, such as the name
 * after {@code Name:}, still cover the text wherever it is masked, and are counted nowhere.
 */
public final class Scanner {

    /** Why a category a model reads was not looked for. */
    public static final String NO_NAME_MODEL =
            "names need a name model, which the Java version does not have; run complydoc in Python to look for them";

    /**
     * Categories where one run of characters can only be one identifier: overlapping matches
     * among them are resolved longest first. Categories outside the group are independent.
     */
    private static final Set<String> EXCLUSIVE_GROUP = Set.of(
            "ni_number", "sort_code", "bank_account_number", "in_bank_account", "iban", "card_number", "phone_number",
            "date_of_birth", "vat_number", "utr", "international_phone", "us_phone", "in_mobile", "us_ssn",
            "us_ein", "us_routing_number", "nl_bsn", "pt_nif", "pt_niss", "pt_civil_id", "pt_phone",
            "es_nie", "es_cif", "de_steuer_id", "be_national_number",
            "pl_pesel", "se_personnummer", "dk_cpr", "no_fnr", "fi_hetu", "fr_nir", "fr_siren", "fr_siret",
            "ch_ahv", "br_cpf", "br_cnpj",
            "in_aadhaar", "pk_cnic", "pk_ntn", "ca_sin", "au_tfn", "au_abn", "au_medicare",
            "api_key", "access_token", "password");

    public record UnscannedCategory(String category, String label, String reason) {}

    /** What a scan of a piece of text found, and what it could not look for. */
    public record TextScan(List<SensitiveMatch> matches, Map<String, String> unscanned) {}

    private record Candidate(String categoryId, CategoryConfig category, RegexDetector.Finding finding,
            List<String> validatorsPassed, boolean byPattern, boolean silent) {

        boolean quiet() {
            return silent || category.silent();
        }
    }

    private Scanner() {}

    /**
     * Scan a piece of text that is not a page, such as a chunk or a metadata value. With
     * {@code masking}, what the silent categories found is returned too: the matches are
     * then for covering the text, not for reporting.
     */
    public static TextScan scanText(String text, Config.Sensitive config, boolean reveal, boolean masking) {
        Map<String, String> unavailable = new LinkedHashMap<>();
        if (Py.blank(text)) {
            return new TextScan(List.of(), unavailable);
        }
        List<SensitiveMatch> silent = new ArrayList<>();
        List<SensitiveMatch> matches = scanPage(1, text, config, reveal, unavailable, silent);
        if (masking) {
            matches = new ArrayList<>(matches);
            matches.addAll(silent);
            matches.sort(Comparator.comparingInt(SensitiveMatch::page)
                    .thenComparingInt(SensitiveMatch::line)
                    .thenComparingInt(SensitiveMatch::column));
        }
        return new TextScan(matches, reported(unavailable, config));
    }

    public static TextScan scanText(String text, Config.Sensitive config) {
        return scanText(text, config, false, false);
    }

    /** {@code text} with every identifier masked, silent categories' included. */
    public static Masking.Masked maskText(String text, Config config) {
        return Masking.maskMatches(text, scanText(text, config.sensitive(), false, true).matches());
    }

    /** What a scan of a document's pages found. */
    public record PageScan(List<SensitiveMatch> matches, List<SensitiveMatch> silent,
            List<UnscannedCategory> unscannedCategories, List<Integer> unreadablePages, int pagesScanned) {}

    /** Scan each page, numbered from 1, as a document is scanned. */
    public static PageScan scanPages(List<String> pages, Config.Sensitive config, boolean reveal) {
        Map<String, String> unavailable = new LinkedHashMap<>();
        List<SensitiveMatch> matches = new ArrayList<>();
        List<SensitiveMatch> silent = new ArrayList<>();
        List<Integer> unreadable = new ArrayList<>();
        int scanned = 0;
        for (int i = 0; i < pages.size(); i++) {
            String text = pages.get(i);
            if (Py.blank(text)) {
                unreadable.add(i + 1);
                continue;
            }
            scanned++;
            matches.addAll(scanPage(i + 1, text, config, reveal, unavailable, silent));
        }
        List<UnscannedCategory> unscanned = new ArrayList<>();
        reported(unavailable, config).forEach((id, reason) -> {
            CategoryConfig category = config.categories().get(id);
            unscanned.add(new UnscannedCategory(id, category != null ? category.label() : id, reason));
        });
        return new PageScan(matches, silent, unscanned, unreadable, scanned);
    }

    private static Map<String, String> reported(Map<String, String> unavailable, Config.Sensitive config) {
        Map<String, String> out = new LinkedHashMap<>();
        unavailable.forEach((id, reason) -> {
            CategoryConfig category = config.categories().get(id);
            if (category == null || !category.silent()) {
                out.put(id, reason);
            }
        });
        return out;
    }

    private static List<SensitiveMatch> scanPage(int page, String text, Config.Sensitive config, boolean reveal,
            Map<String, String> unavailable, List<SensitiveMatch> silent) {
        List<Candidate> candidates = new ArrayList<>();
        for (Map.Entry<String, CategoryConfig> entry : config.enabledCategories().entrySet()) {
            String id = entry.getKey();
            CategoryConfig category = entry.getValue();
            if (unavailable.containsKey(id)) {
                continue;
            }
            Detectors.Detector custom = "regex".equals(category.detector()) ? null : Detectors.get(category.detector());
            boolean ran = custom != null || (!category.modelBacked() && "regex".equals(category.detector()));
            List<RegexDetector.Finding> findings = null;
            String failed = null;
            if (custom != null) {
                try {
                    findings = new ArrayList<>();
                    for (Detectors.Finding f : custom.find(text, new Detectors.Context(id, category))) {
                        findings.add(new RegexDetector.Finding(f.start(), f.end(), f.confidence(), f.contextTerm()));
                    }
                } catch (Detectors.Unavailable e) {
                    findings = null;
                    failed = e.getMessage();
                }
            } else if (ran) {
                findings = RegexDetector.find(text, category);
            }

            // A category a model reads may carry patterns too: what a rule finds without the
            // model is found whether or not the model is there. Here it never is, so these
            // only cover the text.
            if (!"regex".equals(category.detector()) && !category.patterns().isEmpty()) {
                List<RegexDetector.Finding> byModel = findings == null ? List.of() : findings;
                for (RegexDetector.Finding rule : RegexDetector.find(text, category)) {
                    boolean overlaps = byModel.stream().anyMatch(f -> rule.start() < f.end() && f.start() < rule.end());
                    if (overlaps) {
                        continue;
                    }
                    Validators.Outcome outcome = Validators.validate(text.substring(rule.start(), rule.end()),
                            category.validators(), config.checks());
                    if (outcome.passed()) {
                        candidates.add(new Candidate(id, category, rule, outcome.names(), true, findings == null));
                    }
                }
            }
            if (findings == null) {
                unavailable.put(id, failed != null ? failed : category.modelBacked() ? NO_NAME_MODEL
                        : "no detector named '" + category.detector() + "' is registered");
                continue;
            }
            for (RegexDetector.Finding finding : findings) {
                if (finding.confidence() != null && finding.confidence() < category.minConfidence()) {
                    continue;
                }
                Validators.Outcome outcome = Validators.validate(text.substring(finding.start(), finding.end()),
                        category.validators(), config.checks());
                if (!outcome.passed()) {
                    continue;
                }
                if ("email_address".equals(id) && inAConnectionString(text, finding.start())) {
                    continue;
                }
                // Only the identifiers that rest on a shape and a checksum: a pattern of the
                // caller's own, such as a concept, means what it says wherever it is.
                if ("regex".equals(category.detector())
                        && (EXCLUSIVE_GROUP.contains(id) || !category.validators().isEmpty())
                        && anotherFieldsValue(text, finding.start(), finding.end(), id)) {
                    continue;
                }
                candidates.add(new Candidate(id, category, finding, outcome.names(), false, false));
            }
        }

        List<Candidate> reported = resolveOverlaps(candidates.stream().filter(c -> !c.quiet()).toList());
        List<Candidate> quiet = resolveOverlaps(candidates.stream().filter(Candidate::quiet).toList()).stream()
                .filter(c -> reported.stream().noneMatch(r ->
                        c.finding().start() < r.finding().end() && r.finding().start() < c.finding().end()))
                .toList();
        int[] starts = lineStarts(text);
        if (silent != null) {
            silent.addAll(matches(quiet, page, text, starts, config, reveal));
        }
        return matches(reported, page, text, starts, config, reveal);
    }

    private static final Pattern CONNECTION_USER = PyRegex.compile("://[^\\s:/@]{1,64}:$");

    /**
     * Whether an email-shaped match is the {@code password@host} of
     * {@code scheme://user:password@host}. That is a password, reported as one, and no one's
     * email address.
     */
    static boolean inAConnectionString(String text, int start) {
        Matcher match = CONNECTION_USER.matcher(text);
        match.region(backBy(text, start, 90), start);
        return match.find();
    }

    /**
     * A value written after the label of another kind of field is that field, whatever its
     * digits happen to satisfy: {@code Encomenda: 0209396017} is an order number, not a UK
     * phone number, and {@code Tel.: 222880546} is a phone number, not a NIF.
     */
    private static final Pattern OTHER_FIELD = PyRegex.compile(
            "(?i)\\b(?:invoice|fatura|factura|facture|rechnung|fattura|factuur|order|encomenda|"
            + "requisi[çc][ãa]o|pedido|commande|bestell\\w*|auftrag|ordine|bestelnummer|purchase order|po|"
            + "ean|gtin|isbn|imei|serial|s[ée]rie|serien\\w*|matricola|lote?|lotto|batch|charge|partij|"
            + "tracking|policy|ap[óo]lice|polizza|ticket|ref(?:er[êe]ncia|erence|erenz|erentie|erencia|"
            + "érence)?\\.?|kenmerk|vorgang|customer no|account ref|kundennummer|klantnummer|"
            + "delivery note|guia(?: de remessa)?|lieferschein|job(?: number)?|licen[cs]e|"
            + "meter|cpe|hs code|cae|build|version|commit|entidade|atcud|"
            + "tel(?:efone|efon|efoon|[ée]phone|efono)?\\.?|phone|mobile?|telem[óo]vel|m[óo]vil|portable|"
            + "cellulare|fax)\\b[^\\n:]{0,20}[:#]?[ \\t]*$");
    private static final Pattern PHONE_WORDS = PyRegex.compile(
            "(?i)\\b(?:tel|phone|mobile|telefone|telem[óo]vel|tel[ée]fono|m[óo]vil|t[ée]l[ée]phone|"
            + "portable|telefon|mobil|telefoon|mobiel|cellulare|telefono|contacto?|fax|call)\\b");
    private static final Pattern CARD_WORDS = PyRegex.compile(
            "(?i)\\b(?:card|cart[ãa]o|tarjeta|carte|karte|visa|mastercard|amex|pan)"
            + "(?:\\b|(?=\\d|num|no\\b|no\\.?\\d))");
    /**
     * OCR runs the word before into the label and the label into the number, {@code tocard4111...}:
     * a card word right against the digits still names them.
     */
    private static final Pattern GLUED_CARD_WORD = PyRegex.compile(
            "(?i)(?:card|cart[ãa]o|tarjeta|carte|karte)(?:[ ]?(?:number|no\\.?))?[ \\t]*[:#]?[ \\t]*$");
    /**
     * On an Indian invoice "PAN" is the Permanent Account Number, a tax identifier, not a card's
     * primary account number: {@code PAN: AAPFU0939F} names no card.
     */
    private static final Pattern IN_PAN_LABEL = PyRegex.compile(
            "(?i)\\bpan\\b(?:[ \\t]*(?:no|number|#)\\.?)?[ \\t]*[:#-]?[ \\t]*"
            + "(?-i:[A-Z]{3}[ABCFGHJLPT][A-Z]\\d{4}[A-Z])\\b");
    private static final Pattern UNSPACED_UK = PyRegex.compile("0\\d{9,10}");
    private static final Set<String> PHONES = Set.of("phone_number", "international_phone", "us_phone", "in_mobile", "pt_phone");

    /**
     * Whether a pattern's match is better read as some other field's value. Values whose
     * shape is evidence enough stay: an IBAN, an email address, a GSTIN, and a card number
     * written in a card's groups.
     */
    static boolean anotherFieldsValue(String text, int start, int end, String categoryId) {
        String value = text.substring(start, end);
        int lineStart = text.lastIndexOf('\n', start - 1) + 1;
        int lineEnd = text.indexOf('\n', end);
        String line = text.substring(lineStart, lineEnd < 0 ? text.length() : lineEnd);
        String before = text.substring(lineStart, start);
        boolean digits = Py.allDigits(value);
        boolean besideACardWord = CARD_WORDS.matcher(IN_PAN_LABEL.matcher(line).replaceAll(" ")).find()
                || GLUED_CARD_WORD.matcher(before).find();
        if ("card_number".equals(categoryId) && digits && !besideACardWord) {
            // Thirteen to nineteen digits in a row pass Luhn one time in ten: an IMEI, an
            // EAN-13 barcode, a serial number. Unbroken, it is a card only beside a card word.
            return true;
        }
        if ("in_bank_account".equals(categoryId) && besideACardWord && Validators.luhn(value)) {
            // "Visa card account number 4111111111111111" is a card, not a bank account.
            return true;
        }
        if ("phone_number".equals(categoryId) && UNSPACED_UK.matcher(value).matches()
                && !PHONE_WORDS.matcher(line).find()) {
            // Ten or eleven digits from a 0, unspaced, are a UK number in shape only.
            return true;
        }
        if ("iban".equals(categoryId) || "email_address".equals(categoryId) || "in_gstin".equals(categoryId)
                || ("card_number".equals(categoryId) && !digits)) {
            return false;
        }
        Matcher label = OTHER_FIELD.matcher(before);
        if (!label.find()) {
            return false;
        }
        // A phone number after a phone label is where it belongs.
        return !(PHONES.contains(categoryId) && PHONE_WORDS.matcher(label.group()).find());
    }

    private static int backBy(String text, int from, int codePoints) {
        int at = from;
        for (int i = 0; i < codePoints && at > 0; i++) {
            at -= Character.charCount(text.codePointBefore(at));
        }
        return at;
    }

    /**
     * Labelled catch-alls, taken only where no identifier of the exclusive group was found: an
     * account number beside its label may already be reported in its own category.
     */
    private static final Set<String> FALLBACK_GROUP = Set.of("account_number");

    private static List<Candidate> resolveOverlaps(List<Candidate> candidates) {
        List<Candidate> exclusive = new ArrayList<>();
        List<Candidate> fallback = new ArrayList<>();
        List<Candidate> independent = new ArrayList<>();
        for (Candidate candidate : candidates) {
            String id = candidate.categoryId();
            (EXCLUSIVE_GROUP.contains(id) ? exclusive : FALLBACK_GROUP.contains(id) ? fallback : independent)
                    .add(candidate);
        }
        // Longest first; at equal length a match beside its own label wins. A stable sort, as
        // Python's, so ties keep the order the categories are configured in.
        exclusive.sort(Comparator.<Candidate>comparingInt(c -> c.finding().end() - c.finding().start())
                .thenComparing(c -> c.finding().contextTerm() != null)
                .thenComparingDouble(c -> c.finding().confidence() == null ? 0.0 : c.finding().confidence())
                .reversed());
        List<Candidate> accepted = new ArrayList<>();
        List<int[]> taken = new ArrayList<>();
        for (Candidate candidate : exclusive) {
            int start = candidate.finding().start();
            int end = candidate.finding().end();
            if (taken.stream().anyMatch(t -> start < t[1] && t[0] < end)) {
                continue;
            }
            taken.add(new int[] {start, end});
            accepted.add(candidate);
        }
        for (Candidate candidate : fallback) {
            int start = candidate.finding().start();
            int end = candidate.finding().end();
            if (taken.stream().noneMatch(t -> start < t[1] && t[0] < end)) {
                accepted.add(candidate);
            }
        }
        accepted.addAll(independent);
        return accepted;
    }

    private static List<SensitiveMatch> matches(List<Candidate> candidates, int page, String text, int[] starts,
            Config.Sensitive config, boolean reveal) {
        List<SensitiveMatch> out = new ArrayList<>();
        // A second detector may label part of a protected value as an ordinary email.
        List<RegexDetector.Finding> restricted = reveal ? candidates.stream()
                .filter(c -> !Masking.revealAllowed(c.categoryId(), config.masking()))
                .map(Candidate::finding).toList() : List.of();
        for (Candidate candidate : candidates) {
            RegexDetector.Finding finding = candidate.finding();
            String value = text.substring(finding.start(), finding.end());
            boolean show = reveal && restricted.stream().noneMatch(other ->
                    finding.start() < other.end() && other.start() < finding.end());
            String[] rendered = Masking.render(value, candidate.categoryId(), config.masking(), show);
            int line = lineOf(starts, finding.start());
            int column = Py.len(text.substring(starts[line - 1], finding.start()));
            out.add(new SensitiveMatch(
                    candidate.categoryId(),
                    candidate.category().label(),
                    candidate.category().severity(),
                    page,
                    line,
                    column,
                    Py.len(value),
                    rendered[0],
                    rendered[1],
                    evidenceOf(candidate.category().modelBacked() && !candidate.byPattern(),
                            candidate.validatorsPassed(), finding.contextTerm(),
                            labelNear(text, finding, candidate.category())),
                    finding.confidence(),
                    candidate.validatorsPassed(),
                    finding.contextTerm(),
                    Fingerprints.identifier(candidate.categoryId(), value)));
        }
        out.sort(Comparator.comparingInt(SensitiveMatch::page)
                .thenComparingInt(SensitiveMatch::line)
                .thenComparingInt(SensitiveMatch::column));
        return out;
    }

    /** The tier a finding earned from the checks it passed. */
    static String evidenceOf(boolean modelBacked, List<String> validatorsPassed, String contextTerm,
            boolean labelNearby) {
        if (validatorsPassed.stream().anyMatch(name -> !Validators.FORMAT_ONLY.contains(name))) {
            return "confirmed";
        }
        if (contextTerm != null || labelNearby) {
            return "corroborated";
        }
        return modelBacked ? "model" : "pattern";
    }

    private static boolean labelNear(String text, RegexDetector.Finding finding, CategoryConfig category) {
        if (finding.contextTerm() != null && !finding.contextTerm().isEmpty()) {
            return true;
        }
        if (category.contextTerms().isEmpty()) {
            return false;
        }
        return RegexDetector.nearbyTerm(text, finding.start(), finding.end(), category.contextTerms(),
                category.contextWindowChars()) != null;
    }

    private static int[] lineStarts(String text) {
        List<Integer> starts = new ArrayList<>();
        starts.add(0);
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                starts.add(i + 1);
            }
        }
        return starts.stream().mapToInt(Integer::intValue).toArray();
    }

    /** The 1-indexed line holding a UTF-16 offset. */
    private static int lineOf(int[] starts, int offset) {
        int low = 0;
        int high = starts.length;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (starts[mid] <= offset) {
                low = mid + 1;
            } else {
                high = mid;
            }
        }
        return low;
    }
}
