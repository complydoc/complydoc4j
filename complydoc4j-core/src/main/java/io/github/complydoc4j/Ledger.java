package io.github.complydoc4j;

import io.github.complydoc4j.config.Config;
import io.github.complydoc4j.sensitive.Fingerprints;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Where a value went: every document, pipeline stage and host a given identifier reached, and for a vector store
 * the IDs of the items holding it, to delete for an erasure request.
 *
 * <p>Reports do not hold the values they found, only each one's fingerprint: a hash of its category and its
 * characters. To ask where a value went, the value is hashed the same way and the reports are searched for the hash.
 * So the question can be asked of a pile of reports that never held the value, and the value asked about is not
 * written anywhere. A fingerprint is not a secret: a value with few possibilities can be recovered from one by
 * trying them all.
 */
public final class Ledger {

    private static final List<String> STORE_KEYS = List.of("collection_name", "index_name", "table_name", "namespace",
            "persist_directory");
    private static final List<String> LLAMA_INDEX_ADDS = List.of("add", "async_add");

    private Ledger() {}

    /** Everywhere a value was found, newest run first, as the same map complydoc's {@code Trail.to_dict} gives. */
    public static Map<String, Object> findValue(String value, Config config, Path... sources) throws IOException {
        Set<String> wanted = candidateFingerprints(value, config);
        List<Path> reports = findReports(sources);
        List<Map<String, Object>> runs = new ArrayList<>();
        Object label = null;
        Object masked = null;
        Set<String> matched = new TreeSet<>();
        for (Path report : reports) {
            Map<String, Object> found;
            try {
                Object data = load(report);
                found = data instanceof Map<?, ?> m ? inReport(cast(m), name(report, reports, sources), wanted) : null;
            } catch (RuntimeException e) {
                // A report this cannot make sense of is passed over: one of them must not hide the value in the others.
                continue;
            }
            if (found == null) {
                continue;
            }
            runs.add(cast(found.get("sighting")));
            Map<String, Object> described = cast(found.get("described"));
            label = label != null ? label : described.get("label");
            masked = masked != null ? masked : described.get("masked");
            matched.add(String.valueOf(described.get("fingerprint")));
        }
        runs.sort(Comparator.comparing((Map<String, Object> r) -> (String) r.get("started_at")).reversed());
        Map<String, Object> trail = new LinkedHashMap<>();
        trail.put("label", label);
        trail.put("masked", masked);
        trail.put("fingerprints", new ArrayList<>(matched));
        trail.put("runs", runs);
        trail.put("reports_searched", reports.size());
        trail.put("found", !runs.isEmpty());
        return trail;
    }

    /** What {@code value} would be called as each kind of identifier, or itself if it is a fingerprint. */
    static Set<String> candidateFingerprints(String value, Config config) {
        String stripped = value.strip();
        if (stripped.startsWith("id-") && stripped.length() == 19) {
            return Set.of(stripped);
        }
        Set<String> out = new LinkedHashSet<>();
        config.sensitive().categories().keySet().forEach(category ->
                out.add(Fingerprints.identifier(category, stripped)));
        return out;
    }

    // ---- reading reports ----------------------------------------------------------------------------------

    private static Object load(Path path) {
        try {
            LoaderOptions options = new LoaderOptions();
            options.setCodePointLimit(1024 * 1024 * 1024);
            return new Yaml(new SafeConstructor(options)).load(Files.readString(path, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Every audit report in {@code sources}, each a report file or a folder searched below, newest first. */
    private static List<Path> findReports(Path... sources) throws IOException {
        List<Path> given = sources.length == 0 ? List.of(Path.of(".complydoc")) : List.of(sources);
        Map<Path, Path> found = new LinkedHashMap<>();
        for (Path source : given) {
            Path root = source.toAbsolutePath().normalize();
            List<Path> candidates = new ArrayList<>();
            if (Files.isRegularFile(root)) {
                candidates.add(root);
            } else if (Files.isDirectory(root)) {
                try (Stream<Path> walk = Files.walk(root)) {
                    walk.filter(p -> p.getFileName().toString().endsWith(".json") && Files.isRegularFile(p))
                            .filter(p -> {
                                // A report's `.parts` folder holds what is kept out of it, never a report.
                                Path relative = root.relativize(p);
                                for (int i = 0; i < relative.getNameCount() - 1; i++) {
                                    if (relative.getName(i).toString().endsWith(".parts")) {
                                        return false;
                                    }
                                }
                                return true;
                            }).sorted().forEach(candidates::add);
                }
            }
            for (Path path : candidates) {
                if (!found.containsKey(path) && isReport(path)) {
                    found.put(path, root);
                }
            }
        }
        List<Path> out = new ArrayList<>(found.keySet());
        out.sort(Comparator.comparingLong((Path p) -> p.toFile().lastModified()).reversed());
        return out;
    }

    /** Only an audit report has a {@code run} with a schema version and a list of documents. */
    private static boolean isReport(Path path) {
        try {
            Object data = load(path);
            return data instanceof Map<?, ?> m && m.get("run") instanceof Map<?, ?> run && run.containsKey("schema_version")
                    && m.get("documents") instanceof List<?>;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String name(Path report, List<Path> reports, Path... sources) {
        List<Path> given = sources.length == 0 ? List.of(Path.of(".complydoc")) : List.of(sources);
        for (Path source : given) {
            Path root = source.toAbsolutePath().normalize();
            Path base = Files.isRegularFile(root) ? root.getParent() : root;
            if (report.startsWith(base)) {
                return base.relativize(report).toString().replace('\\', '/');
            }
        }
        return report.getFileName().toString();
    }

    // ---- one report ---------------------------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private static <T> T cast(Object o) {
        return (T) o;
    }

    private static List<Object> list(Object o) {
        return o instanceof List<?> l ? cast(l) : List.of();
    }

    private static Map<String, Object> map(Object o) {
        return o instanceof Map<?, ?> m ? cast(m) : Map.of();
    }

    private static Map<String, Object> inReport(Map<String, Object> data, String name, Set<String> wanted) {
        List<Object> documents = new ArrayList<>();
        Map<String, Object> described = null;
        for (Object d : list(data.get("documents"))) {
            Map<String, Object> document = map(d);
            List<Map<String, Object>> matches = new ArrayList<>();
            for (Object m : list(map(document.get("sensitive")).get("matches"))) {
                if (wanted.contains(map(m).get("fingerprint"))) {
                    matches.add(map(m));
                }
            }
            if (!matches.isEmpty()) {
                described = described != null ? described : matches.get(0);
                TreeSet<Integer> pages = new TreeSet<>();
                matches.forEach(m -> {
                    if (m.get("page") != null) {
                        pages.add(((Number) m.get("page")).intValue());
                    }
                });
                Map<String, Object> sighting = new LinkedHashMap<>();
                sighting.put("path", String.valueOf(document.get("relative_path") == null ? "" : document.get("relative_path")));
                sighting.put("pages", new ArrayList<>(pages));
                sighting.put("occurrences", matches.size());
                documents.add(sighting);
            }
        }
        Map<String, Object> trace = map(data.get("trace"));
        boolean pipeline = !trace.isEmpty() && !"audit".equals(trace.get("kind"));
        List<Map<String, Object>> steps = pipeline ? stepSightings(trace, wanted) : List.of();
        List<Map<String, Object>> holding = steps.stream().filter(s -> ((Number) s.get("occurrences")).intValue() > 0)
                .toList();
        if (documents.isEmpty() && holding.isEmpty()) {
            return null;
        }
        if (described == null) {
            outer:
            for (Object stage : list(trace.get("stages"))) {
                for (Object identifier : list(map(stage).get("identifiers"))) {
                    if (wanted.contains(map(identifier).get("fingerprint"))) {
                        described = map(identifier);
                        break outer;
                    }
                }
            }
        }
        Map<String, Object> run = map(data.get("run"));
        Object traceName = pipeline ? trace.get("name") : null;
        String target = run.get("target") == null ? "" : Path.of(String.valueOf(run.get("target"))).getFileName() == null
                ? "" : Path.of(String.valueOf(run.get("target"))).getFileName().toString();
        Map<String, Object> sighting = new LinkedHashMap<>();
        sighting.put("report", name);
        sighting.put("name", truthy(traceName) ? String.valueOf(traceName) : !target.isEmpty() ? target : name);
        sighting.put("kind", pipeline ? "pipeline" : "audit");
        sighting.put("started_at", String.valueOf(run.get("started_at") == null ? "" : run.get("started_at")));
        Object commit = map(run.get("context")).get("commit");
        sighting.put("commit", truthy(commit) ? commit : null);
        sighting.put("documents", documents);
        sighting.put("steps", new ArrayList<>(steps));
        sighting.put("reached", holding.isEmpty() ? null : holding.get(holding.size() - 1).get("step"));
        Set<String> hosts = new LinkedHashSet<>();
        holding.forEach(s -> list(s.get("hosts")).forEach(h -> hosts.add(String.valueOf(h))));
        sighting.put("sent_to", new ArrayList<>(hosts));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sighting", sighting);
        out.put("described", described);
        return out;
    }

    private static boolean truthy(Object o) {
        return o != null && !(o instanceof String s && s.isEmpty());
    }

    private static List<Map<String, Object>> stepSightings(Map<String, Object> trace, Set<String> wanted) {
        List<Map<String, Object>> steps = new ArrayList<>();
        List<Object> last = null;
        for (Object s : list(trace.get("stages"))) {
            Map<String, Object> stage = map(s);
            if (stage.get("parent") != null) {
                continue;
            }
            List<Map<String, Object>> found = new ArrayList<>();
            for (Object i : list(stage.get("identifiers"))) {
                if (wanted.contains(map(i).get("fingerprint"))) {
                    found.add(map(i));
                }
            }
            int held = 0;
            for (Map<String, Object> identifier : found) {
                Object occurrences = identifier.get("occurrences");
                held += occurrences instanceof Number n && n.intValue() != 0 ? n.intValue() : 1;
            }
            List<Object> hosts = new ArrayList<>(list(stage.get("hosts")));
            List<Object> stored = stored(stage, found);
            List<Object> ids = cast(stored.get(0));
            int withheld = (Integer) stored.get(1);
            Map<String, Object> parameters = map(stage.get("parameters"));
            String store = null;
            if ("store".equals(stage.get("kind"))) {
                for (String key : STORE_KEYS) {
                    if (truthy(parameters.get(key))) {
                        store = String.valueOf(parameters.get(key));
                        break;
                    }
                }
            }
            List<Object> same = new ArrayList<>(java.util.Arrays.asList(stage.get("kind"), stage.get("component"),
                    stage.get("method"), store));
            if (!steps.isEmpty() && same.equals(last)) {
                Map<String, Object> before = steps.get(steps.size() - 1);
                Set<Object> merged = new LinkedHashSet<>(list(before.get("ids")));
                merged.addAll(ids);
                List<Object> mergedIds = new ArrayList<>(merged);
                Set<Object> mergedHosts = new LinkedHashSet<>(list(before.get("hosts")));
                mergedHosts.addAll(hosts);
                before.put("calls", (Integer) before.get("calls") + 1);
                before.put("occurrences", (Integer) before.get("occurrences") + held);
                before.put("hosts", new ArrayList<>(mergedHosts));
                before.put("ids", mergedIds);
                before.put("withheld", (Integer) before.get("withheld") + withheld);
                before.put("delete", deleteCall(stage, mergedIds));
            } else {
                Map<String, Object> step = new LinkedHashMap<>();
                step.put("step", steps.size() + 1);
                step.put("kind", String.valueOf(stage.get("kind") == null ? "" : stage.get("kind")));
                step.put("component", String.valueOf(stage.get("component") == null ? "" : stage.get("component")));
                step.put("calls", 1);
                step.put("occurrences", held);
                step.put("hosts", hosts);
                step.put("ids", ids);
                step.put("withheld", withheld);
                step.put("store", store);
                step.put("delete", deleteCall(stage, ids));
                steps.add(step);
            }
            last = same;
        }
        return steps;
    }

    /** The IDs of the stored items holding the value, and how many more were withheld. */
    private static List<Object> stored(Map<String, Object> stage, List<Map<String, Object>> found) {
        List<String> ids = new ArrayList<>();
        for (Object id : list(stage.get("ids"))) {
            ids.add(String.valueOf(id));
        }
        TreeSet<Integer> positions = new TreeSet<>();
        for (Map<String, Object> identifier : found) {
            for (Object p : list(identifier.get("items"))) {
                int position = ((Number) p).intValue();
                if (position >= 0 && position < ids.size()) {
                    positions.add(position);
                }
            }
        }
        List<Object> named = new ArrayList<>();
        for (int p : positions) {
            if (!ids.get(p).isEmpty()) {
                named.add(ids.get(p));
            }
        }
        List<Object> unique = new ArrayList<>(new LinkedHashSet<>(named));
        return List.of(unique, positions.size() - named.size());
    }

    /** The call that removes these items from the store, as the store's framework writes it. */
    private static String deleteCall(Map<String, Object> stage, List<Object> ids) {
        if (!"store".equals(stage.get("kind")) || ids.isEmpty()) {
            return null;
        }
        List<String> quoted = ids.stream().map(i -> "'" + i + "'").toList();
        String list = "[" + String.join(", ", quoted) + "]";
        if (LLAMA_INDEX_ADDS.contains(stage.get("method"))) {
            return "vector_store.delete_nodes(node_ids=" + list + ")";
        }
        return "vector_store.delete(ids=" + list + ")";
    }

}
