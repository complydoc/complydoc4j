package io.github.complydoc4j.onnx;

import ai.onnxruntime.OrtException;
import io.github.complydoc4j.config.CategoryConfig;
import io.github.complydoc4j.sensitive.Detectors;
import io.github.complydoc4j.sensitive.EntityFilters;
import io.github.complydoc4j.text.Py;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The {@code token_classifier} detector of {@code sensitive.yaml}, reading with Veil 1 Mini: the categories that name
 * it ({@code person_name}, {@code organisation_name}) take the entities of their {@code entity_labels}, after the
 * filters their {@code model:} turns on. A page is read once whichever category asks.
 */
public final class NameDetector implements Detectors.Detector {

    public static final String ID = "token_classifier";
    private static final int REMEMBERED_PAGES = 512;

    private final VeilMini model;
    private final Map<String, List<VeilMini.Entity>> pages = Collections.synchronizedMap(
            new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, List<VeilMini.Entity>> eldest) {
                    return size() > REMEMBERED_PAGES;
                }
            });

    public NameDetector(VeilMini model) {
        this.model = model;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public List<Detectors.Finding> find(String text, Detectors.Context context) {
        CategoryConfig.ModelSpec spec = context.category().model();
        if (spec == null) {
            throw new Detectors.Unavailable(
                    "category '" + context.categoryId() + "' uses the token classifier but names no model");
        }
        if (!VeilMini.NAME.equals(spec.name())) {
            throw new Detectors.Unavailable("the ONNX token classifier reads '" + VeilMini.NAME + "', not '"
                    + spec.name() + "'");
        }
        List<VeilMini.Entity> entities = pages.get(text);
        if (entities == null) {
            try {
                entities = model.entities(text);
            } catch (OrtException e) {
                throw new Detectors.Unavailable("the name model failed: " + e.getMessage());
            }
            pages.put(text, entities);
        }
        List<String> wanted = new ArrayList<>();
        spec.entityLabels().forEach(l -> wanted.add(l.toUpperCase(Locale.ROOT)));
        List<Detectors.Finding> findings = new ArrayList<>();
        for (VeilMini.Entity e : entities) {
            if (!wanted.contains(e.label().toUpperCase(Locale.ROOT))) {
                continue;
            }
            int start = Py.utf16(text, e.start());
            int end = Py.utf16(text, e.end());
            if (EntityFilters.dropEntity(text.substring(start, end), spec, EntityFilters.wrapsALine(text, start, end))) {
                continue;
            }
            findings.add(new Detectors.Finding(start, end, e.score(), null));
        }
        return findings;
    }

    /**
     * Makes Veil 1 Mini the reader of every category that names the token classifier. A detector registered later under
     * the same id replaces it.
     */
    public static NameDetector register(VeilMini model) {
        NameDetector detector = new NameDetector(model);
        Detectors.register(detector);
        return detector;
    }
}
