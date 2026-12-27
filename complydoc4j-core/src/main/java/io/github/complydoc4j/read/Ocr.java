package io.github.complydoc4j.read;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;

/**
 * Optional OCR for image files and scanned PDF pages.
 *
 * <p>Implementations stay behind an explicit opt-in flag so default audits keep zero native
 * dependencies. {@link #tesseract()} invokes the system {@code tesseract} binary when installed.
 */
public interface Ocr {

    /** Whether this engine can run in the current environment. */
    boolean available();

    /** Short name reported in limitations and errors, such as {@code tesseract}. */
    String engineName();

    /** Recognise text from an image file on disk. */
    String readImage(Path imagePath) throws IOException;

    /** Recognise text from an in-memory rendered page image. */
    default String readImage(BufferedImage image) throws IOException {
        Path temp = Files.createTempFile("complydoc4j-ocr-", ".png");
        try {
            ImageIO.write(image, "png", temp.toFile());
            return readImage(temp);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /** System {@code tesseract} binary on {@code PATH}, with its default language. */
    static Ocr tesseract() {
        return new TesseractOcr("tesseract", null);
    }

    /** System {@code tesseract} binary at {@code binary} with an optional {@code -l} language code. */
    static Ocr tesseract(String binary, String language) {
        return new TesseractOcr(binary, language);
    }
}
