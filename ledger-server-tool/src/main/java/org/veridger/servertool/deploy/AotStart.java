// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import lombok.experimental.Accessors;
import org.jspecify.annotations.Nullable;
import org.veridger.attestation.Sha256Hex;
import org.veridger.files.FileModes;
import org.veridger.files.NewFile;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PinnedDirectory.NewFileMode;
import org.veridger.servertool.FolderRemoval;

/**
 * How a server program of an installation starts: the services and the operator run {@code java @<lib>/run/<program>.args}. That
 * argument file has a fixed path and names either the installed JAR, or the extracted copy of it with the AOT cache that a training
 * run on this host made (<a href="https://docs.spring.io/spring-boot/reference/packaging/aot-cache.html">Spring Boot: AOT Cache</a>).
 * A JVM that cannot use a cache starts without it.
 *
 * <p>Whoever replaces an installed JAR first points the argument files back at the installed JARs ({@link #reset}), so that an
 * interruption at any moment leaves a file that starts what is installed. The caches are built ({@link #build}) once the new
 * services run and are healthy, so that nobody waits for them, and are used from the next start on. Each build has a folder of
 * its own, so the argument file of before stays usable until {@link #removeUnused}.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class AotStart {

    private static final Duration TRAINING_LIMIT = Duration.ofMinutes(15);
    private static final long MAX_OUTPUT_BYTES = 256 * 1024;
    private static final Pattern BUILD_FOLDER = Pattern.compile("[0-9a-f]{64}-[0-9a-f]{8}");

    /** The programs of an installation that start through an argument file. */
    @Getter
    @Accessors(fluent = true)
    @RequiredArgsConstructor
    enum Program {
        MCP("mcp", DeployLayout.MCP_JAR),
        ADMIN("admin", DeployLayout.ADMIN_JAR),
        SERVER_TOOL("server-tool", DeployLayout.SERVER_TOOL_JAR);

        private final String id;
        private final String jar;

        /** The argument file of this program in the installation whose JARs are in {@code lib}. */
        String argumentsFile(String lib) {
            return lib + "/run/" + id + ".args";
        }
    }

    /** The argument files as they are before a cache is made: each names the installed JAR. */
    static List<RenderedFile> rendered(DeployLayout layout) {
        return Arrays.stream(Program.values())
                .map(program -> new RenderedFile(program.argumentsFile(layout.lib()),
                        arguments(null, layout.lib() + "/" + program.jar()), encoding()))
                .toList();
    }

    /** The java launcher reads an argument file in the encoding of the host, which on Windows is its ANSI code page. */
    private static Charset encoding() {
        return Charset.forName(System.getProperty("native.encoding"));
    }

    private static String arguments(@Nullable String cache, String jar) {
        StringBuilder text = new StringBuilder();
        Text.line(text, Text.GENERATED);
        if (cache != null) {
            Text.line(text, "\"-XX:AOTCache=" + cache + "\"");
            // a cache that the JVM refuses is reported in the log, never on the standard output of the program
            Text.line(text, "-Xlog:disable");
            Text.line(text, "-Xlog:all=warning:stderr");
        }
        Text.line(text, "-jar");
        Text.line(text, "\"" + jar + "\"");
        return text.toString();
    }

    /**
     * Points every argument file that there is at the installed JAR.
     *
     * @return what each of them said, for {@link #restore}
     */
    public static Map<Path, byte[]> reset(Path lib) throws IOException {
        Map<Path, byte[]> previous = new LinkedHashMap<>();
        for (Program program : Program.values()) {
            Path file = Path.of(program.argumentsFile(slashed(lib)));
            if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                previous.put(file, Files.readAllBytes(file));
                write(file, arguments(null, slashed(lib.resolve(program.jar()))).getBytes(encoding()));
            }
        }
        return previous;
    }

    /** Puts back what {@link #reset} returned, when the JARs of that time are installed again. */
    public static void restore(Map<Path, byte[]> previous) throws IOException {
        for (Map.Entry<Path, byte[]> file : previous.entrySet()) {
            write(file.getKey(), file.getValue());
        }
    }

    /**
     * Extracts each installed program that has an argument file, makes its AOT cache with the settings of the installation and
     * switches the argument file to them. Only a training start that succeeded, which shows that the extracted program starts with
     * these settings, switches it; otherwise the program keeps starting from its installed JAR. The services may run meanwhile: a
     * training start takes no port and ends before anything of the program writes.
     *
     * @return the programs that got no cache
     */
    public static List<String> build(HostCommands commands, Path lib, Path etc, String java) throws InterruptedException {
        List<String> incomplete = new ArrayList<>();
        for (Program program : Program.values()) {
            Path file = Path.of(program.argumentsFile(slashed(lib)));
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            try {
                if (!build(commands, program, lib, etc, java, file)) {
                    incomplete.add(program.id());
                }
            } catch (IOException failure) {
                incomplete.add(program.id());
            }
        }
        return incomplete;
    }

    private static boolean build(HostCommands commands, Program program, Path lib, Path etc, String java, Path file)
            throws IOException, InterruptedException {
        Path jar = lib.resolve(program.jar());
        Path programFolder = lib.resolve("run").resolve(program.id());
        Files.createDirectories(programFolder);
        Path folder = programFolder.resolve(
                Sha256Hex.of(Files.readAllBytes(jar)) + "-" + UUID.randomUUID().toString().substring(0, 8));

        List<String> extract = new ArrayList<>(List.of(java));
        extract.addAll(JvmPreset.commandArguments());
        extract.addAll(List.of("-Djarmode=tools", "-jar", slashed(jar), "extract", "--destination", slashed(folder)));
        if (!run(commands, extract, programFolder).succeeded()) {
            FolderRemoval.remove(folder);
            return false;
        }

        Path cache = folder.resolve("app.aot");
        // what the training run leaves behind as temporary files goes with this folder
        Path temporary = Files.createDirectories(folder.resolve("tmp"));
        boolean service = program != Program.SERVER_TOOL;
        List<String> train = new ArrayList<>(List.of(java));
        train.addAll(service ? List.of(JvmPreset.SERVICE_OPTIONS.split(" ")) : JvmPreset.commandArguments());
        train.add("-XX:AOTCacheOutput=" + slashed(cache));
        train.add("-Djava.io.tmpdir=" + slashed(temporary));
        if (service) {
            // the application stops when its beans are made: before the web server and the runners that write
            train.add("-Dspring.context.exit=onRefresh");
        }
        train.addAll(List.of("-jar", slashed(folder.resolve(program.jar()))));
        if (service) {
            // beside the running services, which have their pools open: the start needs next to none
            train.add("--ledger.jdbc.pool-size=2");
            train.add("--spring.config.import=" + configImport(program, lib, etc));
        } else {
            train.add("--help");
        }
        boolean succeeded = run(commands, train, folder).succeeded();
        FolderRemoval.remove(temporary);

        if (!succeeded || !Files.isRegularFile(cache, LinkOption.NOFOLLOW_LINKS)) {
            FolderRemoval.remove(folder);
            return false;
        }
        readableByTheServices(lib.resolve("run"));
        write(file, arguments(slashed(cache), slashed(folder.resolve(program.jar()))).getBytes(encoding()));
        return true;
    }

    private static String configImport(Program program, Path lib, Path etc) {
        // the sources of a service depend on the settings folder alone
        DeployLayout layout = new DeployLayout(DeployLayout.Platform.LINUX, "veridger", slashed(lib), slashed(etc), "", null);
        return DeployRenderer.configImport(layout, program == Program.MCP ? Service.mcp(layout) : Service.admin(layout));
    }

    private static HostCommands.CommandResult run(HostCommands commands, List<String> command, Path folder)
            throws IOException, InterruptedException {
        return commands.run(new HostCommands.CommandSpec(command, folder, Map.of(),
                HostCommands.CommandSpec.MIGRATION_STRIPPED_PREFIXES, TRAINING_LIMIT, MAX_OUTPUT_BYTES, null, null));
    }

    /** The updater may run with a umask that would keep the services out; with ACLs the folders give what their parent gives. */
    private static void readableByTheServices(Path run) throws IOException {
        try (Stream<Path> paths = Files.walk(run)) {
            for (Path path : (Iterable<Path>) paths::iterator) {
                FileModes.apply(path, Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
                        ? FileModes.WORLD_EXECUTABLE : FileModes.WORLD_READABLE);
            }
        }
    }

    /** Removes the folders of the builds that no argument file names, and nothing else. */
    public static void removeUnused(Path lib) throws IOException {
        for (Program program : Program.values()) {
            Path programFolder = lib.resolve("run").resolve(program.id());
            Path file = Path.of(program.argumentsFile(slashed(lib)));
            if (!Files.isDirectory(programFolder, LinkOption.NOFOLLOW_LINKS) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            // the names that are looked for are ASCII, which a one-byte decoding finds in a file of any encoding
            String used = Files.readString(file, StandardCharsets.ISO_8859_1);
            try (DirectoryStream<Path> builds = Files.newDirectoryStream(programFolder)) {
                for (Path build : builds) {
                    String name = String.valueOf(build.getFileName());
                    if (BUILD_FOLDER.matcher(name).matches() && !used.contains("/" + name + "/")) {
                        FolderRemoval.remove(build);
                    }
                }
            }
        }
    }

    private static void write(Path file, byte[] content) throws IOException {
        try (PinnedDirectory folder = PinnedDirectory.open(file.toAbsolutePath().getParent().toRealPath())) {
            folder.writeAtomic(String.valueOf(file.getFileName()),
                    NewFile.of(NewFileMode.WORLD_READABLE).over(NewFile.Existing.ANY_FILE), out -> out.write(content));
        }
    }

    private static String slashed(Path path) {
        return path.toString().replace('\\', '/');
    }
}
