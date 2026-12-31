package io.github.complydoc4j.onnx;

import ai.onnxruntime.OrtException;
import io.github.complydoc4j.hidden.InstructionClassifiers;
import io.github.complydoc4j.sensitive.Detectors;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The Veil models that are on this machine, put to work in one call: names for the scanner, and the instruction
 * classifier for the hidden-text check. A model that is not there is left off, and the report says so as it does
 * without them. Nothing is downloaded and nothing reaches a network.
 */
public final class Veil implements AutoCloseable {

    private final List<AutoCloseable> open = new ArrayList<>();
    private final List<String> models = new ArrayList<>();
    private Detectors.Detector registeredDetector;
    private InstructionClassifiers.Classifier registeredClassifier;

    private Veil() {}

    @FunctionalInterface
    interface Opener<T> {
        Optional<T> open() throws IOException, OrtException;
    }

    /** Registers every Veil model found in {@link VeilInstructionsMini#home()}; returns what it registered. */
    public static Veil useInstalled() throws IOException, OrtException {
        return openAll(
                () -> {
                    var names = VeilMini.installed();
                    return names.isPresent() ? Optional.of(VeilMini.open(names.get())) : Optional.empty();
                },
                () -> {
                    var instructions = VeilInstructionsMini.installed();
                    return instructions.isPresent()
                            ? Optional.of(VeilInstructionsMini.open(instructions.get()))
                            : Optional.empty();
                },
                NameDetector::register,
                VeilInstructionsMini::registerClassifier);
    }

    static <N extends AutoCloseable, I extends AutoCloseable> Veil openAll(
            Opener<N> nameOpener,
            Opener<I> instructionOpener,
            java.util.function.Function<N, Detectors.Detector> registerNames,
            java.util.function.Function<I, InstructionClassifiers.Classifier> registerInstructions)
            throws IOException, OrtException {
        Veil veil = new Veil();
        N mini = null;
        I instructions = null;
        try {
            mini = nameOpener.open().orElse(null);
            if (mini != null) {
                veil.open.add(mini);
            }
            instructions = instructionOpener.open().orElse(null);
            if (instructions != null) {
                veil.open.add(instructions);
            }
        } catch (Throwable failure) {
            for (AutoCloseable c : veil.open) {
                try {
                    c.close();
                } catch (Throwable closeFailure) {
                    failure.addSuppressed(closeFailure);
                }
            }
            throw failure;
        }
        if (mini != null) {
            veil.registeredDetector = registerNames.apply(mini);
            veil.models.add(VeilMini.NAME);
        }
        if (instructions != null) {
            veil.registeredClassifier = registerInstructions.apply(instructions);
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
        if (registeredDetector != null) {
            Detectors.unregister(NameDetector.ID, registeredDetector);
        }
        if (registeredClassifier != null) {
            InstructionClassifiers.unregister(registeredClassifier);
        }
        Exception first = null;
        for (AutoCloseable c : open) {
            try {
                c.close();
            } catch (Exception e) {
                if (first == null) {
                    first = e;
                } else {
                    first.addSuppressed(e);
                }
            }
        }
        if (first != null) {
            throw first;
        }
    }
}
