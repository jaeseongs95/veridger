// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileOwnerAttributeView;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.UserPrincipal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
import org.veridger.domain.value.Sha256;
import org.veridger.files.AclAccess;
import org.veridger.files.FileKind;
import org.veridger.files.FileModes;
import org.veridger.files.HeldFolder;
import org.veridger.files.NewFile;
import org.veridger.files.OwnedPath;
import org.veridger.files.PathGuards;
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
    private static final Pattern BUILD_FOLDER = Pattern.compile("[0-9a-f]{64}-[0-9a-f]{8}(-earlier)?");
    private static final String CACHE = "app.aot";
    private static final String DRIVER_SETTINGS = "jdbc-driver.yaml";
    private static final int COPY_BUFFER_BYTES = 64 * 1024;
    /**
     * One cache is about 160 MB (docs/release-notes/18.4.0.md). The limit keeps the account of the services, which makes the file
     * that is copied, from having root write as much as that account likes.
     */
    private static final long MAX_CACHE_BYTES = 1024L * 1024 * 1024;
    /** Room for the three training runs side by side beside the services and the database that run meanwhile. */
    private static final long MEMORY_TO_BUILD_AT_ONCE = 8L * 1024 * 1024 * 1024;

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
     * <p>The training runs with the rights of the caller, an administrator's, so a service is trained only with settings that no
     * other account can change and with {@code driver}; without them it gets no new cache. Where the services have an account
     * that the caller can run a program as, use {@link #buildAs}.
     *
     * @return the programs that got no cache
     */
    public static List<Uncached> build(HostCommands commands, Path lib, Path etc, String java, @Nullable TrainingDriver driver)
            throws InterruptedException {
        return build(commands, lib, etc, java, driver, null);
    }

    /**
     * As {@link #build}, with the services trained, and their caches tried, by a JVM of their own account, which reads the
     * settings exactly as the service does and can do no more than the service. Such a cache is for that account only: a JVM
     * of the caller never takes it.
     *
     * @param account the command that runs a program as the account of the services, to be put before it; empty where it is
     *                not known, and then no service gets a cache
     */
    public static List<Uncached> buildAs(HostCommands commands, Path lib, Path etc, String java, List<String> account)
            throws InterruptedException {
        return build(commands, lib, etc, java, null, List.copyOf(account));
    }

    private static List<Uncached> build(HostCommands commands, Path lib, Path etc, String java, @Nullable TrainingDriver driver,
            @Nullable List<String> account) throws InterruptedException {
        List<Program> programs = Arrays.stream(Program.values())
                .filter(program -> Files.isRegularFile(Path.of(program.argumentsFile(slashed(lib))), LinkOption.NOFOLLOW_LINKS))
                .toList();
        List<Callable<Built>> builds = programs.stream()
                .<Callable<Built>>map(program -> () -> {
                    try {
                        return build(commands, program, lib, etc, java, driver, account);
                    } catch (FileSystemException refused) {
                        return Built.refused(describe(refused));
                    } catch (IOException failure) {
                        return Built.FAILED;
                    }
                })
                .toList();
        List<Future<Built>> built;
        long memory = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class).getTotalMemorySize();
        try (ExecutorService workers = Executors.newFixedThreadPool(
                buildsAtOnce(Runtime.getRuntime().availableProcessors(), memory))) {
            built = workers.invokeAll(builds);
        }

        List<Uncached> incomplete = new ArrayList<>();
        for (int index = 0; index < programs.size(); index++) {
            Program program = programs.get(index);
            Built result = result(built.get(index));
            Path folder = result.folder();
            if (folder == null || !use(program, lib, folder)) {
                incomplete.add(new Uncached(program.id(), result.refusal()));
            }
        }
        return incomplete;
    }

    /**
     * A program that got no cache.
     *
     * @param program its id
     * @param refusal the path that was refused and why, or what else the host lacks; null after a training start that did not
     *                succeed
     */
    public record Uncached(String program, @Nullable String refusal) {
    }

    /** The folder of a build, or why there is none: a refusal, or null where the build or its training start failed. */
    private record Built(@Nullable Path folder, @Nullable String refusal) {

        private static final Built FAILED = new Built(null, null);

        private static Built of(Path folder) {
            return new Built(folder, null);
        }

        private static Built refused(String refusal) {
            return new Built(null, refusal);
        }
    }

    /**
     * What to tell about the programs that got no cache: a run that was refused something ends the same way when it is run
     * again, so only after a failed training start is another run advised.
     */
    public static String explain(List<Uncached> uncached) {
        Map<Optional<String>, List<String>> programs = new LinkedHashMap<>();
        uncached.forEach(each -> programs.computeIfAbsent(Optional.ofNullable(each.refusal()), _ -> new ArrayList<>())
                .add(each.program()));
        return programs.entrySet().stream()
                .map(entry -> "No AOT cache for " + String.join(", ", entry.getValue()) + ": " + entry.getKey()
                        .map(refusal -> refusal + ". Running the installer again changes nothing until this is put right.")
                        .orElse("the training start did not succeed. Run the installer of this release again to retry."))
                .collect(Collectors.joining(" "));
    }

    /** The path and what speaks against it, never anything that a file holds. */
    private static String describe(FileSystemException refused) {
        String reason = refused.getReason();
        return refused.getFile() + ": " + (reason != null ? reason : refused.getClass().getSimpleName());
    }

    /**
     * The programs are built side by side where that is faster: on one processor the training runs only take turns, and a host
     * with little memory keeps room for the services that run meanwhile.
     */
    static int buildsAtOnce(int processors, long totalMemory) {
        return processors > 1 && totalMemory >= MEMORY_TO_BUILD_AT_ONCE ? Program.values().length : 1;
    }

    private static Built result(Future<Built> built) throws InterruptedException {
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

    /** The folder of the build that the program is to start from, or why no cache could be made. */
    private static Built build(HostCommands commands, Program program, Path lib, Path etc, String java,
            @Nullable TrainingDriver driver, @Nullable List<String> account) throws IOException, InterruptedException {
        boolean service = program != Program.SERVER_TOOL;
        if (service && account != null && account.isEmpty()) {
            return Built.refused("this host offers no command to run a program as the account of the services");
        }
        // the command that a JVM which takes the cache of this program starts with: none for the caller itself
        List<String> as = service && account != null ? account : List.of();
        Path jar = lib.resolve(program.jar());
        Path programFolder = lib.resolve("run").resolve(program.id());
        Files.createDirectories(programFolder);
        String digest;
        try (InputStream content = Files.newInputStream(jar)) {
            digest = Sha256.ofStream(content).hex();
        }
        Path folder = programFolder.resolve(digest + "-" + UUID.randomUUID().toString().substring(0, 8));

        List<String> extract = new ArrayList<>(List.of(java));
        extract.addAll(JvmPreset.commandArguments());
        extract.addAll(List.of("-Djarmode=tools", "-jar", slashed(jar), "extract", "--destination", slashed(folder)));
        if (!run(commands, extract, programFolder).succeeded()) {
            FolderRemoval.remove(folder);
            return Built.FAILED;
        }

        List<String> options = service ? List.of(JvmPreset.SERVICE_OPTIONS.split(" ")) : JvmPreset.commandArguments();
        Path earlier = earlierBuild(programFolder, digest, folder).orElse(null);
        if (earlier != null && putInPlaceOf(earlier, folder)) {
            folder = earlier;
            if (!as.isEmpty()) {
                readableByTheServices(lib, folder);
            }
            if (accepts(commands, program, folder, java, options, as)) {
                return Built.of(folder);
            }
            Files.delete(folder.resolve(CACHE));
        }

        if (service && !as.isEmpty()) {
            readableByTheServices(lib, folder);
            if (trainAs(commands, program, lib, etc, java, options, folder, as)) {
                return Built.of(folder);
            }
            FolderRemoval.remove(folder);
            return Built.FAILED;
        }
        if (service) {
            Optional<String> refusal = driver == null
                    ? Optional.of("no JDBC driver of the installation is there to be read")
                    : refusalToTrain(program, lib, etc, driver);
            if (refusal.isPresent()) {
                FolderRemoval.remove(folder);
                return Built.refused(refusal.orElseThrow());
            }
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
            TrainingDriver trusted = Objects.requireNonNull(driver, "driver");
            // above every file: the driver that the caller trusts, never the one that the admin web registered
            train.add("--ledger.jdbc.driver.jar=" + slashed(trusted.jar()));
            train.add("--ledger.jdbc.driver.sha256=" + trusted.sha256());
            train.add("--ledger.jdbc.driver.class-name=" + trusted.className());
            if (program == Program.ADMIN) {
                train.add("--ledger.admin.driver-file=" + slashed(etc.resolve(DRIVER_SETTINGS)));
            }
        } else {
            train.add("--help");
        }
        boolean succeeded = run(commands, train, folder).succeeded();
        FolderRemoval.remove(temporary);

        if (!succeeded || !Files.isRegularFile(cache, LinkOption.NOFOLLOW_LINKS)) {
            FolderRemoval.remove(folder);
            return Built.FAILED;
        }
        return Built.of(folder);
    }

    /**
     * The training run of a service by its own account. The JVM writes into a folder of that account in the folder of the build,
     * which only the caller can change. The caller takes that folder back before it looks into it, and copies the cache into a
     * new file of its own, from a plain file that the account made. The account's services may run all the while, so nothing in
     * the folder is looked at before they can no longer reach it.
     */
    private static boolean trainAs(HostCommands commands, Program program, Path lib, Path etc, String java, List<String> options,
            Path folder, List<String> as) throws IOException, InterruptedException {
        Path output = Files.createTempDirectory(folder, "tmp");
        // open before the account has it: a folder that the account closed cannot be opened any more
        try (HeldFolder held = HeldFolder.open(output)) {
            UserPrincipal caller = Files.getOwner(output);
            // "... -u <account> --"
            UserPrincipal owner = output.getFileSystem().getUserPrincipalLookupService()
                    .lookupPrincipalByName(as.get(as.size() - 2));
            own(output, owner);
            Path made = output.resolve(CACHE);
            List<String> train = new ArrayList<>(as);
            train.add(java);
            train.addAll(options);
            train.add("-XX:AOTCacheOutput=" + slashed(made));
            train.add("-Djava.io.tmpdir=" + slashed(output));
            train.add("-Dspring.context.exit=onRefresh");
            train.addAll(List.of("-jar", slashed(folder.resolve(program.jar()))));
            train.add("--ledger.jdbc.pool-size=2");
            DeployLayout layout = layout(lib, etc);
            train.add("--spring.config.import=" + DeployRenderer.configImport(layout, service(program, layout)));
            boolean succeeded;
            try {
                succeeded = run(commands, train, folder).succeeded();
            } finally {
                takeBack(output, held, caller);
            }
            if (!succeeded || !Files.isRegularFile(made, LinkOption.NOFOLLOW_LINKS)
                    || !Objects.equals(Files.getOwner(made, LinkOption.NOFOLLOW_LINKS), owner)) {
                return false;
            }
            try (SeekableByteChannel cache = Files.newByteChannel(made, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
                return keepWhole(cache, folder.resolve(CACHE), MAX_CACHE_BYTES);
            }
        } finally {
            FolderRemoval.remove(output);
        }
    }

    /**
     * Makes a folder that another account had the caller's alone. The owner comes first: an account that still owns the folder
     * could change the mode again.
     */
    private static void takeBack(Path folder, HeldFolder held, UserPrincipal caller) throws IOException {
        own(folder, caller);
        held.makePrivate();
    }

    /**
     * Copies {@code from} into the new file {@code copy} as {@link #copyAsItStands} does. The file is left only when it is the
     * whole of it.
     */
    static boolean keepWhole(SeekableByteChannel from, Path copy, long maxBytes) throws IOException {
        OutputStream to = Files.newOutputStream(copy, StandardOpenOption.CREATE_NEW);
        boolean whole = false;
        try {
            try (to) {
                if (!copyAsItStands(from, to, maxBytes)) {
                    return false;
                }
            }
            whole = true;
            return true;
        } finally {
            if (!whole) {
                Files.deleteIfExists(copy);
            }
        }
    }

    /**
     * Copies as many bytes as {@code from} has when asked once, so that a writer that still holds the file open cannot make the
     * copy go on. A file of more than {@code maxBytes} is not copied at all.
     *
     * @return whether the file had just these bytes; not when it has more than {@code maxBytes}, ended before them or grew
     *         meanwhile
     */
    static boolean copyAsItStands(SeekableByteChannel from, OutputStream to, long maxBytes) throws IOException {
        long size = from.size();
        if (size > maxBytes) {
            return false;
        }
        ByteBuffer buffer = ByteBuffer.allocate(COPY_BUFFER_BYTES);
        long left = size;
        while (left > 0) {
            buffer.clear().limit((int) Math.min(buffer.capacity(), left));
            int read = from.read(buffer);
            if (read < 0) {
                return false;
            }
            left -= read;
            to.write(buffer.array(), 0, read);
        }
        return from.read(buffer.clear()) <= 0 && from.size() == size;
    }

    /** Gives {@code path} itself this owner, never what a link points to. */
    private static void own(Path path, UserPrincipal owner) throws IOException {
        Objects.requireNonNull(Files.getFileAttributeView(path, FileOwnerAttributeView.class, LinkOption.NOFOLLOW_LINKS),
                "a file system without owners").setOwner(owner);
    }

    /** An earlier build of the same JAR with a cache that no other account than this one or an administrator can change. */
    private static Optional<Path> earlierBuild(Path programFolder, String digest, Path fresh) throws IOException {
        try (DirectoryStream<Path> folders = Files.newDirectoryStream(programFolder)) {
            for (Path folder : folders) {
                String name = String.valueOf(folder.getFileName());
                Path cache = folder.resolve(CACHE);
                if (!Objects.equals(folder, fresh) && name.startsWith(digest + "-") && BUILD_FOLDER.matcher(name).matches()
                        && Files.isRegularFile(cache, LinkOption.NOFOLLOW_LINKS) && onlyOursToChange(folder)
                        && onlyOursToChange(cache)) {
                    return Optional.of(folder);
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Puts the fresh extraction where an earlier build is and gives it that build's cache. A cache holds the paths of the files
     * it was made with, so it serves only there; everything but its bytes is new, with what the folder of the program gives
     * today, such as the access of the accounts that the services have now.
     *
     * @return whether it did; not where the earlier build cannot be moved, as while a program runs from it
     */
    private static boolean putInPlaceOf(Path earlier, Path fresh) throws IOException {
        Path aside = fresh.resolveSibling(fresh.getFileName() + "-earlier");
        try {
            Files.move(earlier, aside, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException inUse) {
            return false;
        }
        Files.move(fresh, earlier, StandardCopyOption.ATOMIC_MOVE);
        // into a file that is made new; one that was cut short is refused when the JVM is asked
        try (InputStream bytes = Files.newInputStream(aside.resolve(CACHE), LinkOption.NOFOLLOW_LINKS)) {
            Files.copy(bytes, earlier.resolve(CACHE));
        }
        FolderRemoval.remove(aside);
        return true;
    }

    /** Whether the JVM takes the cache of the build: with {@code -XX:AOTMode=on} it does not start without it. */
    private static boolean accepts(HostCommands commands, Program program, Path folder, String java, List<String> options,
            List<String> as) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(as);
        command.add(java);
        command.addAll(options);
        command.addAll(List.of("-XX:AOTCache=" + slashed(folder.resolve(CACHE)), "-XX:AOTMode=on",
                "-cp", slashed(folder.resolve(program.jar())), "-version"));
        return run(commands, command, folder).succeeded();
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

    /** The settings that a training start imports: those of the service, without the folder that the admin web writes. */
    private static String configImport(Program program, Path lib, Path etc) {
        DeployLayout layout = layout(lib, etc);
        return DeployRenderer.configImport(layout, service(program, layout))
                .replace(",optional:file:" + layout.driverStateDirectory() + "/" + DRIVER_SETTINGS, "");
    }

    /**
     * Why a service is not trained, empty when nothing that its training start reads is reached through a link, cannot be looked
     * at or can be changed by another account than the caller's, the administrative ones and those that installed the secrets.
     */
    private static Optional<String> refusalToTrain(Program program, Path lib, Path etc, TrainingDriver driver) throws IOException {
        DeployLayout layout = layout(lib, etc);
        Service service = service(program, layout);
        Path secrets = Path.of(layout.secretDirectory());
        List<Path> read = new ArrayList<>(List.of(driver.jar()));
        Stream.of("application.yaml", service.settingsFile(), "local.yaml", DRIVER_SETTINGS).map(etc::resolve).forEach(read::add);
        read.add(secrets);
        try {
            // first, and with nobody else: only what an administrator alone can change says who installed the secrets
            requireUnchangeable(etc, Set.of());
            Set<UserPrincipal> installers = installers(secrets);
            for (Path path : read) {
                requireUnchangeable(path, installers);
            }
            for (var secretFolder : service.secretFolders()) {
                Path folder = Path.of(layout.secretFolder(secretFolder));
                // the folder before it is listed: a link in its place is refused, not walked
                if (requireUnchangeable(folder, installers).filter(BasicFileAttributes::isDirectory).isPresent()) {
                    // a configuration tree takes the files of the folders below too
                    for (Path path : tree(folder)) {
                        requireUnchangeable(path, installers);
                    }
                }
            }
        } catch (FileSystemException refused) {
            return Optional.of(describe(refused));
        }
        return Optional.empty();
    }

    /**
     * Refuses what is there at {@code path} when it is a link, is below one, or can be changed by another account, and what
     * cannot be looked at. Returns what is there.
     */
    private static Optional<BasicFileAttributes> requireUnchangeable(Path path, Set<UserPrincipal> alsoOwn) throws IOException {
        Optional<BasicFileAttributes> there = PathGuards.attributesIfPresent(path, LinkOption.NOFOLLOW_LINKS);
        if (there.isPresent()) {
            PathGuards.requireNoLinkAncestors(path);
            OwnedPath.require(path, alsoOwn);
        }
        return there;
    }

    /**
     * The persons that the secret directory lets change its ACL: on a file system with ACLs the installation makes the secrets
     * the installing user's, who is no one else to the host updater that runs as SYSTEM. A group is never one of them.
     */
    private static Set<UserPrincipal> installers(Path secrets) throws IOException {
        Set<UserPrincipal> installers = new LinkedHashSet<>();
        if (Files.isDirectory(secrets, LinkOption.NOFOLLOW_LINKS) && FileKind.of(secrets) == FileKind.ACL) {
            for (AclEntry entry : AclAccess.read(secrets)) {
                if (entry.type() == AclEntryType.ALLOW && entry.permissions().contains(AclEntryPermission.WRITE_ACL)
                        && !entry.flags().contains(AclEntryFlag.INHERIT_ONLY)
                        && !(entry.principal() instanceof GroupPrincipal)) {
                    installers.add(entry.principal());
                }
            }
        }
        return installers;
    }

    private static DeployLayout layout(Path lib, Path etc) {
        // the sources of a service depend on the settings folder alone
        return new DeployLayout(DeployLayout.Platform.LINUX, "veridger", slashed(lib), slashed(etc), "", null);
    }

    private static Service service(Program program, DeployLayout layout) {
        return program == Program.MCP ? Service.mcp(layout) : Service.admin(layout);
    }

    private static HostCommands.CommandResult run(HostCommands commands, List<String> command, Path folder)
            throws IOException, InterruptedException {
        return commands.run(new HostCommands.CommandSpec(command, folder, Map.of(),
                HostCommands.CommandSpec.MIGRATION_STRIPPED_PREFIXES, TRAINING_LIMIT, MAX_OUTPUT_BYTES, null, null));
    }

    /** The updater may run with a umask that would keep the services out; with ACLs the folders give what their parent gives. */
    private static void readableByTheServices(Path run) throws IOException {
        for (Path path : tree(run)) {
            FileModes.apply(path, Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
                    ? FileModes.WORLD_EXECUTABLE : FileModes.WORLD_READABLE);
        }
    }

    /** {@code folder} and all below it; a part that cannot be listed fails as every other access does. */
    private static List<Path> tree(Path folder) throws IOException {
        try (Stream<Path> paths = Files.walk(folder)) {
            return paths.toList();
        } catch (UncheckedIOException unlisted) {
            throw unlisted.getCause();
        }
    }

    /** One build and the folders above it; the other programs are built meanwhile, so their folders are not walked. */
    private static void readableByTheServices(Path lib, Path folder) throws IOException {
        Path run = lib.resolve("run");
        FileModes.apply(run, FileModes.WORLD_EXECUTABLE);
        FileModes.apply(run.resolve(String.valueOf(folder.getParent().getFileName())), FileModes.WORLD_EXECUTABLE);
        readableByTheServices(folder);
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
