package io.github.complydoc4j.clean;

import io.github.complydoc4j.Governance;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * An exportable compliance certificate for a run of {@link Cleaner}: the SHA-256 of each source and cleaned file,
 * category counts, the metadata removed, and whether the run was offline. Original sensitive values are never written.
 */
public final class Certificate {

    private Certificate() {}

    /** The certificate as a structure, in the key order the Python package writes. */
    public static Map<String, Object> build(List<CleanResult> results, String mode, boolean offlineGuarded,
            String version) {
        List<Object> documents = new ArrayList<>();
        int masked = 0, confirmed = 0, written = 0, skipped = 0;
        for (CleanResult result : results) {
            if (result.written()) {
                written++;
            } else {
                skipped++;
            }
            masked += result.masked;
            confirmed += result.maskedConfirmed;
            Map<String, Integer> categories = new TreeMap<>();
            result.changes.forEach(c -> categories.merge(c.category(), 1, Integer::sum));
            Map<String, Object> document = new LinkedHashMap<>();
            document.put("source_name", result.source.getFileName().toString());
            document.put("source_sha256", Files.isRegularFile(result.source) ? sha256(result.source) : null);
            document.put("output_name", result.output == null ? null : result.output.getFileName().toString());
            document.put("output_sha256",
                    result.output != null && Files.isRegularFile(result.output) ? sha256(result.output) : null);
            document.put("format", result.format);
            document.put("written", result.written());
            document.put("skipped", result.skipped);
            document.put("masked", result.masked);
            document.put("masked_confirmed", result.maskedConfirmed);
            document.put("categories", categories);
            document.put("metadata_removed", List.copyOf(result.metadataRemoved));
            document.put("unscanned_categories", new TreeMap<>(result.unscannedCategories));
            document.put("notes", List.copyOf(result.notes));
            documents.add(document);
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("documents_total", results.size());
        summary.put("documents_written", written);
        summary.put("documents_skipped", skipped);
        summary.put("identifiers_masked", masked);
        summary.put("identifiers_confirmed", confirmed);
        Map<String, Object> certificate = new LinkedHashMap<>();
        certificate.put("schema_version", 1);
        certificate.put("generated_at_utc", OffsetDateTime.now(ZoneOffset.UTC).toString());
        certificate.put("complydoc_version", version);
        certificate.put("mode", mode);
        certificate.put("offline_guarded", offlineGuarded);
        certificate.put("summary", summary);
        certificate.put("documents", documents);
        return certificate;
    }

    /** Writes the certificate to {@code path}: HTML for {@code .html} and {@code .htm}, JSON otherwise. */
    public static Path write(List<CleanResult> results, Path path, String mode, boolean offlineGuarded,
            String version) throws IOException {
        Path parent = path.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Map<String, Object> certificate = build(results, mode, offlineGuarded, version);
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        String text = name.endsWith(".html") || name.endsWith(".htm") ? html(certificate)
                : Governance.pretty(certificate, 2) + "\n";
        Files.writeString(path, text, StandardCharsets.UTF_8);
        return path;
    }

    @SuppressWarnings("unchecked")
    private static String html(Map<String, Object> certificate) {
        StringBuilder rows = new StringBuilder();
        for (Object item : (List<Object>) certificate.get("documents")) {
            Map<String, Object> doc = (Map<String, Object>) item;
            StringBuilder categories = new StringBuilder();
            ((Map<String, Object>) doc.get("categories")).forEach((k, v) -> categories
                    .append(categories.length() > 0 ? ", " : "").append(k).append(": ").append(v));
            String meta = String.join(", ", (List<String>) doc.get("metadata_removed"));
            String status = Boolean.TRUE.equals(doc.get("written")) ? "Cleaned" : "Skipped (" + doc.get("skipped") + ")";
            rows.append("<tr>").append(cell(doc.get("source_name"))).append(cell(status)).append("<td>")
                    .append(doc.get("masked")).append("</td>")
                    .append(cell(categories.length() == 0 ? "—" : categories.toString()))
                    .append(cell(meta.isEmpty() ? "—" : meta)).append("<td><code>")
                    .append(escape(prefix(doc.get("source_sha256")))).append("</code> &rarr; <code>")
                    .append(escape(prefix(doc.get("output_sha256")))).append("</code></td></tr>");
        }
        Map<String, Object> summary = (Map<String, Object>) certificate.get("summary");
        return "<!doctype html>\n<html lang=\"en\"><head><meta charset=\"utf-8\">"
                + "<title>ComplyDoc Sanitization Certificate</title><style>"
                + "body{font-family:system-ui,-apple-system,sans-serif;max-width:960px;margin:2rem auto;"
                + "padding:0 1rem;color:#111;line-height:1.5}h1{font-size:1.5rem;margin-bottom:.25rem}"
                + ".meta{color:#555;font-size:.9rem;margin-bottom:1.5rem}"
                + ".cards{display:flex;gap:1rem;flex-wrap:wrap;margin-bottom:1.5rem}"
                + ".card{border:1px solid #ddd;border-radius:6px;padding:.75rem 1rem;min-width:140px}"
                + ".card b{display:block;font-size:1.25rem}table{width:100%;border-collapse:collapse;font-size:.875rem}"
                + "th,td{border-bottom:1px solid #e5e5e5;padding:.5rem .6rem;text-align:left}"
                + "th{background:#f7f7f7}code{font-size:.8rem}@media print{body{margin:0;max-width:none}}"
                + "</style></head><body><h1>ComplyDoc Sanitization Certificate</h1>"
                + "<div class='meta'>Generated: " + escape(String.valueOf(certificate.get("generated_at_utc")))
                + " &middot; complydoc " + escape(String.valueOf(certificate.get("complydoc_version")))
                + " &middot; Mode: " + escape(String.valueOf(certificate.get("mode"))) + " &middot; Offline guard: "
                + (Boolean.TRUE.equals(certificate.get("offline_guarded")) ? "active" : "off") + "</div>"
                + "<div class='cards'><div class='card'>Documents cleaned<b>" + summary.get("documents_written") + "/"
                + summary.get("documents_total") + "</b></div><div class='card'>Identifiers masked<b>"
                + summary.get("identifiers_masked") + "</b></div><div class='card'>Checksum-confirmed<b>"
                + summary.get("identifiers_confirmed") + "</b></div></div><table><thead><tr>"
                + "<th>Document</th><th>Status</th><th>Masked</th><th>Categories</th><th>Metadata removed</th>"
                + "<th>SHA-256 (source &rarr; output)</th></tr></thead><tbody>" + rows + "</tbody></table></body></html>\n";
    }

    private static String cell(Object value) {
        return "<td>" + escape(String.valueOf(value)) + "</td>";
    }

    private static String prefix(Object hash) {
        String text = hash == null ? "—" : hash.toString();
        return text.substring(0, Math.min(16, text.length()));
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
                .replace("'", "&#x27;");
    }

    private static String sha256(Path file) {
        try {
            StringBuilder hex = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (IOException | java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
