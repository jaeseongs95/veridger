// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import groovy.json.JsonException;
import groovy.json.JsonSlurper;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;
import org.jspecify.annotations.Nullable;

/**
 * One command for the way of the files in build/veridger to the ledger. The calls that register and sync them stay with the session
 * that may write to the ledger; this task does what stands around them, with the installed ledger-cli:
 *
 * <pre>
 * ./gradlew veridgerSend -Pveridger.cli=&lt;ledger-cli.jar&gt;                                  checks every file, prints size and sha256
 * ./gradlew veridgerSend -Pveridger.cli=&lt;ledger-cli.jar&gt; -Pveridger.staging=&lt;file&gt;  sends the file that the saved answer is about
 * </pre>
 *
 * <p>The answer of the ledger holds the ticket of the transfer, so it is named as a file and never written to the log.
 */
@UntrackedTask(because = "the ledger and the installed ledger-cli are no files of the build")
public abstract class VeridgerSend extends DefaultTask {

    private static final List<String> SUITES = List.of("java", "admin-web", "js", "python", "scripts", "frameworks");

    /** A file for the ledger and the command of ledger-cli that takes it. */
    private record LedgerFile(Path path, String command) {
    }

    /** The path of the installed ledger-cli.jar. */
    @Internal
    public abstract Property<String> getCli();

    /** The path of the saved answer of the ledger, when a file is sent. */
    @Internal
    public abstract Property<String> getStaging();

    /** The folder of the files. */
    @Internal
    public abstract DirectoryProperty getFolder();

    /** The folder that the two paths are relative to. */
    @Internal
    public abstract DirectoryProperty getBaseDirectory();

    @TaskAction
    void send() throws IOException, InterruptedException {
        if (!getCli().isPresent()) {
            throw new GradleException("name the installed ledger-cli.jar with -Pveridger.cli");
        }
        Path base = getBaseDirectory().get().getAsFile().toPath();
        Path folder = getFolder().get().getAsFile().toPath();
        String cli = base.resolve(getCli().get()).toString();
        List<LedgerFile> written = written(folder);
        if (!getStaging().isPresent()) {
            if (written.isEmpty()) {
                throw new GradleException("no file for the ledger in " + folder);
            }
            for (LedgerFile file : written) {
                run(cli, file, "plan", List.of(), base);
            }
            return;
        }
        Path answer = base.resolve(getStaging().get());
        String wanted = sha256Of(answer);
        List<LedgerFile> named = new ArrayList<>();
        for (LedgerFile file : written) {
            if (sha256(file.path()).equals(wanted)) {
                named.add(file);
            }
        }
        if (named.isEmpty()) {
            throw new GradleException("no file in " + folder + " has the SHA-256 that the answer names");
        }
        for (LedgerFile file : named) {
            run(cli, file, "send", List.of("--staging=" + answer), base);
        }
    }

    /** The files of the folder that a run wrote; the others are named in the log. */
    private List<LedgerFile> written(Path folder) {
        List<LedgerFile> written = new ArrayList<>();
        for (String suite : SUITES) {
            for (LedgerFile file : List.of(new LedgerFile(folder.resolve(suite + "-manifest.ndjson"), "tests-sync"),
                    new LedgerFile(folder.resolve(suite + "-results.ndjson"), "tests-upload"))) {
                if (Files.isRegularFile(file.path())) {
                    written.add(file);
                } else {
                    getLogger().warn("not written by a run: {}", file.path());
                }
            }
        }
        return written;
    }

    /** The SHA-256 that the answer names, read where ledger-cli reads it: {@code upload}, {@code data.upload}, or the answer itself. */
    private static @Nullable String sha256Of(Path answer) {
        Object root;
        try {
            root = new JsonSlurper().parse(answer.toFile(), StandardCharsets.UTF_8.name());
        } catch (JsonException e) {
            // its message quotes the text of the file, which may hold the ticket, so it goes no further
            throw new GradleException("the answer of the ledger is no JSON: " + answer);
        }
        Object upload = member(root, "upload");
        if (upload == null) {
            upload = member(member(root, "data"), "upload");
        }
        return member(upload == null ? root : upload, "sha256") instanceof String sha256 ? sha256 : null;
    }

    private static @Nullable Object member(@Nullable Object json, String name) {
        return json instanceof Map<?, ?> object ? object.get(name) : null;
    }

    private static String sha256(Path file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java platform has SHA-256", e);
        }
        try (InputStream in = new DigestInputStream(Files.newInputStream(file), digest)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private void run(String cli, LedgerFile file, String step, List<String> options, Path base) throws IOException, InterruptedException {
        List<String> words = Stream.concat(Stream.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-jar", cli,
                file.command(), step, file.path().toString()), options.stream()).toList();
        Process process = new ProcessBuilder(words).directory(base.toFile()).redirectErrorStream(true).start();
        process.getOutputStream().close();
        try (var lines = process.inputReader(StandardCharsets.UTF_8)) {
            lines.lines().forEach(line -> getLogger().quiet(line));
        }
        if (process.waitFor() != 0) {
            throw new GradleException("ledger-cli " + file.command() + " refused " + file.path());
        }
    }
}
