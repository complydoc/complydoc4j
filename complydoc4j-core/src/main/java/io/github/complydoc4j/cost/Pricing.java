package io.github.complydoc4j.cost;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * {@code pricing.yaml} and the vendored price table, merged as complydoc's {@code load_config} merges
 * them: the curated entries take the catalogue's prices, the catalogue's models are added behind them,
 * and each provider's current line-up is the comparison.
 */
public final class Pricing {

    private static final String SHIPPED = "/io/github/complydoc4j/config/";

    /** The model the summary quotes when it has to name one number. */
    public static final String HEADLINE_MODEL = "claude-sonnet-5";

    public record Tokenizer(String encoding, String fidelity, String note, double ratio) {
        /** A name for the count this produces: two models that count alike share it. */
        public String key() {
            if (fidelity.equals("exact")) {
                return encoding;
            }
            return encoding + "x" + g(ratio);
        }

        private static String g(double value) {
            if (value == Math.rint(value) && Math.abs(value) < 1e15) {
                return Long.toString((long) value);
            }
            String s = Double.toString(value);
            return s.contains("E") ? new java.math.BigDecimal(s).stripTrailingZeros().toPlainString() : s;
        }
    }

    /** One formula for counting a page's image tokens: kind is width_height, tiled or flat_per_image. */
    public record Formula(String kind, double divisor, Integer capTokens, int baseTokens, int tileTokens,
            int tilePx, int maxShortSidePx, int maxLongSidePx, int tokensPerImage, Integer tileAbovePx) {}

    public record Model(String id, String provider, String displayName, boolean enabled, Double inputPerMtok,
            Double outputPerMtok, Double batchInputPerMtok, boolean supportsVision, String visionFormula,
            Tokenizer tokenizer, Integer maxInputTokens, boolean acceptsPdf, Double inputTokensPerSecond,
            LocalDate lastVerified, String priceSource, LocalDate importedOn, String sourceUrl) {

        public boolean priced() {
            return inputPerMtok != null;
        }

        Model withEnabled(boolean value) {
            return new Model(id, provider, displayName, value, inputPerMtok, outputPerMtok, batchInputPerMtok,
                    supportsVision, visionFormula, tokenizer, maxInputTokens, acceptsPdf, inputTokensPerSecond,
                    lastVerified, priceSource, importedOn, sourceUrl);
        }
    }

    public record Config(int stalenessWarnDays, String reportIn, Double usdToReport, Map<String, Formula> formulas,
            Map<String, Integer> resolutions, List<Model> models) {

        /** Models that are switched on and carry a price. */
        public List<Model> usable() {
            return models.stream().filter(m -> m.enabled() && m.priced()).toList();
        }
    }

    private static volatile Config shipped;

    private Pricing() {}

    public static Config shipped() {
        Config config = shipped;
        if (config == null) {
            synchronized (Pricing.class) {
                if (shipped == null) {
                    shipped = load(read("pricing.yaml"), read("model_prices.json"));
                }
                config = shipped;
            }
        }
        return config;
    }

    public static Config load(String pricingYaml, String tableJson) {
        Map<String, Object> raw = parse(pricingYaml);
        Table table = new Table(parse(tableJson));
        Map<String, Formula> formulas = new LinkedHashMap<>();
        map(raw.get("vision_formulas")).forEach((name, value) -> formulas.put(name, formula(map(value))));
        Map<String, Integer> resolutions = new LinkedHashMap<>();
        map(raw.get("resolution_presets")).forEach((name, value) ->
                resolutions.put(name, integer(map(value).get("long_edge_px"), 0)));
        List<Model> curated = new ArrayList<>();
        for (Object entry : list(raw.get("models"))) {
            curated.add(model(map(entry), table));
        }
        Map<String, Object> compare = map(raw.get("compare"));
        Map<String, Object> currency = map(raw.get("currency"));
        Map<String, Object> fx = map(currency.get("usd_to_gbp"));
        List<Model> merged = withImported(curated, formulas, compare, table);
        return new Config(integer(raw.get("staleness_warn_days"), 90),
                string(currency.get("report_in"), "GBP").toUpperCase(Locale.ROOT),
                fx.get("rate") instanceof Number n ? n.doubleValue() : null, formulas, resolutions, merged);
    }

    // ---- the catalogue ------------------------------------------------------------------------------------

    /** The vendored price table, {@code model_prices.json}. */
    record Table(Map<String, Object> data) {

        Map<String, Object> models() {
            return map(data.get("models"));
        }

        LocalDate imported() {
            return date(data.get("imported"));
        }

        String sourceUrl() {
            return data.get("source_url") instanceof String s ? s : null;
        }

        Map<String, Object> entry(String id) {
            Map<String, Object> models = models();
            Object found = models.get(id);
            if (found == null) {
                found = models.get(bare(id));
            }
            return found == null ? Map.of() : map(found);
        }

        String displayNameFor(String id) {
            Object name = entry(id).get("display_name");
            return name instanceof String s && !s.isEmpty() ? s : null;
        }

        LocalDate releasedOn(String id) {
            return date(entry(id).get("release_date"));
        }
    }

    private static final Map<String, String> VISION_FORMULA = Map.of("anthropic", "width_height_area", "openai",
            "tiled_512", "gemini", "flat_then_tiled", "deepseek", "tiled_512", "moonshot", "tiled_512", "zai",
            "tiled_512", "mistral", "tiled_512", "xai", "tiled_512");

    private static Tokenizer imported(String provider) {
        if (provider.equals("openai")) {
            return new Tokenizer("o200k_base", "exact", null, 1.0);
        }
        return new Tokenizer("o200k_base", "approximate", provider
                + " does not publish an offline tokenizer; token counts are approximated with the o200k_base"
                + " encoding.", 1.0);
    }

    /** Every model the table lists, switched off. */
    private static List<Model> catalogue(Table table) {
        List<Model> out = new ArrayList<>();
        new TreeMap<>(table.models()).forEach((name, value) -> {
            Map<String, Object> entry = map(value);
            String provider = string(entry.get("provider"), "unknown");
            String formula = VISION_FORMULA.get(provider);
            boolean takesImages = Boolean.TRUE.equals(entry.get("accepts_image"));
            String display = entry.get("display_name") instanceof String s && !s.isEmpty() ? s : name;
            out.add(new Model(name, provider, display, false, number(entry.get("input_per_mtok_usd")),
                    number(entry.get("output_per_mtok_usd")), number(entry.get("batch_input_per_mtok_usd")),
                    takesImages && formula != null, takesImages ? formula : null, imported(provider),
                    entry.get("max_input_tokens") instanceof Number n ? n.intValue() : null,
                    Boolean.TRUE.equals(entry.get("accepts_pdf")), null, null, "imported", table.imported(),
                    table.sourceUrl()));
        });
        return out;
    }

    private static List<Model> withImported(List<Model> curated, Map<String, Formula> formulas,
            Map<String, Object> compare, Table table) {
        Map<String, Model> catalogue = new LinkedHashMap<>();
        for (Model model : catalogue(table)) {
            catalogue.put(model.id(), model);
        }
        List<Model> pricing = new ArrayList<>();
        for (Model model : curated) {
            pricing.add(pricedFrom(model, catalogue));
        }
        Set<String> known = new LinkedHashSet<>();
        for (Model model : pricing) {
            known.add(model.id());
            known.add(bare(model.id()));
        }
        List<Model> extra = catalogue.values().stream().filter(m -> !known.contains(m.id())).toList();
        if (extra.isEmpty()) {
            return pricing;
        }
        List<Model> merged = new ArrayList<>(pricing);
        for (Model model : extra) {
            if (model.visionFormula() == null || formulas.containsKey(model.visionFormula())) {
                merged.add(model);
            }
        }
        boolean topUp = !Boolean.FALSE.equals(compare.get("top_up_from_catalogue"));
        if (topUp) {
            List<String> wanted = new ArrayList<>();
            for (Object provider : list(compare.get("providers"))) {
                wanted.add(provider.toString().toLowerCase(Locale.ROOT));
            }
            merged = select(merged, integer(compare.get("per_provider"), 4), wanted, table);
        }
        return merged;
    }

    private static Model pricedFrom(Model model, Map<String, Model> catalogue) {
        Model listed = catalogue.get(model.id());
        if (listed == null) {
            listed = catalogue.get(bare(model.id()));
        }
        if (listed == null || !listed.priced()) {
            return model;
        }
        return new Model(model.id(), model.provider(), model.displayName(), model.enabled(),
                model.inputPerMtok() != null ? model.inputPerMtok() : listed.inputPerMtok(),
                model.outputPerMtok() != null ? model.outputPerMtok() : listed.outputPerMtok(),
                model.batchInputPerMtok() != null ? model.batchInputPerMtok() : listed.batchInputPerMtok(),
                model.supportsVision(), model.visionFormula(), model.tokenizer(),
                model.maxInputTokens() != null && model.maxInputTokens() != 0 ? model.maxInputTokens()
                        : listed.maxInputTokens(),
                model.acceptsPdf() || listed.acceptsPdf(), model.inputTokensPerSecond(), null, "imported",
                listed.importedOn(), listed.sourceUrl());
    }

    private static final List<String> SPECIALISED = List.of("codex", "computer-use", "realtime", "live", "tts",
            "audio", "omni", "customtools", "search", "guard", "moderation", "translate", "build", "multi-agent",
            "codex", "codestral", "devstral", "voxtral", "whisper");

    private static final Map<String, List<String>> MARQUES = new LinkedHashMap<>();

    static {
        MARQUES.put("anthropic", List.of("claude"));
        MARQUES.put("openai", List.of("gpt", "o1", "o3", "o4"));
        MARQUES.put("gemini", List.of("gemini", "gemma"));
        MARQUES.put("deepseek", List.of("deepseek"));
        MARQUES.put("moonshot", List.of("kimi"));
        MARQUES.put("zai", List.of("glm"));
        MARQUES.put("mistral", List.of("mistral", "pixtral", "devstral", "codestral", "magistral", "ministral"));
        MARQUES.put("xai", List.of("grok"));
    }

    private static List<String> otherProviders(String provider) {
        List<String> words = new ArrayList<>();
        if (!MARQUES.containsKey(provider)) {
            return words;
        }
        MARQUES.forEach((other, list) -> {
            if (!other.equals(provider)) {
                words.addAll(list);
            }
        });
        return words;
    }

    private static List<Model> select(List<Model> models, int perProvider, List<String> providers, Table table) {
        Map<String, List<Model>> candidates = new LinkedHashMap<>();
        for (Model model : models) {
            if (!providers.isEmpty() && !providers.contains(model.provider().toLowerCase(Locale.ROOT))) {
                continue;
            }
            if (!model.priced()) {
                continue;
            }
            String name = bare(model.id()).toLowerCase(Locale.ROOT);
            if (SPECIALISED.stream().anyMatch(name::contains)) {
                continue;
            }
            if (otherProviders(model.provider()).stream().anyMatch(name::contains)) {
                continue;
            }
            candidates.computeIfAbsent(model.provider(), k -> new ArrayList<>()).add(model);
        }
        Set<String> chosen = new LinkedHashSet<>();
        for (List<Model> available : candidates.values()) {
            for (Model model : currentLineup(available, perProvider, table)) {
                chosen.add(model.id());
            }
        }
        List<Model> out = new ArrayList<>();
        for (Model model : models) {
            out.add(model.withEnabled(chosen.contains(model.id())));
        }
        return out;
    }

    private static List<Model> currentLineup(List<Model> models, int wanted, Table table) {
        if (models.isEmpty()) {
            return List.of();
        }
        List<Model> byLine = new ArrayList<>(models);
        // Newest cut first, then the shortest name, then a verified price: sorted in reverse, ties in order.
        byLine.sort((a, b) -> {
            int c = compare(table.releasedOn(b.id()), table.releasedOn(a.id()));
            if (c != 0) {
                return c;
            }
            c = Integer.compare(-bare(b.id()).length(), -bare(a.id()).length());
            if (c != 0) {
                return c;
            }
            return Boolean.compare(b.priceSource().equals("verified"), a.priceSource().equals("verified"));
        });
        Map<String, Model> newest = new LinkedHashMap<>();
        for (Model model : byLine) {
            newest.putIfAbsent(lineOf(bare(model.id())), model);
        }
        List<Model> lines = new ArrayList<>(newest.values());
        lines.sort((a, b) -> {
            String lineA = lineOf(bare(a.id()));
            String lineB = lineOf(bare(b.id()));
            int c = compare(table.releasedOn(b.id()), table.releasedOn(a.id()));
            if (c != 0) {
                return c;
            }
            c = Integer.compare(count(lineB, '-'), count(lineA, '-'));
            if (c != 0) {
                return c;
            }
            c = Boolean.compare(b.priceSource().equals("verified"), a.priceSource().equals("verified"));
            if (c != 0) {
                return c;
            }
            return lineB.compareTo(lineA);
        });
        return lines.subList(0, Math.min(wanted, lines.size()));
    }

    private static int compare(LocalDate a, LocalDate b) {
        return (a == null ? LocalDate.MIN : a).compareTo(b == null ? LocalDate.MIN : b);
    }

    private static int count(String text, char c) {
        return (int) text.chars().filter(ch -> ch == c).count();
    }

    private static final Pattern VERSION =
            Pattern.compile("(?:^|-)(?:v?\\d+(?:[.\\-]\\d+)*|k\\d+(?:\\.\\d+)*)(?=-|$)");
    private static final Pattern QUALIFIER =
            Pattern.compile("-(latest|preview|exp|chat|non-reasoning|reasoning|highspeed)(?=-|$)");

    /** The product line a model belongs to, with its version taken off. */
    static String lineOf(String modelId) {
        String stem = bare(modelId);
        stem = QUALIFIER.matcher(stem).replaceAll("");
        stem = VERSION.matcher(stem).replaceAll("-");
        stem = stem.replaceAll("-+", "-");
        int start = 0;
        int end = stem.length();
        while (start < end && stem.charAt(start) == '-') {
            start++;
        }
        while (end > start && stem.charAt(end - 1) == '-') {
            end--;
        }
        return stem.substring(start, end);
    }

    static String bare(String id) {
        return id.substring(id.lastIndexOf('/') + 1);
    }

    // ---- curated entries ----------------------------------------------------------------------------------

    private static Model model(Map<String, Object> raw, Table table) {
        String id = string(raw.get("id"), "");
        String display = string(raw.get("display_name"), id);
        if (display.equals(id)) {
            String better = table.displayNameFor(id);
            if (better != null) {
                display = better;
            }
        }
        Map<String, Object> tokenizer = map(raw.get("tokenizer"));
        Tokenizer spec = new Tokenizer(string(tokenizer.get("encoding"), "o200k_base"),
                string(tokenizer.get("fidelity"), "approximate"),
                tokenizer.get("approximation_note") instanceof String s ? s : null,
                tokenizer.get("approximate_ratio") instanceof Number n ? n.doubleValue() : 1.0);
        return new Model(id, string(raw.get("provider"), ""), display, !Boolean.FALSE.equals(raw.get("enabled")),
                number(raw.get("input_per_mtok_usd")), number(raw.get("output_per_mtok_usd")),
                number(raw.get("batch_input_per_mtok_usd")), !Boolean.FALSE.equals(raw.get("supports_vision")),
                raw.get("vision_formula") instanceof String s ? s : null, spec,
                raw.get("max_input_tokens") instanceof Number n ? n.intValue() : null,
                Boolean.TRUE.equals(raw.get("accepts_pdf")), number(raw.get("input_tokens_per_second")),
                date(raw.get("last_verified")), string(raw.get("price_source"), "verified"),
                date(raw.get("imported_on")), raw.get("source_url") instanceof String s ? s : null);
    }

    private static Formula formula(Map<String, Object> raw) {
        return new Formula(string(raw.get("kind"), ""), number(raw.get("divisor")) == null ? 0
                : number(raw.get("divisor")), raw.get("cap_tokens") instanceof Number n ? n.intValue() : null,
                integer(raw.get("base_tokens"), 0), integer(raw.get("tile_tokens"), 0),
                integer(raw.get("tile_px"), 0), integer(raw.get("max_short_side_px"), 0),
                integer(raw.get("max_long_side_px"), 0), integer(raw.get("tokens_per_image"), 0),
                raw.get("tile_above_px") instanceof Number n ? n.intValue() : null);
    }

    // ---- reading ------------------------------------------------------------------------------------------

    private static String read(String name) {
        try (InputStream in = Pricing.class.getResourceAsStream(SHIPPED + name)) {
            if (in == null) {
                throw new IllegalStateException("missing resource " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parse(String raw) {
        LoaderOptions options = new LoaderOptions();
        options.setCodePointLimit(Integer.MAX_VALUE);
        Object parsed = new Yaml(new SafeConstructor(options)).load(raw);
        return parsed instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private static List<?> list(Object value) {
        return value instanceof List<?> l ? l : List.of();
    }

    private static String string(Object value, String fallback) {
        return value == null ? fallback : value.toString();
    }

    private static int integer(Object value, int fallback) {
        return value instanceof Number n ? n.intValue() : fallback;
    }

    private static Double number(Object value) {
        return value instanceof Number n ? n.doubleValue() : null;
    }

    private static LocalDate date(Object value) {
        if (value instanceof Date d) {
            return d.toInstant().atZone(java.time.ZoneOffset.UTC).toLocalDate();
        }
        if (value instanceof String s && !s.isEmpty()) {
            try {
                return LocalDate.parse(s);
            } catch (RuntimeException e) {
                return null;
            }
        }
        return null;
    }
}
