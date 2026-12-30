// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;
import javax.tools.ToolProvider;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.testing.ChildProcesses;
import org.veridger.testing.Waits;

/** The JVM that the discovery of a Maven project runs in, with a stand-in for the discovery and for the objects of Maven. */
@VeridgerKind("CLI")
class MavenDiscoveryProcessTest {

    /** Stands where the discovery stands: starts a child, writes both ids beside its classes, and stays. */
    private static final String STAND_IN = """
            package org.veridger.adapter.junit5;

            import java.nio.file.Files;
            import java.nio.file.Path;
            import java.nio.file.StandardCopyOption;

            public class VeridgerJUnitDiscovery {
                public static void main(String[] args) throws Exception {
                    if (args[0].equals("child")) {
                        Thread.sleep(600_000);
                        return;
                    }
                    Path classes = Path.of(
                            VeridgerJUnitDiscovery.class.getProtectionDomain().getCodeSource().getLocation().toURI());
                    Process child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                            classes.toString(), VeridgerJUnitDiscovery.class.getName(), "child").start();
                    Path written = Files.writeString(classes.resolve("ids.part"),
                            ProcessHandle.current().pid() + " " + child.pid());
                    Files.move(written, classes.resolve("ids"), StandardCopyOption.ATOMIC_MOVE);
                    Thread.sleep(600_000);
                }
            }
            """;

    @TempDir
    Path dir;

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-NEWD06")
    @Test
    @DisplayName("an interrupted discovery of a Maven project ends its JVM and what that JVM started")
    void anInterruptedDiscoveryLeavesNoProcess() throws Exception {
        Path classes = compileStandIn();
        Path ids = classes.resolve("ids");
        Project project = new Project(List.of(classes.toString()), new Build(dir.resolve("target").toString()));
        MavenDiscovery discovery = new MavenDiscovery(new Object(), new Session(project));
        AtomicReference<@Nullable IllegalStateException> failure = new AtomicReference<>();
        Thread build = new Thread(() -> {
            try {
                discovery.run();
            } catch (IllegalStateException ended) {
                failure.set(ended);
            }
        }, "maven-build");

        try (ChildProcesses children = new ChildProcesses()) {
            build.start();
            Waits.untilOrFail("the ids of the discovery", Waits.STUCK, () -> Files.exists(ids) || !build.isAlive());
            assertThat(ids).as("the discovery started: %s", failure.get()).exists();
            List<Long> started = List.of(Files.readString(ids).split(" ")).stream().map(Long::valueOf).toList();
            started.forEach(children::track);

            build.interrupt();

            assertThat(build.join(Waits.STUCK)).isTrue();
            assertThat(failure.get()).hasMessage("the discovery was interrupted");
            assertThat(started).allSatisfy(id -> assertThat(ProcessHandle.of(id).filter(ProcessHandle::isAlive)).isEmpty());
        }
    }

    private Path compileStandIn() throws IOException {
        Path source = Files.writeString(dir.resolve("VeridgerJUnitDiscovery.java"), STAND_IN, StandardCharsets.UTF_8);
        Path classes = Files.createDirectory(dir.resolve("classes"));
        assertThat(ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", classes.toString(), source.toString()))
                .as("the stand-in compiles").isZero();
        return classes;
    }

    // What the discovery asks Maven for, by the names of the methods.

    public record Session(Project project) {

        public Project getCurrentProject() {
            return project;
        }

        public Properties getUserProperties() {
            return new Properties();
        }
    }

    public record Project(List<String> classPath, Build build) {

        public List<String> getTestClasspathElements() {
            return classPath;
        }

        /** The launcher is among them, so none has to be resolved. */
        public List<Artifact> getArtifacts() {
            return List.of(new Artifact());
        }

        public Build getBuild() {
            return build;
        }

        public @Nullable Object getGoalConfiguration(String group, String artifact, String execution, String goal) {
            return null;
        }

        public Properties getProperties() {
            return new Properties();
        }
    }

    public record Build(String directory) {

        public String getDirectory() {
            return directory;
        }
    }

    public record Artifact() {

        public String getGroupId() {
            return "org.junit.platform";
        }

        public String getArtifactId() {
            return "junit-platform-launcher";
        }

        public String getVersion() {
            return "1";
        }
    }
}
