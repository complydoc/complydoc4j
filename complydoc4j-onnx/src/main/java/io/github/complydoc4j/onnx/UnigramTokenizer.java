package io.github.complydoc4j.onnx;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The tokenizers of the Veil models (mDeBERTa-v3, a SentencePiece Unigram), read from the {@code tokenizer.json}
 * Hugging Face writes, with no native code.
 *
 * <p>It does what that file says: its normalizers (the precompiled character map, NFC and the other forms,
 * stripping, a replacement by regular expression), the Metaspace pre-tokenizer, and a Unigram model that takes the
 * cut of highest total score, an unknown piece costing ten less than the lowest score. The ids and the character
 * offsets it returns are checked against the Python {@code tokenizers} library on a corpus of many scripts, emoji
 * and odd whitespace.
 */
public final class UnigramTokenizer {

    /** The ids of a text without the special tokens a model adds at the ends, and where each token sits in it. */
    public record Encoding(int[] ids, int[] starts, int[] ends) {
        public int length() {
            return ids.length;
        }
    }

    private static final int SPACE_MARK = 0x2581;
    private static final double UNKNOWN_PENALTY = 10.0;
    private static final Pattern GRAPHEME = Pattern.compile("\\X");

    /** Characters with where each came from, in code points of the original text. */
    private record Chars(int[] cps, int[] from, int[] to) {
        static Chars of(String text) {
            int[] cps = text.codePoints().toArray();
            int[] from = new int[cps.length];
            int[] to = new int[cps.length];
            for (int i = 0; i < cps.length; i++) {
                from[i] = i;
                to[i] = i + 1;
            }
            return new Chars(cps, from, to);
        }

        int length() {
            return cps.length;
        }

        String string() {
            return new String(cps, 0, cps.length);
        }
    }

    private static final class Builder {
        private int[] cps = new int[16];
        private int[] from = new int[16];
        private int[] to = new int[16];
        private int size;

        void add(int cp, int f, int t) {
            if (size == cps.length) {
                cps = Arrays.copyOf(cps, size * 2);
                from = Arrays.copyOf(from, size * 2);
                to = Arrays.copyOf(to, size * 2);
            }
            cps[size] = cp;
            from[size] = f;
            to[size] = t;
            size++;
        }

        void add(String text, int f, int t) {
            text.codePoints().forEach(c -> add(c, f, t));
        }

        Chars build() {
            return new Chars(Arrays.copyOf(cps, size), Arrays.copyOf(from, size), Arrays.copyOf(to, size));
        }
    }

    private final Map<String, Integer> ids = new HashMap<>();
    private final double[] scores;
    private final int unknown;
    private final double unknownScore;
    private final int longest;
    private final Map<String, Integer> added = new LinkedHashMap<>();
    private final List<Function<Chars, Chars>> normalizers = new ArrayList<>();
    private final int[] trie;
    private final byte[] mapped;
    private final Map<String, String> cache = new HashMap<>();

    private UnigramTokenizer(JsonNode root) throws IOException {
        JsonNode model = root.get("model");
        if (!"Unigram".equals(model.get("type").asText())) {
            throw new IOException("only a Unigram tokenizer is supported");
        }
        JsonNode vocab = model.get("vocab");
        scores = new double[vocab.size()];
        double lowest = Double.MAX_VALUE;
        int max = 1;
        for (int i = 0; i < vocab.size(); i++) {
            String piece = vocab.get(i).get(0).asText();
            scores[i] = vocab.get(i).get(1).asDouble();
            ids.put(piece, i);
            lowest = Math.min(lowest, scores[i]);
            max = Math.max(max, piece.codePointCount(0, piece.length()));
        }
        longest = max;
        unknown = model.get("unk_id").asInt();
        unknownScore = lowest - UNKNOWN_PENALTY;
        for (JsonNode token : root.get("added_tokens")) {
            added.put(token.get("content").asText(), token.get("id").asInt());
        }
        int[] charmap = new int[0];
        byte[] pool = new byte[0];
        JsonNode normalizer = root.get("normalizer");
        if (normalizer != null && !normalizer.isNull()) {
            List<JsonNode> steps = new ArrayList<>();
            if ("Sequence".equals(normalizer.get("type").asText())) {
                normalizer.get("normalizers").forEach(steps::add);
            } else {
                steps.add(normalizer);
            }
            for (JsonNode step : steps) {
                switch (step.get("type").asText()) {
                    case "Precompiled" -> {
                        byte[] map = Base64.getDecoder().decode(step.get("precompiled_charsmap").asText());
                        ByteBuffer buffer = ByteBuffer.wrap(map).order(ByteOrder.LITTLE_ENDIAN);
                        int size = buffer.getInt();
                        charmap = new int[size / 4];
                        for (int i = 0; i < charmap.length; i++) {
                            charmap[i] = buffer.getInt();
                        }
                        pool = new byte[map.length - 4 - size];
                        buffer.get(pool);
                        normalizers.add(this::precompiled);
                    }
                    case "Strip" -> {
                        boolean left = step.path("strip_left").asBoolean(true);
                        boolean right = step.path("strip_right").asBoolean(true);
                        normalizers.add(c -> strip(c, left, right));
                    }
                    case "Replace" -> {
                        JsonNode pattern = step.get("pattern");
                        String regex = pattern.has("Regex") ? pattern.get("Regex").asText()
                                : Pattern.quote(pattern.get("String").asText());
                        Pattern compiled = Pattern.compile(regex, Pattern.UNICODE_CHARACTER_CLASS);
                        String content = step.get("content").asText();
                        normalizers.add(c -> replace(c, compiled, content));
                    }
                    case "NFC" -> normalizers.add(c -> form(c, Normalizer.Form.NFC));
                    case "NFD" -> normalizers.add(c -> form(c, Normalizer.Form.NFD));
                    case "NFKC" -> normalizers.add(c -> form(c, Normalizer.Form.NFKC));
                    case "NFKD" -> normalizers.add(c -> form(c, Normalizer.Form.NFKD));
                    default -> throw new IOException("unsupported normalizer " + step.get("type").asText());
                }
            }
        }
        trie = charmap;
        mapped = pool;
    }

    public static UnigramTokenizer load(Path tokenizerJson) throws IOException {
        return new UnigramTokenizer(new ObjectMapper().readTree(Files.readAllBytes(tokenizerJson)));
    }

    /** The id of a special token such as {@code [CLS]}, or -1 when the tokenizer has none by that name. */
    public int id(String token) {
        return added.getOrDefault(token, -1);
    }

    /** The ids of {@code text}, without the special tokens a model adds at the ends. */
    public int[] encode(String text) {
        return tokenize(text).ids();
    }

    /** The ids of {@code text} and the code-point offsets of each token in it. */
    public Encoding tokenize(String text) {
        List<int[]> out = new ArrayList<>();
        int from = 0;
        while (from <= text.length()) {
            int nextAt = -1;
            String next = null;
            for (String token : added.keySet()) {
                int at = text.indexOf(token, from);
                if (at >= 0 && (nextAt < 0 || at < nextAt)) {
                    nextAt = at;
                    next = token;
                }
            }
            int stop = nextAt < 0 ? text.length() : nextAt;
            if (stop > from) {
                int base = text.codePointCount(0, from);
                encodeSegment(text.substring(from, stop), base, out);
            }
            if (next == null) {
                break;
            }
            int start = text.codePointCount(0, nextAt);
            out.add(new int[] {added.get(next), start, start + next.codePointCount(0, next.length())});
            from = nextAt + next.length();
        }
        int[] tokenIds = new int[out.size()];
        int[] starts = new int[out.size()];
        int[] ends = new int[out.size()];
        for (int i = 0; i < tokenIds.length; i++) {
            tokenIds[i] = out.get(i)[0];
            starts[i] = out.get(i)[1];
            ends[i] = out.get(i)[2];
        }
        return new Encoding(tokenIds, starts, ends);
    }

    private void encodeSegment(String segment, int base, List<int[]> out) {
        Chars chars = Chars.of(segment);
        for (Function<Chars, Chars> step : normalizers) {
            chars = step.apply(chars);
        }
        if (chars.length() == 0) {
            return;
        }
        // Metaspace: spaces become the mark, one is put first when there is none, and each mark starts a piece.
        Builder marked = new Builder();
        if (chars.cps()[0] != ' ' && chars.cps()[0] != SPACE_MARK) {
            marked.add(SPACE_MARK, chars.from()[0], chars.to()[0]);
        }
        for (int i = 0; i < chars.length(); i++) {
            marked.add(chars.cps()[i] == ' ' ? SPACE_MARK : chars.cps()[i], chars.from()[i], chars.to()[i]);
        }
        Chars text = marked.build();
        int start = 0;
        for (int i = 1; i <= text.length(); i++) {
            if (i == text.length() || text.cps()[i] == SPACE_MARK) {
                encodePiece(text, start, i, base, out);
                start = i;
            }
        }
    }

    /** The best cut of one piece: highest total score, the first found winning a tie, runs of unknowns as one. */
    private void encodePiece(Chars text, int first, int last, int base, List<int[]> out) {
        int size = last - first;
        double[] best = new double[size + 1];
        int[] back = new int[size + 1];
        int[] id = new int[size + 1];
        boolean[] reached = new boolean[size + 1];
        reached[0] = true;
        for (int at = 0; at < size; at++) {
            if (!reached[at]) {
                continue;
            }
            boolean single = false;
            int stop = Math.min(size, at + longest);
            for (int end = at + 1; end <= stop; end++) {
                Integer found = ids.get(new String(text.cps(), first + at, end - at));
                if (found == null) {
                    continue;
                }
                double candidate = best[at] + scores[found];
                if (!reached[end] || candidate > best[end]) {
                    best[end] = candidate;
                    back[end] = at;
                    id[end] = found;
                    reached[end] = true;
                }
                if (end - at == 1) {
                    single = true;
                }
            }
            if (!single) {
                double candidate = best[at] + unknownScore;
                if (!reached[at + 1] || candidate > best[at + 1]) {
                    best[at + 1] = candidate;
                    back[at + 1] = at;
                    id[at + 1] = unknown;
                    reached[at + 1] = true;
                }
            }
        }
        List<int[]> path = new ArrayList<>();
        for (int end = size; end > 0; end = back[end]) {
            path.add(new int[] {id[end], back[end], end});
        }
        int[] previous = null;
        for (int i = path.size() - 1; i >= 0; i--) {
            int[] token = path.get(i);
            int s = base + text.from()[first + token[1]];
            int e = base + text.to()[first + token[2] - 1];
            if (token[0] == unknown && previous != null && previous[0] == unknown) {
                previous[2] = e;
                continue;
            }
            previous = new int[] {token[0], s, e};
            out.add(previous);
        }
    }

    // ---------------------------------------------------------------- normalizers

    private static Chars strip(Chars c, boolean left, boolean right) {
        int start = 0;
        int end = c.length();
        while (left && start < end && whitespace(c.cps()[start])) {
            start++;
        }
        while (right && end > start && whitespace(c.cps()[end - 1])) {
            end--;
        }
        return new Chars(Arrays.copyOfRange(c.cps(), start, end), Arrays.copyOfRange(c.from(), start, end),
                Arrays.copyOfRange(c.to(), start, end));
    }

    private static boolean whitespace(int c) {
        return (c >= 9 && c <= 13) || c == 32 || c == 0x85 || c == 0xA0 || c == 0x1680 || (c >= 0x2000 && c <= 0x200A)
                || c == 0x2028 || c == 0x2029 || c == 0x202F || c == 0x205F || c == 0x3000;
    }

    /** A match is put back as {@code content}, which takes the place, in the original, of the match's last character. */
    private static Chars replace(Chars c, Pattern pattern, String content) {
        String text = c.string();
        int[] index = new int[text.length() + 1];
        for (int u = 0, cp = 0; u < text.length(); cp++) {
            int width = Character.charCount(text.codePointAt(u));
            for (int k = 0; k < width; k++) {
                index[u + k] = cp;
            }
            u += width;
        }
        index[text.length()] = c.length();
        Builder out = new Builder();
        Matcher matcher = pattern.matcher(text);
        int copied = 0;
        while (matcher.find()) {
            if (matcher.end() == matcher.start()) {
                continue;
            }
            for (int i = index[copied]; i < index[matcher.start()]; i++) {
                out.add(c.cps()[i], c.from()[i], c.to()[i]);
            }
            int last = index[matcher.end()] - 1;
            out.add(content, c.from()[last], c.to()[last]);
            copied = matcher.end();
        }
        for (int i = index[copied]; i < c.length(); i++) {
            out.add(c.cps()[i], c.from()[i], c.to()[i]);
        }
        return out.build();
    }

    private static boolean joins(int cp) {
        int type = Character.getType(cp);
        return type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK
                || type == Character.COMBINING_SPACING_MARK || (cp >= 0x1100 && cp <= 0x11FF)
                || (cp >= 0xAC00 && cp <= 0xD7A3) || cp == 0x200D;
    }

    /** A Unicode form, a character with its marks at a time. */
    private static Chars form(Chars c, Normalizer.Form form) {
        Builder out = new Builder();
        int i = 0;
        while (i < c.length()) {
            int j = i + 1;
            while (j < c.length() && joins(c.cps()[j])) {
                j++;
            }
            String cluster = new String(c.cps(), i, j - i);
            String done = Normalizer.normalize(cluster, form);
            if (done.equals(cluster)) {
                for (int k = i; k < j; k++) {
                    out.add(c.cps()[k], c.from()[k], c.to()[k]);
                }
            } else {
                // Each output character belongs to the first input character that made the output reach it, so a
                // character that decomposes lends its place to both halves and a mark that composes is absorbed.
                int[] result = done.codePoints().toArray();
                int[] reach = new int[j - i];
                int longest = 0;
                for (int k = 0; k < reach.length; k++) {
                    String prefix = new String(c.cps(), i, k + 1);
                    longest = Math.max(longest, Normalizer.normalize(prefix, form).codePointCount(0, Normalizer
                            .normalize(prefix, form).length()));
                    reach[k] = longest;
                }
                for (int o = 0; o < result.length; o++) {
                    int owner = j - 1 - i;
                    for (int k = 0; k < reach.length; k++) {
                        if (reach[k] > o) {
                            owner = k;
                            break;
                        }
                    }
                    out.add(result[o], c.from()[i + owner], c.to()[i + owner]);
                }
            }
            i = j;
        }
        return out.build();
    }

    /** SentencePiece's character map, applied to each grapheme, or to each character of a long one. */
    private Chars precompiled(Chars c) {
        Builder out = new Builder();
        String text = c.string();
        Matcher matcher = GRAPHEME.matcher(text);
        int cp = 0;
        while (matcher.find()) {
            String grapheme = matcher.group();
            int width = grapheme.codePointCount(0, grapheme.length());
            if (grapheme.getBytes(StandardCharsets.UTF_8).length < 6) {
                String done = transform(grapheme);
                if (done != null) {
                    out.add(done, c.from()[cp], c.to()[cp + width - 1]);
                    cp += width;
                    continue;
                }
            }
            for (int k = 0; k < width; k++) {
                int one = c.cps()[cp + k];
                String done = transform(new String(Character.toChars(one)));
                if (done == null) {
                    out.add(one, c.from()[cp + k], c.to()[cp + k]);
                } else {
                    out.add(done, c.from()[cp + k], c.to()[cp + k]);
                }
            }
            cp += width;
        }
        return out.build();
    }

    private String transform(String chunk) {
        String cached = cache.get(chunk);
        if (cached != null || cache.containsKey(chunk)) {
            return cached;
        }
        String result = lookup(chunk.getBytes(StandardCharsets.UTF_8));
        if (cache.size() < 100_000) {
            cache.put(chunk, result);
        }
        return result;
    }

    /** The replacement of the first key that begins {@code key} in the double array, or null. */
    private String lookup(byte[] key) {
        int node = 0;
        int unit = trie[node];
        node ^= offset(unit);
        for (byte b : key) {
            int c = b & 0xFF;
            if (c == 0) {
                break;
            }
            node ^= c;
            if (node >= trie.length) {
                return null;
            }
            unit = trie[node];
            if ((unit & ((1 << 31) | 0xFF)) != c) {
                return null;
            }
            node ^= offset(unit);
            if (((unit >>> 8) & 1) == 1) {
                int start = trie[node] & 0x7FFFFFFF;
                int end = start;
                while (end < mapped.length && mapped[end] != 0) {
                    end++;
                }
                return new String(mapped, start, end - start, StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    private static int offset(int unit) {
        return (unit >>> 10) << ((unit & (1 << 9)) >>> 6);
    }
}
