package io.github.complydoc4j.onnx;

import java.nio.file.Files;
import java.nio.file.Path;

/** Where the tests find the model files, which are not in the repository: {@code COMPLYDOC_VIM_DIR}. */
final class TestModels {
    private TestModels() {}

    static Path instructions() {
        String dir = System.getenv("COMPLYDOC_VIM_DIR");
        if (dir == null || dir.isBlank()) {
            return null;
        }
        Path path = Path.of(dir);
        return Files.isRegularFile(path.resolve("tokenizer.json")) ? path : null;
    }
}
