// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * {@link Main} starts the hook from the pre-generated AOT initializer that the packaged jar carries, found by the class
 * loader that it is given, through the initializer type of Spring (no cast of its own). The generated class exists only in the
 * packaged jar, so the test compiles a stand-in of that name into a folder and loads it from there.
 */
@VeridgerKind("UNIT")
@Isolated("calls Main.execute which configures the shared Logback context of the JVM")
class AotInitializerTest {

    private static final String INITIALIZER = "org.veridger.hook.Main__ApplicationContextInitializer";

    private static URLClassLoader loaderWith(Path folder, String source) throws IOException {
        Path file = folder.resolve("src/org/veridger/hook/Main__ApplicationContextInitializer.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, source, StandardCharsets.UTF_8);
        Path classes = Files.createDirectories(folder.resolve("classes"));
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler).as("the JDK compiler of the test JVM").isNotNull();
        int status = compiler.run(null, null, null, "-proc:none", "-d", classes.toString(), "-classpath",
                System.getProperty("java.class.path"), file.toString());
        assertThat(status).as("the stand-in of the generated initializer compiles").isZero();
        return new URLClassLoader(new URL[] {classes.toUri().toURL()}, AotInitializerTest.class.getClassLoader());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1845")
    @Test
    @DisplayName("with the generated initializer in the class loader, the hook starts from it, runs its ApplicationRunner with the arguments, exits with the code that the context gives, and closes the context")
    void startsFromTheGeneratedInitializer(@TempDir Path folder) throws Exception {
        String source = """
                package org.veridger.hook;

                import java.util.List;
                import org.springframework.boot.ApplicationRunner;
                import org.springframework.boot.ExitCodeGenerator;
                import org.springframework.context.ApplicationContextInitializer;
                import org.springframework.context.support.GenericApplicationContext;

                public class Main__ApplicationContextInitializer implements ApplicationContextInitializer<GenericApplicationContext> {
                    public static final List<String> SEEN = new java.util.concurrent.CopyOnWriteArrayList<>();
                    public static volatile boolean closed;

                    @Override
                    public void initialize(GenericApplicationContext context) {
                        SEEN.add("loader=" + (context.getClassLoader() == Main__ApplicationContextInitializer.class.getClassLoader()));
                        context.registerBean("runner", ApplicationRunner.class,
                                () -> arguments -> SEEN.addAll(List.of(arguments.getSourceArgs())));
                        context.registerBean("exit", ExitCodeGenerator.class, () -> () -> 7);
                        context.addApplicationListener(event -> {
                            if (event instanceof org.springframework.context.event.ContextClosedEvent) {
                                closed = true;
                            }
                        });
                    }
                }
                """;
        try (URLClassLoader loader = loaderWith(folder, source)) {
            int status = Main.execute(Main.jarOnlyEnvironment(), loader, new String[] {"--debug", "claude"});

            assertThat(status).isEqualTo(7);
            Class<?> initializer = loader.loadClass(INITIALIZER);
            assertThat(((List<?>) initializer.getField("SEEN").get(null)).stream().map(String::valueOf).toList())
                    .containsExactly("loader=true", "--debug", "claude");
            assertThat(initializer.getField("closed").get(null)).isEqualTo(true);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1846")
    @Test
    @DisplayName("a class of that name that is not an application context initializer is refused")
    void refusesAClassThatIsNotAnInitializer(@TempDir Path folder) throws Exception {
        String source = """
                package org.veridger.hook;

                public class Main__ApplicationContextInitializer {
                }
                """;
        try (URLClassLoader loader = loaderWith(folder, source)) {
            assertThatThrownBy(() -> Main.execute(Main.jarOnlyEnvironment(), loader, new String[0]))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
