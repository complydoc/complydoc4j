package io.github.complydoc4j.clean;

import io.github.complydoc4j.config.Config;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Safe copies of Office files: masked text, and the metadata taken out. An Office file is a zip of XML parts. The
 * text lives in runs, cells and shape text, and each of those is masked on its own. The metadata is a separate part
 * no reader of the document sees, which is why a copy that masks the body and keeps {@code docProps} has not done
 * the job: the author, the company and the title travel with the file.
 */
final class OfficeCleaner {

    private static final String NOTE = "Each run, cell and shape was masked on its own, so an identifier split across"
            + " two of them was not seen as one value.";
    private static final String W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String S = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    private static final String A = "http://schemas.openxmlformats.org/drawingml/2006/main";
    private static final String R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String PKG_REL = "http://schemas.openxmlformats.org/package/2006/relationships";
    private static final String THUMBNAIL = "http://schemas.openxmlformats.org/package/2006/relationships/metadata/thumbnail";
    private static final String EXTENDED_PROPERTIES = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties";
    private static final String HYPERLINK = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink";

    /** The core properties python-docx names, in the order they are checked, with the element each lives in. */
    private static final String[][] DOCX_CORE = {{"author", "creator"}, {"category", "category"}, {"comments", "description"},
        {"content_status", "contentStatus"}, {"identifier", "identifier"}, {"keywords", "keywords"},
        {"language", "language"}, {"last_modified_by", "lastModifiedBy"}, {"subject", "subject"}, {"title", "title"},
        {"version", "version"}};
    /** The core properties openpyxl names, in the order they are checked, with the element each lives in. */
    private static final String[][] XLSX_CORE = {{"creator", "creator"}, {"description", "description"},
        {"contentStatus", "contentStatus"}, {"category", "category"}, {"identifier", "identifier"},
        {"keywords", "keywords"}, {"language", "language"}, {"subject", "subject"}, {"title", "title"},
        {"version", "version"}};

    private OfficeCleaner() {}

    static CleanResult clean(Path source, Path target, String format, Config config) throws IOException {
        CleanResult result = new CleanResult(source, format);
        result.notes.add(NOTE);
        try {
            Map<String, byte[]> parts = readZip(source);
            switch (format) {
                case "docx" -> docx(parts, config, result);
                case "xlsx" -> xlsx(parts, config, result);
                default -> pptx(parts, config, result);
            }
            writeZip(parts, target);
            result.output = target;
        } catch (Exception e) {
            result.output = null;
            result.skipped = "the file could not be rewritten (" + e.getClass().getSimpleName() + ": "
                    + e.getMessage() + ")";
            Files.deleteIfExists(target);
        }
        return result;
    }

    // ---- zip ----------------------------------------------------------------------------------------------

    private static Map<String, byte[]> readZip(Path path) throws IOException {
        Map<String, byte[]> parts = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(path))) {
            for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                if (!entry.isDirectory()) {
                    parts.put(entry.getName(), in.readAllBytes());
                }
            }
        }
        return parts;
    }

    private static void writeZip(Map<String, byte[]> parts, Path target) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(target))) {
            for (Map.Entry<String, byte[]> part : parts.entrySet()) {
                out.putNextEntry(new ZipEntry(part.getKey()));
                out.write(part.getValue());
                out.closeEntry();
            }
        }
    }

    // ---- xml ----------------------------------------------------------------------------------------------

    private static Document parse(byte[] data) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setExpandEntityReferences(false);
        DocumentBuilder builder = factory.newDocumentBuilder();
        return builder.parse(new ByteArrayInputStream(data));
    }

    private static byte[] serialise(Document document) throws Exception {
        Transformer transformer = TransformerFactory.newInstance().newTransformer();
        transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
        transformer.setOutputProperty(OutputKeys.STANDALONE, "yes");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        transformer.transform(new DOMSource(document), new StreamResult(out));
        return out.toByteArray();
    }

    private static List<Element> children(Node parent, String ns, String name) {
        List<Element> out = new ArrayList<>();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && ns.equals(e.getNamespaceURI()) && name.equals(e.getLocalName())) {
                out.add(e);
            }
        }
        return out;
    }

    private static List<Element> descendants(Node parent, String ns, String name) {
        List<Element> out = new ArrayList<>();
        NodeList list = ((Element) parent).getElementsByTagNameNS(ns, name);
        for (int i = 0; i < list.getLength(); i++) {
            out.add((Element) list.item(i));
        }
        return out;
    }

    private static Element child(Node parent, String ns, String name) {
        List<Element> all = children(parent, ns, name);
        return all.isEmpty() ? null : all.get(0);
    }

    // ---- core properties ----------------------------------------------------------------------------------

    /** Blank every core property that carries a value. */
    private static void clearCore(Map<String, byte[]> parts, String[][] properties, List<String> removed)
            throws Exception {
        byte[] data = parts.get("docProps/core.xml");
        if (data == null) {
            return;
        }
        Document core = parse(data);
        boolean changed = false;
        for (String[] property : properties) {
            Element element = null;
            NodeList all = core.getDocumentElement().getChildNodes();
            for (int i = 0; i < all.getLength(); i++) {
                if (all.item(i) instanceof Element e && property[1].equals(e.getLocalName())) {
                    element = e;
                    break;
                }
            }
            if (element == null || element.getTextContent().isEmpty()) {
                continue;
            }
            element.setTextContent("");
            removed.add("docProps " + property[0]);
            changed = true;
        }
        if (changed) {
            parts.put("docProps/core.xml", serialise(core));
        }
    }

    // ---- docx ---------------------------------------------------------------------------------------------

    private static void docx(Map<String, byte[]> parts, Config config, CleanResult result) throws Exception {
        Document document = parse(parts.get("word/document.xml"));
        Element body = child(document.getDocumentElement(), W, "body");
        maskParagraphs(children(body, W, "p"), "paragraph", config, result);
        int number = 0;
        for (Element table : children(body, W, "tbl")) {
            number++;
            for (Element row : children(table, W, "tr")) {
                for (Element cell : children(row, W, "tc")) {
                    maskParagraphs(children(cell, W, "p"), "table " + number, config, result);
                }
            }
        }
        parts.put("word/document.xml", serialise(document));

        // The default header and footer of each section; a section with none takes the previous one's.
        Map<String, String> rels = relationships(parts, "word/_rels/document.xml.rels", "word/");
        Set<String> done = new LinkedHashSet<>();
        String header = null;
        String footer = null;
        for (Element section : descendants(document.getDocumentElement(), W, "sectPr")) {
            for (Element reference : children(section, W, "headerReference")) {
                if ("default".equals(reference.getAttributeNS(W, "type"))) {
                    header = rels.get(reference.getAttributeNS(R, "id"));
                }
            }
            for (Element reference : children(section, W, "footerReference")) {
                if ("default".equals(reference.getAttributeNS(W, "type"))) {
                    footer = rels.get(reference.getAttributeNS(R, "id"));
                }
            }
            for (String[] area : new String[][] {{"header", header}, {"footer", footer}}) {
                if (area[1] != null && parts.containsKey(area[1]) && done.add(area[1])) {
                    Document part = parse(parts.get(area[1]));
                    maskParagraphs(children(part.getDocumentElement(), W, "p"), area[0], config, result);
                    parts.put(area[1], serialise(part));
                }
            }
        }

        clearCore(parts, DOCX_CORE, result.metadataRemoved);
        stripWordMetadata(parts, result);
    }

    private static Map<String, String> relationships(Map<String, byte[]> parts, String name, String base)
            throws Exception {
        Map<String, String> out = new LinkedHashMap<>();
        if (!parts.containsKey(name)) {
            return out;
        }
        Document rels = parse(parts.get(name));
        for (Element rel : descendants(rels.getDocumentElement(), PKG_REL, "Relationship")) {
            String target = rel.getAttribute("Target");
            out.put(rel.getAttribute("Id"), target.startsWith("/") ? target.substring(1) : base + target);
        }
        return out;
    }

    /** Remove thumbnail and extended-properties parts, plus external hyperlink targets in Word parts. */
    private static void stripWordMetadata(Map<String, byte[]> parts, CleanResult result) throws Exception {
        byte[] data = parts.get("_rels/.rels");
        if (data != null) {
            Document rels = parse(data);
            boolean dropped = false;
            for (Element rel : descendants(rels.getDocumentElement(), PKG_REL, "Relationship")) {
                String type = rel.getAttribute("Type");
                if (THUMBNAIL.equals(type) || EXTENDED_PROPERTIES.equals(type)) {
                    String target = rel.getAttribute("Target");
                    String normalised = target.startsWith("/") ? target.substring(1) : target;
                    parts.remove(normalised);
                    rel.getParentNode().removeChild(rel);
                    String base = normalised.substring(normalised.lastIndexOf('/') + 1);
                    result.metadataRemoved.add("docProps " + base);
                    dropped = true;
                }
            }
            if (dropped) {
                parts.put("_rels/.rels", serialise(rels));
            }
        }

        int links = 0;
        for (String relsPath : new ArrayList<>(parts.keySet())) {
            if (!relsPath.startsWith("word/_rels/") || !relsPath.endsWith(".rels")) {
                continue;
            }
            Document rels = parse(parts.get(relsPath));
            Set<String> external = new LinkedHashSet<>();
            for (Element rel : descendants(rels.getDocumentElement(), PKG_REL, "Relationship")) {
                if (HYPERLINK.equals(rel.getAttribute("Type"))
                        && "External".equalsIgnoreCase(rel.getAttribute("TargetMode"))) {
                    external.add(rel.getAttribute("Id"));
                    rel.getParentNode().removeChild(rel);
                }
            }
            if (external.isEmpty()) {
                continue;
            }
            parts.put(relsPath, serialise(rels));
            String partName = "word/" + relsPath.substring("word/_rels/".length(), relsPath.length() - ".rels".length());
            if (parts.containsKey(partName)) {
                Document part = parse(parts.get(partName));
                NodeList all = part.getElementsByTagName("*");
                for (int i = 0; i < all.getLength(); i++) {
                    if (all.item(i) instanceof Element element) {
                        String rid = element.getAttributeNS(R, "id");
                        if (!rid.isEmpty() && external.contains(rid)) {
                            element.removeAttributeNS(R, "id");
                        }
                    }
                }
                parts.put(partName, serialise(part));
            }
            links += external.size();
        }
        if (links > 0) {
            result.notes.add("Removed " + links + " external hyperlink target(s).");
        }
    }

    private static void maskParagraphs(List<Element> paragraphs, String area, Config config, CleanResult result) {
        int index = 0;
        for (Element paragraph : paragraphs) {
            index++;
            for (Element run : descendants(paragraph, W, "r")) {
                String text = runText(run);
                Cleaner.Masked masked = Cleaner.mask(text, config, area + " " + index, result.changes, false);
                if (masked.replaced() > 0) {
                    setRunText(run, masked.text());
                }
                Cleaner.mergeTotals(result, masked);
            }
        }
    }

    private static String runText(Element run) {
        StringBuilder out = new StringBuilder();
        for (Node n = run.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!(n instanceof Element e) || !W.equals(e.getNamespaceURI())) {
                continue;
            }
            switch (e.getLocalName()) {
                case "t" -> out.append(e.getTextContent());
                case "tab", "ptab" -> out.append('\t');
                case "br", "cr" -> {
                    String type = e.getAttributeNS(W, "type");
                    if (type.isEmpty() || type.equals("textWrapping")) {
                        out.append('\n');
                    }
                }
                case "noBreakHyphen" -> out.append('-');
                default -> { }
            }
        }
        return out.toString();
    }

    private static void setRunText(Element run, String text) {
        List<Node> remove = new ArrayList<>();
        for (Node n = run.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e && W.equals(e.getNamespaceURI()) && !e.getLocalName().equals("rPr")) {
                remove.add(n);
            }
        }
        remove.forEach(run::removeChild);
        Document owner = run.getOwnerDocument();
        StringBuilder pending = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\t' || c == '\n' || c == '\r') {
                flush(run, owner, pending);
                run.appendChild(owner.createElementNS(W, "w:" + (c == '\t' ? "tab" : "br")));
            } else {
                pending.append(c);
            }
        }
        flush(run, owner, pending);
    }

    private static void flush(Element run, Document owner, StringBuilder pending) {
        if (pending.length() == 0) {
            return;
        }
        Element t = owner.createElementNS(W, "w:t");
        t.setTextContent(pending.toString());
        t.setAttributeNS("http://www.w3.org/XML/1998/namespace", "xml:space", "preserve");
        run.appendChild(t);
        pending.setLength(0);
    }

    // ---- xlsx ---------------------------------------------------------------------------------------------

    private static void xlsx(Map<String, byte[]> parts, Config config, CleanResult result) throws Exception {
        List<String> shared = new ArrayList<>();
        if (parts.containsKey("xl/sharedStrings.xml")) {
            Document strings = parse(parts.get("xl/sharedStrings.xml"));
            for (Element si : children(strings.getDocumentElement(), S, "si")) {
                StringBuilder text = new StringBuilder();
                for (Element t : descendants(si, S, "t")) {
                    if (!"rPh".equals(t.getParentNode().getLocalName())) {
                        text.append(t.getTextContent());
                    }
                }
                shared.add(text.toString());
            }
        }
        Document workbook = parse(parts.get("xl/workbook.xml"));
        Map<String, String> rels = relationships(parts, "xl/_rels/workbook.xml.rels", "xl/");
        Element sheets = child(workbook.getDocumentElement(), S, "sheets");
        for (Element sheet : children(sheets, S, "sheet")) {
            String part = rels.get(sheet.getAttributeNS(R, "id"));
            if (part == null || !parts.containsKey(part) || !part.contains("worksheets/")) {
                continue;
            }
            String title = sheet.getAttribute("name");
            Document worksheet = parse(parts.get(part));
            boolean changed = false;
            for (Element cell : descendants(worksheet.getDocumentElement(), S, "c")) {
                String type = cell.getAttribute("t");
                Element formula = child(cell, S, "f");
                Element value = child(cell, S, "v");
                String text;
                if (formula != null) {
                    text = "=" + formula.getTextContent();
                } else if (type.equals("s") && value != null) {
                    text = shared.get(Integer.parseInt(value.getTextContent().strip()));
                } else if (type.equals("inlineStr")) {
                    Element inline = child(cell, S, "is");
                    StringBuilder joined = new StringBuilder();
                    if (inline != null) {
                        for (Element t : descendants(inline, S, "t")) {
                            joined.append(t.getTextContent());
                        }
                    }
                    text = joined.toString();
                } else if (type.equals("str") && value != null) {
                    text = value.getTextContent();
                } else {
                    continue;
                }
                Cleaner.Masked masked = Cleaner.mask(text, config, title + "!" + cell.getAttribute("r"),
                        result.changes, false);
                if (masked.replaced() > 0) {
                    changed = true;
                    if (formula != null) {
                        formula.setTextContent(masked.text().substring(1));
                    } else {
                        setCellString(cell, masked.text());
                    }
                }
                Cleaner.mergeTotals(result, masked);
            }
            if (changed) {
                parts.put(part, serialise(worksheet));
            }
        }
        clearCore(parts, XLSX_CORE, result.metadataRemoved);
    }

    /** The cell now holds its text in line, so the shared string it used to point at is left alone. */
    private static void setCellString(Element cell, String text) {
        Document owner = cell.getOwnerDocument();
        for (Element old : new ArrayList<>(children(cell, S, "v"))) {
            cell.removeChild(old);
        }
        for (Element old : new ArrayList<>(children(cell, S, "is"))) {
            cell.removeChild(old);
        }
        if (cell.getAttribute("t").equals("str")) {
            Element v = owner.createElementNS(S, cell.getPrefix() == null ? "v" : cell.getPrefix() + ":v");
            v.setTextContent(text);
            cell.appendChild(v);
            return;
        }
        cell.setAttribute("t", "inlineStr");
        String prefix = cell.getPrefix() == null ? "" : cell.getPrefix() + ":";
        Element inline = owner.createElementNS(S, prefix + "is");
        Element t = owner.createElementNS(S, prefix + "t");
        t.setTextContent(text);
        t.setAttributeNS("http://www.w3.org/XML/1998/namespace", "xml:space", "preserve");
        inline.appendChild(t);
        cell.appendChild(inline);
    }

    // ---- pptx ---------------------------------------------------------------------------------------------

    private static void pptx(Map<String, byte[]> parts, Config config, CleanResult result) throws Exception {
        for (Map.Entry<String, byte[]> part : new ArrayList<>(parts.entrySet())) {
            String name = part.getKey();
            int slash = name.lastIndexOf('/');
            String folder = slash < 0 ? "" : name.substring(0, slash);
            if (!(folder.startsWith("ppt/slides") || folder.startsWith("ppt/notesSlides")) || !name.endsWith(".xml")) {
                continue;
            }
            Document slide = parse(part.getValue());
            boolean changed = false;
            String place = name.substring(slash + 1, name.length() - ".xml".length());
            for (Element t : descendants(slide.getDocumentElement(), A, "t")) {
                if (t.getTextContent().isEmpty()) {
                    continue;
                }
                Cleaner.Masked masked = Cleaner.mask(t.getTextContent(), config, place, result.changes, false);
                if (masked.replaced() > 0) {
                    t.setTextContent(masked.text());
                    changed = true;
                }
                Cleaner.mergeTotals(result, masked);
            }
            if (changed) {
                parts.put(name, serialise(slide));
            }
        }
        List<String> dropped = new ArrayList<>();
        for (String name : new ArrayList<>(parts.keySet())) {
            String base = name.substring(name.lastIndexOf('/') + 1);
            if (name.equals("docProps/core.xml") || name.equals("docProps/app.xml")
                    || base.toLowerCase(java.util.Locale.ROOT).contains("thumbnail")) {
                dropped.add("docProps " + base);
                parts.remove(name);
            }
        }
        if (!dropped.isEmpty()) {
            dropRelationships(parts);
            result.metadataRemoved.addAll(dropped);
        }
    }

    /** Remove package relationships pointing at parts that are no longer there. */
    private static void dropRelationships(Map<String, byte[]> parts) throws Exception {
        byte[] data = parts.get("_rels/.rels");
        if (data == null) {
            return;
        }
        Document rels = parse(data);
        for (Element rel : descendants(rels.getDocumentElement(), PKG_REL, "Relationship")) {
            String target = rel.getAttribute("Target");
            target = target.startsWith("/") ? target.substring(1) : target;
            if (!target.isEmpty() && !parts.containsKey(target)) {
                rel.getParentNode().removeChild(rel);
            }
        }
        parts.put("_rels/.rels", serialise(rels));
    }
}
