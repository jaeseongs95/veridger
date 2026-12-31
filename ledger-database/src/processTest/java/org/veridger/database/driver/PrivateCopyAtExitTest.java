// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ChildProcesses;

/**
 * What is left of the private copy of a driver jar when the JVM ends. The copy is deleted when the driver is closed, and only
 * then: nothing of it may stay on the list of files that the JDK deletes when the JVM ends ({@link java.io.File#deleteOnExit}),
 * a list that only grows while the process runs. That list is not visible from inside the JVM, but what it does is: a path on it
 * is deleted when the JVM ends, whatever file is there by then. So a child JVM loads and closes a driver, puts a file of its own
 * at the path of the closed copy, and ends; the file must still be there after that.
 */
@VeridgerKind("CLI")
class PrivateCopyAtExitTest {

    /** The file in which the child JVM leaves the path of the copy that it closed. */
    private static final String PATH_OF_THE_COPY = "path-of-the-copy.txt";

    /** What the child JVM runs: a check and a load of the driver, as a program does, then a file at the path of the copy. */
    public static final class LoadAndCloseThenEnd {

        static void main(String[] arguments) throws IOException {
            Path directory = Path.of(arguments[0]);
            Path jar = jarOfTheDriver(directory.resolve("one-url.jar"));
            Path copies = Files.createDirectory(directory.resolve("copies"));
            DriverLoader loader = new DriverLoader() {
                @Override
                Path copyDirectory() {
                    return copies;
                }
            };
            DriverRegistration registration = loader.describe(jar, OneUrlDriver.class.getName(), OneUrlDriver.URL,
                    Instant.now());
            Path copy;
            try (RegisteredDriver driver = loader.load(registration)) {
                driver.requireAccepts(OneUrlDriver.URL);
                copy = onlyFileIn(copies);
            }
            if (Files.exists(copy)) {
                throw new IllegalStateException("closing the driver left its copy " + copy);
            }
            Files.writeString(copy, "a file of the program, made after the driver was closed", StandardCharsets.UTF_8);
            Files.writeString(directory.resolve(PATH_OF_THE_COPY), copy.toString(), StandardCharsets.UTF_8);
        }
    }

    @TempDir
    Path temp;

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1622")
    @Test
    @DisplayName("loading and closing a driver leaves nothing for the end of the JVM: the copy is gone when the driver is closed, and a "
            + "file that the program puts at the same path later outlives the JVM")
    void aClosedCopyIsNotDeletedAgainWhenTheJvmEnds() throws Exception {
        try (ChildProcesses children = new ChildProcesses()) {
            Process process = children.start(new ProcessBuilder(
                    List.of(Path.of(ProcessHandle.current().info().command().orElseThrow()).toString(), "-cp",
                            System.getProperty("java.class.path"), LoadAndCloseThenEnd.class.getName(), temp.toString()))
                    .redirectErrorStream(true));
            String output;
            try (BufferedReader reader = process.inputReader(StandardCharsets.UTF_8)) {
                output = reader.lines().collect(Collectors.joining("\n"));
            }
            assertThat(process.waitFor(60, TimeUnit.SECONDS)).as(output).isTrue();
            assertThat(process.exitValue()).as(output).isZero();
        }

        Path fileAtTheCopy = Path.of(Files.readString(temp.resolve(PATH_OF_THE_COPY), StandardCharsets.UTF_8));
        assertThat(fileAtTheCopy.getParent()).isEqualTo(temp.resolve("copies"));
        assertThat(fileAtTheCopy).as("the JVM ended without deleting a path of a copy that was closed before").exists()
                .hasContent("a file of the program, made after the driver was closed");
    }

    /** A jar that holds {@link OneUrlDriver} and nothing else. */
    private static Path jarOfTheDriver(Path jar) throws IOException {
        String entry = OneUrlDriver.class.getName().replace('.', '/') + ".class";
        try (OutputStream file = Files.newOutputStream(jar); JarOutputStream out = new JarOutputStream(file);
                InputStream in = Objects.requireNonNull(OneUrlDriver.class.getClassLoader().getResourceAsStream(entry),
                        entry)) {
            out.putNextEntry(new JarEntry(entry));
            in.transferTo(out);
            out.closeEntry();
        }
        return jar;
    }

    private static Path onlyFileIn(Path directory) throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            List<Path> all = files.toList();
            if (all.size() != 1) {
                throw new IllegalStateException("expected the one copy of the open driver in " + directory + ": " + all);
            }
            return all.getFirst();
        }
    }
}
