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
 * A jar that plays {@code ledger-client-hook.jar} for the hook installers: real Java runs it, so the command that an installer
 * stores for a host runs for real in a real shell. Called with one of the three client names it reads its input and prints
 * the answer of a hook that signed ({@code _hostAttestation} with the author {@code <vendor>:install-smoke}); called with
 * {@code start}, {@code stop} or anything else it does nothing, except that {@code start} fails the way a start that is out
 * of time fails (a line on the standard error, the exit code given) when the environment variable {@code FAKE_HOOK_START_EXIT}
 * names an exit code. Every call appends its arguments to the file that the environment variable {@code FAKE_HOOK_LOG} names,
 * when there is one.
 */
final class FakeHookJar {

    private static final String SOURCE = """
            import java.nio.charset.StandardCharsets;
            import java.nio.file.Files;
            import java.nio.file.Path;
            import java.nio.file.StandardOpenOption;
            import java.util.Base64;

            public class FakeHook {
                public static void main(String[] args) throws Exception {
                    String log = System.getenv("FAKE_HOOK_LOG");
                    if (log != null) {
                        Files.writeString(Path.of(log), String.join(" ", args) + "\\n", StandardCharsets.UTF_8,
                                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                    }
                    String startExit = System.getenv("FAKE_HOOK_START_EXIT");
                    if (args.length == 1 && args[0].equals("start") && startExit != null) {
                        System.err.println("ledger: the hook program is not available: the resident hook program did not get ready in time");
                        System.exit(Integer.parseInt(startExit));
                    }
                    String smokeExit = System.getenv("FAKE_HOOK_SMOKE_EXIT");
                    if (args.length == 1 && java.util.List.of("claude", "codex", "antigravity").contains(args[0])) {
                        if (smokeExit != null) {
                            System.err.println("fake smoke failure");
                            System.exit(Integer.parseInt(smokeExit));
                        }
                        System.in.readAllBytes();
                        String vendor = args[0].equals("antigravity") ? "gemini" : args[0];
                        String part = Base64.getUrlEncoder().withoutPadding()
                                .encodeToString((vendor + ":install-smoke").getBytes(StandardCharsets.UTF_8));
                        System.out.println("{\\"hookSpecificOutput\\":{\\"updatedInput\\":{\\"_hostAttestation\\":\\"ala5.MTUuMC4w." + part + ".tool.sig\\"}}}");
                    }
                }
            }
            """;

    private FakeHookJar() {
    }

    /** Writes {@code ledger-client-hook.jar} and a {@code ledger-hook-resident.jar} of one byte into the directory. */
    static void build(Path directory) throws IOException {
        Files.createDirectories(directory);
        Path work = Files.createTempDirectory(directory, "fake-hook-build");
        Path source = work.resolve("FakeHook.java");
        Files.writeString(source, SOURCE, StandardCharsets.UTF_8);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("the tests run on a JDK that has a compiler");
        }
        int result = compiler.run(null, null, null, "-d", work.toString(), source.toString());
        if (result != 0) {
            throw new IllegalStateException("the fake hook did not compile");
        }
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "FakeHook");
        try (OutputStream out = Files.newOutputStream(directory.resolve("ledger-client-hook.jar"));
                JarOutputStream jar = new JarOutputStream(out, manifest)) {
            jar.putNextEntry(new JarEntry("FakeHook.class"));
            jar.write(Files.readAllBytes(work.resolve("FakeHook.class")));
            jar.closeEntry();
        }
        Files.writeString(directory.resolve("ledger-hook-resident.jar"), "r", StandardCharsets.UTF_8);
        for (Path file : List.of(source, work.resolve("FakeHook.class"))) {
            Files.deleteIfExists(file);
        }
        Files.deleteIfExists(work);
    }
}
