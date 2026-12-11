package io.github.complydoc4j.onnx;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The tokenizer of mDeBERTa-v3, read from the {@code tokenizer.json} Hugging Face writes, with no native code.
 *
 * <p>It does what that file says and nothing else: a SentencePiece normaliser (the precompiled character map, then
 * trailing space stripped and runs of spaces cut to one), the Metaspace pre-tokenizer, and a Unigram model that
 * takes the cut of highest total score, with an unknown piece costing ten less than the lowest score. The ids it
 * returns are checked against the Python {@code tokenizers} library on a corpus of many scripts, emoji and odd
 * whitespace.
 */
public final class UnigramTokenizer {

    private static final char SPACE_MARK = '▁';
    private static final double UNKNOWN_PENALTY = 10.0;
    private static final Pattern GRAPHEME = Pattern.compile("\\X");
    private static final Pattern SPACES = Pattern.compile(" {2,}");

    private final Map<String, Integer> ids = new HashMap<>();
    private final double[] scores;
    private final int unknown;
    private final double unknownScore;
    private final int longest;
    private final Map<String, Integer> added = new LinkedHashMap<>();
    private final int[] trie;
    private final byte[] normalized;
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
            max = Math.max(max, piece.length());
        }
        longest = max;
        unknown = model.get("unk_id").asInt();
        unknownScore = lowest - UNKNOWN_PENALTY;
        for (JsonNode token : root.get("added_tokens")) {
            added.put(token.get("content").asText(), token.get("id").asInt());
        }
        byte[] map = null;
        JsonNode normalizer = root.get("normalizer");
        if (normalizer != null && !normalizer.isNull()) {
            for (JsonNode step : normalizer.get("normalizers")) {
                if ("Precompiled".equals(step.get("type").asText())) {
                    map = Base64.getDecoder().decode(step.get("precompiled_charsmap").asText());
                }
            }
        }
        if (map == null) {
            trie = new int[0];
            normalized = new byte[0];
        } else {
            ByteBuffer buffer = ByteBuffer.wrap(map).order(ByteOrder.LITTLE_ENDIAN);
            int size = buffer.getInt();
            trie = new int[size / 4];
            for (int i = 0; i < trie.length; i++) {
                trie[i] = buffer.getInt();
            }
            normalized = new byte[map.length - 4 - size];
            buffer.get(normalized);
        }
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
        List<Integer> out = new ArrayList<>();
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
            String segment = text.substring(from, nextAt < 0 ? text.length() : nextAt);
            if (!segment.isEmpty()) {
                encodeSegment(segment, out);
            }
            if (next == null) {
                break;
            }
            out.add(added.get(next));
            from = nextAt + next.length();
        }
        return out.stream().mapToInt(Integer::intValue).toArray();
    }

    private void encodeSegment(String segment, List<Integer> out) {
        String text = strip(normalize(segment));
        if (text.isEmpty()) {
            return;
        }
        text = SPACES.matcher(text).replaceAll(" ").replace(' ', SPACE_MARK);
        if (text.isEmpty() || text.charAt(0) != SPACE_MARK) {
            text = SPACE_MARK + text;
        }
        int start = 0;
        for (int i = 1; i <= text.length(); i++) {
            if (i == text.length() || text.charAt(i) == SPACE_MARK) {
                encodePiece(text.substring(start, i), out);
                start = i;
            }
        }
    }

    /** The best cut of one piece: highest total score, the first found winning a tie, runs of unknowns as one. */
    private void encodePiece(String piece, List<Integer> out) {
        int size = piece.length();
        double[] best = new double[size + 1];
        int[] from = new int[size + 1];
        int[] id = new int[size + 1];
        boolean[] reached = new boolean[size + 1];
        reached[0] = true;
        int at = 0;
        while (at < size) {
            if (!reached[at]) {
                at += Character.charCount(piece.codePointAt(at));
                continue;
            }
            int width = Character.charCount(piece.codePointAt(at));
            boolean single = false;
            int stop = Math.min(size, at + longest);
            for (int end = at + 1; end <= stop; end++) {
                if (Character.isLowSurrogate(piece.charAt(end - 1)) == false
                        && Character.isHighSurrogate(piece.charAt(end - 1))) {
                    continue;
                }
                Integer found = ids.get(piece.substring(at, end));
                if (found == null) {
                    continue;
                }
                double candidate = best[at] + scores[found];
                if (!reached[end] || candidate > best[end]) {
                    best[end] = candidate;
                    from[end] = at;
                    id[end] = found;
                    reached[end] = true;
                }
                if (end - at == width) {
                    single = true;
                }
            }
            if (!single) {
                double candidate = best[at] + unknownScore;
                int end = at + width;
                if (!reached[end] || candidate > best[end]) {
                    best[end] = candidate;
                    from[end] = at;
                    id[end] = unknown;
                    reached[end] = true;
                }
            }
            at += width;
        }
        List<Integer> path = new ArrayList<>();
        for (int end = size; end > 0; end = from[end]) {
            path.add(id[end]);
        }
        boolean previousUnknown = false;
        for (int i = path.size() - 1; i >= 0; i--) {
            int token = path.get(i);
            boolean isUnknown = token == unknown;
            if (!(isUnknown && previousUnknown)) {
                out.add(token);
            }
            previousUnknown = isUnknown;
        }
    }

    private static String strip(String text) {
        int end = text.length();
        while (end > 0 && whitespace(text.codePointBefore(end))) {
            end -= Character.charCount(text.codePointBefore(end));
        }
        return text.substring(0, end);
    }

    private static boolean whitespace(int c) {
        return (c >= 9 && c <= 13) || c == 32 || c == 0x85 || c == 0xA0 || c == 0x1680 || (c >= 0x2000 && c <= 0x200A)
                || c == 0x2028 || c == 0x2029 || c == 0x202F || c == 0x205F || c == 0x3000;
    }

    /** SentencePiece's character map, applied to each grapheme, or to each character of a long one. */
    private String normalize(String text) {
        if (trie.length == 0) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length());
        Matcher matcher = GRAPHEME.matcher(text);
        while (matcher.find()) {
            String grapheme = matcher.group();
            if (grapheme.getBytes(StandardCharsets.UTF_8).length < 6) {
                String mapped = transform(grapheme);
                if (mapped != null) {
                    out.append(mapped);
                    continue;
                }
            }
            for (int i = 0; i < grapheme.length(); ) {
                int c = grapheme.codePointAt(i);
                String part = new String(Character.toChars(c));
                String mapped = transform(part);
                out.append(mapped == null ? part : mapped);
                i += Character.charCount(c);
            }
        }
        return out.toString();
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
                while (end < normalized.length && normalized[end] != 0) {
                    end++;
                }
                return new String(normalized, start, end - start, StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    private static int offset(int unit) {
        return (unit >>> 10) << ((unit & (1 << 9)) >>> 6);
    }
}
