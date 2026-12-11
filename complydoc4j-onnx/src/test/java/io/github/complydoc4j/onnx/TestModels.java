package io.github.complydoc4j.onnx;

import java.nio.file.Files;
import java.nio.file.Path;

/** Where the tests find the model files, which are not in the repository: {@code COMPLYDOC_VIM_DIR}. */
final class TestModels {
    private TestModels() {}

    static Path instructions() {
        return folder("COMPLYDOC_VIM_DIR");
    }

    /** Veil 1 Mini, the model that reads names: {@code COMPLYDOC_VM_DIR}. */
    static Path mini() {
        return folder("COMPLYDOC_VM_DIR");
    }

    private static Path folder(String variable) {
        String dir = System.getenv(variable);
        if (dir == null || dir.isBlank()) {
            return null;
        }
        Path path = Path.of(dir);
        return Files.isRegularFile(path.resolve("tokenizer.json")) ? path : null;
    }
}
