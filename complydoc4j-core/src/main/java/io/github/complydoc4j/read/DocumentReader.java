package io.github.complydoc4j.read;

import io.github.complydoc4j.report.DocumentAudit;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.contentstream.PDFStreamEngine;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.util.Matrix;
import io.github.complydoc4j.text.Py;

/**
 * Reads a file into pages of text, the way complydoc's own readers do: a PDF a page a page
 * with PDFBox; a Word file as one logical page, its paragraphs and then its tables' cells;
 * an Excel file a sheet a page, its cells tab-separated; a PowerPoint file a slide a page,
 * speaker notes after the slide; an HTML page, an email and a text or Markdown file as one
 * page.
 */
public final class DocumentReader {

    /** The name a report gives this reader, where Python's says {@code complydoc}. */
    public static final String NAME = "complydoc4j";

    /**
     * @param pageCountKnown whether the format has pages of its own (a PDF), rather than
     *     logical pages complydoc4j made up
     */
    public record Read(String format, List<String> pages, boolean pageCountKnown, List<String> warnings,
            List<Geometry> geometry, int acroformFields, List<String> pageSources, List<String> ocrTexts) {
        public Read(String format, List<String> pages, boolean pageCountKnown, List<String> warnings) {
            this(format, pages, pageCountKnown, warnings, List.of(), 0, List.of(), List.of());
        }

        public Read(String format, List<String> pages, boolean pageCountKnown, List<String> warnings,
                List<Geometry> geometry, int acroformFields) {
            this(format, pages, pageCountKnown, warnings, geometry, acroformFields, List.of(), List.of());
        }
    }

    /** A PDF page's size in points, its resolution where it is a scan, and the share of it text covers. */
    public record Geometry(double widthPt, double heightPt, Double dpi, double textCoveragePct,
            double imageCoveragePct, int rotation, java.util.Set<String> fonts, Boolean embeddedFonts,
            Integer columns) {}

    /** A file complydoc4j has no reader for. */
    public static final class Unsupported extends IOException {
        public Unsupported(String message) {
            super(message);
        }
    }

    private DocumentReader() {}

    public static boolean supported(Path path) {
        return supported(path, false);
    }

    public static boolean supported(Path path, boolean withOcr) {
        String format = DocumentAudit.formatOf(path.toString());
        if (withOcr && format.equals("image")) {
            return true;
        }
        return List.of("pdf", "docx", "xlsx", "pptx", "html", "email", "text", "markdown").contains(format);
    }

    /** An attachment above this size is not read. */
    private static final long MAX_ATTACHMENT_BYTES = 50L * 1024 * 1024;
    /** Emails inside emails are read to this depth. */
    private static final int MAX_ATTACHMENT_DEPTH = 3;
    private static final float OCR_RENDER_DPI = 200f;

    public static Read read(Path path) throws IOException {
        return read(path, 0, null);
    }

    public static Read read(Path path, Ocr ocr) throws IOException {
        return read(path, 0, ocr);
    }

    private static Read read(Path path, int depth, Ocr ocr) throws IOException {
        String format = DocumentAudit.formatOf(path.toString());
        switch (format) {
            case "pdf" -> {
                return pdf(path, ocr);
            }
            case "image" -> {
                if (ocr == null || !ocr.available()) {
                    throw new Unsupported("complydoc4j needs OCR to read image files");
                }
                String text = ocr.readImage(path);
                return new Read(format, List.of(text), true, List.of(), List.of(), 0,
                        List.of("ocr"), List.of(text));
            }
            case "docx" -> {
                try (OfficeXml file = OfficeXml.open(path)) {
                    return new Read(format, List.of(file.docxText()), false, List.of());
                }
            }
            case "xlsx" -> {
                try (OfficeXml file = OfficeXml.open(path)) {
                    List<String> pages = new ArrayList<>();
                    for (OfficeXml.Sheet sheet : file.workbook().sheets()) {
                        pages.add(OfficeXml.sheetText(sheet));
                    }
                    return new Read(format, pages, false, List.of());
                }
            }
            case "pptx" -> {
                return pptx(path);
            }
            case "html" -> {
                return html(path);
            }
            case "email" -> {
                return email(path, depth, ocr);
            }
            case "text", "markdown" -> {
                return text(path, format);
            }
            default -> throw new Unsupported("complydoc4j has no reader for " + format + " files yet");
        }
    }

    /**
     * An email: page 1 is the message, then the pages of each attachment that has a reader (PDF, Office, HTML, text,
     * a forwarded email), read recursively. Attachments without a reader or over 50 MB are reported in the warnings.
     */
    private static Read email(Path path, int depth, Ocr ocr) throws IOException {
        boolean withOcr = ocr != null && ocr.available();
        Mail.Read mail = Mail.read(path);
        List<String> pages = new ArrayList<>(List.of(mail.text()));
        List<String> warnings = new ArrayList<>();
        java.util.TreeSet<String> unreadTypes = new java.util.TreeSet<>();
        int unread = 0;
        List<jakarta.mail.Part> parts = Mail.attachmentParts(Mail.message(path));
        if (!parts.isEmpty()) {
            Path temp = Files.createTempDirectory("complydoc-eml-");
            try {
                for (int i = 0; i < parts.size(); i++) {
                    jakarta.mail.Part part = parts.get(i);
                    String type;
                    String name;
                    try {
                        type = Mail.contentType(part);
                        name = Mail.fileName(part, i + 1);
                    } catch (jakarta.mail.MessagingException e) {
                        throw new IOException(e);
                    }
                    Path file = temp.resolve((i + 1) + "_" + name);
                    String kind = DocumentAudit.formatOf(file.toString());
                    if (!supported(file, withOcr) || (kind.equals("email") && depth >= MAX_ATTACHMENT_DEPTH)) {
                        unread++;
                        unreadTypes.add(type);
                        continue;
                    }
                    byte[] raw = Mail.bytes(part);
                    if (raw.length > MAX_ATTACHMENT_BYTES) {
                        unread++;
                        unreadTypes.add(type);
                        continue;
                    }
                    Files.write(file, raw);
                    Read inner;
                    try {
                        inner = read(file, depth + 1, ocr);
                    } catch (IOException | RuntimeException e) {
                        unread++;
                        unreadTypes.add(type);
                        warnings.add("Attachment '" + name + "' could not be read (" + e.getMessage() + ").");
                        continue;
                    }
                    pages.addAll(inner.pages());
                    for (String warning : inner.warnings()) {
                        warnings.add("Attachment '" + name + "': " + warning);
                    }
                }
            } finally {
                try (var walk = Files.walk(temp)) {
                    walk.sorted(java.util.Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
                }
            }
        }
        if (unread > 0) {
            warnings.add(unread + " attachment" + (unread == 1 ? "" : "s") + " (" + String.join(", ", unreadTypes)
                    + ") " + (unread == 1 ? "was" : "were") + " not read. Save attachments and audit them separately.");
        }
        return new Read("email", pages, false, warnings);
    }

    private static Read pptx(Path path) throws IOException {
        List<Pptx.Slide> slides = Pptx.read(path);
        List<String> pages = new ArrayList<>();
        List<String> picturesOnly = new ArrayList<>();
        for (Pptx.Slide slide : slides) {
            pages.add(slide.text());
            if (slide.pictures() > 0 && Py.len(Py.strip(slide.text())) < Pptx.FEW_CHARACTERS) {
                picturesOnly.add(String.valueOf(slide.number()));
            }
        }
        List<String> warnings = new ArrayList<>();
        if (slides.isEmpty()) {
            warnings.add("The presentation has no slides.");
        }
        if (!picturesOnly.isEmpty()) {
            warnings.add("Slides " + String.join(", ", picturesOnly)
                    + " hold pictures and little text. Text inside pictures is not read.");
        }
        return new Read("pptx", pages, true, warnings);
    }

    private static Read html(Path path) throws IOException {
        byte[] data = Files.readAllBytes(path);
        if (Py.blank(new String(data, StandardCharsets.ISO_8859_1))) {
            return new Read("html", List.of(""), false, List.of());
        }
        org.jsoup.nodes.Element root = Html.root(Html.parse(data));
        String text = Html.text(root);
        int scripts = Html.scripts(root);
        List<String> warnings = new ArrayList<>();
        if (scripts > 0 && text.codePoints().filter(Py::isAlnum).count() < Html.FEW_LETTERS) {
            warnings.add("The page has little text and " + scripts + " script" + (scripts == 1 ? "" : "s")
                    + ". Text a script adds in a browser is not in the file, so it was not read.");
        }
        return new Read("html", List.of(text), false, warnings);
    }

    private static Read pdf(Path path, Ocr ocr) throws IOException {
        try (PDDocument document = Loader.loadPDF(path.toFile())) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            stripper.setLineSeparator("\n");
            List<String> pages = new ArrayList<>();
            List<String> sources = new ArrayList<>();
            List<String> ocrTexts = new ArrayList<>();
            PDFRenderer renderer = (ocr != null && ocr.available()) ? new PDFRenderer(document) : null;
            List<String> ocrWarnings = new ArrayList<>();
            for (int n = 1; n <= document.getNumberOfPages(); n++) {
                stripper.setStartPage(n);
                stripper.setEndPage(n);
                String nativeText = io.github.complydoc4j.text.Py.rstrip(stripper.getText(document));
                if (renderer != null && Py.len(Py.strip(nativeText)) < OCR_MIN_CHARS) {
                    try {
                        BufferedImage rendered = renderer.renderImageWithDPI(n - 1, OCR_RENDER_DPI, ImageType.RGB);
                        String recognised = ocr.readImage(rendered);
                        if (!Py.blank(recognised)) {
                            pages.add(recognised);
                            sources.add("ocr");
                            ocrTexts.add(recognised);
                            continue;
                        }
                    } catch (IOException | RuntimeException e) {
                        ocrWarnings.add("OCR failed on page " + n + " (" + e.getMessage() + ").");
                    }
                }
                pages.add(nativeText);
                sources.add("native");
                ocrTexts.add("");
            }
            List<Geometry> geometry = new ArrayList<>();
            List<String> warnings = new ArrayList<>(pictureWarnings(document, pages, geometry));
            warnings.addAll(ocrWarnings);
            int fields = document.getDocumentCatalog().getAcroForm() == null ? 0
                    : document.getDocumentCatalog().getAcroForm().getFields().size();
            return new Read("pdf", pages, true, warnings, geometry, fields, sources, ocrTexts);
        }
    }

    /** Share of a page that pictures must cover for the reader to say they went unread. */
    static final double PICTURE_SHARE = 0.25;
    /** A page with fewer characters than this is read by OCR in Python, so is not warned of here. */
    private static final int OCR_MIN_CHARS = 40;

    /**
     * The pages with a text layer whose pictures cover a quarter or more: a chart, table or text drawn
     * as a picture is not in the text layer, so its content was not read.
     */
    private static List<String> pictureWarnings(PDDocument document, List<String> pages, List<Geometry> geometry)
            throws IOException {
        List<Integer> numbers = new ArrayList<>();
        for (int n = 1; n <= pages.size(); n++) {
            PDPage page = document.getPage(n - 1);
            PDRectangle crop = page.getCropBox();
            double width = crop.getWidth();
            double height = crop.getHeight();
            Boxes boxes = new Boxes(crop);
            boolean measured = width > 0 && height > 0;
            if (measured) {
                try {
                    boxes.processPage(page);
                } catch (IOException | RuntimeException e) {
                    boxes.rects.clear();
                }
            }
            double imageCoverage = measured ? coverage(boxes.rects, width, height) : 0.0;
            List<double[]> blocks = measured ? textBlocks(document, n) : List.of();
            java.util.Set<String> fonts = new java.util.TreeSet<>();
            Boolean embedded = null;
            if (page.getResources() != null) {
                boolean all = true;
                for (COSName name : page.getResources().getFontNames()) {
                    try {
                        org.apache.pdfbox.pdmodel.font.PDFont font = page.getResources().getFont(name);
                        if (font == null) {
                            continue;
                        }
                        fonts.add(font.getName());
                        all &= font.isEmbedded() || font.isStandard14();
                        embedded = all;
                    } catch (IOException | RuntimeException e) {
                        // a font that cannot be read is not counted
                    }
                }
            }
            geometry.add(new Geometry(width, height, imageCoverage > 0.5 ? dpiOf(boxes.rects) : null,
                    measured ? Math.rint(coverage(blocks, width, height) * 10000.0) / 100.0 : 0.0,
                    Math.rint(imageCoverage * 10000.0) / 100.0, page.getRotation(), fonts, embedded,
                    columnCount(blocks, width)));
            if (Py.len(pages.get(n - 1).strip()) < OCR_MIN_CHARS || !measured) {
                continue;
            }
            if (imageCoverage >= PICTURE_SHARE) {
                numbers.add(n);
            }
        }
        if (numbers.isEmpty()) {
            return List.of();
        }
        String listed = numbers.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(", "));
        return List.of(String.format(java.util.Locale.US, "%,d %s hold pictures covering at least %d%% of the page, and a chart, table or "
                + "text drawn in a picture is not in the text layer, so their content was not read: %s.",
                numbers.size(), numbers.size() == 1 ? "page" : "pages", (int) Math.round(PICTURE_SHARE * 100), listed));
    }

    /** Effective scan resolution, from the largest picture on the page. */
    private static Double dpiOf(List<double[]> rects) {
        double[] biggest = null;
        double area = 0;
        for (double[] r : rects) {
            double a = (r[2] - r[0]) * (r[3] - r[1]);
            if (r[4] > 0 && r[5] > 0 && a > area) {
                biggest = r;
                area = a;
            }
        }
        if (biggest == null) {
            return null;
        }
        double inches = (biggest[2] - biggest[0]) / 72.0;
        return inches <= 0 ? null : Math.rint(biggest[4] / inches * 10.0) / 10.0;
    }

    /** Where the text stripper placed each run of glyphs on a page, in points from its top left corner. */
    private static List<double[]> textBlocks(PDDocument document, int number) throws IOException {
        List<double[]> rects = new ArrayList<>();
        PDFTextStripper stripper = new PDFTextStripper() {
            @Override
            protected void writeString(String text, List<org.apache.pdfbox.text.TextPosition> positions) {
                for (org.apache.pdfbox.text.TextPosition p : positions) {
                    rects.add(new double[] {p.getXDirAdj(), p.getYDirAdj() - p.getHeightDir(),
                            p.getXDirAdj() + p.getWidthDirAdj(), p.getYDirAdj()});
                }
            }
        };
        stripper.setStartPage(number);
        stripper.setEndPage(number);
        stripper.getText(document);
        return rects;
    }

    /** Columns, by the full-height vertical gaps between text: null where the page has too little text. */
    private static Integer columnCount(List<double[]> blocks, double width) {
        int bins = 200;
        if (width <= 0 || blocks.size() < 25) {
            return null;
        }
        boolean[] occupied = new boolean[bins];
        boolean any = false;
        for (double[] b : blocks) {
            int start = (int) Math.max(0, Math.min(bins - 1, b[0] / width * bins));
            int end = (int) Math.max(1, Math.min(bins, Math.ceil(b[2] / width * bins)));
            for (int i = start; i < end; i++) {
                occupied[i] = true;
                any = true;
            }
        }
        if (!any) {
            return null;
        }
        int first = 0;
        while (!occupied[first]) {
            first++;
        }
        int last = bins;
        while (!occupied[last - 1]) {
            last--;
        }
        int minGap = Math.max(1, (int) (0.035 * bins));
        int gutters = 0;
        int run = 0;
        for (int i = first; i < last; i++) {
            if (occupied[i]) {
                if (run >= minGap) {
                    gutters++;
                }
                run = 0;
            } else {
                run++;
            }
        }
        return gutters + 1;
    }

    /** Fraction of the page covered by {@code rects} (x0, y0, x1, y1), on a coarse grid as complydoc does. */
    static double coverage(List<double[]> rects, double width, double height) {
        int grid = 240;
        boolean[][] mask = new boolean[grid][grid];
        double scaleX = grid / width;
        double scaleY = grid / height;
        for (double[] r : rects) {
            int col0 = Math.max(0, Math.min(grid, (int) (r[0] * scaleX)));
            int col1 = Math.max(0, Math.min(grid, (int) Math.ceil(r[2] * scaleX)));
            int row0 = Math.max(0, Math.min(grid, (int) (r[1] * scaleY)));
            int row1 = Math.max(0, Math.min(grid, (int) Math.ceil(r[3] * scaleY)));
            for (int row = row0; row < row1; row++) {
                for (int col = col0; col < col1; col++) {
                    mask[row][col] = true;
                }
            }
        }
        int on = 0;
        for (boolean[] row : mask) {
            for (boolean b : row) {
                if (b) {
                    on++;
                }
            }
        }
        return (double) on / (grid * grid);
    }

    /** Where each picture is drawn on a page, in points from its top left corner. */
    private static final class Boxes extends PDFStreamEngine {
        final List<double[]> rects = new ArrayList<>();
        private final PDRectangle crop;

        Boxes(PDRectangle crop) {
            this.crop = crop;
            addOperator(new org.apache.pdfbox.contentstream.operator.state.Concatenate(this));
            addOperator(new org.apache.pdfbox.contentstream.operator.state.Save(this));
            addOperator(new org.apache.pdfbox.contentstream.operator.state.Restore(this));
            addOperator(new org.apache.pdfbox.contentstream.operator.state.SetMatrix(this));
            addOperator(new org.apache.pdfbox.contentstream.operator.DrawObject(this));
        }

        @Override
        protected void processOperator(Operator operator, List<COSBase> operands) throws IOException {
            if ("Do".equals(operator.getName()) && !operands.isEmpty() && operands.get(0) instanceof COSName name
                    && getResources() != null) {
                PDXObject object = getResources().getXObject(name);
                if (object instanceof PDImageXObject picture) {
                    Matrix ctm = getGraphicsState().getCurrentTransformationMatrix();
                    double x0 = Double.MAX_VALUE, y0 = Double.MAX_VALUE, x1 = -Double.MAX_VALUE, y1 = -Double.MAX_VALUE;
                    for (double[] corner : new double[][] {{0, 0}, {1, 0}, {0, 1}, {1, 1}}) {
                        java.awt.geom.Point2D.Float p = ctm.transformPoint((float) corner[0], (float) corner[1]);
                        double x = p.x - crop.getLowerLeftX();
                        double y = crop.getUpperRightY() - p.y;
                        x0 = Math.min(x0, x);
                        y0 = Math.min(y0, y);
                        x1 = Math.max(x1, x);
                        y1 = Math.max(y1, y);
                    }
                    rects.add(new double[] {x0, y0, x1, y1, picture.getWidth(), picture.getHeight()});
                }
            }
            super.processOperator(operator, operands);
        }
    }

    /** A text file's text, and the note saying how it was decoded when it was not UTF-8. */
    public record TextFile(String text, String note) {}

    public static TextFile readText(Path path) throws IOException {
        Read read = text(path, "text");
        return new TextFile(read.pages().get(0), read.warnings().isEmpty() ? null : read.warnings().get(0));
    }

    /** UTF-8, or UTF-16 with its mark; failing both, Windows-1252, as Python reads a text file. */
    private static Read text(Path path, String format) throws IOException {
        byte[] data = Files.readAllBytes(path);
        if (data.length >= 2 && ((data[0] == (byte) 0xFF && data[1] == (byte) 0xFE)
                || (data[0] == (byte) 0xFE && data[1] == (byte) 0xFF))) {
            return new Read(format, List.of(new String(data, StandardCharsets.UTF_16)), false, List.of());
        }
        for (int i = 0; i < Math.min(4096, data.length); i++) {
            if (data[i] == 0) {
                throw new IOException("the file contains binary data rather than text");
            }
        }
        int start = data.length >= 3 && data[0] == (byte) 0xEF && data[1] == (byte) 0xBB && data[2] == (byte) 0xBF ? 3 : 0;
        try {
            String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data, start, data.length - start)).toString();
            return new Read(format, List.of(text), false, List.of());
        } catch (CharacterCodingException e) {
            String text = new String(data, Charset.forName("windows-1252"));
            return new Read(format, List.of(text), false, List.of("The file is not valid UTF-8, so it was read as "
                    + "Windows-1252. Some characters may be wrong."));
        }
    }
}
