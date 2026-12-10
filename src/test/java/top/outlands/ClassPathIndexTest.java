package top.outlands;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import top.outlands.foundation.boot.ActualClassLoader;
import top.outlands.foundation.boot.ClassPathIndex;
import top.outlands.foundation.boot.ClassPathSource;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The index must answer what {@link URLClassLoader#findResource(String)} answers, or {@link ClassPathIndex#UNKNOWN}. */
class ClassPathIndexTest {

    @Test
    void plainJarsAreAnsweredFromTheIndex(@TempDir Path dir) throws Exception {
        JarBuilder.first(dir, "first.jar")
                .entry("one/A.class", "A1")
                .entry("one/B.class", "B1")
                .entry("two/C.class", "C1")
                .build();
        JarBuilder.first(dir, "second.jar")
                .entry("one/A2.class", "A2")
                .entry("three/D.class", "D2")
                .build();
        JarBuilder.first(dir, "third.jar").entry("four/E.class", "E3").build();

        assertMatches(
                urls(dir, "first.jar", "second.jar", "third.jar"),
                List.of("one/A.class", "one/B.class", "one/A2.class", "two/C.class", "three/D.class",
                        "four/E.class", "one/Missing.class", "five/Missing.class"));
    }

    @Test
    void classesInTheDefaultPackageAreIndexed(@TempDir Path dir) throws Exception {
        JarBuilder.first(dir, "default.jar").entry("TopLevel.class", "top-level").build();
        JarBuilder.first(dir, "later.jar").entry("TopLevel.class", "shadowed").build();

        URL[] urls = urls(dir, "default.jar", "later.jar");
        assertMatches(urls, List.of("TopLevel.class", "Missing.class"));
    }

    @Test
    void aClassInSeveralJarsComesFromTheFirstOne(@TempDir Path dir) throws Exception {
        JarBuilder.first(dir, "a.jar").entry("dup/Target.class", "from-a").build();
        JarBuilder.first(dir, "b.jar").entry("dup/Target.class", "from-b").build();

        URL[] urls = urls(dir, "a.jar", "b.jar");
        assertMatches(urls, List.of("dup/Target.class"));
        try (URLClassLoader loader = new URLClassLoader(urls, null)) {
            assertEquals("from-a", read(loader, "dup/Target.class"), "the first jar on the classpath wins");
        }
    }

    @Test
    void manifestClassPathIsSearchedRightAfterItsJar(@TempDir Path dir) throws Exception {
        // b.jar is only reachable through a.jar's manifest and shadows c.jar
        JarBuilder.first(dir, "b.jar").entry("shadow/Target.class", "from-b").build();
        JarBuilder.first(dir, "a.jar").classPath("b.jar").entry("only/A.class", "only-a").build();
        JarBuilder.first(dir, "c.jar").entry("shadow/Target.class", "from-c").build();

        URL[] urls = urls(dir, "a.jar", "c.jar");
        assertMatches(urls, List.of("only/A.class", "shadow/Target.class"));
        try (URLClassLoader loader = new URLClassLoader(urls, null)) {
            assertEquals("from-b", read(loader, "shadow/Target.class"), "the Class-Path jar shadows a later jar");
        }
    }

    @Test
    void aManifestClassPathEntryAlsoOnTheClasspathKeepsItsPlace(@TempDir Path dir) throws Exception {
        // what ManifestCPParser produces: the Class-Path jars are also appended to the classpath
        JarBuilder.first(dir, "b.jar").entry("shadow/Target.class", "from-b").build();
        JarBuilder.first(dir, "a.jar").classPath("b.jar").entry("only/A.class", "only-a").build();
        JarBuilder.first(dir, "c.jar").entry("shadow/Target.class", "from-c").build();

        URL[] urls = urls(dir, "a.jar", "c.jar", "b.jar");
        assertMatches(urls, List.of("only/A.class", "shadow/Target.class"));
        try (URLClassLoader loader = new URLClassLoader(urls, null)) {
            assertEquals("from-b", read(loader, "shadow/Target.class"), "the Class-Path jar is moved, not duplicated");
        }
    }

    @Test
    void multiReleaseJarsServeTheVersionedClass(@TempDir Path dir) throws Exception {
        JarBuilder.first(dir, "multi.jar")
                .multiRelease()
                .entry("mr/Cls.class", "base")
                .entry("META-INF/versions/9/mr/Cls.class", "versioned")
                .build();

        URL[] urls = urls(dir, "multi.jar");
        assertMatches(urls, List.of("mr/Cls.class", "mr/Missing.class"));
        try (URLClassLoader loader = new URLClassLoader(urls, null)) {
            URL url = loader.findResource("mr/Cls.class");
            assertNotNull(url);
            assertTrue(url.toExternalForm().contains("META-INF/versions/9/"),
                    () -> "the runtime version's copy must be used, was " + url);
        }
    }

    @Test
    void directoriesAreIndexedToo(@TempDir Path dir) throws Exception {
        Path classes = Files.createDirectories(dir.resolve("classes"));
        Path packageDir = Files.createDirectories(classes.resolve("pack"));
        Files.writeString(packageDir.resolve("FromDir.class"), "dir");
        JarBuilder.first(dir, "jar.jar").entry("pack/FromJar.class", "jar").entry("pack/FromDir.class", "shadowed").build();

        URL[] urls = {classes.toUri().toURL(), dir.resolve("jar.jar").toUri().toURL()};
        assertMatches(urls, List.of("pack/FromDir.class", "pack/FromJar.class", "pack/Missing.class"));
        try (URLClassLoader loader = new URLClassLoader(urls, null)) {
            assertEquals("dir", read(loader, "pack/FromDir.class"), "a directory earlier in the classpath wins");
        }
    }

    @Test
    void addedUrlsAreIndexed(@TempDir Path dir) throws Exception {
        JarBuilder.first(dir, "first.jar").entry("one/A.class", "A1").build();
        JarBuilder.first(dir, "added.jar").entry("late/B.class", "B").build();

        URL[] urls = urls(dir, "first.jar");
        URL added = dir.resolve("added.jar").toUri().toURL();
        ClassPathIndex index = new ClassPathIndex(urls);
        try (AddableClassLoader loader = new AddableClassLoader(urls)) {
            assertNull(index.lookup("late/B.class"), "not on the classpath yet");
            loader.addURL(added);
            index.add(added);
            assertEquals(
                    loader.findResource("late/B.class").toExternalForm(),
                    ((URL) index.lookup("late/B.class")).toExternalForm());
        }
    }

    @Test
    void classpathEntriesTheIndexCannotModelFallBack(@TempDir Path dir) throws Exception {
        JarBuilder.first(dir, "jar.jar").entry("one/A.class", "A1").build();
        URL[] urls = {new URL("http://example.invalid/remote.jar"), dir.resolve("jar.jar").toUri().toURL()};

        ClassPathIndex index = new ClassPathIndex(urls);
        assertSame(
                ClassPathIndex.UNKNOWN,
                index.lookup("one/A.class"),
                "an entry the index can't read makes everything after it unknown");
        assertSame(ClassPathIndex.UNKNOWN, index.lookup("two/Missing.class"));
    }

    @Test
    void theLoaderUsesTheIndexForClassFiles(@TempDir Path dir) throws Exception {
        // a class file of an included package, in a jar that is not otherwise on the classpath
        Path classFile = Path.of(
                "build", "classes", "java", "main", "top", "outlands", "foundation", "IExplicitTransformer.class");
        JarBuilder.first(dir, "included.jar")
                .entry("top/outlands/foundation/IExplicitTransformer.class", Files.readAllBytes(classFile))
                .build();

        try (ActualClassLoader loader = new ActualClassLoader(
                new URL[] {dir.resolve("included.jar").toUri().toURL()}, ActualClassLoader.class.getClassLoader())) {
            Class<?> loaded = loader.loadClass("top.outlands.foundation.IExplicitTransformer");
            assertSame(loader, loaded.getClassLoader(), "the class must come from the jar");
        }
    }

    @Test
    void theLoaderStillFindsResourcesTheRegularWay(@TempDir Path dir) throws Exception {
        JarBuilder.first(dir, "res.jar").entry("assets/data.txt", "payload").entry("one/A.class", "A1").build();

        try (ActualClassLoader loader = new ActualClassLoader(
                new URL[] {dir.resolve("res.jar").toUri().toURL()}, ActualClassLoader.class.getClassLoader())) {
            try (var stream = loader.getResourceAsStream("assets/data.txt")) {
                assertEquals("payload", new String(stream.readAllBytes(), StandardCharsets.UTF_8));
            }
            assertNull(loader.findResource("assets/missing.txt"));
            assertEquals(
                    loader.findResource("assets/data.txt").toExternalForm(),
                    ((URL) loader.lookupIndexed("assets/data.txt")).toExternalForm(),
                    "the index answers a resource of any kind, not just a class file");
            assertNull(loader.lookupIndexed("assets/missing.txt"));
            assertEquals("payload", text(loader.readIndexed("assets/data.txt")));
        }
    }

    @Test
    void aRegisteredSourceIsIndexedAndLaterJarsStayIndexed(@TempDir Path dir) throws Exception {
        JarBuilder.first(dir, "first.jar").entry("one/A.class", "A1").build();
        JarBuilder.first(dir, "later.jar").entry("three/C.class", "from-later").entry("four/D.class", "from-later").build();
        URL nested = nestedUrl();
        ClassPathIndex.registerSourceFactory("mem", url -> new MapSource(url,
                Map.of("two/B.class", "from-nested", "three/C.class", "from-nested"), true));
        try {
            ClassPathIndex index = new ClassPathIndex(new URL[] {
                    dir.resolve("first.jar").toUri().toURL(), nested, dir.resolve("later.jar").toUri().toURL()});

            assertEquals(-1, index.unknownFrom(), "a protocol somebody can open is not a barrier");
            assertEquals("from-nested", text(index.read("two/B.class")));
            assertEquals("A1", text(index.read("one/A.class")));
            assertEquals("from-nested", text(index.read("three/C.class")), "the first entry on the classpath that has it wins");
            assertEquals("from-later", text(index.read("four/D.class")), "the jar after it is indexed too");
            assertNull(index.lookup("one/Missing.class"));
            assertNull(index.lookup("two/Missing.class"));
            assertNull(index.lookup("four/Missing.class"));
        } finally {
            ClassPathIndex.unregisterSourceFactory("mem");
        }
    }

    @Test
    void aSourceThatCannotListIsProbedInItsPlace(@TempDir Path dir) throws Exception {
        JarBuilder.first(dir, "first.jar").entry("one/A.class", "from-first").entry("two/B.class", "from-first").build();
        JarBuilder.first(dir, "last.jar").entry("two/B.class", "from-last").entry("three/C.class", "from-last").build();
        URL nested = nestedUrl();
        ClassPathIndex.registerSourceFactory("mem", url -> new MapSource(url,
                Map.of("two/B.class", "from-nested", "three/C.class", "from-nested"), false));
        try {
            ClassPathIndex index = new ClassPathIndex(new URL[] {
                    dir.resolve("first.jar").toUri().toURL(), nested, dir.resolve("last.jar").toUri().toURL()});

            assertEquals(-1, index.unknownFrom());
            assertEquals("from-first", text(index.read("one/A.class")), "a package it does not list is still answered by the jar that has it");
            assertEquals("from-first", text(index.read("two/B.class")), "the jar before it wins");
            assertEquals("from-nested", text(index.read("three/C.class")), "it wins over the jar after it");
            assertNull(index.lookup("one/Missing.class"));
            assertNull(index.lookup("three/Missing.class"));
            assertNull(index.lookup("four/Missing.class"));
        } finally {
            ClassPathIndex.unregisterSourceFactory("mem");
        }
    }

    @Test
    void aFactoryThatCannotOpenAnEntryStillMakesItABarrier(@TempDir Path dir) throws Exception {
        JarBuilder.first(dir, "jar.jar").entry("one/A.class", "A1").build();
        URL nested = nestedUrl();
        ClassPathIndex.registerSourceFactory("mem", url -> null);
        try {
            ClassPathIndex index = new ClassPathIndex(new URL[] {nested, dir.resolve("jar.jar").toUri().toURL()});
            assertSame(ClassPathIndex.UNKNOWN, index.lookup("one/A.class"));
        } finally {
            ClassPathIndex.unregisterSourceFactory("mem");
        }
    }

    @Test
    void lookupsRunWhileEntriesAreAdded(@TempDir Path dir) throws Exception {
        int jars = 40;
        URL[] urls = new URL[jars];
        for (int i = 0; i < jars; i++) {
            JarBuilder.first(dir, "j" + i + ".jar").entry("p" + i + "/C.class", "C" + i).entry("shared/S.class", "S" + i).build();
            urls[i] = dir.resolve("j" + i + ".jar").toUri().toURL();
        }
        ClassPathIndex index = new ClassPathIndex(new URL[] {urls[0]});

        var failures = new ConcurrentLinkedQueue<Throwable>();
        var done = new CountDownLatch(8);
        for (int t = 0; t < 8; t++) {
            new Thread(() -> {
                try {
                    for (int round = 0; round < 2000; round++) {
                        if (!(index.lookup("shared/S.class") instanceof URL)) {
                            throw new AssertionError("shared/S.class is in every jar and must always be answered");
                        }
                        Object missing = index.lookup("p" + (round % jars) + "/Missing.class");
                        if (missing != null && missing != ClassPathIndex.UNKNOWN) {
                            throw new AssertionError("a class no jar has must stay missing: " + missing);
                        }
                        if (index.read("shared/S.class") == null) {
                            throw new AssertionError("read has to agree with lookup");
                        }
                    }
                } catch (Throwable failure) {
                    failures.add(failure);
                } finally {
                    done.countDown();
                }
            }).start();
        }
        for (int i = 1; i < jars; i++) {
            index.add(urls[i]);
        }
        done.await();

        assertTrue(failures.isEmpty(), () -> "a lookup must never see half an addition: " + failures);
        for (int i = 0; i < jars; i++) {
            assertEquals("C" + i, text(index.read("p" + i + "/C.class")));
        }
    }

    /** A URL of a protocol the index cannot open, standing in for a jar inside another jar. */
    private static URL nestedUrl() throws MalformedURLException {
        return new URL("mem", "nested", -1, "/inner.jar", new URLStreamHandler() {
            @Override
            protected URLConnection openConnection(URL url) {
                throw new UnsupportedOperationException("the test never opens it");
            }
        });
    }

    private static String text(Object bytes) {
        return new String((byte[]) bytes, StandardCharsets.UTF_8);
    }

    /** A source over a map of path to contents, which is what whoever owns a protocol answers with. */
    private static final class MapSource implements ClassPathSource {
        private final URL base;
        private final Map<String, String> entries;
        private final boolean lists;

        MapSource(URL base, Map<String, String> entries, boolean lists) {
            this.base = base;
            this.entries = entries;
            this.lists = lists;
        }

        @Override
        public List<String> packages() {
            if (!lists) {
                return null;
            }
            return entries.keySet().stream()
                    .map(path -> path.substring(0, path.lastIndexOf('/') + 1))
                    .distinct()
                    .toList();
        }

        @Override
        public URL find(String path) {
            return entries.containsKey(path) ? url(path) : null;
        }

        @Override
        public byte[] read(String path) {
            String content = entries.get(path);
            return content == null ? null : content.getBytes(StandardCharsets.UTF_8);
        }

        private URL url(String path) {
            try {
                return new URL(base, path);
            } catch (MalformedURLException e) {
                throw new AssertionError(e);
            }
        }
    }

    /** Asserts that the index and the JDK agree on every path, and that the index answered at all. */
    private static void assertMatches(URL[] urls, List<String> paths) throws IOException {
        ClassPathIndex index = new ClassPathIndex(urls);
        try (URLClassLoader reference = new URLClassLoader(urls, null)) {
            for (String path : paths) {
                final URL expected = reference.findResource(path);
                final Object actual = index.lookup(path);
                assertNotSame(ClassPathIndex.UNKNOWN, actual, () -> "the index gave up on " + path);
                if (expected == null) {
                    assertNull(actual, () -> "the index found " + actual + " where the JDK finds nothing: " + path);
                } else {
                    assertNotNull(actual, () -> "the index found nothing where the JDK finds " + expected + ": " + path);
                    assertEquals(expected.toExternalForm(), ((URL) actual).toExternalForm(), path);
                }
            }
        }
    }

    private static URL[] urls(Path dir, String... names) throws IOException {
        final List<URL> urls = new ArrayList<>(names.length);
        for (String name : names) {
            urls.add(dir.resolve(name).toUri().toURL());
        }
        return urls.toArray(new URL[0]);
    }

    /** A loader whose {@code addURL} is reachable from the test. */
    private static final class AddableClassLoader extends URLClassLoader {
        AddableClassLoader(URL[] urls) {
            super(urls, null);
        }

        @Override
        public void addURL(URL url) {
            super.addURL(url);
        }
    }

    private static String read(URLClassLoader loader, String path) throws IOException {
        try (var stream = loader.getResourceAsStream(path)) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** Writes a jar with a manifest and the given entries. */
    private static final class JarBuilder {
        private final Path file;
        private final Map<String, byte[]> entries = new LinkedHashMap<>();
        private String classPath;
        private boolean multiRelease;

        private JarBuilder(Path file) {
            this.file = file;
        }

        static JarBuilder first(Path dir, String name) {
            return new JarBuilder(dir.resolve(name));
        }

        JarBuilder entry(String path, String text) {
            entries.put(path, text.getBytes(StandardCharsets.UTF_8));
            return this;
        }

        JarBuilder entry(String path, byte[] bytes) {
            entries.put(path, bytes);
            return this;
        }

        JarBuilder classPath(String value) {
            classPath = value;
            return this;
        }

        JarBuilder multiRelease() {
            multiRelease = true;
            return this;
        }

        Path build() throws IOException {
            final StringBuilder manifest = new StringBuilder("Manifest-Version: 1.0\r\n");
            if (multiRelease) {
                manifest.append("Multi-Release: true\r\n");
            }
            if (classPath != null) {
                manifest.append("Class-Path: ").append(classPath).append("\r\n");
            }
            manifest.append("\r\n");
            try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(file))) {
                out.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
                out.write(manifest.toString().getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
                for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                    out.putNextEntry(new ZipEntry(entry.getKey()));
                    out.write(entry.getValue());
                    out.closeEntry();
                }
            }
            return file;
        }
    }
}
