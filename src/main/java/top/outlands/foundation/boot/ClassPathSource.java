package top.outlands.foundation.boot;

import java.io.IOException;
import java.net.URL;
import java.util.List;

/**
 * A classpath entry the index cannot open itself: a jar inside another jar, or anything else whose protocol is not
 * {@code file:}. Whoever knows the protocol registers a factory with
 * {@link ClassPathIndex#registerSourceFactory(String, java.util.function.Function)} and answers through this.
 *
 * <p>{@link #packages()} is asked once, when the entry is added, to know which lookups have to probe it at all; a
 * source that cannot list its contents returns null and is probed for every path instead. {@link #find(String)} and
 * {@link #read(String)} are then asked in classpath order and have to answer exactly as the regular resource lookup
 * would: the first entry that has the path wins, and an entry that does not have it answers null without throwing.
 */
public interface ClassPathSource {

    /** @return the package directories that hold files, each ending in {@code /}, or null when the source cannot list them */
    List<String> packages();

    /** @return the URL {@code findResource} would return for {@code path}, or null when this entry has no such file */
    URL find(String path);

    /** @return the file contents, or null when this entry has no such file */
    byte[] read(String path) throws IOException;
}
