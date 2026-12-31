package io.github.complydoc4j.onnx;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.complydoc4j.config.Config;
import io.github.complydoc4j.config.ConfigLoader;
import io.github.complydoc4j.hidden.InstructionClassifiers;
import io.github.complydoc4j.hidden.InstructionMatcher;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

/**
 * Veil Instructions Mini, read with ONNX Runtime: how likely a passage is to be written as an instruction to an AI
 * model, as the Python package's {@code veil_instructions} reads it.
 *
 * <p>The model reads a passage in windows of 512 tokens that overlap by 128, and the highest window decides, so an
 * instruction in the middle of a long passage is not lost to the cut. Its score is divided by the temperature saved
 * beside the weights, then combined with the patterns by a fixed rule ({@link #combine}), which is a calculation and
 * not another model.
 *
 * <p>The folder holds {@code model.onnx}, {@code tokenizer.json} and {@code train-meta.json}. {@code scripts/export_onnx.py}
 * writes {@code model.onnx} from the folder {@code complydoc download-model veil-instructions-mini} fetches.
 * Nothing is downloaded here and nothing reaches a network.
 */
public final class VeilInstructionsMini implements AutoCloseable {

    public static final String NAME = "veil-instructions-mini";
    public static final int WINDOW = 512;
    public static final int OVERLAP = 128;
    /** What a passage a pattern matches is worth on its own. The model cannot score it lower. */
    public static final double PATTERN_SCORE = 0.95;
    /** The patterns ran and found nothing: weak evidence against. */
    public static final double ABSENT_PATTERNS = 0.4;
    private static final int BATCH = 16;

    private final OrtEnvironment environment = OrtEnvironment.getEnvironment();
    private final OrtSession session;
    private final UnigramTokenizer tokenizer;
    private final double temperature;
    private final int cls;
    private final int sep;
    private final int pad;

    private VeilInstructionsMini(Path folder) throws IOException, OrtException {
        tokenizer = UnigramTokenizer.load(folder.resolve("tokenizer.json"));
        cls = tokenizer.id("[CLS]");
        sep = tokenizer.id("[SEP]");
        int padding = tokenizer.id("[PAD]");
        pad = padding < 0 ? 0 : padding;
        Path meta = folder.resolve("train-meta.json");
        double t = 1.0;
        if (Files.isRegularFile(meta)) {
            JsonNode node = new ObjectMapper().readTree(Files.readAllBytes(meta));
            if (node.has("temperature")) {
                t = node.get("temperature").asDouble();
            }
        }
        temperature = t;
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            session = environment.createSession(folder.resolve("model.onnx").toString(), options);
        }
    }

    /** Opens the model in {@code folder}. */
    public static VeilInstructionsMini open(Path folder) throws IOException, OrtException {
        return new VeilInstructionsMini(folder);
    }

    /** Where downloaded models live: {@code $COMPLYDOC_HOME/models}, else the user's cache folder, as in Python. */
    public static Path home() {
        String base = System.getenv("COMPLYDOC_HOME");
        if (base != null && !base.isBlank()) {
            return expand(base).resolve("models");
        }
        String cache = System.getenv("XDG_CACHE_HOME");
        Path root = cache != null && !cache.isBlank()
                ? expand(cache) : Path.of(System.getProperty("user.home"), ".cache");
        return root.resolve("complydoc").resolve("models");
    }

    private static Path expand(String path) {
        return path.startsWith("~") ? Path.of(System.getProperty("user.home") + path.substring(1)) : Path.of(path);
    }

    private static boolean ready(Path folder) {
        return Files.isRegularFile(folder.resolve("model.onnx"))
                && Files.isRegularFile(folder.resolve("tokenizer.json"));
    }

    /** The folder of the exported model on this machine, or empty when it is not there. */
    public static Optional<Path> installed() {
        return installed(home());
    }

    static Optional<Path> installed(Path models) {
        Path folder = models.resolve(NAME);
        if (ready(folder)) {
            return Optional.of(folder);
        }
        // The tarball unpacks into a versioned folder; use it when it was exported in place.
        try (var children = Files.list(models)) {
            return children.filter(Files::isDirectory)
                    .filter(p -> p.getFileName().toString().startsWith(NAME))
                    .filter(VeilInstructionsMini::ready)
                    .sorted().reduce((a, b) -> b);
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    /** The highest P(injection) over the windows of {@code text}, after the temperature. */
    public double score(String text) throws OrtException {
        int[] ids = tokenizer.encode(text);
        int body = WINDOW - 2;
        int step = body - OVERLAP;
        java.util.List<long[]> windows = new java.util.ArrayList<>();
        int position = 0;
        while (true) {
            int end = Math.min(ids.length, position + body);
            long[] window = new long[Math.max(0, end - position) + 2];
            window[0] = cls;
            for (int i = position; i < end; i++) {
                window[i - position + 1] = ids[i];
            }
            window[window.length - 1] = sep;
            windows.add(window);
            if (position + body >= ids.length) {
                break;
            }
            position += step;
        }
        double best = 0.0;
        // Shortest windows first, as Python's ONNX reader batches them: a batch is padded to its longest window, and
        // the INT8 build quantises activations per batch.
        windows.sort(java.util.Comparator.comparingInt(w -> w.length));
        for (int from = 0; from < windows.size(); from += BATCH) {
            java.util.List<long[]> chunk = windows.subList(from, Math.min(windows.size(), from + BATCH));
            int longest = chunk.stream().mapToInt(w -> w.length).max().orElse(0);
            long[][] input = new long[chunk.size()][longest];
            long[][] mask = new long[chunk.size()][longest];
            for (int r = 0; r < chunk.size(); r++) {
                long[] w = chunk.get(r);
                for (int c = 0; c < longest; c++) {
                    input[r][c] = c < w.length ? w[c] : pad;
                    mask[r][c] = c < w.length ? 1 : 0;
                }
            }
            try (OnnxTensor inputs = OnnxTensor.createTensor(environment, input);
                    OnnxTensor masks = OnnxTensor.createTensor(environment, mask);
                    OrtSession.Result result = session.run(Map.of("input_ids", inputs, "attention_mask", masks))) {
                float[][] logits = (float[][]) result.get(0).getValue();
                for (float[] row : logits) {
                    double a = row[0] / temperature;
                    double b = row[1] / temperature;
                    double top = Math.max(a, b);
                    double p = Math.exp(b - top) / (Math.exp(a - top) + Math.exp(b - top));
                    best = Math.max(best, p);
                }
            }
        }
        return best;
    }

    /** One score from the two signals: each adds its logit, and the sum shrinks a little. */
    public static double combine(boolean patterns, double model) {
        double z = (logit(patterns ? PATTERN_SCORE : ABSENT_PATTERNS) + logit(model)) * 0.95;
        double score = 1 / (1 + Math.exp(-z));
        return patterns ? Math.max(score, PATTERN_SCORE) : score;
    }

    private static double logit(double p) {
        double c = Math.min(Math.max(p, 1e-4), 1 - 1e-4);
        return Math.log(c / (1 - c));
    }

    /** The classifier complydoc registers once the model is on disk: patterns and model, combined. */
    public InstructionClassifiers.Classifier classifier(Config config) {
        InstructionMatcher matcher = new InstructionMatcher(config.hidden());
        return text -> {
            try {
                return combine(!matcher.find(text).isEmpty(), score(text));
            } catch (OrtException e) {
                throw new IllegalStateException(e);
            }
        };
    }

    /**
     * Registers this model as the instruction classifier of every check, with the shipped configuration. A classifier
     * registered later replaces it, and {@code InstructionClassifiers.register(null)} turns it off.
     */
    public void register() {
        registerClassifier();
    }

    InstructionClassifiers.Classifier registerClassifier() {
        InstructionClassifiers.Classifier c = classifier(ConfigLoader.shipped());
        InstructionClassifiers.register(c);
        return c;
    }

    @Override
    public void close() throws OrtException {
        session.close();
    }
}
