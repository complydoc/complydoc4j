package io.github.complydoc4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A page with a text layer and pictures over a quarter of it says its pictures went unread. */
class PictureWarningTest {

    private static final String TEXT = "Quarterly report of the logistics division, with a chart below.";

    private Path pdf(Path dir, double share) throws IOException {
        Path file = dir.resolve("page-" + share + ".pdf");
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            PDImageXObject picture = LosslessFactory.createFromImage(document, new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB));
            try (PDPageContentStream out = new PDPageContentStream(document, page)) {
                out.beginText();
                out.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 11);
                out.newLineAtOffset(50, 780);
                out.showText(TEXT);
                out.endText();
                float width = (float) (PDRectangle.A4.getWidth() * Math.sqrt(share));
                float height = (float) (PDRectangle.A4.getHeight() * Math.sqrt(share));
                out.drawImage(picture, 20, 20, width, height);
            }
            document.save(file.toFile());
        }
        return file;
    }

    @Test
    void aLargePictureIsSaidToBeUnread(@TempDir Path dir) throws IOException {
        Gateway.Result result = Gateway.create().read(pdf(dir, 0.5));
        assertEquals(Gateway.Verdict.CAREFUL, result.verdict());
        assertNotNull(result.unread());
        assertTrue(result.unread().startsWith("1 page hold pictures covering at least 25% of the page"));
        assertTrue(result.unread().endsWith(": 1."));
    }

    @Test
    void aSmallPictureIsNot(@TempDir Path dir) throws IOException {
        Gateway.Result result = Gateway.create().read(pdf(dir, 0.05));
        assertEquals(Gateway.Verdict.READY, result.verdict());
        assertNull(result.unread());
    }
}
