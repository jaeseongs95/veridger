// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.tests;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.core.retry.RetryException;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.util.backoff.FixedBackOff;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.files.PathGuards;
import org.veridger.files.PrivateTemp;
import org.veridger.files.ProcessTree;
import org.veridger.testformat.IngestFormatException;
import org.veridger.testformat.IngestProblem;
import org.veridger.testformat.TestNdjsonReader;
import org.veridger.testformat.TestRecord;
import org.veridger.testformat.TestRecord.TestLine;

/**
 * Finds the tests of JS/TS and Python sources with the tools of those languages: the parser of each language reads
 * them, not a second parser of this program. The discoverers of the adapters (adapters/js/veridger-js-discover.js and
 * adapters/pytest/veridger_discover.py) are carried in this jar, written to a private temporary folder and run with
 * node and python; they write the same test lines of the manifest v3 as the runtime adapters, which are read back here.
 *
 * <p>A runtime is found by running it (capability detection), never by the name of the operating system: for Python
 * {@code python3} or {@code python}, whichever folder of the {@code PATH} comes first, for JS {@code node}. A missing runtime refuses the scan of that language only
 * when it has files to scan. No shell is involved, the environment variables that change what node loads are removed,
 * Python runs isolated ({@code -I}), and a run that outlives its time is ended with every process it started.
 *
 * <p>The files go to the discoverer as a list of paths each ended by a NUL character ({@code --files0-from}), taken as
 * written, so a file name may hold a line break or edge spaces. Of the output and the errors of a run only the first
 * {@value #MAX_STREAM_BYTES} bytes are read.
 *
 * <p>A discoverer names every problem of what the sources declare at once and ends with the exit code
 * {@value #REFUSED}. That is not a failure here: the scan puts it together with the problems of the other languages.
 *
 * <p>{@code tests-migrate} runs the scripts beside the discoverers in the same way, which read what Veridger 17 wrote in the
 * sources.
 */
@Slf4j
@RequiredArgsConstructor
final class LanguageDiscovery {
    private static final String RESOURCES = "/org/veridger/client/tests/discover/";
    /** How long the product lets the discoverer of one language run over all its files. */
    static final Duration RUN_TIME = Duration.ofMinutes(5);
    private static final Duration PROBE_TIME = Duration.ofSeconds(20);
    private static final int MAX_ERROR_CHARS = 500;
    /**
     * The most bytes of the output or the errors of a run that are read. A refusal names every file with a problem in a line of
     * about a hundred bytes; what is cut off is marked ({@link Run#errorText}).
     */
    static final int MAX_STREAM_BYTES = 1024 * 1024;
    /** The exit code of a discoverer that refuses what the sources declare. */
    private static final int REFUSED = 2;
    /** A discoverer asks for a suite when the tests have several frameworks; its header is not read, so any name will do. */
    private static final String UNREAD_SUITE = "tests-scan";
    /** How long the processes of a run that outlived its time are given to end after they are killed. */
    private static final Duration END_TIME = Duration.ofSeconds(5);
    private static final Duration RELEASE_POLL = Duration.ofMillis(50);

    /** The discoverer of one language: its files in the jar, the script to run, and the commands that may run it. */
    @RequiredArgsConstructor
    enum Tool {
        JS(SourceScanLanguage.JS, List.of("js/veridger-manifest.js", "js/veridger-sdk.js"),
                "js/veridger-js-discover.js", "js/veridger-js-migrate.js", List.of(List.of("node")), List.of(),
                List.of("-e", "process.stdout.write(process.versions.node.split('.')[0])"), 18),
        PYTHON(SourceScanLanguage.PYTHON,
                List.of("pytest/veridger_pytest.py", "pytest/veridger_sdk.py"),
                "pytest/veridger_discover.py", "pytest/veridger_migrate.py",
                List.of(List.of("python3"), List.of("python")), List.of("-I", "-B"),
                List.of("-I", "-c", "import sys; print(sys.version_info[0] * 100 + sys.version_info[1])"), 310);

        private final SourceScanLanguage language;
        private final List<String> libraries;
        private final String discoverer;
        private final String migrationReader;
        @Getter
        private final List<List<String>> commands;
        private final List<String> runtimeOptions;
        private final List<String> probe;
        private final int minimumVersion;

        static Tool of(SourceScanLanguage language) {
            for (Tool tool : values()) {
                if (tool.language == language) {
                    return tool;
                }
            }
            throw new IllegalArgumentException("no discoverer for " + language);
        }
    }

    private static final Pattern PATH_SPLIT = Pattern.compile(Pattern.quote(File.pathSeparator));

    /** How long the discoverer of one language may run over all its files. */
    private final Duration runTime;
    /** The commands that may run a tool, the first one that is there and recent enough. */
    private final Function<Tool, List<List<String>>> commands;

    /** The tests of the sources of one language, or none and the text of the discoverer that names every problem. */
    record Discovery(List<TestLine> tests, @Nullable String refusal) {
    }

    /** Reads the file that a script has written, or tells what the script refused. */
    private interface Answer<T> {

        T of(@Nullable Path out, @Nullable String refusal) throws IOException;
    }

    /**
     * The tests of {@code files} (absolute paths below or beside {@code root}).
     *
     * @param variables the environment variables of the call: the runtime is found on their {@code PATH} and gets them
     */
    Discovery discover(SourceScanLanguage language, List<Path> files, Path root, @Nullable String framework,
            Map<String, String> variables) {
        Tool tool = Tool.of(language);
        List<String> options = new ArrayList<>(List.of("--suite=" + UNREAD_SUITE));
        if (framework != null) {
            options.add("--framework=" + framework);
        }
        return runScript(tool, tool.discoverer, files, root, options, variables,
                (out, refusal) -> new Discovery(out == null ? List.of() : read(tool, out), refusal));
    }

    /**
     * What {@code files} of Veridger 17 say of their tests, as the JSON of a list of {@link MigrationSource}.
     *
     * @param options the options that the script takes besides the files and the root
     * @param variables the environment variables of the call, as for {@link #discover}
     */
    byte[] readForMigration(SourceScanLanguage language, List<Path> files, Path root, List<String> options,
            Map<String, String> variables) {
        Tool tool = Tool.of(language);
        return runScript(tool, tool.migrationReader, files, root, options, variables, (out, refusal) -> {
            if (out == null) {
                throw new FailureException(ClientErrorCode.TESTS_DECLARATIONS_REFUSED, Objects.requireNonNull(refusal));
            }
            return Files.readAllBytes(out);
        });
    }

    private <T> T runScript(Tool tool, String scriptName, List<Path> files, Path root, List<String> options,
            Map<String, String> variables, Answer<T> answer) {
        Path work;
        try {
            work = PrivateTemp.directory("veridger-discover-");
        } catch (IOException failed) {
            throw failure(tool, failed, failed.getClass().getSimpleName());
        }
        try {
            List<String> runtime = runtime(tool, work, variables);
            extract(tool, work);
            Path list = work.resolve("files.txt");
            Path out = work.resolve("out.txt");
            try (OutputStream listOut = Files.newOutputStream(list, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                listOut.write(fileList(files));
            }
            List<String> command = new ArrayList<>(runtime);
            command.addAll(tool.runtimeOptions);
            command.add(work.resolve(scriptName).toString());
            command.add("--out=" + out);
            command.add("--root=" + root);
            command.add("--files0-from=" + list);
            command.addAll(options);
            Run run = run(command, work, runTime, variables);
            if (run.timedOut()) {
                throw failure(tool, null, "it did not finish within " + runTime.toSeconds() + " seconds");
            }
            if (run.exit() == REFUSED && !run.errorText().isEmpty()) {
                return answer.of(null, run.errorText());
            }
            if (run.exit() != 0) {
                throw failure(tool, null, run.firstErrorLine());
            }
            return answer.of(out, null);
        } catch (IOException failed) {
            throw failure(tool, failed, failed.getClass().getSimpleName());
        } finally {
            if (!deleted(work, END_TIME)) {
                deleteQuietly(work);
            }
        }
    }

    /**
     * Deletes the work folder, trying again for at most {@code patience} while something in it is still held: a process that
     * was ended may let its files go a moment after its exit code is there ({@code ProcessHandle.onExit} returns then).
     *
     * @return whether the folder is gone; what stays is left for {@link #deleteQuietly} to report
     */
    private static boolean deleted(Path work, Duration patience) {
        RetryTemplate deletions = new RetryTemplate(RetryPolicy.builder()
                .backOff(new FixedBackOff(RELEASE_POLL.toMillis(), patience.dividedBy(RELEASE_POLL) - 1))
                .includes(IOException.class)
                .build());
        try {
            deletions.execute(() -> {
                PathGuards.requirePlainDirectories(work, true);
                for (Path entry : below(work)) {
                    Files.deleteIfExists(entry);
                }
                return work;
            });
            return true;
        } catch (RetryException stillHeld) {
            // an interrupt ends the tries too and stays set
            LOG.debug("The private work folder {} of the discoverer is still held.", work, stillHeld);
            return false;
        }
    }

    /** The list of {@code files} for {@code --files0-from}: each path as written, in UTF-8, ended by a NUL character. */
    static byte[] fileList(List<Path> files) {
        StringBuilder list = new StringBuilder();
        for (Path file : files) {
            list.append(file).append('\0');
        }
        return list.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** The first command of {@code tool} that runs and is recent enough, or a refusal that names the ones tried. */
    private List<String> runtime(Tool tool, Path work, Map<String, String> variables) {
        List<List<String>> candidates = commands.apply(tool);
        for (List<String> command : onThePath(candidates, variables)) {
            List<String> probe = new ArrayList<>(command);
            probe.addAll(tool.probe);
            Run run;
            try {
                run = run(probe, work, PROBE_TIME, variables);
            } catch (IOException notThere) {
                LOG.debug("The runtime command {} could not be run.", command, notThere);
                continue;
            }
            if (!run.timedOut() && run.exit() == 0 && version(run.output().text()) >= tool.minimumVersion) {
                return command;
            }
        }
        throw new FailureException(ClientErrorCode.TESTS_RUNTIME_MISSING, tool.language.token(),
                String.join(", ", candidates.stream().map(c -> String.join(" ", c)).toList()));
    }

    /**
     * The commands of {@code candidates} whose program is on the {@code PATH} of the call, each with the file of its program: folder
     * by folder, and within a folder in the order of the candidates. So the {@code python} of an active virtual environment comes
     * before a {@code python3} of a later folder. The operating system would look on the {@code PATH} of this process, which may be
     * another one. A host whose programs carry an ending in their file name has the variable {@code PATHEXT}. The name of a variable
     * is written in any case there.
     */
    static List<List<String>> onThePath(List<List<String>> candidates, Map<String, String> variables) {
        String ending = values("PATHEXT", variables).findAny().isPresent() ? ".exe" : "";
        return values("PATH", variables).flatMap(PATH_SPLIT::splitAsStream).flatMap(entry -> folder(entry).stream())
                .flatMap(folder -> candidates.stream().flatMap(candidate -> {
                    Path program = folder.resolve(candidate.getFirst() + ending);
                    // the alias of an app of the Windows Store is a link that only a start of the program follows
                    return Files.exists(program, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(program)
                            ? Stream.of(Stream.concat(Stream.of(program.toString()), candidate.stream().skip(1)).toList())
                            : Stream.empty();
                })).distinct().toList();
    }

    private static Stream<String> values(String name, Map<String, String> variables) {
        return variables.entrySet().stream().filter(variable -> name.equalsIgnoreCase(variable.getKey())).map(Map.Entry::getValue);
    }

    private static Optional<Path> folder(String entry) {
        try {
            return Optional.of(Path.of(entry.replace("\"", ""))).filter(Path::isAbsolute);
        } catch (InvalidPathException noFolder) {
            LOG.debug("The entry {} of the PATH names no folder.", entry, noFolder);
            return Optional.empty();
        }
    }

    private static int version(String output) {
        try {
            return Integer.parseInt(output.strip());
        } catch (NumberFormatException notAVersion) {
            return -1;
        }
    }

    /** Writes the scripts of the language into {@code work}; a package.json keeps node reading them as CommonJS. */
    private static void extract(Tool tool, Path work) throws IOException {
        List<String> names = new ArrayList<>(tool.libraries);
        names.add(tool.discoverer);
        names.add(tool.migrationReader);
        for (String name : names) {
            Path target = work.resolve(name);
            Files.createDirectories(target.getParent());
            try (InputStream in = LanguageDiscovery.class.getResourceAsStream(RESOURCES + name)) {
                if (in == null) {
                    throw new IOException("the discoverer file " + name + " is not in this program");
                }
                Files.copy(in, target);
            }
        }
        if (tool == Tool.JS) {
            byte[] commonJs = "{\"type\":\"commonjs\"}\n".getBytes(StandardCharsets.UTF_8);
            Files.copy(new ByteArrayInputStream(commonJs), work.resolve("js/package.json"));
        }
    }

    /** The first {@value #MAX_STREAM_BYTES} bytes of a stream of a run as text, and whether there were more. */
    record Head(String text, boolean cut) {

        static final Head EMPTY = new Head("", false);
    }

    /** How one run ended: its exit code, whether it outlived its time, and the heads of its output and its errors. */
    record Run(int exit, boolean timedOut, Head output, Head errors) {

        /** The errors without control characters other than line breaks; a text that was cut ends with a mark. */
        String errorText() {
            String text = errors.text().lines().map(Run::visible).collect(Collectors.joining("\n")).strip();
            return errors.cut() ? text + " [...]" : text;
        }

        String firstErrorLine() {
            String line = errors.text().lines().map(String::strip).filter(l -> !l.isEmpty()).findFirst()
                    .orElse("it ended with exit code " + exit);
            String visible = visible(line);
            return visible.length() > MAX_ERROR_CHARS ? visible.substring(0, MAX_ERROR_CHARS) : visible;
        }

        private static String visible(String line) {
            return line.codePoints().filter(cp -> !Character.isISOControl(cp))
                    .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
        }
    }

    /**
     * Runs {@code command} without a shell in {@code work}, its output in files of which the first {@value #MAX_STREAM_BYTES}
     * bytes are read. When the run is over, or has outlived {@code time}, it is ended with the processes it started.
     *
     * @param variables the environment variables that the command gets, and no others
     */
    static Run run(List<String> command, Path work, Duration time, Map<String, String> variables) throws IOException {
        Path stdout = PrivateTemp.file(work, "out-", ".txt");
        Path stderr = PrivateTemp.file(work, "err-", ".txt");
        ProcessBuilder builder = new ProcessBuilder(command).directory(work.toFile())
                .redirectOutput(stdout.toFile()).redirectError(stderr.toFile());
        builder.environment().clear();
        builder.environment().putAll(variables);
        builder.environment().keySet().removeIf(LanguageDiscovery::changesTheRuntime);
        Process process = builder.start();
        try {
            process.getOutputStream().close();
            boolean finished = process.waitFor(time);
            if (!finished) {
                return new Run(-1, true, Head.EMPTY, Head.EMPTY);
            }
            return new Run(process.exitValue(), false, head(stdout), head(stderr));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", interrupted);
        } finally {
            // also after a run that ended by itself: a discoverer leaves no process behind
            endTree(process);
        }
    }

    /** Kills {@code process} with every process it started and waits, at most {@link #END_TIME}, until they are gone. */
    private static void endTree(Process process) {
        List<ProcessHandle> left = ProcessTree.of(process).end(Duration.ZERO, END_TIME);
        if (!left.isEmpty()) {
            LOG.warn("The processes of a discoverer run are still running: {}", ProcessTree.describe(left));
        }
    }

    /** The first {@value #MAX_STREAM_BYTES} bytes of {@code file} as UTF-8 text; the rest of the file is never read. */
    private static Head head(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            String text = StandardCharsets.UTF_8.decode(ByteBuffer.wrap(in.readNBytes(MAX_STREAM_BYTES))).toString();
            return new Head(text, in.read() >= 0);
        }
    }

    /** The variables that load other code into node or python, or change where they look for it. */
    static boolean changesTheRuntime(String name) {
        String upper = name.toUpperCase(Locale.ROOT);
        return upper.startsWith("NODE_") || upper.startsWith("PYTHON");
    }

    private static List<TestLine> read(Tool tool, Path out) throws IOException {
        List<TestLine> tests = new ArrayList<>();
        try (InputStream in = Files.newInputStream(out, LinkOption.NOFOLLOW_LINKS)) {
            TestNdjsonReader.read(in, found -> {
                if (found instanceof TestLine line) {
                    tests.add(line);
                } else if (!(found instanceof TestRecord.Header)) {
                    throw new IngestFormatException(IngestProblem.NOT_MANIFEST, 0);
                }
            });
        } catch (IngestFormatException refused) {
            throw failure(tool, refused, "it wrote a line that is not a test (" + refused.problem() + ")");
        }
        return tests;
    }

    private static FailureException failure(Tool tool, @Nullable Exception cause, String reason) {
        return cause == null
                ? new FailureException(ClientErrorCode.TESTS_DISCOVERY_FAILED, tool.language.token(), reason)
                : new FailureException(ClientErrorCode.TESTS_DISCOVERY_FAILED, cause, tool.language.token(), reason);
    }

    /** What is in {@code folder} and the folder itself, the deepest first; what a symbolic link or a junction leads to is not among it. */
    private static List<Path> below(Path folder) throws IOException {
        List<Path> found = new ArrayList<>();
        try (DirectoryStream<Path> children = Files.newDirectoryStream(folder)) {
            for (Path child : children) {
                BasicFileAttributes attributes = Files.readAttributes(child, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (attributes.isDirectory() && !PathGuards.isLinkOrReparse(attributes)) {
                    found.addAll(below(child));
                } else {
                    found.add(child);
                }
            }
        } catch (DirectoryIteratorException unreadable) {
            throw unreadable.getCause();
        }
        found.add(folder);
        return found;
    }

    /** Deletes the private work folder; what cannot be deleted stays behind alone, and the log says which and why. */
    static void deleteQuietly(Path work) {
        List<Path> entries;
        try {
            // a link that has taken the place of the folder or of one above it is refused
            PathGuards.requirePlainDirectories(work, true);
            entries = below(work);
        } catch (IOException unreadable) {
            LOG.warn("The private work folder {} of the discoverer could not be listed to delete it.", work, unreadable);
            return;
        }
        for (Path entry : entries) {
            try {
                Files.deleteIfExists(entry);
            } catch (IOException stillHeld) {
                LOG.warn("The private work file {} of the discoverer could not be deleted.", entry, stillHeld);
            }
        }
    }
}
