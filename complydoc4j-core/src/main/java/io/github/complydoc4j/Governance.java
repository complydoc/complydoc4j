package io.github.complydoc4j;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.yaml.snakeyaml.Yaml;

/**
 * Team governance for {@link Gateway}: a managed policy and an audit log, as in the Python package. Configured
 * with the environment variables {@code COMPLYDOC_MANAGED_POLICY} and {@code COMPLYDOC_AUDIT_LOG}, or passed
 * to {@link Gateway#managedPolicy(ManagedPolicy)} and {@link Gateway#auditLog(Path)}, so an organisation can
 * enforce blocking rules and keep a JSONL trail of every document read or filtered, with no sensitive value or
 * document text in it.
 */
public final class Governance {

    private Governance() {}

    /** Organisation-level blocking rules applied by a gateway even when it is not {@code blocking()}. */
    public record ManagedPolicy(boolean blockOnInstruction, boolean blockOnSensitive, boolean blockOnUnread,
            List<String> blockLabels) {

        public ManagedPolicy {
            blockLabels = List.copyOf(blockLabels);
        }

        /** Why a result is blocked, as the audit log says it, or null. */
        public String blockReason(Gateway.Result result) {
            if (blockOnInstruction && result.instruction()) {
                return "managed_policy:instruction";
            }
            if (blockOnUnread && result.verdict() == Gateway.Verdict.UNREAD) {
                return "managed_policy:unread";
            }
            if (blockOnSensitive && !result.sensitive().isEmpty()) {
                return "managed_policy:sensitive(" + String.join(",", result.sensitive()) + ")";
            }
            if (!blockLabels.isEmpty()) {
                Set<String> wanted = new java.util.HashSet<>();
                blockLabels.forEach(l -> wanted.add(l.toLowerCase(Locale.ROOT)));
                List<String> hit = new ArrayList<>(result.identifiers().keySet().stream()
                        .filter(l -> wanted.contains(l.toLowerCase(Locale.ROOT))).toList());
                java.util.Collections.sort(hit);
                if (!hit.isEmpty()) {
                    return "managed_policy:label(" + String.join(",", hit) + ")";
                }
            }
            return null;
        }

        /** The policy in the YAML file at {@code path}. */
        public static ManagedPolicy load(Path path) {
            Object data;
            try {
                data = new Yaml().load(Files.readString(path, StandardCharsets.UTF_8));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            if (data == null) {
                data = Map.of();
            }
            if (!(data instanceof Map<?, ?> map)) {
                throw new IllegalArgumentException("managed policy in " + path + " must be a YAML mapping");
            }
            Object labels = map.get("block_labels");
            List<String> names = new ArrayList<>();
            if (labels instanceof String one) {
                names.add(one);
            } else if (labels instanceof Iterable<?> many) {
                many.forEach(l -> names.add(String.valueOf(l)));
            }
            return new ManagedPolicy(flag(map.get("block_on_instruction")), flag(map.get("block_on_sensitive")),
                    flag(map.get("block_on_unread")), names);
        }

        /** The policy named by {@code COMPLYDOC_MANAGED_POLICY}, or null when it is not set. */
        public static ManagedPolicy fromEnvironment() {
            String raw = System.getenv("COMPLYDOC_MANAGED_POLICY");
            return raw == null || raw.isBlank() ? null : load(expand(raw));
        }

        private static boolean flag(Object value) {
            return value != null && !Boolean.FALSE.equals(value) && !Integer.valueOf(0).equals(value)
                    && !"".equals(value);
        }
    }

    /** An append-only JSONL trail of gateway reads and filters, without any identifier value or document text. */
    public static final class AuditLog {

        private final Path path;

        public AuditLog(Path path) {
            this.path = path;
        }

        /** The log named by {@code COMPLYDOC_AUDIT_LOG}, or one that writes nothing. */
        public static AuditLog fromEnvironment() {
            String raw = System.getenv("COMPLYDOC_AUDIT_LOG");
            return new AuditLog(raw == null || raw.isBlank() ? null : expand(raw));
        }

        public Path path() {
            return path;
        }

        synchronized void record(String action, Gateway.Result result, boolean blocked,
                String blockReason) {
            if (path == null) {
                return;
            }
            String sha = null;
            if (result.source() != null) {
                Path source = Path.of(result.source());
                if (Files.isRegularFile(source)) {
                    sha = sha256(source);
                }
            }
            Map<String, Object> entry = new TreeMap<>();
            entry.put("timestamp", OffsetDateTime.now(ZoneOffset.UTC).toString());
            entry.put("user", System.getProperty("user.name"));
            entry.put("host", host());
            entry.put("action", action);
            entry.put("source", result.source());
            entry.put("source_sha256", sha);
            entry.put("verdict", result.verdict().code());
            entry.put("blocked", blocked);
            entry.put("block_reason", blockReason);
            entry.put("masked", result.masked());
            entry.put("removed", result.removed());
            entry.put("instruction", result.instruction());
            entry.put("identifiers", new TreeMap<>(result.identifiers()));
            entry.put("sensitive", result.sensitive());
            entry.put("engine", "complydoc");
            try {
                appendPrivateLine(path, json(entry) + "\n");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    static void appendPrivateLine(Path path, String line) throws IOException {
        Path parent = path.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        var options = java.util.EnumSet.of(
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND,
                StandardOpenOption.WRITE);
        java.nio.ByteBuffer bytes = java.nio.ByteBuffer.wrap(line.getBytes(StandardCharsets.UTF_8));
        try (java.nio.channels.SeekableByteChannel channel = openPrivateChannel(path, options)) {
            while (bytes.hasRemaining()) {
                channel.write(bytes);
            }
        }
    }

    private static java.nio.channels.SeekableByteChannel openPrivateChannel(
            Path path, java.util.Set<StandardOpenOption> options) throws IOException {
        try {
            var attr = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"));
            return Files.newByteChannel(path, options, attr);
        } catch (UnsupportedOperationException ignored) {
            return Files.newByteChannel(path, options);
        }
    }

    private static Path expand(String raw) {
        return raw.startsWith("~/") ? Path.of(System.getProperty("user.home"), raw.substring(2)) : Path.of(raw);
    }

    private static String host() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (IOException e) {
            return "localhost";
        }
    }

    static String sha256(Path file) {
        try (java.io.InputStream in = Files.newInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                md.update(buf, 0, n);
            }
            return java.util.HexFormat.of().formatHex(md.digest());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** JSON as Python's {@code json.dumps(..., sort_keys=True)} writes it: ASCII only, ", " and ": ". */
    static String json(Object value) {
        StringBuilder out = new StringBuilder();
        write(out, value, -1, 0, true);
        return out.toString();
    }

    /** JSON as Python's {@code json.dumps(value, indent=indent)} writes it, keys in the order given. */
    public static String pretty(Object value, int indent) {
        StringBuilder out = new StringBuilder();
        write(out, value, indent, 0, false);
        return out.toString();
    }

    private static void newline(StringBuilder out, int indent, int level) {
        if (indent >= 0) {
            out.append('\n').append(" ".repeat(indent * level));
        }
    }

    private static void write(StringBuilder out, Object value, int indent, int level, boolean sort) {
        if (value == null) {
            out.append("null");
        } else if (value instanceof Map<?, ?> raw) {
            Map<?, ?> map = sort ? new TreeMap<>(raw) : raw;
            if (map.isEmpty()) {
                out.append("{}");
                return;
            }
            out.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                out.append(first ? "" : indent >= 0 ? "," : ", ");
                first = false;
                newline(out, indent, level + 1);
                write(out, String.valueOf(e.getKey()), indent, level + 1, sort);
                out.append(": ");
                write(out, e.getValue(), indent, level + 1, sort);
            }
            newline(out, indent, level);
            out.append('}');
        } else if (value instanceof Iterable<?> items) {
            if (!items.iterator().hasNext()) {
                out.append("[]");
                return;
            }
            out.append('[');
            boolean first = true;
            for (Object item : items) {
                out.append(first ? "" : indent >= 0 ? "," : ", ");
                first = false;
                newline(out, indent, level + 1);
                write(out, item, indent, level + 1, sort);
            }
            newline(out, indent, level);
            out.append(']');
        } else if (value instanceof Boolean || value instanceof Number) {
            out.append(value);
        } else {
            out.append('"');
            String text = value.toString();
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                switch (c) {
                    case '"' -> out.append("\\\"");
                    case '\\' -> out.append("\\\\");
                    case '\n' -> out.append("\\n");
                    case '\r' -> out.append("\\r");
                    case '\t' -> out.append("\\t");
                    case '\b' -> out.append("\\b");
                    case '\f' -> out.append("\\f");
                    default -> {
                        if (c < 0x20 || c > 0x7f) {
                            out.append(String.format("\\u%04x", (int) c));
                        } else {
                            out.append(c);
                        }
                    }
                }
            }
            out.append('"');
        }
    }
}
