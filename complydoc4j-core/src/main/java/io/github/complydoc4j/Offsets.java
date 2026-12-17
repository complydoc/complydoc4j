package io.github.complydoc4j;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Page-local character offsets through successive edits, without retaining source text. Offsets are in code
 * points, as Python's slices are.
 */
public final class Offsets {

    /** What stands in the text where a hidden passage was taken out. */
    public static final String REMOVED = "[hidden text removed]";

    private Offsets() {}

    /**
     * A range taken out of the original page, in code points. A passage can contain invisible runs; both are
     * reported in their original positions.
     *
     * @param page the page number for a file, null for plain text
     * @param kind {@code passage} or {@code invisible}
     */
    public record RemovedSpan(Integer page, int start, int end, String kind) {}

    /** An edit: input range, and the range its replacement takes in the output. */
    record Edit(int start, int end, int outputStart, int outputEnd) {}

    /** One pass of ordered, non-overlapping edits in the same input coordinates. */
    public record Layer(Integer page, String kind, List<Edit> edits) {

        /** The first or last included character; at a deletion the two slices land on opposite sides of it. */
        int boundary(int position, boolean end) {
            int target = position - (end ? 1 : 0);
            int index = -1;
            for (int i = 0; i < edits.size(); i++) {
                if (edits.get(i).outputStart() <= target) {
                    index = i;
                } else {
                    break;
                }
            }
            if (index < 0) {
                return position;
            }
            Edit edit = edits.get(index);
            if (position < edit.outputEnd()) {
                return end ? edit.end() : edit.start();
            }
            return edit.end() + position - edit.outputEnd();
        }
    }

    /** Record (input start, input end, replacement length) edits as a layer; nothing for no edits. */
    public static void record(List<Layer> layers, Integer page, String kind, List<int[]> changes) {
        List<Edit> edits = new ArrayList<>();
        int shift = 0;
        for (int[] change : changes) {
            edits.add(new Edit(change[0], change[1], change[0] + shift, change[0] + shift + change[2]));
            shift += change[2] - (change[1] - change[0]);
        }
        if (!edits.isEmpty()) {
            layers.add(new Layer(page, kind, List.copyOf(edits)));
        }
    }

    /** The slice of the original text that covers {@code [start, end)} of the cleaned text. */
    public static int[] original(List<Layer> layers, int start, int end) {
        for (int i = layers.size() - 1; i >= 0; i--) {
            start = layers.get(i).boundary(start, false);
            end = layers.get(i).boundary(end, true);
        }
        return new int[] {start, end};
    }

    /** Passages and invisible runs removed, in original page order, without their text. */
    public static List<RemovedSpan> removals(List<Layer> layers) {
        Map<Integer, List<Layer>> prior = new HashMap<>();
        List<RemovedSpan> spans = new ArrayList<>();
        for (Layer layer : layers) {
            if (layer.kind().equals("number")) {
                continue;
            }
            List<Layer> here = prior.computeIfAbsent(layer.page() == null ? -1 : layer.page(), k -> new ArrayList<>());
            for (Edit edit : layer.edits()) {
                int[] range = original(here, edit.start(), edit.end());
                spans.add(new RemovedSpan(layer.page(), range[0], range[1], layer.kind()));
            }
            here.add(layer);
        }
        spans.sort(Comparator.comparingInt((RemovedSpan s) -> s.page() == null ? 0 : s.page())
                .thenComparingInt(RemovedSpan::start));
        return List.copyOf(spans);
    }

    /** The layers of one page. */
    static List<Layer> onPage(List<Layer> layers, Integer page) {
        return layers.stream().filter(l -> Objects.equals(l.page(), page)).toList();
    }
}
