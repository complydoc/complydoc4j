package io.github.complydoc4j.clean;

import io.github.complydoc4j.config.Config;
import io.github.complydoc4j.read.DocumentReader;
import io.github.complydoc4j.sensitive.Masking;
import io.github.complydoc4j.sensitive.Scanner;
import io.github.complydoc4j.sensitive.SensitiveMatch;
import io.github.complydoc4j.text.Py;
import jakarta.mail.MessagingException;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.internet.MimePart;
import jakarta.mail.internet.MimeUtility;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Comment;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;

/**
 * Safe copies of documents, with identifiers masked and metadata removed: the same document with every identifier
 * found replaced by its masked form. It is meant for the case where a document has to reach a model, a vendor or a
 * ticket, and the values in it should not.
 *
 * <p>PDFs are the exception to masking. Text in a PDF is drawn at coordinates, so a copy cannot have its text
 * rewritten in place without laying the page out again. Drawing a black rectangle over the words leaves the text
 * underneath, so that is only done together with rendering the pages to images ({@code redact}). Otherwise a PDF copy
 * has its metadata stripped, and {@code rasterise} rebuilds the file
 * from page images, which removes the text layer along with everything else in it.
 */
public final class Cleaner {

    static final String SPLIT_NOTE = "Each piece of text was masked on its own, so an identifier written across two of"
            + " them was not seen as one value.";
    private static final String KEPT_TEXT_NOTE = "The text layer is unchanged: identifiers in the page text are still"
            + " there, in full. Pass rasterise to render the pages to images and rebuild the file without it.";
    private static final String RASTER_NOTE = "Every page was rendered to an image and the file rebuilt from those, so"
            + " no text layer survives. Nothing in the copy can be selected, searched or read by a text extractor, and"
            + " a model reading it needs OCR or vision.";

    private static final Map<String, String> BY_SUFFIX = Map.ofEntries(Map.entry(".txt", "text"),
            Map.entry(".md", "markdown"), Map.entry(".markdown", "markdown"), Map.entry(".html", "html"),
            Map.entry(".htm", "html"), Map.entry(".eml", "email"), Map.entry(".docx", "docx"),
            Map.entry(".xlsx", "xlsx"), Map.entry(".xlsm", "xlsx"), Map.entry(".pptx", "pptx"),
            Map.entry(".pdf", "pdf"));

    private Cleaner() {}

    /** The outcome of masking one piece of text. */
    record Masked(String text, int replaced, int confirmed, Map<String, String> unscanned) {}

    /**
     * {@code text} with its identifiers masked, the counts, and what could not be scanned. Each identifier covered
     * over is recorded in {@code into}, said in terms of {@code where} it sat; only the masked form is kept.
     */
    static Masked mask(String text, Config config, String where, List<CleanResult.Change> into, boolean line) {
        if (Py.blank(text)) {
            return new Masked(text, 0, 0, Map.of());
        }
        Scanner.TextScan scan = Scanner.scanText(text, config.sensitive());
        Masking.Masked masked = Masking.maskMatches(text, scan.matches());
        if (into != null) {
            for (SensitiveMatch match : scan.matches()) {
                String place = line ? (where.isEmpty() ? "" : where + " ") + "line " + match.line()
                        : (where.isEmpty() ? "text" : where);
                into.add(new CleanResult.Change(match.category(), match.label(), match.masked(), place.strip()));
            }
        }
        return new Masked(masked.text(), masked.replaced(), masked.confirmed(), scan.unscanned());
    }

    public static CleanResult clean(Path path, Path outDir, Config config, boolean rasterise) throws IOException {
        return clean(path, outDir, config, rasterise, false);
    }

    /**
     * As above; {@code redact} also paints solid black boxes over every identifier found in a PDF's text before the
     * pages are rendered to images, so the copy has neither a text layer nor the identifiers.
     */
    public static CleanResult clean(Path path, Path outDir, Config config, boolean rasterise, boolean redact)
            throws IOException {
        String name = path.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String suffix = dot < 0 ? "" : name.substring(dot).toLowerCase(Locale.ROOT);
        String format = BY_SUFFIX.get(suffix);
        if (format == null) {
            CleanResult result = new CleanResult(path, "other");
            result.skipped = "no safe copy is made of " + (suffix.isEmpty() ? "a file with no extension" : suffix);
            return result;
        }
        if (!Files.isRegularFile(path)) {
            CleanResult result = new CleanResult(path, format);
            result.skipped = "no such file";
            return result;
        }
        Files.createDirectories(outDir);
        Path target = outDir.resolve(name);
        return switch (format) {
            case "text", "markdown" -> text(path, target, format, config);
            case "html" -> html(path, target, config);
            case "email" -> email(path, target, config);
            case "docx", "xlsx", "pptx" -> OfficeCleaner.clean(path, target, format, config);
            default -> pdf(path, target, config, rasterise, redact);
        };
    }

    // ---- text ---------------------------------------------------------------------------------------------

    private static CleanResult text(Path source, Path target, String format, Config config) throws IOException {
        CleanResult result = new CleanResult(source, format);
        DocumentReader.TextFile file;
        try {
            file = DocumentReader.readText(source);
        } catch (IOException e) {
            result.skipped = e.getMessage();
            return result;
        }
        if (file.note() != null) {
            result.notes.add(file.note());
        }
        Masked masked = mask(file.text(), config, "", result.changes, true);
        Files.writeString(target, masked.text(), StandardCharsets.UTF_8);
        result.output = target;
        result.masked = masked.replaced();
        result.maskedConfirmed = masked.confirmed();
        result.unscannedCategories = new LinkedHashMap<>(masked.unscanned());
        return result;
    }

    // ---- html ---------------------------------------------------------------------------------------------

    /** An HTML copy with the identifiers in its text nodes masked. Comments are removed: loaders read them. */
    private static CleanResult html(Path source, Path target, Config config) throws IOException {
        CleanResult result = new CleanResult(source, "html");
        byte[] data;
        try {
            data = Files.readAllBytes(source);
        } catch (IOException e) {
            result.skipped = "the file could not be read (" + e.getMessage() + ")";
            return result;
        }
        if (Py.blank(new String(data, StandardCharsets.ISO_8859_1))) {
            result.skipped = "the file is empty";
            return result;
        }
        org.jsoup.nodes.Document document = Jsoup.parse(new String(data, StandardCharsets.UTF_8));
        int comments = 0;
        int replaced = 0;
        int confirmed = 0;
        Map<String, String> unavailable = new LinkedHashMap<>();
        // Elements in document order, each with the text before its first child and the text after it, as the
        // copy is read by anything that walks the tree.
        List<Element> elements = new ArrayList<>(document.getAllElements());
        List<Comment> found = new ArrayList<>();
        for (Element element : elements) {
            for (Node child : element.childNodes()) {
                if (child instanceof Comment comment) {
                    found.add(comment);
                }
            }
        }
        for (Element element : elements) {
            String tag = element.tagName();
            for (int i = 0; i < element.childNodeSize(); i++) {
                Node child = element.childNode(i);
                if (!(child instanceof TextNode node) || Py.blank(node.getWholeText())) {
                    continue;
                }
                Element before = null;
                for (int j = i - 1; j >= 0; j--) {
                    Node previous = element.childNode(j);
                    if (previous instanceof Element e) {
                        before = e;
                        break;
                    }
                }
                String place = "<" + (before != null ? before.tagName() : tag) + ">";
                Masked masked = mask(node.getWholeText(), config, place, result.changes, true);
                if (masked.replaced() > 0) {
                    node.text(masked.text());
                }
                replaced += masked.replaced();
                confirmed += masked.confirmed();
                unavailable.putAll(masked.unscanned());
            }
        }
        for (Comment comment : found) {
            comment.remove();
            comments++;
        }
        Files.write(target, document.outerHtml().getBytes(StandardCharsets.UTF_8));
        result.output = target;
        result.masked = replaced;
        result.maskedConfirmed = confirmed;
        result.unscannedCategories = unavailable;
        result.notes.add(SPLIT_NOTE);
        if (comments > 0) {
            result.metadataRemoved.add(comments + " HTML comment(s)");
        }
        return result;
    }

    // ---- email --------------------------------------------------------------------------------------------

    private static final List<String> REMOVED_HEADERS = List.of("From", "To", "Cc", "Bcc", "Reply-To");

    /**
     * An .eml copy with its text parts masked and its address headers removed. A masked address is not an address,
     * so those headers are dropped and reported rather than written malformed. Attachments are carried over
     * untouched: they are separate documents.
     */
    private static CleanResult email(Path source, Path target, Config config) throws IOException {
        CleanResult result = new CleanResult(source, "email");
        MimeMessage message;
        try (InputStream in = Files.newInputStream(source)) {
            message = new MimeMessage(Session.getDefaultInstance(new java.util.Properties()), in);
        } catch (MessagingException e) {
            result.skipped = "the file could not be parsed as an email (" + e.getMessage() + ")";
            return result;
        } catch (IOException e) {
            result.skipped = "the file could not be read (" + e.getMessage() + ")";
            return result;
        }
        int[] counts = new int[3];
        Map<String, String> unavailable = new LinkedHashMap<>();
        try {
            walk(message, config, result, counts, unavailable);
            String subject = message.getHeader("Subject", null);
            if (subject != null && !subject.isEmpty()) {
                String decoded = MimeUtility.decodeText(subject);
                Masked masked = mask(decoded, config, "Subject header", result.changes, true);
                if (masked.replaced() > 0) {
                    message.setSubject(masked.text(), "UTF-8");
                    counts[0] += masked.replaced();
                    counts[1] += masked.confirmed();
                }
                unavailable.putAll(masked.unscanned());
            }
            List<String> removed = new ArrayList<>();
            for (String header : REMOVED_HEADERS) {
                String value = message.getHeader(header, null);
                if (value != null && !value.isEmpty()) {
                    removed.add(header);
                }
            }
            for (String header : removed) {
                message.removeHeader(header);
            }
            message.saveChanges();
            try (OutputStream out = Files.newOutputStream(target)) {
                message.writeTo(out);
            }
            removed.forEach(h -> result.metadataRemoved.add(h + " header"));
        } catch (MessagingException e) {
            result.skipped = "the file could not be rewritten (" + e.getMessage() + ")";
            Files.deleteIfExists(target);
            return result;
        }
        result.output = target;
        result.masked = counts[0];
        result.maskedConfirmed = counts[1];
        result.unscannedCategories = unavailable;
        result.notes.add(SPLIT_NOTE);
        if (counts[2] > 0) {
            result.notes.add(counts[2] + " attachment(s) were copied unchanged; audit and clean them separately.");
        }
        return result;
    }

    private static void walk(Part part, Config config, CleanResult result, int[] counts,
            Map<String, String> unavailable) throws MessagingException, IOException {
        if (part.isMimeType("multipart/*")) {
            MimeMultipart multipart = (MimeMultipart) part.getContent();
            for (int i = 0; i < multipart.getCount(); i++) {
                walk(multipart.getBodyPart(i), config, result, counts, unavailable);
            }
            return;
        }
        if (Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition())) {
            counts[2]++;
            return;
        }
        if (!part.isMimeType("text/*")) {
            return;
        }
        Object content;
        try {
            content = part.getContent();
        } catch (java.io.UnsupportedEncodingException e) {
            return;
        }
        if (!(content instanceof String text)) {
            return;
        }
        String type = part.getContentType().split(";")[0].strip().toLowerCase(Locale.ROOT);
        Masked masked = mask(text, config, type, result.changes, true);
        if (masked.replaced() > 0) {
            String subtype = type.substring(type.indexOf('/') + 1);
            ((MimePart) part).setText(masked.text(), "UTF-8", subtype);
        }
        counts[0] += masked.replaced();
        counts[1] += masked.confirmed();
        unavailable.putAll(masked.unscanned());
    }

    // ---- pdf ----------------------------------------------------------------------------------------------

    private static final String REDACT_NOTE = "Detected identifiers were painted over with solid black boxes on"
            + " rasterised page images and the PDF was rebuilt without a text layer or metadata.";

    private static CleanResult pdf(Path source, Path target, Config config, boolean rasterise, boolean redact) {
        CleanResult result = new CleanResult(source, "pdf");
        try (PDDocument document = Loader.loadPDF(source.toFile())) {
            if (document.isEncrypted()) {
                result.skipped = "the file is encrypted";
                return result;
            }
            PDDocumentInformation info = document.getDocumentInformation();
            List<String> keys = new ArrayList<>();
            for (COSName key : info.getCOSObject().keySet()) {
                keys.add(key.getName());
            }
            keys.sort(null);
            if (redact) {
                if (!rasterise(document, target, config, result)) {
                    result.skipped = "the file has no pages to render";
                    return result;
                }
                result.notes.add(REDACT_NOTE);
            } else if (rasterise) {
                if (!rasterise(document, target, null, result)) {
                    result.skipped = "the file has no pages to render";
                    return result;
                }
                result.notes.add(RASTER_NOTE);
            } else {
                document.setDocumentInformation(new PDDocumentInformation());
                document.getDocumentCatalog().setMetadata(null);
                document.save(target.toFile());
                result.notes.add(KEPT_TEXT_NOTE);
            }
            result.output = target;
            result.metadataRemoved = keys;
        } catch (org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException e) {
            result.skipped = "the file is encrypted";
        } catch (Exception e) {
            result.output = null;
            result.skipped = "the file could not be rewritten (" + e.getClass().getSimpleName() + ": "
                    + e.getMessage() + ")";
            try {
                Files.deleteIfExists(target);
            } catch (IOException ignored) {
                // nothing more can be done about a copy that was not written
            }
        }
        return result;
    }

    /** A word on a page, with its box in points from the top left. */
    private record Word(String text, double x0, double top, double x1, double bottom) {}

    /** The words of one page, in reading order. */
    private static List<Word> words(PDDocument document, int page) throws IOException {
        List<Word> found = new ArrayList<>();
        org.apache.pdfbox.text.PDFTextStripper stripper = new org.apache.pdfbox.text.PDFTextStripper() {
            @Override
            protected void writeString(String text, List<org.apache.pdfbox.text.TextPosition> positions)
                    throws IOException {
                StringBuilder word = new StringBuilder();
                double x0 = 0, top = 0, x1 = 0, bottom = 0;
                for (org.apache.pdfbox.text.TextPosition p : positions) {
                    String unicode = p.getUnicode();
                    if (unicode == null || unicode.isBlank()) {
                        if (word.length() > 0) {
                            found.add(new Word(word.toString(), x0, top, x1, bottom));
                            word.setLength(0);
                        }
                        continue;
                    }
                    double left = p.getXDirAdj();
                    double right = left + p.getWidthDirAdj();
                    double up = p.getYDirAdj() - p.getHeightDir();
                    double down = p.getYDirAdj();
                    if (word.length() == 0) {
                        x0 = left;
                        top = up;
                        x1 = right;
                        bottom = down;
                    } else {
                        x0 = Math.min(x0, left);
                        top = Math.min(top, up);
                        x1 = Math.max(x1, right);
                        bottom = Math.max(bottom, down);
                    }
                    word.append(unicode);
                }
                if (word.length() > 0) {
                    found.add(new Word(word.toString(), x0, top, x1, bottom));
                }
            }
        };
        stripper.setSortByPosition(true);
        stripper.setStartPage(page + 1);
        stripper.setEndPage(page + 1);
        stripper.getText(document);
        return found;
    }

    /** Black boxes over the identifiers found in the words of one rendered page. */
    private static void redact(BufferedImage image, List<Word> words, Config config, int page, CleanResult result) {
        StringBuilder stream = new StringBuilder();
        List<int[]> spans = new ArrayList<>();
        for (Word word : words) {
            if (stream.length() > 0) {
                stream.append(' ');
            }
            int start = Py.len(stream.toString());
            stream.append(word.text());
            spans.add(new int[] {start, Py.len(stream.toString())});
        }
        if (stream.length() == 0) {
            return;
        }
        double scale = 150.0 / 72.0;
        int pad = 2;
        Scanner.TextScan scan = Scanner.scanText(stream.toString(), config.sensitive());
        result.unscannedCategories.putAll(scan.unscanned());
        java.awt.Graphics2D draw = image.createGraphics();
        draw.setColor(java.awt.Color.BLACK);
        try {
            for (SensitiveMatch match : scan.matches()) {
                int from = Math.max(0, match.column());
                int to = from + match.length();
                boolean hit = false;
                for (int i = 0; i < spans.size(); i++) {
                    if (spans.get(i)[1] <= from || spans.get(i)[0] >= to) {
                        continue;
                    }
                    Word word = words.get(i);
                    int x0 = Math.max(0, (int) (word.x0() * scale) - pad);
                    int y0 = Math.max(0, (int) (word.top() * scale) - pad);
                    int x1 = Math.min(image.getWidth(), (int) (word.x1() * scale) + pad);
                    int y1 = Math.min(image.getHeight(), (int) (word.bottom() * scale) + pad);
                    draw.fillRect(x0, y0, Math.max(0, x1 - x0), Math.max(0, y1 - y0));
                    hit = true;
                }
                if (hit) {
                    result.masked++;
                    if (match.evidence().equals("confirmed")) {
                        result.maskedConfirmed++;
                    }
                    result.changes.add(new CleanResult.Change(match.category(), match.label(), match.masked(),
                            "page " + (page + 1)));
                }
            }
        } finally {
            draw.dispose();
        }
    }

    private static boolean rasterise(PDDocument document, Path target, Config redactWith, CleanResult result)
            throws IOException {
        int pages = document.getNumberOfPages();
        if (pages == 0) {
            return false;
        }
        PDFRenderer renderer = new PDFRenderer(document);
        try (PDDocument out = new PDDocument()) {
            for (int i = 0; i < pages; i++) {
                BufferedImage image = renderer.renderImageWithDPI(i, 150, ImageType.RGB);
                if (redactWith != null) {
                    redact(image, words(document, i), redactWith, i, result);
                }
                PDPage page = new PDPage(new PDRectangle(image.getWidth() * 72f / 150f, image.getHeight() * 72f / 150f));
                out.addPage(page);
                PDImageXObject picture = LosslessFactory.createFromImage(out, image);
                try (PDPageContentStream stream = new PDPageContentStream(out, page)) {
                    stream.drawImage(picture, 0, 0, page.getMediaBox().getWidth(), page.getMediaBox().getHeight());
                }
            }
            out.save(target.toFile());
        }
        return true;
    }

}
