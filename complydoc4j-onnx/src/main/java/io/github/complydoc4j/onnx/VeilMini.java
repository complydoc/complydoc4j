package io.github.complydoc4j.onnx;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.complydoc4j.text.Py;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Veil 1 Mini, read with ONNX Runtime: the people, organisations, addresses and other personal data in a page, as
 * the Python package's token classifier reads them.
 *
 * <p>The model tags each token B, I, E, S or O (BIOES) with a label. A page is cut into windows of 1200 characters at
 * line boundaries (between words, the two overlapping, where a paragraph has none), each window is read on its own, and the tags are decoded by the likeliest path that is legal in
 * BIOES. A window that is more tokens than the model takes is read in overlapping pieces. An entity's score is the mean, over its tokens, of the probability that the token belongs to its label in
 * any position. All positions are in code points of the page, as Python's are.
 *
 * <p>The folder holds {@code model.onnx}, {@code tokenizer.json} and {@code config.json};
 * {@code scripts/export_onnx.py} writes {@code model.onnx} from the folder {@code complydoc download-model veil-mini}
 * fetches. Nothing is downloaded here and nothing reaches a network.
 */
public final class VeilMini implements AutoCloseable {

    public static final String NAME = "veil-mini";

    /** One entity: its label, where it is in the page (code points) and the model's score for it. */
    public record Entity(String label, int start, int end, double score) {}

    private static final int WINDOW_CHARS = 1200;
    /** The characters read twice where a window has no line break to end on. Longer than a name. */
    private static final int OVERLAP_CHARS = 200;
    private static final int BATCH = 8;
    private static final int MAX_TOKENS = 512;
    /** The tokens two pieces of a split window share. */
    private static final int OVERLAP = 64;

    private final OrtEnvironment environment = OrtEnvironment.getEnvironment();
    private final OrtSession session;
    private final UnigramTokenizer tokenizer;
    private final String[] tags;
    private final int cls;
    private final int sep;
    private final int pad;

    private VeilMini(Path folder) throws IOException, OrtException {
        tokenizer = UnigramTokenizer.load(folder.resolve("tokenizer.json"));
        cls = tokenizer.id("[CLS]");
        sep = tokenizer.id("[SEP]");
        pad = Math.max(0, tokenizer.id("[PAD]"));
        JsonNode labels = new ObjectMapper().readTree(Files.readAllBytes(folder.resolve("config.json"))).get("id2label");
        tags = new String[labels.size()];
        for (int i = 0; i < tags.length; i++) {
            tags[i] = labels.get(String.valueOf(i)).asText();
        }
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            session = environment.createSession(folder.resolve("model.onnx").toString(), options);
        }
    }

    public static VeilMini open(Path folder) throws IOException, OrtException {
        return new VeilMini(folder);
    }

    /** The folder of the exported model on this machine, or empty when it is not there. */
    public static Optional<Path> installed() {
        Path folder = VeilInstructionsMini.home().resolve(NAME);
        return Files.isRegularFile(folder.resolve("model.onnx")) && Files.isRegularFile(folder.resolve("tokenizer.json"))
                ? Optional.of(folder) : Optional.empty();
    }

    /** Every entity the model finds on the page, of any label, in the order of their windows. */
    public List<Entity> entities(String text) throws OrtException {
        int[] cps = text.codePoints().toArray();
        List<int[]> windows = new ArrayList<>();
        for (int[] window : windows(cps)) {
            if (!Py.blank(new String(cps, window[0], window[1] - window[0]))) {
                windows.add(window);
            }
        }
        // Windows are read shortest first, in batches, as Python's ONNX reader does: a batch is padded to its longest
        // window, and the INT8 build's activations are quantised per batch, so which windows share one shows in the
        // scores. The entities come back in the order of their windows.
        Integer[] order = new Integer[windows.size()];
        for (int i = 0; i < order.length; i++) {
            order[i] = i;
        }
        Arrays.sort(order, Comparator.comparingInt(i -> windows.get(i)[1] - windows.get(i)[0]));
        @SuppressWarnings("unchecked")
        List<Entity>[] perWindow = new List[windows.size()];
        for (int from = 0; from < order.length; from += BATCH) {
            List<int[]> chunk = new ArrayList<>();
            for (int i = from; i < Math.min(order.length, from + BATCH); i++) {
                chunk.add(windows.get(order[i]));
            }
            List<List<Entity>> read = read(cps, chunk);
            for (int i = 0; i < read.size(); i++) {
                perWindow[order[from + i]] = read.get(i);
            }
        }
        List<Entity> found = new ArrayList<>();
        for (List<Entity> one : perWindow) {
            found.addAll(one);
        }
        int readTo = 0;
        boolean overlapped = false;
        for (int[] window : windows) {
            overlapped |= window[0] < readTo;
            readTo = window[1];
        }
        return overlapped ? mergeSplit(found) : found;
    }

    /**
     * The page in pieces small enough to read, as [start, end) in code points. Cut at line boundaries; a paragraph
     * longer than a window is cut between words and the next window starts before the cut, so that a name on the cut
     * is whole in one of the two.
     */
    static List<int[]> windows(int[] cps) {
        List<int[]> pieces = new ArrayList<>();
        if (cps.length <= WINDOW_CHARS) {
            pieces.add(new int[] {0, cps.length});
            return pieces;
        }
        int start = 0;
        while (start < cps.length) {
            int end = Math.min(start + WINDOW_CHARS, cps.length);
            int following = end;
            if (end < cps.length) {
                int cut = lastIndexOf(cps, '\n', start, end);
                if (cut > start) {
                    end = cut + 1;
                    following = end;
                } else {
                    int space = lastIndexOf(cps, ' ', end - OVERLAP_CHARS, end);
                    if (space >= 0) {
                        end = space + 1;
                    }
                    following = end - OVERLAP_CHARS;
                    for (int i = following; i < end - 1; i++) {
                        if (cps[i] == ' ') {
                            following = i + 1;
                            break;
                        }
                    }
                }
            }
            pieces.add(new int[] {start, end});
            start = following;
        }
        return pieces;
    }

    /** The last {@code wanted} in [from, to), or -1. */
    private static int lastIndexOf(int[] cps, char wanted, int from, int to) {
        for (int i = to - 1; i >= from; i--) {
            if (cps[i] == wanted) {
                return i;
            }
        }
        return -1;
    }

    /**
     * A window's tokens in pieces the model takes, as [from, to) over them, overlapping as Python's tokenizer cuts a
     * long window. A window is measured in characters and the model's limit in tokens: a page of figures goes past
     * 512 tokens well before 1200 characters.
     */
    static List<int[]> pieces(int tokens) {
        int room = MAX_TOKENS - 2;
        List<int[]> out = new ArrayList<>();
        for (int from = 0; ; from += room - OVERLAP) {
            int to = Math.min(tokens, from + room);
            out.add(new int[] {from, to});
            if (to == tokens) {
                return out;
            }
        }
    }

    /** Keeps once what two overlapping pieces of the page both saw. */
    static List<Entity> mergeSplit(List<Entity> found) {
        List<Entity> sorted = new ArrayList<>(found);
        sorted.sort(Comparator.comparingInt(Entity::start)
                .thenComparing(Comparator.comparingInt(Entity::end).reversed()));
        List<Entity> merged = new ArrayList<>();
        for (Entity entity : sorted) {
            int last = merged.size() - 1;
            while (last >= 0 && !merged.get(last).label().equals(entity.label())) {
                last--;
            }
            if (last >= 0 && entity.start() < merged.get(last).end()) {
                Entity kept = merged.get(last);
                merged.set(last, new Entity(kept.label(), kept.start(), Math.max(kept.end(), entity.end()),
                        Math.max(kept.score(), entity.score())));
            } else {
                merged.add(entity);
            }
        }
        return merged;
    }

    /** One row of a batch: a piece of a window, from its token {@code from}, between the model's special tokens. */
    private record Row(int window, int from, long[] ids) {}

    private List<List<Entity>> read(int[] page, List<int[]> windows) throws OrtException {
        int count = windows.size();
        String[] texts = new String[count];
        UnigramTokenizer.Encoding[] encodings = new UnigramTokenizer.Encoding[count];
        List<Row> batch = new ArrayList<>();
        List<List<Entity>> out = new ArrayList<>();
        int[] split = new int[count];
        int longest = 0;
        for (int w = 0; w < count; w++) {
            texts[w] = new String(page, windows.get(w)[0], windows.get(w)[1] - windows.get(w)[0]);
            encodings[w] = tokenizer.tokenize(texts[w]);
            out.add(new ArrayList<>());
            for (int[] piece : pieces(encodings[w].length())) {
                int tokens = piece[1] - piece[0];
                long[] row = new long[tokens + 2];
                row[0] = cls;
                for (int i = 0; i < tokens; i++) {
                    row[i + 1] = encodings[w].ids()[piece[0] + i];
                }
                row[tokens + 1] = sep;
                batch.add(new Row(w, piece[0], row));
                split[w]++;
                longest = Math.max(longest, row.length);
            }
        }
        long[][] ids = new long[batch.size()][longest];
        long[][] mask = new long[batch.size()][longest];
        for (int r = 0; r < batch.size(); r++) {
            long[] row = batch.get(r).ids();
            for (int c = 0; c < longest; c++) {
                ids[r][c] = c < row.length ? row[c] : pad;
                mask[r][c] = c < row.length ? 1 : 0;
            }
        }
        try (OnnxTensor inputs = OnnxTensor.createTensor(environment, ids);
                OnnxTensor masks = OnnxTensor.createTensor(environment, mask);
                OrtSession.Result result = session.run(Map.of("input_ids", inputs, "attention_mask", masks))) {
            float[][][] logits = (float[][][]) result.get(0).getValue();
            for (int r = 0; r < batch.size(); r++) {
                int w = batch.get(r).window();
                int tokens = batch.get(r).ids().length - 2;
                List<double[]> rows = new ArrayList<>();
                List<int[]> offsets = new ArrayList<>();
                for (int i = 0; i < tokens; i++) {
                    int start = encodings[w].starts()[batch.get(r).from() + i];
                    int end = encodings[w].ends()[batch.get(r).from() + i];
                    if (start < end) {
                        rows.add(logSoftmax(logits[r][i + 1]));
                        offsets.add(new int[] {start, end});
                    }
                }
                int base = windows.get(w)[0];
                for (Entity e : BioesDecoder.entities(texts[w], rows, offsets, tags)) {
                    out.get(w).add(new Entity(e.label(), base + e.start(), base + e.end(), e.score()));
                }
            }
        }
        for (int w = 0; w < count; w++) {
            if (split[w] > 1) {
                out.set(w, mergeSplit(out.get(w)));
            }
        }
        return out;
    }

    /**
     * The log-probabilities of a token's tags. Not divided by the calibration temperature in {@code veil_card.json}:
     * Python's readers do not, and each category's {@code min_confidence} is set against their scores.
     */
    private static double[] logSoftmax(float[] raw) {
        double top = Double.NEGATIVE_INFINITY;
        for (float v : raw) {
            top = Math.max(top, v);
        }
        double sum = 0;
        for (float v : raw) {
            sum += Math.exp(v - top);
        }
        double log = top + Math.log(sum);
        double[] out = new double[raw.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = raw[i] - log;
        }
        return out;
    }

    @Override
    public void close() throws OrtException {
        session.close();
        Arrays.fill(tags, null);
    }
}
