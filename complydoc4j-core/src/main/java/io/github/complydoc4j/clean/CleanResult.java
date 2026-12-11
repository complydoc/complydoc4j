package io.github.complydoc4j.clean;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** What was written, and what was done to it. */
public final class CleanResult {

    /**
     * One identifier covered over, and where in the document it was. {@code masked} is the form the copy now
     * carries; the value that was there is not recorded, since a record of the originals would undo the point of
     * making a copy.
     */
    public record Change(String category, String label, String masked, String where) {}

    public final Path source;
    public final String format;
    public Path output;
    /** Identifiers replaced by their masked form. */
    public int masked;
    /** The subset of those that passed a checksum. */
    public int maskedConfirmed;
    /** Metadata keys and parts taken out of the copy. */
    public List<String> metadataRemoved = new ArrayList<>();
    /** Categories nothing was looked for, so none of that kind were masked. */
    public Map<String, String> unscannedCategories = new LinkedHashMap<>();
    public final List<Change> changes = new ArrayList<>();
    /** What the copy does not cover, in the caller's own terms. */
    public final List<String> notes = new ArrayList<>();
    /** Set when no copy was written, with the reason. */
    public String skipped;

    CleanResult(Path source, String format) {
        this.source = source;
        this.format = format;
    }

    public boolean written() {
        return output != null;
    }
}
