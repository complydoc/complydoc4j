package io.github.complydoc4j.onnx;

import io.github.complydoc4j.onnx.VeilMini.Entity;
import io.github.complydoc4j.text.Py;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Entities from a BIOES model's token probabilities, as the Python package decodes them: the likeliest sequence of
 * tags that is legal in BIOES, grouped into entities scored by the mean probability of their tokens, with entities of
 * one label a space apart joined.
 */
final class BioesDecoder {

    private BioesDecoder() {}

    private record Tag(char prefix, String label) {}

    private static Tag parse(String tag) {
        int dash = tag.indexOf('-');
        if (dash > 0 && dash < tag.length() - 1) {
            char p = Character.toUpperCase(tag.charAt(0));
            if (dash == 1) {
                char mapped = switch (p) {
                    case 'B' -> 'B';
                    case 'I' -> 'I';
                    case 'E', 'L' -> 'E';
                    case 'S', 'U' -> 'S';
                    default -> '?';
                };
                if (mapped != '?') {
                    return new Tag(mapped, tag.substring(dash + 1));
                }
            }
        }
        return new Tag('O', "");
    }

    /** The likeliest tag path that is legal in BIOES: I and E follow B or I of the same label only. */
    static int[] viterbi(List<double[]> logprobs, Tag[] parsed) {
        int n = parsed.length;
        List<Integer> closed = new ArrayList<>();
        List<Integer> opening = new ArrayList<>();
        Map<Integer, List<Integer>> inside = new HashMap<>();
        for (int k = 0; k < n; k++) {
            char p = parsed[k].prefix();
            if (p == 'O' || p == 'E' || p == 'S') {
                closed.add(k);
            }
            if (p == 'O' || p == 'B' || p == 'S') {
                opening.add(k);
            }
            if (p == 'I' || p == 'E') {
                List<Integer> before = new ArrayList<>();
                for (int j = 0; j < n; j++) {
                    if ((parsed[j].prefix() == 'B' || parsed[j].prefix() == 'I')
                            && parsed[j].label().equals(parsed[k].label())) {
                        before.add(j);
                    }
                }
                inside.put(k, before);
            }
        }
        double[] score = new double[n];
        java.util.Arrays.fill(score, Double.NEGATIVE_INFINITY);
        for (int k : opening) {
            score[k] = logprobs.get(0)[k];
        }
        int[][] back = new int[logprobs.size() - 1][];
        for (int t = 1; t < logprobs.size(); t++) {
            double[] row = logprobs.get(t);
            int best = argmax(closed, score);
            int[] step = new int[n];
            java.util.Arrays.fill(step, best);
            double[] next = new double[n];
            java.util.Arrays.fill(next, Double.NEGATIVE_INFINITY);
            for (int k : opening) {
                next[k] = score[best] + row[k];
            }
            for (Map.Entry<Integer, List<Integer>> e : inside.entrySet()) {
                if (!e.getValue().isEmpty()) {
                    int came = argmax(e.getValue(), score);
                    step[e.getKey()] = came;
                    next[e.getKey()] = score[came] + row[e.getKey()];
                }
            }
            back[t - 1] = step;
            score = next;
        }
        int[] path = new int[logprobs.size()];
        path[path.length - 1] = argmax(closed, score);
        for (int t = path.length - 1; t > 0; t--) {
            path[t - 1] = back[t - 1][path[t]];
        }
        return path;
    }

    /** The first index of the highest score, as Python's {@code max(key=...)} takes it. */
    private static int argmax(List<Integer> among, double[] score) {
        int best = among.get(0);
        for (int k : among) {
            if (score[k] > score[best]) {
                best = k;
            }
        }
        return best;
    }

    private static final class Span {
        final String label;
        final int start;
        int end;
        final List<Double> probs = new ArrayList<>();

        Span(String label, int start, int end) {
            this.label = label;
            this.start = start;
            this.end = end;
        }
    }

    /**
     * A window's entities from its tokens' log-probabilities and offsets (both without the special tokens), as
     * [start, end) in code points of {@code text}, with whitespace at the edges trimmed and a word the model stopped
     * inside taken whole.
     */
    static List<Entity> entities(String text, List<double[]> logprobs, List<int[]> offsets, String[] tags) {
        List<Entity> found = new ArrayList<>();
        if (logprobs.isEmpty()) {
            return found;
        }
        Tag[] parsed = new Tag[tags.length];
        Map<String, List<Integer>> byLabel = new LinkedHashMap<>();
        for (int k = 0; k < tags.length; k++) {
            parsed[k] = parse(tags[k]);
            if (!parsed[k].label().isEmpty()) {
                byLabel.computeIfAbsent(parsed[k].label(), x -> new ArrayList<>()).add(k);
            }
        }
        int[] path = viterbi(logprobs, parsed);
        List<Span> spans = new ArrayList<>();
        Span current = null;
        for (int t = 0; t < path.length; t++) {
            Tag tag = parsed[path[t]];
            if (tag.prefix() == 'O') {
                current = null;
                continue;
            }
            int[] offset = offsets.get(t);
            if (current == null || tag.prefix() == 'B' || tag.prefix() == 'S') {
                current = new Span(tag.label(), offset[0], offset[1]);
                spans.add(current);
            }
            current.end = offset[1];
            double sum = 0;
            for (int j : byLabel.get(tag.label())) {
                sum += Math.exp(logprobs.get(t)[j]);
            }
            current.probs.add(sum);
            if (tag.prefix() == 'E' || tag.prefix() == 'S') {
                current = null;
            }
        }
        int[] cps = text.codePoints().toArray();
        List<Span> merged = new ArrayList<>();
        for (Span span : spans) {
            Span before = merged.isEmpty() ? null : merged.get(merged.size() - 1);
            if (before != null && before.label.equals(span.label) && onlySpaces(cps, before.end, span.start)
                    && span.start - before.end <= 1) {
                before.end = span.end;
                before.probs.addAll(span.probs);
                continue;
            }
            merged.add(span);
        }
        for (Span span : merged) {
            boolean letters = false;
            for (int i = span.start; i < span.end && i < cps.length; i++) {
                if (Py.isAlnum(cps[i])) {
                    letters = true;
                    break;
                }
            }
            if (!letters) {
                continue;
            }
            double mean = 0;
            for (double p : span.probs) {
                mean += p;
            }
            mean /= span.probs.size();
            int[] trimmed = trimmed(cps, span.start, span.end);
            found.add(new Entity(span.label, trimmed[0], trimmed[1], mean));
        }
        return found;
    }

    private static boolean onlySpaces(int[] cps, int from, int to) {
        for (int i = from; i < to; i++) {
            if (cps[i] != ' ') {
                return false;
            }
        }
        return true;
    }

    /** The span without the whitespace at its edges, and with the whole of its first and last words. */
    static int[] trimmed(int[] cps, int start, int end) {
        while (start < end && Py.isSpace(cps[start])) {
            start++;
        }
        while (end > start && Py.isSpace(cps[end - 1])) {
            end--;
        }
        if (start < end) {
            while (start > 0 && Py.isAlnum(cps[start - 1]) && Py.isAlnum(cps[start])) {
                start--;
            }
            while (end < cps.length && Py.isAlnum(cps[end]) && Py.isAlnum(cps[end - 1])) {
                end++;
            }
        }
        return new int[] {start, end};
    }
}
