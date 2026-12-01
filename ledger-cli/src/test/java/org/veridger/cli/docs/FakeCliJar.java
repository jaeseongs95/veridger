// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * A jar that plays {@code ledger-cli.jar} for the hook installers: real Java runs it, so the command that an installer writes
 * ({@code ledger-cli}, {@code ledger-cli.cmd}) runs for real in a real shell. It prints {@code ledger-cli:} and its arguments, one
 * per line between brackets, so that a test sees exactly the arguments that the command passed on.
 */
final class FakeCliJar {

    private static final String SOURCE = """
            public class FakeCli {
                public static void main(String[] args) {
                    System.out.println("ledger-cli:");
                    for (String argument : args) {
                        System.out.println("[" + argument + "]");
                    }
                }
            }
            """;

    private FakeCliJar() {
    }

    /** Writes {@code ledger-cli.jar} into the directory. */
    static void build(Path directory) throws IOException {
        Files.createDirectories(directory);
        Path work = Files.createTempDirectory(directory, "fake-cli-build");
        Path source = work.resolve("FakeCli.java");
        Files.writeString(source, SOURCE, StandardCharsets.UTF_8);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("the tests run on a JDK that has a compiler");
        }
        int result = compiler.run(null, null, null, "-d", work.toString(), source.toString());
        if (result != 0) {
            throw new IllegalStateException("the fake CLI did not compile");
        }
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "FakeCli");
        try (OutputStream out = Files.newOutputStream(directory.resolve("ledger-cli.jar"));
                JarOutputStream jar = new JarOutputStream(out, manifest)) {
            jar.putNextEntry(new JarEntry("FakeCli.class"));
            jar.write(Files.readAllBytes(work.resolve("FakeCli.class")));
            jar.closeEntry();
        }
        for (Path file : List.of(source, work.resolve("FakeCli.class"))) {
            Files.deleteIfExists(file);
        }
        Files.deleteIfExists(work);
    }
}
