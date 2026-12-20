// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * Jars of one class that a test writes for a script to run (a fake hook, a fake CLI). The class is compiled once in the JVM of
 * the tests, the first time it is asked for; every jar after that is written from the compiled class, because the tests that
 * run an installer many times need the same jar each time.
 */
final class RunnableJars {

    private static final Map<String, byte[]> COMPILED = new ConcurrentHashMap<>();

    private RunnableJars() {
    }

    /** Writes {@code jar}, whose main class is {@code className} compiled from {@code source} (one class, default package). */
    static void write(Path jar, String className, String source) throws IOException {
        byte[] compiled;
        try {
            compiled = COMPILED.computeIfAbsent(className + "\n" + source, _ -> compile(className, source));
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, className);
        try (OutputStream out = Files.newOutputStream(jar);
                JarOutputStream entries = new JarOutputStream(out, manifest)) {
            entries.putNextEntry(new JarEntry(className + ".class"));
            entries.write(compiled);
            entries.closeEntry();
        }
    }

    private static byte[] compile(String className, String source) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("the tests run on a JDK that has a compiler");
        }
        try {
            Path work = Files.createTempDirectory("runnable-jar-");
            try {
                Path file = Files.writeString(work.resolve(className + ".java"), source, StandardCharsets.UTF_8);
                if (compiler.run(null, null, null, "-d", work.toString(), file.toString()) != 0) {
                    throw new IllegalStateException(className + " did not compile");
                }
                return Files.readAllBytes(work.resolve(className + ".class"));
            } finally {
                try (Stream<Path> files = Files.walk(work)) {
                    for (Path each : files.sorted(Comparator.reverseOrder()).toList()) {
                        Files.deleteIfExists(each);
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
