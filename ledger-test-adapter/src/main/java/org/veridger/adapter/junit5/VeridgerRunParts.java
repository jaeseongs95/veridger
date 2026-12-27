// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The files of a test run that several JVMs share. A build tool gives every test JVM of a task the same settings, so with one
 * output file each JVM would replace what the others wrote. With a parts folder ({@code veridger.parts.dir}) each JVM writes files
 * of its own there, and this program joins them after the tests, also when tests failed.
 *
 * <p>A JVM leaves a mark in the folder when it starts and takes it away once its files are written. While a mark is left, a JVM
 * was stopped or refused to write: then nothing is joined, because the file would look complete without the results of that JVM.
 *
 * <p>The results of a JVM name the part of a test case also when there is only one: another JVM may have run another part of it,
 * such as another class that inherits the test, and the joined file then lists them all as a run in one JVM does.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class VeridgerRunParts {

    private static final System.Logger LOG = System.getLogger(VeridgerRunParts.class.getName());

    static final String MANIFEST = ".manifest.ndjson";
    static final String RESULTS = ".results.ndjson";
    static final String UNFINISHED = ".unfinished";

    /** The property with which Gradle numbers its test JVMs; without it the process ID tells the JVMs apart. */
    private static final String GRADLE_WORKER = "org.gradle.test.worker";

    /** The file of this JVM in the parts folder. */
    static String ofThisJvm(String partsDir, String ending) {
        String jvm = Objects.requireNonNullElseGet(System.getProperty(GRADLE_WORKER),
                () -> String.valueOf(ProcessHandle.current().pid()));
        return Path.of(partsDir, "jvm-" + jvm + ending).toString();
    }

    /**
     * CLI entry point: {@code --parts=<folder> [--manifest-out=<file>] [--results-out=<file>] [--tool=<name>]}. A file that cannot
     * be written is told on the error stream and does not fail the build: the outcome of the tests stays what it is.
     */
    static void main(String[] args) {
        String parts = null;
        String tool = VeridgerNdjsonMerger.DEFAULT_TOOL_NAME;
        List<Output> outputs = new ArrayList<>();
        for (String arg : args) {
            String value = arg.substring(arg.indexOf('=') + 1);
            if (arg.startsWith("--parts=")) {
                parts = value;
            } else if (arg.startsWith("--manifest-out=")) {
                outputs.add(new Output("manifest", MANIFEST, value));
            } else if (arg.startsWith("--results-out=")) {
                outputs.add(new Output("results", RESULTS, value));
            } else if (arg.startsWith("--tool=")) {
                tool = value;
            } else {
                throw new IllegalArgumentException("unknown option: " + arg);
            }
        }
        if (parts == null || outputs.isEmpty()) {
            throw new IllegalArgumentException("--parts=<folder> and --manifest-out=<file> or --results-out=<file> are required");
        }
        for (Output output : outputs) {
            try {
                join(parts, output, tool);
            } catch (IOException | IllegalArgumentException | IllegalStateException refused) {
                LOG.log(System.Logger.Level.ERROR, "the tests ran, but the adapter did not write " + output.file() + ": "
                        + refused.getMessage() + " (run the test task with --info to see the output of the test JVMs)");
            }
        }
    }

    /** One file to write from the parts with an ending. */
    record Output(String mode, String ending, String file) {
    }

    /** Joins the parts into the file; the file of an earlier run is gone whatever happens. */
    static void join(String parts, Output output, String tool) throws IOException {
        SafeFileWriter.clearStaleOutput(output.file());
        Path folder = SafeFileWriter.givenFolder(parts);
        List<String> unfinished = names(folder, UNFINISHED);
        if (!unfinished.isEmpty()) {
            throw new IOException(unfinished.size() + " test JVM(s) did not finish writing");
        }
        List<String> files = names(folder, output.ending());
        if (files.isEmpty()) {
            throw new IOException("no test JVM wrote its part");
        }
        List<String> arguments = new ArrayList<>(List.of("--mode=" + output.mode(), "--out=" + output.file(), "--tool=" + tool));
        arguments.addAll(files);
        VeridgerNdjsonMerger.run(arguments.toArray(String[]::new));
    }

    private static List<String> names(Path folder, String ending) throws IOException {
        try (Stream<Path> files = Files.list(folder)) {
            return files.map(Path::toString).filter(name -> name.endsWith(ending)).sorted().toList();
        }
    }
}
