package io.github.complydoc4j.sensitive;

import io.github.complydoc4j.config.Check;
import io.github.complydoc4j.text.Py;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checksum and format validators, run after a pattern matches. A match that fails its
 * validators is discarded, so the counts in the report mean something.
 *
 * <p>Each is the Python package's validator of the same name, and is checked against it on
 * every value in the Python tests and a few thousand generated ones.
 */
public final class Validators {

    /**
     * Validators that check a shape rather than compute a check digit. A finding that passed
     * only these earns its tier from the label beside it, not {@code confirmed}.
     */
    public static final Set<String> FORMAT_ONLY = Set.of(
            "sort_code", "uk_postcode", "uk_phone", "plausible_dob", "in_pan", "in_ifsc", "bic_swift", "pk_cnic",
            "card_issuer",
            "card_grouping", "dk_cpr", "e164_phone", "eu_vat", "nanp_phone", "ni_prefix",
            "us_ein", "us_ssn", "ipv4", "real_secret");

    public static final Map<String, Predicate<String>> VALIDATORS;

    static {
        Map<String, Predicate<String>> v = new LinkedHashMap<>();
        v.put("luhn", Validators::luhn);
        v.put("card_issuer", Validators::cardIssuer);
        v.put("iban_mod97", Validators::ibanMod97);
        v.put("ni_prefix", Validators::niPrefix);
        v.put("vat_mod97", Validators::vatMod97);
        v.put("sort_code", Validators::sortCode);
        v.put("uk_postcode", Validators::ukPostcode);
        v.put("uk_phone", Validators::ukPhone);
        v.put("plausible_dob", Validators::plausibleDob);
        v.put("us_ssn", Validators::usSsn);
        v.put("us_ein", Validators::usEin);
        v.put("ipv4", Validators::ipv4);
        v.put("aba_routing", Validators::abaRouting);
        v.put("nl_bsn", Validators::nlBsn);
        v.put("pt_nif", Validators::ptNif);
        v.put("es_dni", Validators::esDni);
        v.put("es_nie", Validators::esNie);
        v.put("es_cif", Validators::esCif);
        v.put("ie_pps", Validators::iePps);
        v.put("fr_nir", Validators::frNir);
        v.put("fr_siren", Validators::frSiren);
        v.put("fr_siret", Validators::frSiret);
        v.put("de_steuer_id", Validators::deSteuerId);
        v.put("eu_vat", Validators::euVat);
        v.put("card_grouping", Validators::cardGrouping);
        v.put("e164_phone", Validators::e164Phone);
        v.put("nanp_phone", Validators::nanpPhone);
        v.put("it_codice_fiscale", Validators::itCodiceFiscale);
        v.put("be_national_number", Validators::beNationalNumber);
        v.put("pl_pesel", Validators::plPesel);
        v.put("se_personnummer", Validators::sePersonnummer);
        v.put("dk_cpr", Validators::dkCpr);
        v.put("no_fnr", Validators::noFnr);
        v.put("fi_hetu", Validators::fiHetu);
        v.put("ch_ahv", Validators::chAhv);
        v.put("br_cpf", Validators::brCpf);
        v.put("br_cnpj", Validators::brCnpj);
        v.put("in_aadhaar", Validators::inAadhaar);
        v.put("in_pan", Validators::inPan);
        v.put("in_gstin", Validators::inGstin);
        v.put("in_ifsc", Validators::inIfsc);
        v.put("bic_swift", Validators::bicSwift);
        v.put("pk_cnic", Validators::pkCnic);
        v.put("ca_sin", Validators::caSin);
        v.put("au_tfn", Validators::auTfn);
        v.put("au_abn", Validators::auAbn);
        v.put("au_medicare", Validators::auMedicare);
        v.put("tr_tckn", Validators::trTckn);
        v.put("tr_vkn", Validators::trVkn);
        v.put("jwt_header", Validators::jwtHeader);
        v.put("real_secret", Validators::realSecret);
        VALIDATORS = java.util.Collections.unmodifiableMap(v);
    }

    /** Whether every named validator passed, and the names of those that did, in order. */
    public record Outcome(boolean passed, List<String> names) {}

    private Validators() {}

    /** Run the named validators; an unknown name is skipped, as in Python. */
    public static Outcome validate(String value, List<String> names) {
        return validate(value, names, Map.of());
    }

    /** Run the named validators, written in code or declared in {@code checks}. */
    public static Outcome validate(String value, List<String> names, Map<String, Check> checks) {
        List<String> passed = new ArrayList<>();
        for (String name : names) {
            Predicate<String> code = VALIDATORS.get(name);
            boolean ok;
            if (code != null) {
                ok = code.test(value);
            } else if (checks.containsKey(name)) {
                ok = declared(checks.get(name), value);
            } else {
                continue;
            }
            if (!ok) {
                return new Outcome(false, passed);
            }
            passed.add(name);
        }
        return new Outcome(true, passed);
    }

    /** Whether {@code value} passes a check declared in {@code sensitive.yaml}. */
    public static boolean declared(Check check, String value) {
        String digits = digits(value);
        if (!check.lengths().contains(digits.length())) {
            return false;
        }
        if (!check.startsWith().isEmpty() && check.startsWith().stream().noneMatch(digits::startsWith)) {
            return false;
        }
        if ("luhn".equals(check.method())) {
            return luhnValid(digits);
        }
        List<Integer> weights = check.weights();
        int total = 0;
        for (int i = 0; i < weights.size() && i < digits.length(); i++) {
            total += d(digits, i) * weights.get(i);
        }
        // Python's modulo: never negative, whatever the sign of a weight.
        int remainder = Math.floorMod(total, check.modulus());
        if (check.zero()) {
            return remainder == 0;
        }
        int result = check.subtractFrom() == null ? remainder : check.subtractFrom() - remainder;
        if (check.invalid().contains(result)) {
            return false;
        }
        return check.replace().getOrDefault(result, result) == d(digits, weights.size());
    }

    // --- helpers ------------------------------------------------------------------

    private static String digits(String value) {
        StringBuilder out = new StringBuilder();
        value.codePoints().filter(Py::isDigit)
                .forEach(c -> out.append((char) ('0' + Character.digit(c, 10))));
        return out.toString();
    }

    private static int d(String digits, int index) {
        return digits.charAt(index) - '0';
    }

    private static String noSpace(String value) {
        return String.join("", Py.split(value));
    }

    private static java.math.BigInteger integer(String s) {
        return new java.math.BigInteger(digits(s));
    }

    private static boolean luhnValid(String digits) {
        int total = 0;
        for (int index = 0; index < digits.length(); index++) {
            int digit = d(digits, digits.length() - 1 - index);
            if (index % 2 == 1) {
                digit *= 2;
                if (digit > 9) {
                    digit -= 9;
                }
            }
            total += digit;
        }
        return total % 10 == 0;
    }

    private static int weightedMod(String digits, int[] weights, int modulus) {
        if (digits.length() != weights.length) {
            throw new IllegalArgumentException("lengths differ");
        }
        int total = 0;
        for (int i = 0; i < weights.length; i++) {
            total += d(digits, i) * weights[i];
        }
        return Math.floorMod(total, modulus);
    }

    private static int distinct(String s) {
        return (int) s.chars().distinct().count();
    }

    private static boolean plausibleDate(int day, int month) {
        return 1 <= month && month <= 12 && 1 <= day && day <= 31;
    }

    // --- cards ----------------------------------------------------------------------

    public static boolean luhn(String value) {
        String digits = digits(value);
        return 12 <= digits.length() && digits.length() <= 19 && luhnValid(digits);
    }

    private record Issuer(String low, String high, Set<Integer> lengths) {}

    private static Set<Integer> range(int from, int to) {
        Set<Integer> out = new java.util.HashSet<>();
        for (int i = from; i < to; i++) {
            out.add(i);
        }
        return out;
    }

    private static final List<Issuer> CARD_ISSUERS = List.of(
            new Issuer("4", "4", Set.of(13, 16, 19)),
            new Issuer("51", "55", Set.of(16)),
            new Issuer("2221", "2720", Set.of(16)),
            new Issuer("34", "34", Set.of(15)),
            new Issuer("37", "37", Set.of(15)),
            new Issuer("6011", "6011", range(16, 20)),
            new Issuer("644", "649", range(16, 20)),
            new Issuer("65", "65", range(16, 20)),
            new Issuer("300", "305", range(14, 20)),
            new Issuer("36", "36", range(14, 20)),
            new Issuer("38", "39", range(14, 20)),
            new Issuer("3528", "3589", range(16, 20)),
            new Issuer("62", "62", range(16, 20)),
            new Issuer("50", "50", range(12, 20)),
            new Issuer("56", "69", range(12, 20)),
            new Issuer("2200", "2204", range(16, 20)),
            new Issuer("60", "60", Set.of(16)),
            new Issuer("81", "82", Set.of(16)),
            new Issuer("508", "508", Set.of(16)),
            new Issuer("1", "1", Set.of(15)));

    public static boolean cardIssuer(String value) {
        String digits = digits(value);
        for (Issuer issuer : CARD_ISSUERS) {
            if (digits.length() < issuer.low().length()) {
                continue;
            }
            String prefix = digits.substring(0, issuer.low().length());
            if (issuer.low().compareTo(prefix) <= 0 && prefix.compareTo(issuer.high()) <= 0
                    && issuer.lengths().contains(digits.length())) {
                return true;
            }
        }
        return false;
    }

    private static final Set<List<Integer>> CARD_GROUPS = Set.of(
            List.of(4, 4, 4, 4), List.of(4, 6, 5), List.of(4, 6, 4), List.of(4, 4, 4, 4, 3),
            List.of(4, 4, 4, 1));

    public static boolean cardGrouping(String value) {
        List<Integer> groups = new ArrayList<>();
        for (String part : Py.strip(value).split("[ -]", -1)) {
            if (!part.isEmpty()) {
                groups.add(Py.len(part));
            }
        }
        long fours = groups.stream().filter(g -> g == 4).count();
        return groups.size() == 1 || CARD_GROUPS.contains(groups) || fours >= 3;
    }

    // --- UK -------------------------------------------------------------------------

    /**
     * ISO 13616 lengths for the countries whose IBANs these documents most often carry. A
     * country not listed is checked by mod-97 and the general length range alone.
     */
    private static final Map<String, Integer> IBAN_LENGTHS = Map.ofEntries(
            Map.entry("AD", 24), Map.entry("AE", 23), Map.entry("AT", 20), Map.entry("BE", 16),
            Map.entry("BG", 22), Map.entry("BR", 29), Map.entry("CH", 21), Map.entry("CY", 28),
            Map.entry("CZ", 24), Map.entry("DE", 22), Map.entry("DK", 18), Map.entry("EE", 20),
            Map.entry("ES", 24), Map.entry("FI", 18), Map.entry("FR", 27), Map.entry("GB", 22),
            Map.entry("GI", 23), Map.entry("GR", 27), Map.entry("HR", 21), Map.entry("HU", 28),
            Map.entry("IE", 22), Map.entry("IS", 26), Map.entry("IT", 27), Map.entry("LI", 21),
            Map.entry("LT", 20), Map.entry("LU", 20), Map.entry("LV", 21), Map.entry("MC", 27),
            Map.entry("MT", 31), Map.entry("NL", 18), Map.entry("NO", 15), Map.entry("PL", 28),
            Map.entry("PT", 25), Map.entry("RO", 24), Map.entry("SA", 24), Map.entry("SE", 24),
            Map.entry("SI", 19), Map.entry("SK", 24), Map.entry("SM", 27), Map.entry("TR", 26));

    /** The SWIFT IBAN registry, and the countries of Africa that use IBANs outside it. */
    private static final Set<String> IBAN_COUNTRIES = Set.of(
            "AD", "AE", "AL", "AT", "AZ", "BA", "BE", "BG", "BH", "BI", "BR", "BY", "CH", "CR", "CY", "CZ",
            "DE", "DJ", "DK", "DO", "EE", "EG", "ES", "FI", "FK", "FO", "FR", "GB", "GE", "GI", "GL", "GR",
            "GT", "HN", "HR", "HU", "IE", "IL", "IQ", "IS", "IT", "JO", "KW", "KZ", "LB", "LC", "LI", "LT",
            "LU", "LV", "LY", "MC", "MD", "ME", "MK", "MN", "MR", "MT", "MU", "NI", "NL", "NO", "OM", "PK",
            "PL", "PS", "PT", "QA", "RO", "RS", "RU", "SA", "SC", "SD", "SE", "SI", "SK", "SM", "SO", "ST",
            "SV", "TL", "TN", "TR", "UA", "VA", "VG", "XK", "YE", "AO", "BF", "BJ", "CF", "CG", "CI", "CM",
            "CV", "DZ", "GA", "GQ", "GW", "IR", "KM", "MA", "MG", "ML", "MZ", "NE", "SN", "TD", "TG");

    public static boolean ibanMod97(String value) {
        String cleaned = Py.upper(noSpace(value));
        int length = Py.len(cleaned);
        if (length < 15 || length > 34 || !Py.allAlpha(Py.head(cleaned, 2))
                || !Py.allDigits(Py.slice(cleaned, 2, 4))) {
            return false;
        }
        // Only the countries that issue IBANs: a code in a US patient list passed mod-97 with a
        // country that does not exist.
        if (!IBAN_COUNTRIES.contains(Py.head(cleaned, 2))) {
            return false;
        }
        // Each country's IBAN has one length. Without it, a Portuguese CPE code and the word
        // after it pass mod-97 about once in 97 tries.
        Integer expected = IBAN_LENGTHS.get(Py.head(cleaned, 2));
        if (expected != null && length != expected) {
            return false;
        }
        String rearranged = Py.slice(cleaned, 4, length) + Py.head(cleaned, 4);
        StringBuilder converted = new StringBuilder();
        for (int c : rearranged.codePoints().toArray()) {
            if (Py.isDigit(c)) {
                converted.append(Character.digit(c, 10));
            } else if (Py.isAlpha(c)) {
                converted.append(c - 55);
            } else {
                return false;
            }
        }
        try {
            return new java.math.BigInteger(converted.toString()).mod(java.math.BigInteger.valueOf(97))
                    .intValue() == 1;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static final String NI_INVALID_FIRST = "DFIQUV";
    private static final String NI_INVALID_SECOND = "DFIOQUV";
    private static final Set<String> NI_RESERVED_PAIRS = Set.of("BG", "GB", "NK", "KN", "TN", "NT", "ZZ");

    public static boolean niPrefix(String value) {
        String cleaned = Py.upper(noSpace(value));
        if (Py.len(cleaned) < 2) {
            return false;
        }
        String first = Py.slice(cleaned, 0, 1);
        String second = Py.slice(cleaned, 1, 2);
        if (NI_INVALID_FIRST.contains(first) || NI_INVALID_SECOND.contains(second)) {
            return false;
        }
        return !NI_RESERVED_PAIRS.contains(Py.head(cleaned, 2));
    }

    public static boolean vatMod97(String value) {
        String digits = digits(value);
        if (digits.length() != 9 && digits.length() != 12) {
            return false;
        }
        int weighted = 0;
        int[] weights = {8, 7, 6, 5, 4, 3, 2};
        for (int i = 0; i < 7; i++) {
            weighted += d(digits, i) * weights[i];
        }
        int check = Integer.parseInt(digits.substring(7, 9));
        return (weighted + check) % 97 == 0 || (weighted + 55 + check) % 97 == 0;
    }

    public static boolean sortCode(String value) {
        String digits = digits(value);
        return digits.length() == 6 && distinct(digits) > 1;
    }

    private static final Pattern UK_POSTCODE = Pattern.compile(
            "^(GIR ?0AA|[A-PR-UWYZ]([0-9]{1,2}|([A-HK-Y][0-9]([0-9ABEHMNPRV-Y])?)"
                    + "|[0-9][A-HJKPS-UW]) ?[0-9][ABD-HJLNP-UW-Z]{2})$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    public static boolean ukPostcode(String value) {
        // Python's `$` also matches before a final newline; strip() has removed any.
        return UK_POSTCODE.matcher(Py.strip(value)).find();
    }

    private static final List<String> UK_PHONE_PREFIXES = List.of("01", "02", "03", "05", "07", "08", "09");

    public static boolean ukPhone(String value) {
        String cleaned = noSpace(value).replace("-", "");
        if (cleaned.startsWith("+44")) {
            cleaned = "0" + cleaned.substring(3);
        }
        String digits = digits(cleaned);
        if (digits.length() != 10 && digits.length() != 11) {
            return false;
        }
        return UK_PHONE_PREFIXES.stream().anyMatch(digits::startsWith);
    }

    // --- dates of birth -------------------------------------------------------------

    private static final String DAY = "(3[01]|[12]\\d|0[1-9]|[1-9]| [1-9])";
    private static final String MONTH = "(1[0-2]|0[1-9]|[1-9])";
    private static final String YEAR = "(\\d\\d\\d\\d)";
    private static final String SHORT_YEAR = "(\\d\\d)";
    private static final List<String> MONTHS = List.of("january", "february", "march", "april",
            "may", "june", "july", "august", "september", "october", "november", "december");
    private static final String ABBREVIATED = "(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)";
    private static final String FULL = "(" + String.join("|", MONTHS) + ")";

    private enum Order { DMY, YMD }

    private record DateFormat(Pattern pattern, Order order, boolean shortYear, boolean named) {}

    /** The formats Python's {@code strptime} is tried with, in its order, as it reads them. */
    private static final List<DateFormat> DATE_FORMATS = List.of(
            format(DAY + "/" + MONTH + "/" + YEAR, Order.DMY, false, false),
            format(DAY + "-" + MONTH + "-" + YEAR, Order.DMY, false, false),
            format(DAY + "\\." + MONTH + "\\." + YEAR, Order.DMY, false, false),
            format(DAY + "/" + MONTH + "/" + SHORT_YEAR, Order.DMY, true, false),
            format(DAY + "\\s+" + ABBREVIATED + "\\s+" + YEAR, Order.DMY, false, true),
            format(DAY + "\\s+" + FULL + "\\s+" + YEAR, Order.DMY, false, true),
            format(YEAR + "-" + MONTH + "-" + DAY, Order.YMD, false, false));

    private static DateFormat format(String regex, Order order, boolean shortYear, boolean named) {
        return new DateFormat(Pattern.compile("(?i)" + regex), order, shortYear, named);
    }

    /** Where a written date's spaces were: between a digit and a letter. */
    private static final Pattern DIGIT_LETTER = Pattern.compile(
            "(?<=\\d)(?=[^\\W\\d_])|(?<=[^\\W\\d_])(?=\\d)", Pattern.UNICODE_CHARACTER_CLASS);

    public static boolean plausibleDob(String value) {
        // OCR drops the spaces of a written date: 14March1981.
        String text = DIGIT_LETTER.matcher(Py.collapse(value)).replaceAll(" ");
        for (DateFormat format : DATE_FORMATS) {
            Matcher m = format.pattern().matcher(text);
            if (!m.matches()) {
                continue;
            }
            String dayText = format.order() == Order.DMY ? m.group(1) : m.group(3);
            String monthText = m.group(2);
            String yearText = format.order() == Order.DMY ? m.group(3) : m.group(1);
            int day = Integer.parseInt(dayText.trim());
            int month = format.named()
                    ? monthOf(monthText)
                    : Integer.parseInt(monthText);
            int year = Integer.parseInt(yearText);
            if (format.shortYear()) {
                year += year <= 68 ? 2000 : 1900;
            }
            LocalDate parsed;
            try {
                parsed = LocalDate.of(year, month, day);
            } catch (java.time.DateTimeException e) {
                continue;
            }
            double age = ChronoUnit.DAYS.between(parsed, LocalDate.now()) / 365.25;
            return 0 <= age && age <= 120;
        }
        return false;
    }

    private static int monthOf(String name) {
        String lower = Py.lower(name);
        for (int i = 0; i < MONTHS.size(); i++) {
            if (MONTHS.get(i).equals(lower) || MONTHS.get(i).startsWith(lower) && lower.length() == 3) {
                return i + 1;
            }
        }
        throw new IllegalArgumentException(name);
    }

    // --- other jurisdictions ----------------------------------------------------------

    /** An SSN that shows only its last four digits, which HIPAA still counts as an identifier. */
    private static final Pattern MASKED_SSN =
            Pattern.compile("[xX*•#]{3}-[xX*•#]{2}-(\\d{4})", Pattern.UNICODE_CHARACTER_CLASS);

    public static boolean usSsn(String value) {
        Matcher masked = MASKED_SSN.matcher(Py.strip(value));
        if (masked.matches()) {
            return !masked.group(1).equals("0000");
        }
        String digits = digits(value);
        if (digits.length() != 9) {
            return false;
        }
        String area = digits.substring(0, 3);
        String group = digits.substring(3, 5);
        String serial = digits.substring(5);
        if (area.equals("000") || area.equals("666") || area.startsWith("9")) {
            return false;
        }
        return !group.equals("00") && !serial.equals("0000");
    }

    /** Four numbers from 0 to 255, none written with a leading zero. */
    public static boolean ipv4(String value) {
        String[] parts = value.split("\\.", -1);
        if (parts.length != 4) {
            return false;
        }
        for (String part : parts) {
            if (part.isEmpty() || !Py.allDigits(part)
                    || part.length() > 1 && part.startsWith("0") || integer(part).intValue() > 255) {
                return false;
            }
        }
        return true;
    }

    public static boolean usEin(String value) {
        String digits = digits(value);
        return digits.length() == 9
                && !Set.of("00", "07", "08", "09", "17", "18", "19").contains(digits.substring(0, 2));
    }

    public static boolean abaRouting(String value) {
        String digits = digits(value);
        return digits.length() == 9 && weightedMod(digits, new int[] {3, 7, 1, 3, 7, 1, 3, 7, 1}, 10) == 0;
    }

    public static boolean nlBsn(String value) {
        String digits = digits(value);
        if (digits.length() != 9 || digits.equals("000000000")) {
            return false;
        }
        return weightedMod(digits, new int[] {9, 8, 7, 6, 5, 4, 3, 2, -1}, 11) == 0;
    }

    private static final Set<String> PT_NIF_PREFIXES = Set.of("45", "70", "71", "72", "74", "75", "77", "78", "79");

    public static boolean ptNif(String value) {
        String digits = digits(value);
        // People: 1, 2 and, since the 2s ran out, 3; 45 for non-residents. Companies and other
        // entities: 5, 6, 8, 9 and the 7s (estates, funds, non-resident bodies).
        if (digits.length() != 9
                || ("1235689".indexOf(digits.charAt(0)) < 0 && !PT_NIF_PREFIXES.contains(digits.substring(0, 2)))) {
            return false;
        }
        int total = 0;
        for (int i = 0; i < 8; i++) {
            total += d(digits, i) * (9 - i);
        }
        int check = 11 - (total % 11);
        return d(digits, 8) == (check >= 10 ? 0 : check);
    }

    public static boolean esDni(String value) {
        String cleaned = Py.upper(noSpace(value)).replace("-", "");
        if (Py.len(cleaned) != 9) {
            return false;
        }
        String body = Py.head(cleaned, 8);
        String letter = Py.slice(cleaned, 8, 9);
        String first = Py.head(body, 1);
        if (first.equals("X") || first.equals("Y") || first.equals("Z")) {
            body = ("XYZ".indexOf(first)) + body.substring(1);
        }
        if (!Py.allDigits(body) || !Py.allAlpha(letter)) {
            return false;
        }
        int index = integer(body).mod(java.math.BigInteger.valueOf(23)).intValue();
        return String.valueOf("TRWAGMYFPDXBNJZSQVHLCKE".charAt(index)).equals(letter);
    }

    public static boolean esNie(String value) {
        String cleaned = Py.upper(noSpace(value)).replace("-", "");
        return !cleaned.isEmpty() && "XYZ".indexOf(cleaned.charAt(0)) >= 0 && esDni(cleaned);
    }

    public static boolean esCif(String value) {
        String cleaned = Py.upper(noSpace(value)).replace("-", "");
        if (cleaned.length() != 9 || !Py.allDigits(cleaned.substring(1, 8))) {
            return false;
        }
        int sum = 0;
        for (int i = 1; i <= 7; i++) {
            int product = d(cleaned, i) * (i % 2 == 1 ? 2 : 1);
            sum += product / 10 + product % 10;
        }
        int check = (10 - sum % 10) % 10;
        char prefix = cleaned.charAt(0);
        char control = cleaned.charAt(8);
        boolean digit = control == '0' + check;
        boolean letter = control == "JABCDEFGHI".charAt(check);
        if ("ABEH".indexOf(prefix) >= 0) {
            return digit;
        }
        if ("NPQRSW".indexOf(prefix) >= 0) {
            return letter;
        }
        return "CDFGJUV".indexOf(prefix) >= 0 && (letter || digit);
    }

    public static boolean iePps(String value) {
        String cleaned = Py.upper(noSpace(value));
        int length = Py.len(cleaned);
        if ((length != 8 && length != 9) || !Py.allDigits(Py.head(cleaned, 7))) {
            return false;
        }
        String seven = digits(Py.head(cleaned, 7));
        int total = 0;
        for (int i = 0; i < 7; i++) {
            total += d(seven, i) * (8 - i);
        }
        if (length == 9 && Py.allAlpha(Py.slice(cleaned, 8, 9))) {
            total += (Py.slice(cleaned, 8, 9).codePointAt(0) - 64) * 9;
        }
        int index = Math.floorMod(total, 23);
        return String.valueOf("WABCDEFGHIJKLMNOPQRSTUV".charAt(index)).equals(Py.slice(cleaned, 7, 8));
    }

    /** How a NIR is written: unbroken, with its key apart, or in the groups of the carte Vitale. */
    private static final Set<List<Integer>> NIR_GROUPS = Set.of(
            List.of(15), List.of(13, 2), List.of(1, 2, 2, 2, 3, 3, 2), List.of(1, 2, 2, 5, 3, 2));

    /**
     * The key passes one number in 97, so an eleven-digit member ID and a ZIP code side by side
     * in a table now and then pass it. A NIR is not broken up that way.
     */
    public static boolean frNir(String value) {
        if (!NIR_GROUPS.contains(Py.split(value).stream().map(Py::len).toList())) {
            return false;
        }
        String cleaned = Py.upper(noSpace(value));
        String body = Py.head(cleaned, 13).replace("2A", "19").replace("2B", "18");
        String check = Py.slice(cleaned, 13, 15);
        if (!Py.allDigits(body) || !Py.allDigits(check)) {
            return false;
        }
        java.math.BigInteger ninetySeven = java.math.BigInteger.valueOf(97);
        return integer(check).intValue() == 97 - integer(body).mod(ninetySeven).intValue();
    }

    /** French SIREN company number: nine digits with a Luhn check digit. */
    public static boolean frSiren(String value) {
        String digits = digits(value);
        return digits.length() == 9 && !"000000000".equals(digits) && luhnValid(digits);
    }

    /** French SIRET: a SIREN and a 5-digit NIC. La Poste's other sites use a digit sum mod 5. */
    public static boolean frSiret(String value) {
        String digits = digits(value);
        if (digits.length() != 14 || !frSiren(digits.substring(0, 9))) {
            return false;
        }
        if (digits.startsWith("356000000") && !"35600000000048".equals(digits)) {
            int total = 0;
            for (int i = 0; i < digits.length(); i++) {
                total += d(digits, i);
            }
            return total % 5 == 0;
        }
        return luhnValid(digits);
    }

    public static boolean deSteuerId(String value) {
        String digits = digits(value);
        if (digits.length() != 11) {
            return false;
        }
        String ten = digits.substring(0, 10);
        int most = 0;
        for (char c : ten.toCharArray()) {
            most = Math.max(most, (int) ten.chars().filter(x -> x == c).count());
        }
        if (most != 2 && most != 3) {
            return false;
        }
        int product = 10;
        for (int i = 0; i < 10; i++) {
            int total = (d(ten, i) + product) % 10;
            if (total == 0) {
                total = 10;
            }
            product = (2 * total) % 11;
        }
        int check = (11 - product) % 10;
        return check == d(digits, 10);
    }

    private static final Map<String, Pattern> EU_VAT_BODIES = new LinkedHashMap<>();

    static {
        String[][] bodies = {
            {"AT", "U\\d{8}"}, {"BE", "[01]\\d{9}"}, {"BG", "\\d{9,10}"}, {"CY", "\\d{8}[A-Z]"},
            {"CZ", "\\d{8,10}"}, {"DE", "\\d{9}"}, {"DK", "\\d{8}"}, {"EE", "\\d{9}"},
            {"EL", "\\d{9}"}, {"ES", "[A-Z0-9]\\d{7}[A-Z0-9]"}, {"FI", "\\d{8}"},
            {"FR", "[A-HJ-NP-Z0-9]{2}\\d{9}"}, {"HR", "\\d{11}"}, {"HU", "\\d{8}"},
            {"IE", "\\d{7}[A-Z]{1,2}|\\d[A-Z+*]\\d{5}[A-Z]"}, {"IT", "\\d{11}"},
            {"LT", "\\d{9}|\\d{12}"}, {"LU", "\\d{8}"}, {"LV", "\\d{11}"}, {"MT", "\\d{8}"},
            {"NL", "\\d{9}B\\d{2}"}, {"PL", "\\d{10}"}, {"PT", "\\d{9}"}, {"RO", "\\d{2,10}"},
            {"SE", "\\d{12}"}, {"SI", "\\d{8}"}, {"SK", "\\d{10}"},
        };
        for (String[] body : bodies) {
            EU_VAT_BODIES.put(body[0], Pattern.compile(body[1], Pattern.UNICODE_CHARACTER_CLASS));
        }
    }

    public static boolean euVat(String value) {
        String written = noSpace(value).replace("-", "");
        if (Py.len(written) < 4 || !Py.allAlpha(Py.head(written, 2)) || !Py.isUpper(Py.head(written, 2))) {
            return false;
        }
        String country = Py.head(written, 2);
        String body = Py.upper(Py.slice(written, 2, Py.len(written)));
        if (country.equals("GB")) {
            return (Py.len(body) == 9 || Py.len(body) == 12) && vatMod97(body);
        }
        Pattern shape = EU_VAT_BODIES.get(country);
        return shape != null && shape.matcher(body).matches();
    }

    private static final Set<String> TWO_DIGIT_COUNTRY_CODES = Set.of(
            "20", "27", "30", "31", "32", "33", "34", "36", "39", "40", "41", "43", "44", "45",
            "46", "47", "48", "49", "51", "52", "53", "54", "55", "56", "57", "58", "60", "61",
            "62", "63", "64", "65", "66", "81", "82", "84", "86", "90", "91", "92", "93", "94",
            "95", "98");

    private static final Pattern LEAD = Pattern.compile("\\+(\\d+)", Pattern.UNICODE_CHARACTER_CLASS);

    private static boolean countryCodeIsWhole(String value) {
        Matcher lead = LEAD.matcher(Py.strip(value));
        if (!lead.lookingAt()) {
            return false;
        }
        String first = lead.group(1);
        int length = Py.len(first);
        if (length > 3) {
            return true;
        }
        if (length == 1) {
            return first.equals("1") || first.equals("7");
        }
        if (length == 2) {
            return TWO_DIGIT_COUNTRY_CODES.contains(first);
        }
        return "17".indexOf(first.charAt(0)) < 0 && !TWO_DIGIT_COUNTRY_CODES.contains(Py.head(first, 2));
    }

    public static boolean e164Phone(String value) {
        String digits = digits(value);
        return Py.strip(value).startsWith("+")
                && 8 <= digits.length() && digits.length() <= 15
                && !digits.startsWith("44")
                && countryCodeIsWhole(value);
    }

    public static boolean nanpPhone(String value) {
        String digits = digits(value);
        if (digits.length() == 11 && digits.startsWith("1")) {
            digits = digits.substring(1);
        }
        return digits.length() == 10 && "23456789".indexOf(digits.charAt(0)) >= 0
                && "23456789".indexOf(digits.charAt(3)) >= 0;
    }

    private static final String CF_KEYS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ";
    private static final int[] CF_ODD = {1, 0, 5, 7, 9, 13, 15, 17, 19, 21, 1, 0, 5, 7, 9, 13,
        15, 17, 19, 21, 2, 4, 18, 20, 11, 3, 6, 8, 12, 14, 16, 10, 22, 25, 24, 23};

    public static boolean itCodiceFiscale(String value) {
        String code = Py.upper(noSpace(value));
        if (Py.len(code) != 16 || !Py.allAlnum(code)) {
            return false;
        }
        int[] chars = code.codePoints().toArray();
        int total = 0;
        for (int position = 0; position < 15; position++) {
            int c = chars[position];
            if (position % 2 == 0) {
                int key = c < 128 ? CF_KEYS.indexOf(c) : -1;
                if (key < 0) {
                    return false;
                }
                total += CF_ODD[key];
            } else {
                total += Py.isDigit(c) ? Character.digit(c, 10) : c - 65;
            }
        }
        return total % 26 + 65 == chars[15];
    }

    public static boolean beNationalNumber(String value) {
        String digits = digits(value);
        if (digits.length() != 11) {
            return false;
        }
        long body = Long.parseLong(digits.substring(0, 9));
        int check = Integer.parseInt(digits.substring(9));
        long withTwo = Long.parseLong("2" + digits.substring(0, 9));
        return check == 97 - body % 97 || check == 97 - withTwo % 97;
    }

    public static boolean plPesel(String value) {
        String digits = digits(value);
        if (digits.length() != 11) {
            return false;
        }
        int total = weightedMod(digits.substring(0, 10), new int[] {1, 3, 7, 9, 1, 3, 7, 9, 1, 3}, 10);
        return (10 - total) % 10 == d(digits, 10);
    }

    public static boolean sePersonnummer(String value) {
        String digits = digits(value);
        if (digits.length() == 12) {
            digits = digits.substring(2);
        }
        if (digits.length() != 10) {
            return false;
        }
        int day = Integer.parseInt(digits.substring(4, 6));
        return plausibleDate(day > 60 ? day - 60 : day, Integer.parseInt(digits.substring(2, 4)))
                && luhnValid(digits);
    }

    public static boolean dkCpr(String value) {
        String digits = digits(value);
        return digits.length() == 10
                && plausibleDate(Integer.parseInt(digits.substring(0, 2)), Integer.parseInt(digits.substring(2, 4)));
    }

    public static boolean noFnr(String value) {
        String digits = digits(value);
        if (digits.length() != 11) {
            return false;
        }
        int day = Integer.parseInt(digits.substring(0, 2));
        int month = Integer.parseInt(digits.substring(2, 4));
        // D-numbers add 40 to the day; H-numbers add 40 to the month (41 to 52).
        if (!plausibleDate(day > 40 ? day - 40 : day, month > 40 ? month - 40 : month)) {
            return false;
        }
        int[] w1 = {3, 7, 6, 1, 8, 9, 4, 5, 2};
        int[] w2 = {5, 4, 3, 2, 7, 6, 5, 4, 3, 2};
        int r1 = weightedMod(digits.substring(0, 9), w1, 11);
        int k1 = r1 == 0 ? 0 : 11 - r1;
        if (k1 != d(digits, 9)) {
            return false;
        }
        int r2 = weightedMod(digits.substring(0, 10), w2, 11);
        int k2 = r2 == 0 ? 0 : 11 - r2;
        return k2 == d(digits, 10);
    }

    private static final Pattern FI_HETU =
            Pattern.compile("\\d{6}[+\\-A-FU-Y]\\d{3}[0-9A-Z]", Pattern.UNICODE_CHARACTER_CLASS);

    /** Finnish identity code (henkilötunnus): DDMMYY, century sign, three digits, check character. */
    public static boolean fiHetu(String value) {
        String code = Py.strip(value).toUpperCase(java.util.Locale.ROOT);
        if (!FI_HETU.matcher(code).matches()) {
            return false;
        }
        char sign = code.charAt(6);
        int century = sign == '+' ? 1800 : "-YXWVU".indexOf(sign) >= 0 ? 1900 : 2000;
        String numbers = digits(code.substring(0, 6)) + digits(code.substring(7, 10));
        try {
            LocalDate.of(century + Integer.parseInt(numbers.substring(4, 6)),
                    Integer.parseInt(numbers.substring(2, 4)), Integer.parseInt(numbers.substring(0, 2)));
        } catch (java.time.DateTimeException e) {
            return false;
        }
        return "0123456789ABCDEFHJKLMNPRSTUVWXY".charAt((int) (Long.parseLong(numbers) % 31)) == code.charAt(10);
    }

    public static boolean chAhv(String value) {
        String digits = digits(value);
        if (digits.length() != 13 || !digits.startsWith("756")) {
            return false;
        }
        int total = 0;
        for (int i = 0; i < 12; i++) {
            total += d(digits, i) * (i % 2 == 1 ? 3 : 1);
        }
        return (10 - total % 10) % 10 == d(digits, 12);
    }

    private static int mod11Digit(String digits, int[] weights) {
        int remainder = weightedMod(digits, weights, 11);
        return remainder < 2 ? 0 : 11 - remainder;
    }

    private static int[] descending(int from, int length) {
        int[] out = new int[length];
        for (int i = 0; i < length; i++) {
            out[i] = from - i;
        }
        return out;
    }

    public static boolean brCpf(String value) {
        String digits = digits(value);
        if (digits.length() != 11 || distinct(digits) == 1) {
            return false;
        }
        int first = mod11Digit(digits.substring(0, 9), descending(10, 9));
        int second = mod11Digit(digits.substring(0, 10), descending(11, 10));
        return digits.substring(9).equals("" + first + second);
    }

    public static boolean brCnpj(String value) {
        String digits = digits(value);
        if (digits.length() != 14 || distinct(digits) == 1) {
            return false;
        }
        int first = mod11Digit(digits.substring(0, 12), new int[] {5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2});
        int second = mod11Digit(digits.substring(0, 13), new int[] {6, 5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2});
        return digits.substring(12).equals("" + first + second);
    }

    private static final int[][] VERHOEFF_D = {
        {0, 1, 2, 3, 4, 5, 6, 7, 8, 9}, {1, 2, 3, 4, 0, 6, 7, 8, 9, 5},
        {2, 3, 4, 0, 1, 7, 8, 9, 5, 6}, {3, 4, 0, 1, 2, 8, 9, 5, 6, 7},
        {4, 0, 1, 2, 3, 9, 5, 6, 7, 8}, {5, 9, 8, 7, 6, 0, 4, 3, 2, 1},
        {6, 5, 9, 8, 7, 1, 0, 4, 3, 2}, {7, 6, 5, 9, 8, 2, 1, 0, 4, 3},
        {8, 7, 6, 5, 9, 3, 2, 1, 0, 4}, {9, 8, 7, 6, 5, 4, 3, 2, 1, 0},
    };
    private static final int[][] VERHOEFF_P = {
        {0, 1, 2, 3, 4, 5, 6, 7, 8, 9}, {1, 5, 7, 6, 2, 8, 3, 0, 9, 4},
        {5, 8, 0, 3, 7, 9, 6, 1, 4, 2}, {8, 9, 1, 6, 0, 4, 3, 5, 2, 7},
        {9, 4, 5, 3, 1, 2, 6, 8, 7, 0}, {4, 2, 8, 6, 5, 7, 3, 9, 0, 1},
        {2, 7, 9, 3, 8, 0, 6, 4, 1, 5}, {7, 0, 4, 6, 9, 1, 3, 2, 5, 8},
    };

    static boolean verhoeff(String value) {
        String digits = digits(value);
        int checksum = 0;
        for (int position = 0; position < digits.length(); position++) {
            int digit = d(digits, digits.length() - 1 - position);
            checksum = VERHOEFF_D[checksum][VERHOEFF_P[position % 8][digit]];
        }
        return checksum == 0;
    }

    public static boolean inAadhaar(String value) {
        String digits = digits(value);
        return digits.length() == 12 && "01".indexOf(digits.charAt(0)) < 0 && verhoeff(digits);
    }

    public static boolean inPan(String value) {
        String code = Py.upper(noSpace(value));
        return Py.len(code) == 10
                && Py.allAlpha(Py.head(code, 5))
                && Py.allDigits(Py.slice(code, 5, 9))
                && Py.allAlpha(Py.slice(code, 9, 10))
                && "ABCFGHJLPT".contains(Py.slice(code, 3, 4));
    }

    private static final String BASE36 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ";

    /**
     * Indian GSTIN: a state code, the holder's PAN, an entity digit, Z, a check character. The
     * check character is a base-36 Luhn variant over the first fourteen characters.
     */
    public static boolean inGstin(String value) {
        String code = Py.upper(noSpace(value));
        if (code.length() != 15 || code.chars().anyMatch(c -> BASE36.indexOf(c) < 0)
                || !Py.allDigits(code.substring(0, 2))) {
            return false;
        }
        int state = Integer.parseInt(code.substring(0, 2));
        // 97 is "Other Territory", for places outside the numbered states.
        if ((state < 1 || state > 38) && state != 97) {
            return false;
        }
        if (!inPan(code.substring(2, 12)) || code.charAt(13) != 'Z') {
            return false;
        }
        int total = 0;
        for (int i = 0; i < 14; i++) {
            int product = BASE36.indexOf(code.charAt(i)) * (i % 2 == 0 ? 1 : 2);
            total += product / 36 + product % 36;
        }
        return BASE36.charAt((36 - total % 36) % 36) == code.charAt(14);
    }

    /** Indian IFSC: four letters for the bank, a zero, six characters for the branch. */
    public static boolean inIfsc(String value) {
        String code = Py.upper(noSpace(value));
        return Py.len(code) == 11
                && Py.allAlpha(Py.head(code, 4))
                && "0".equals(Py.slice(code, 4, 5))
                && Py.allAlnum(Py.slice(code, 5, 11));
    }

    /** ISO 3166-1 alpha-2 country codes, one line for each first letter. */
    private static final Set<String> ISO_COUNTRY_CODES = Set.of(String.join(" ",
            "AD AE AF AG AI AL AM AO AQ AR AS AT AU AW AX AZ",
            "BA BB BD BE BF BG BH BI BJ BL BM BN BO BQ BR BS BT BV BW BY BZ",
            "CA CC CD CF CG CH CI CK CL CM CN CO CR CU CV CW CX CY CZ",
            "DE DJ DK DM DO DZ",
            "EC EE EG EH ER ES ET",
            "FI FJ FK FM FO FR",
            "GA GB GD GE GF GG GH GI GL GM GN GP GQ GR GS GT GU GW GY",
            "HK HM HN HR HT HU",
            "ID IE IL IM IN IO IQ IR IS IT",
            "JE JM JO JP",
            "KE KG KH KI KM KN KP KR KW KY KZ",
            "LA LB LC LI LK LR LS LT LU LV LY",
            "MA MC MD ME MF MG MH MK ML MM MN MO MP MQ MR MS MT MU MV MW MX MY MZ",
            "NA NC NE NF NG NI NL NO NP NR NU NZ",
            "OM",
            "PA PE PF PG PH PK PL PM PN PR PS PT PW PY",
            "QA",
            "RE RO RS RU RW",
            "SA SB SC SD SE SG SH SI SJ SK SL SM SN SO SR SS ST SV SX SY SZ",
            "TC TD TF TG TH TJ TK TL TM TN TO TR TT TV TW TZ",
            "UA UG UM US UY UZ",
            "VA VC VE VG VI VN VU",
            "WF WS",
            "YE YT",
            "ZA ZM ZW").split(" "));

    /** ISO 9362 BIC / SWIFT: 4 bank letters, 2 country letters, 2 location, optional 3 branch. */
    public static boolean bicSwift(String value) {
        String code = noSpace(value);
        int length = Py.len(code);
        return (length == 8 || length == 11)
                && code.chars().allMatch(c -> c < 128)
                && Py.allAlnum(code)
                && Py.upper(code).equals(code)
                && Py.allAlpha(Py.head(code, 4))
                && ISO_COUNTRY_CODES.contains(Py.slice(code, 4, 6));
    }

    /** Pakistani CNIC: thirteen digits, the first naming the province, 1 to 7. */
    public static boolean pkCnic(String value) {
        String digits = digits(value);
        return digits.length() == 13 && "1234567".indexOf(digits.charAt(0)) >= 0;
    }

    public static boolean caSin(String value) {
        String digits = digits(value);
        return digits.length() == 9 && "08".indexOf(digits.charAt(0)) < 0 && luhnValid(digits);
    }

    public static boolean auTfn(String value) {
        String digits = digits(value);
        return digits.length() == 9 && weightedMod(digits, new int[] {1, 4, 3, 7, 5, 8, 6, 9, 10}, 11) == 0;
    }

    public static boolean auAbn(String value) {
        String digits = digits(value);
        if (digits.length() != 11 || d(digits, 0) == 0) return false;
        String adjusted = (d(digits, 0) - 1) + digits.substring(1);
        return weightedMod(adjusted, new int[] {10, 1, 3, 5, 7, 9, 11, 13, 15, 17, 19}, 89) == 0;
    }

    public static boolean auMedicare(String value) {
        String digits = digits(value);
        if (digits.length() != 10 && digits.length() != 11) return false;
        if (d(digits, 0) < 2 || d(digits, 0) > 6 || digits.indexOf('0', 9) >= 0) return false;
        return weightedMod(digits.substring(0, 8), new int[] {1, 3, 7, 9, 1, 3, 7, 9}, 10) == d(digits, 8);
    }

    /** Turkish citizen number (T.C. Kimlik No): eleven digits, the last two check digits. */
    public static boolean trTckn(String value) {
        String digits = digits(value);
        if (digits.length() != 11 || digits.charAt(0) == '0') {
            return false;
        }
        int odd = 0;
        int even = 0;
        for (int i = 0; i < 9; i++) {
            if (i % 2 == 0) {
                odd += d(digits, i);
            } else {
                even += d(digits, i);
            }
        }
        int tenth = Math.floorMod(7 * odd - even, 10);
        return d(digits, 9) == tenth && d(digits, 10) == (odd + even + tenth) % 10;
    }

    /** Turkish tax number (Vergi Kimlik No): ten digits, the last a check digit. */
    public static boolean trVkn(String value) {
        String digits = digits(value);
        if (digits.length() != 10 || digits.equals("0000000000")) {
            return false;
        }
        int total = 0;
        for (int i = 0; i < 9; i++) {
            int shifted = (d(digits, i) + 9 - i) % 10;
            total += shifted == 9 ? 9 : (shifted << (9 - i)) % 9;
        }
        return d(digits, 9) == Math.floorMod(-total, 10);
    }

    // --- Credentials ----------------------------------------------------------------

    /**
     * A JSON Web Token: its first part decodes to a JSON object that names an {@code alg}.
     * Three runs of base64 joined by dots are common enough in URLs and logs. The header is
     * what makes one a token.
     */
    public static boolean jwtHeader(String value) {
        int dot = value.indexOf('.');
        String header = dot < 0 ? value : value.substring(0, dot);
        // Python's decoder skips what is not base64; the pattern lets nothing else through.
        String padded = header + "=".repeat(Math.floorMod(-header.length(), 4));
        String json;
        try {
            byte[] decoded = java.util.Base64.getUrlDecoder().decode(padded);
            json = java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                    .decode(java.nio.ByteBuffer.wrap(decoded)).toString();
        } catch (IllegalArgumentException | java.nio.charset.CharacterCodingException e) {
            return false;
        }
        return JsonObject.hasKey(json, "alg");
    }

    private static final Pattern PLACEHOLDER = io.github.complydoc4j.text.PyRegex.compile(
            "(?i)^(?:x+|\\*+|\\.+|-+|_+|0+|1234\\w*|changeme\\w*|password\\w*|passw(?:or)?d?|secret\\w*|"
            + "your[_-]?\\w*|my[_-]?\\w*|example\\w*|sample\\w*|dummy\\w*|test\\w*|placeholder\\w*|"
            + "redacted|none|null|undefined|todo|tbd|<[^>]*>|.*example.*|\\$\\{[^}]*\\}|\\{\\{[^}]*\\}\\}|%\\w+%|\\$\\w+)$");

    /**
     * A value that could be a working secret rather than a placeholder for one. Documentation
     * is full of {@code api_key=your_key_here} and {@code postgres://user:password@host}. A
     * real key mixes letters and digits and does not repeat itself much.
     */
    public static boolean realSecret(String value) {
        String secret = Py.strip(value, "'\"");
        int length = Py.len(secret);
        if (length < 8 || PLACEHOLDER.matcher(secret).find()) {
            return false;
        }
        Map<Integer, Integer> counts = new LinkedHashMap<>();
        secret.codePoints().forEach(c -> counts.merge(c, 1, Integer::sum));
        double entropy = 0.0;
        for (int n : counts.values()) {
            double p = (double) n / length;
            entropy -= p * (Math.log(p) / Math.log(2));
        }
        boolean hasDigit = secret.codePoints().anyMatch(Py::isDigit);
        boolean hasLetter = secret.codePoints().anyMatch(Py::isAlpha);
        return hasDigit && hasLetter && entropy >= 3.0;
    }
}
