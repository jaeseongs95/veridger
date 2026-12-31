// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;
import org.veridger.attestation.Sha256Hex;
import org.veridger.files.FileModes;
import org.veridger.files.NewFile;
import org.veridger.files.OwnedPath;
import org.veridger.files.PinnedDirectory;
import org.veridger.files.PinnedDirectory.NewFileMode;
import org.veridger.servertool.FolderRemoval;

import com.sun.management.OperatingSystemMXBean;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import lombok.experimental.Accessors;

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
    private static final String CACHE = "app.aot";
    /** The training runs of the three programs take about this much together. */
    private static final long MEMORY_TO_BUILD_AT_ONCE = 4L * 1024 * 1024 * 1024;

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
     * Extracts each installed program that has an argument file, gives it an AOT cache for the settings of the installation and
     * switches the argument file to them. The cache of an earlier build of the same JAR stays in use while the JVM accepts it
     * with these options; otherwise a training run makes one. Only a training start that succeeded, which shows that the
     * extracted program starts with these settings, makes a cache; a program without one keeps starting from its installed JAR.
     * The services may run meanwhile: a training start takes no port and ends before anything of the program writes.
     *
     * @return the programs that got no cache
     */
    public static List<String> build(HostCommands commands, Path lib, Path etc, String java) throws InterruptedException {
        List<Program> programs = Arrays.stream(Program.values())
                .filter(program -> Files.isRegularFile(Path.of(program.argumentsFile(slashed(lib))), LinkOption.NOFOLLOW_LINKS))
                .toList();
        List<Callable<Optional<Path>>> builds = programs.stream()
                .<Callable<Optional<Path>>>map(program -> () -> {
                    try {
                        return build(commands, program, lib, etc, java);
                    } catch (IOException failure) {
                        return Optional.empty();
                    }
                })
                .toList();
        List<Future<Optional<Path>>> built;
        long memory = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class).getTotalMemorySize();
        try (ExecutorService workers = Executors.newFixedThreadPool(
                buildsAtOnce(Runtime.getRuntime().availableProcessors(), memory))) {
            built = workers.invokeAll(builds);
        }

        List<String> incomplete = new ArrayList<>();
        for (int index = 0; index < programs.size(); index++) {
            Program program = programs.get(index);
            Optional<Path> folder = result(built.get(index));
            if (!folder.map(made -> use(program, lib, made)).orElse(false)) {
                incomplete.add(program.id());
            }
        }
        return incomplete;
    }

    /**
     * The programs are built side by side where that is faster: on one processor the training runs only take turns, and a host
     * with little memory keeps room for the services that run meanwhile.
     */
    static int buildsAtOnce(int processors, long totalMemory) {
        return processors > 1 && totalMemory >= MEMORY_TO_BUILD_AT_ONCE ? Program.values().length : 1;
    }

    private static Optional<Path> result(Future<Optional<Path>> built) throws InterruptedException {
        try {
            return built.get();
        } catch (ExecutionException failure) {
            throw new IllegalStateException("the cache of a program could not be made", failure.getCause());
        }
    }

    /** Lets the services read the build and points the argument file of the program at it. */
    private static boolean use(Program program, Path lib, Path folder) {
        try {
            readableByTheServices(lib.resolve("run"));
            write(Path.of(program.argumentsFile(slashed(lib))),
                    arguments(slashed(folder.resolve(CACHE)), slashed(folder.resolve(program.jar()))).getBytes(encoding()));
            return true;
        } catch (IOException failure) {
            return false;
        }
    }

    /** The folder of the build that the program is to start from, empty where no cache could be made. */
    private static Optional<Path> build(HostCommands commands, Program program, Path lib, Path etc, String java)
            throws IOException, InterruptedException {
        Path jar = lib.resolve(program.jar());
        Path programFolder = lib.resolve("run").resolve(program.id());
        Files.createDirectories(programFolder);
        String digest = Sha256Hex.of(Files.readAllBytes(jar));
        Path folder = programFolder.resolve(digest + "-" + UUID.randomUUID().toString().substring(0, 8));

        List<String> extract = new ArrayList<>(List.of(java));
        extract.addAll(JvmPreset.commandArguments());
        extract.addAll(List.of("-Djarmode=tools", "-jar", slashed(jar), "extract", "--destination", slashed(folder)));
        if (!run(commands, extract, programFolder).succeeded()) {
            FolderRemoval.remove(folder);
            return Optional.empty();
        }

        boolean service = program != Program.SERVER_TOOL;
        List<String> options = service ? List.of(JvmPreset.SERVICE_OPTIONS.split(" ")) : JvmPreset.commandArguments();
        Optional<Path> earlier = earlierBuild(commands, program, folder, digest, java, options);
        if (earlier.isPresent()) {
            FolderRemoval.remove(folder);
            return earlier;
        }

        Path cache = folder.resolve(CACHE);
        // what the training run leaves behind as temporary files goes with this folder
        Path temporary = Files.createDirectories(folder.resolve("tmp"));
        List<String> train = new ArrayList<>(List.of(java));
        train.addAll(options);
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
            return Optional.empty();
        }
        return Optional.of(folder);
    }

    /**
     * An earlier build of the same JAR whose cache this JVM still takes. A cache holds the paths, sizes and times of the files it
     * was made with, so it serves only where it is: its files must be the ones of the fresh extraction, and no other account may
     * be able to change them. The JVM itself says whether it takes the cache: with {@code -XX:AOTMode=on} it does not start without.
     */
    private static Optional<Path> earlierBuild(HostCommands commands, Program program, Path fresh, String digest, String java,
            List<String> options) throws IOException, InterruptedException {
        List<Path> builds = new ArrayList<>();
        try (DirectoryStream<Path> folders = Files.newDirectoryStream(fresh.getParent())) {
            for (Path folder : folders) {
                String name = String.valueOf(folder.getFileName());
                if (!Objects.equals(folder, fresh) && name.startsWith(digest + "-") && BUILD_FOLDER.matcher(name).matches()) {
                    builds.add(folder);
                }
            }
        }
        for (Path folder : builds) {
            if (!sameProgram(folder, fresh)) {
                continue;
            }
            List<String> accept = new ArrayList<>(List.of(java));
            accept.addAll(options);
            accept.addAll(List.of("-XX:AOTCache=" + slashed(folder.resolve(CACHE)), "-XX:AOTMode=on",
                    "-cp", slashed(folder.resolve(program.jar())), "-version"));
            if (run(commands, accept, folder).succeeded()) {
                return Optional.of(folder);
            }
        }
        return Optional.empty();
    }

    private static boolean sameProgram(Path build, Path fresh) throws IOException {
        Path cache = build.resolve(CACHE);
        if (!Files.isRegularFile(cache, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        Set<Path> expected = files(fresh);
        Set<Path> found = files(build);
        found.remove(Path.of(CACHE));
        if (!found.equals(expected) || !onlyOursToChange(build) || !onlyOursToChange(cache)) {
            return false;
        }
        for (Path file : expected) {
            Path kept = build.resolve(file);
            if (!onlyOursToChange(kept) || Files.mismatch(kept, fresh.resolve(file)) != -1) {
                return false;
            }
        }
        return true;
    }

    /** Everything but the folders, relative to {@code root}; links are not followed. */
    private static Set<Path> files(Path root) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(path -> !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
                    .map(root::relativize)
                    .collect(Collectors.toCollection(HashSet::new));
        }
    }

    /** Whether {@code path} is no link, is this account's or an administrator's, and no other account can change it. */
    private static boolean onlyOursToChange(Path path) throws IOException {
        try {
            OwnedPath.require(path);
            return true;
        } catch (FileSystemException refused) {
            return false;
        }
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
