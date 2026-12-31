package io.github.complydoc4j.onnx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.complydoc4j.hidden.InstructionClassifiers;
import io.github.complydoc4j.sensitive.Detectors;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class VeilLifecycleTest {

    @AfterEach
    void cleanup() {
        Detectors.unregister(NameDetector.ID);
        InstructionClassifiers.register(null);
    }

    private static Detectors.Detector stubDetector() {
        return new Detectors.Detector() {
            @Override
            public String id() {
                return NameDetector.ID;
            }

            @Override
            public List<Detectors.Finding> find(String text, Detectors.Context context) {
                return List.of();
            }
        };
    }

    @Test
    void secondOpenFailureClosesFirstAndRegistersNothing() {
        AtomicBoolean firstClosed = new AtomicBoolean(false);
        assertThrows(
                IOException.class,
                () -> Veil.openAll(
                        () -> Optional.of((AutoCloseable) () -> firstClosed.set(true)),
                        () -> {
                            throw new IOException("second model failed");
                        },
                        ignored -> {
                            Detectors.Detector d = stubDetector();
                            Detectors.register(d);
                            return d;
                        },
                        ignored -> {
                            InstructionClassifiers.Classifier c = text -> 0.0;
                            InstructionClassifiers.register(c);
                            return c;
                        }));
        assertTrue(firstClosed.get(), "first model should be closed on second open failure");
        assertFalse(Detectors.isRegistered(NameDetector.ID));
        assertEquals(null, InstructionClassifiers.registered());
    }

    @Test
    void closingOlderInstanceDoesNotUnregisterNewerInstance() throws Exception {
        InstructionClassifiers.Classifier firstClassifier = text -> 0.1;
        InstructionClassifiers.Classifier secondClassifier = text -> 0.9;
        Veil first = Veil.openAll(
                () -> Optional.of((AutoCloseable) () -> {}),
                () -> Optional.of((AutoCloseable) () -> {}),
                ignored -> {
                    Detectors.Detector d = stubDetector();
                    Detectors.register(d);
                    return d;
                },
                ignored -> {
                    InstructionClassifiers.register(firstClassifier);
                    return firstClassifier;
                });
        Veil second = Veil.openAll(
                () -> Optional.of((AutoCloseable) () -> {}),
                () -> Optional.of((AutoCloseable) () -> {}),
                ignored -> {
                    Detectors.Detector d = stubDetector();
                    Detectors.register(d);
                    return d;
                },
                ignored -> {
                    InstructionClassifiers.register(secondClassifier);
                    return secondClassifier;
                });
        try {
            first.close();
            assertTrue(Detectors.isRegistered(NameDetector.ID));
            assertSame(secondClassifier, InstructionClassifiers.registered());
        } finally {
            second.close();
        }
        assertFalse(Detectors.isRegistered(NameDetector.ID));
        assertEquals(null, InstructionClassifiers.registered());
    }
}
