package io.github.complydoc4j.onnx;

import ai.onnxruntime.OrtException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * The Veil models that are on this machine, put to work in one call: names for the scanner, and the instruction
 * classifier for the hidden-text check. A model that is not there is left off, and the report says so as it does
 * without them. Nothing is downloaded and nothing reaches a network.
 */
public final class Veil implements AutoCloseable {

    private final List<AutoCloseable> open = new ArrayList<>();
    private final List<String> models = new ArrayList<>();

    private Veil() {}

    /** Registers every Veil model found in {@link VeilInstructionsMini#home()}; returns what it registered. */
    public static Veil useInstalled() throws IOException, OrtException {
        Veil veil = new Veil();
        var names = VeilMini.installed();
        if (names.isPresent()) {
            VeilMini mini = VeilMini.open(names.get());
            veil.open.add(mini);
            NameDetector.register(mini);
            veil.models.add(VeilMini.NAME);
        }
        var instructions = VeilInstructionsMini.installed();
        if (instructions.isPresent()) {
            VeilInstructionsMini model = VeilInstructionsMini.open(instructions.get());
            veil.open.add(model);
            model.register();
            veil.models.add(VeilInstructionsMini.NAME);
        }
        return veil;
    }

    /** The models registered, by name. */
    public List<String> models() {
        return List.copyOf(models);
    }

    @Override
    public void close() throws Exception {
        io.github.complydoc4j.sensitive.Detectors.unregister(NameDetector.ID);
        io.github.complydoc4j.hidden.InstructionClassifiers.register(null);
        for (AutoCloseable c : open) {
            c.close();
        }
    }
}
