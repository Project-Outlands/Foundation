package top.outlands;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import top.outlands.foundation.boot.ActualClassLoader;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSigner;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every class of a signed jar has to be defined with the signers of that jar, whether or not something read its class
 * file as a resource first. The index reads class files through a handle of its own, and the signers are taken from
 * the entry of another handle, which only knows them once the entry has been read through it.
 */
class SignedJarClassLoadingTest {

    @Test
    void aClassReadAsAResourceFirstDoesNotLeaveTheRestOfItsPackageUnsigned(@TempDir Path dir) throws Exception {
        Path jar = signedJar(dir, "signed.jar", Map.of(
            "pkg/one/First.class", emptyClass("pkg/one/First"),
            "pkg/one/Second.class", emptyClass("pkg/one/Second")));

        try (ActualClassLoader loader = new ActualClassLoader(new URL[] {jar.toUri().toURL()}, parent())) {
            // what a mixin does to its own class before the class is loaded
            try (InputStream resource = loader.getResourceAsStream("pkg/one/First.class")) {
                assertNotNull(resource);
                resource.readAllBytes();
            }

            Class<?> first = loader.loadClass("pkg.one.First");
            Class<?> second = loader.loadClass("pkg.one.Second");

            assertSame(loader, first.getClassLoader());
            assertNotNull(signers(first), "First carries the signers of the jar");
            assertArrayEquals(signers(first), signers(second), "Second carries the same signers");
        }
    }

    @Test
    void aClassNobodyReadAsAResourceStillCarriesTheSigners(@TempDir Path dir) throws Exception {
        Path jar = signedJar(dir, "signed.jar", Map.of("pkg/one/Only.class", emptyClass("pkg/one/Only")));

        try (ActualClassLoader loader = new ActualClassLoader(new URL[] {jar.toUri().toURL()}, parent())) {
            Class<?> only = loader.loadClass("pkg.one.Only");

            assertNotNull(signers(only), "the jar is signed, so its class is too");
        }
    }

    private static CodeSigner[] signers(Class<?> loaded) {
        return loaded.getProtectionDomain().getCodeSource().getCodeSigners();
    }

    private static ClassLoader parent() {
        return ActualClassLoader.class.getClassLoader();
    }

    /** Writes the entries into a jar and signs it with a key made for this test. */
    private static Path signedJar(Path dir, String name, Map<String, byte[]> entries) throws Exception {
        Path jar = dir.resolve(name);
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey()));
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
        Path keyStore = dir.resolve("keystore.p12");
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        run(bin.resolve("keytool"), "-genkeypair", "-keystore", keyStore.toString(), "-storepass", "changeit",
            "-alias", "signer", "-keyalg", "RSA", "-dname", "CN=signer", "-validity", "1");
        run(bin.resolve("jarsigner"), "-keystore", keyStore.toString(), "-storepass", "changeit",
            jar.toString(), "signer");
        return jar;
    }

    private static void run(Path tool, String... args) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add(tool.toString());
        command.addAll(Arrays.asList(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(2, TimeUnit.MINUTES), tool + " did not finish");
        assertEquals(0, process.exitValue(), output);
    }

    private static byte[] emptyClass(String internalName) {
        final ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V25, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, internalName, null, "java/lang/Object", null);
        final MethodVisitor constructor = writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        constructor.visitCode();
        constructor.visitVarInsn(Opcodes.ALOAD, 0);
        constructor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        constructor.visitInsn(Opcodes.RETURN);
        constructor.visitMaxs(1, 1);
        constructor.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }
}
