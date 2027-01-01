// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The files of a test run that several JVMs share. A build tool gives every test JVM of a task the same settings, so with one
 * output file each JVM would replace what the others wrote. With a parts folder ({@code veridger.parts.dir}) each JVM writes files
 * of its own there, and this program joins them after the tests, also when tests failed.
 *
 * <p>A build that names itself ({@code veridger.run.id}) puts that name before the name of every file of its JVMs. Of several
 * runs in the folders only the newest one is joined: the files of an older run, such as the ones of a test task that did not run
 * again, are left out and told. Files without such a name are joined only when no file has one.
 *
 * <p>A JVM leaves a mark in the folder when it starts and takes it away once its files are written. While a mark of the joined
 * run is left, a JVM was stopped or refused to write: then nothing is joined, because the file would look complete without the
 * results of that JVM.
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

    /** What stands between the name of the run and the rest of the name of a file. */
    private static final char RUN_END = '~';

    /** A name of a run: it is a part of a file name, and names that sort by time pick the newest run. */
    private static final Pattern RUN_ID = Pattern.compile("[0-9A-Za-z-]+");

    /** The property with which Gradle numbers its test JVMs; without it the process ID tells the JVMs apart. */
    private static final String GRADLE_WORKER = "org.gradle.test.worker";

    /**
     * What a join made.
     *
     * @param runId   the run that was joined, or null when the files name none
     * @param tests   the number of the lines of the manifest, 0 when none was asked for
     * @param results the number of the lines of the results, 0 when none were asked for
     * @param leftOut the folders that hold files of other runs, which were left out
     */
    public record Joined(@Nullable String runId, int tests, int results, List<Path> leftOut) {

        public Joined {
            leftOut = List.copyOf(leftOut);
        }
    }

    /** One file of a parts folder; {@code runId} is null when its name has none. */
    private record Part(Path folder, Path file, @Nullable String runId) {
    }

    /** The file of this JVM in the parts folder. */
    static String ofThisJvm(String partsDir, @Nullable String runId, String ending) {
        if (runId != null && !RUN_ID.matcher(runId).matches()) {
            throw new IllegalArgumentException("the id of the run may hold ASCII letters, digits and '-' only: " + runId);
        }
        String jvm = Objects.requireNonNullElseGet(System.getProperty(GRADLE_WORKER),
                () -> String.valueOf(ProcessHandle.current().pid()));
        String prefix = runId == null ? "" : runId + RUN_END;
        return Path.of(partsDir, prefix + "jvm-" + jvm + ending).toString();
    }

    /**
     * CLI entry point: {@code --parts=<folder> [--parts=<folder>...] [--manifest-out=<file>] [--results-out=<file>]
     * [--tool=<name>]}. A file that cannot be written is told on the error stream and does not fail the build: the outcome of
     * the tests stays what it is.
     */
    static void main(String[] args) {
        try {
            run(args);
        } catch (IOException refused) {
            LOG.log(System.Logger.Level.ERROR, "the adapter did not write every file: " + refused.getMessage()
                    + " (run the test task with --info to see the output of the test JVMs)", refused);
        }
    }

    /**
     * Joins as the arguments of {@link #main} say and answers what was made.
     *
     * @throws IllegalArgumentException for arguments that cannot be used
     * @throws IOException              when a file that was asked for could not be written
     */
    public static Joined run(String[] args) throws IOException {
        List<Path> roots = new ArrayList<>();
        Path manifestOut = null;
        Path resultsOut = null;
        String tool = VeridgerNdjsonMerger.DEFAULT_TOOL_NAME;
        for (String arg : args) {
            String value = arg.substring(arg.indexOf('=') + 1);
            if (arg.startsWith("--tool=")) {
                tool = value;
                continue;
            }
            // every other option names a path
            Path path = Path.of(value);
            if (arg.startsWith("--parts=")) {
                roots.add(path);
            } else if (arg.startsWith("--manifest-out=")) {
                manifestOut = path;
            } else if (arg.startsWith("--results-out=")) {
                resultsOut = path;
            } else {
                throw new IllegalArgumentException("unknown option: " + arg);
            }
        }
        if (roots.isEmpty() || manifestOut == null && resultsOut == null) {
            throw new IllegalArgumentException("--parts=<folder> and --manifest-out=<file> or --results-out=<file> are required");
        }
        return join(roots, manifestOut, resultsOut, tool);
    }

    /**
     * Joins the files of the newest run below the roots into the files that are asked for. A root holds files of JVMs, or one
     * level of folders that hold them. The files of an earlier run at the outputs are gone whatever happens; an output that can
     * be written is written also when the other one cannot. Not so when an output cannot be held against other runs, because
     * another run holds it or its lock file cannot be opened: then nothing is written and the earlier files stay.
     *
     * @throws IOException when an output cannot be held, or a file that was asked for could not be written
     */
    public static Joined join(List<Path> roots, @Nullable Path manifestOut, @Nullable Path resultsOut, String tool)
            throws IOException {
        // held from before the stale files go until the new ones are written
        try (OutputLocks _ = OutputLocks.hold(manifestOut == null ? null : manifestOut.toString(),
                resultsOut == null ? null : resultsOut.toString())) {
            return joinHeld(roots, manifestOut, resultsOut, tool);
        }
    }

    private static Joined joinHeld(List<Path> roots, @Nullable Path manifestOut, @Nullable Path resultsOut, String tool)
            throws IOException {
        clearEarlier(manifestOut);
        clearEarlier(resultsOut);
        List<Part> parts = new ArrayList<>();
        for (Path root : roots) {
            read(root, parts);
        }
        String newest = parts.stream().map(Part::runId).filter(Objects::nonNull).max(String::compareTo).orElse(null);
        List<Part> chosen = parts.stream().filter(part -> Objects.equals(part.runId(), newest)).toList();
        List<Path> leftOut = List.copyOf(new TreeSet<>(parts.stream()
                .filter(part -> !Objects.equals(part.runId(), newest)).map(Part::folder).toList()));
        if (!leftOut.isEmpty()) {
            long files = parts.size() - (long) chosen.size();
            LOG.log(System.Logger.Level.WARNING, files + " file(s) of other runs than " + newest + " were left out, in "
                    + leftOut);
        }
        long unfinished = chosen.stream().filter(part -> named(part, UNFINISHED)).count();
        if (unfinished > 0) {
            throw new IOException(unfinished + " test JVM(s) did not finish writing");
        }
        List<IOException> refused = new ArrayList<>();
        int tests = manifestOut == null ? 0 : write("manifest", MANIFEST, chosen, manifestOut, tool, refused);
        int results = resultsOut == null ? 0 : write("results", RESULTS, chosen, resultsOut, tool, refused);
        if (!refused.isEmpty()) {
            IOException all = new IOException(refused.stream().map(IOException::getMessage).collect(Collectors.joining("; ")),
                    refused.getFirst().getCause());
            refused.stream().skip(1).forEach(all::addSuppressed);
            throw all;
        }
        return new Joined(newest, tests, results, leftOut);
    }

    /**
     * Clears the file of an earlier run at an output. A path that is refused for its text holds none: the write of that output
     * tells why, and the other output is cleared and written.
     */
    private static void clearEarlier(@Nullable Path out) throws IOException {
        try {
            SafeFileWriter.clearStaleOutput(out == null ? null : out.toString());
        } catch (SafeFileWriter.UnusablePathException unusable) {
            LOG.log(System.Logger.Level.DEBUG, "nothing to clear at " + out + ": " + unusable.getMessage());
        }
    }

    /** Writes one file from the parts with an ending and answers its lines, or adds why it cannot to {@code refused}. */
    private static int write(String mode, String ending, List<Part> chosen, Path out, String tool, List<IOException> refused) {
        List<String> files = chosen.stream().filter(part -> named(part, ending)).map(part -> part.file().toString()).toList();
        if (files.isEmpty()) {
            refused.add(new IOException(out + ": no test JVM wrote its part"));
            return 0;
        }
        List<String> arguments = new ArrayList<>(List.of("--mode=" + mode, "--out=" + out, "--tool=" + tool));
        arguments.addAll(files);
        try {
            return VeridgerNdjsonMerger.run(arguments.toArray(String[]::new));
        } catch (IOException | IllegalArgumentException | IllegalStateException failed) {
            refused.add(new IOException(out + ": " + failed.getMessage(), failed));
            return 0;
        }
    }

    private static boolean named(Part part, String ending) {
        return part.file().toString().endsWith(ending);
    }

    private static void read(Path root, List<Part> parts) throws IOException {
        Path folder = SafeFileWriter.givenFolder(root.toString());
        for (Path entry : entries(folder)) {
            if (Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
                for (Path file : entries(entry)) {
                    add(entry, file, parts);
                }
            } else {
                add(folder, entry, parts);
            }
        }
    }

    private static void add(Path folder, Path file, List<Part> parts) {
        String name = String.valueOf(file.getFileName());
        if (name.endsWith(MANIFEST) || name.endsWith(RESULTS) || name.endsWith(UNFINISHED)) {
            int end = name.indexOf(RUN_END);
            parts.add(new Part(folder, file, end < 0 ? null : name.substring(0, end)));
        }
    }

    private static List<Path> entries(Path folder) throws IOException {
        try (Stream<Path> files = Files.list(folder)) {
            return files.sorted().toList();
        }
    }
}
