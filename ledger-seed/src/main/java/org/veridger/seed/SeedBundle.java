// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.seed;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.veridger.files.FileProtection;
import org.veridger.files.ProcessAccount;

/**
 * The seed bundle: the initial data of a new installation, the default common codes and the defaults of the installation, as
 * the build wrote them into one H2 file ({@link SeedBuilder}). The bundle is read once, on the first question, and then lives
 * in memory; nothing is written to it. H2 only gives the data its format: the data is moved into the ledger database, which is
 * always a DBMS that the operator installs, by {@code ledger-cli setup}.
 */
public final class SeedBundle {

    /** The name of the bundle file, and of the class path resource it is packed as. */
    public static final String RESOURCE = "ledger-seed.mv.db";

    private static final Map<String, String> READ_ONLY_OPTIONS = Map.of(
            "ACCESS_MODE_DATA", "r",
            "IFEXISTS", "TRUE");

    private record Content(List<SeedCode> codes, Map<String, String> defaults) {
    }

    @FunctionalInterface
    interface TempDirectoryOpener {

        TempDirectory open() throws IOException;
    }

    @FunctionalInterface
    interface DirectoryRemover {

        void remove(Path directory) throws IOException;
    }

    @FunctionalInterface
    interface DirectoryVerifier {

        void verify(Path directory) throws IOException;
    }

    /** AutoCloseable owner-private temporary directory so cleanup errors are attached via {@code addSuppressed}. */
    static final class TempDirectory implements AutoCloseable {

        private final Path path;
        private final DirectoryRemover remover;

        TempDirectory(Path path, DirectoryRemover remover) {
            this.path = path;
            this.remover = remover;
        }

        Path path() {
            return path;
        }

        static TempDirectory create() throws IOException {
            return create(parseTempParent(System.getProperty("java.io.tmpdir")));
        }

        static TempDirectory create(Path parent) throws IOException {
            Path realParent = validateTempParent(parent);
            FileProtection protection = FileProtection.select(
                    realParent.getFileSystem(),
                    fileSystem -> new FileProtection.Acl(ProcessAccount.principal(fileSystem)))
                    .orElseThrow(() -> new IOException(
                            "no user-private temporary directory available: file system supports neither POSIX nor ACL"));
            return createProtected(realParent, protection,
                    dir -> verifyProtection(dir, protection), SeedBundle::removeTree);
        }

        static TempDirectory createProtected(Path realParent, FileProtection protection,
                DirectoryVerifier verifier, DirectoryRemover remover) throws IOException {
            Path directory = Files.createTempDirectory(realParent, "ledger-seed", protection.directoryAttributes());
            try {
                verifier.verify(directory);
                return new TempDirectory(directory, remover);
            } catch (IOException failure) {
                try {
                    remover.remove(directory);
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }

        static void verifyProtection(Path directory, FileProtection protection) throws IOException {
            Optional<FileProtection.Exposure> exposure = protection.settle(directory, false);
            if (exposure.isPresent()) {
                throw new IOException("temporary seed directory is exposed: " + exposure.orElseThrow());
            }
            BasicFileAttributes created = Files.readAttributes(
                    directory, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (isNotPlainDirectory(created)) {
                throw new IOException("temporary seed directory is not a regular directory: " + directory);
            }
        }

        @Override
        public void close() throws IOException {
            remover.remove(path);
        }
    }

    private final Supplier<Content> source;
    private Content content;

    private SeedBundle(Supplier<Content> source) {
        this.source = source;
    }

    /** The bundle that is packed with the program: the resource {@value #RESOURCE} of the class path. */
    public static SeedBundle packaged() {
        return packaged(SeedBundle.class.getClassLoader());
    }

    static SeedBundle packaged(ClassLoader loader) {
        return packaged(loader, TempDirectory::create);
    }

    static SeedBundle packaged(ClassLoader loader, TempDirectoryOpener opener) {
        return new SeedBundle(() -> readPackaged(loader, opener));
    }

    /** The bundle in a file of the file system (the build output, a test). */
    public static SeedBundle ofFile(Path file) {
        return new SeedBundle(() -> read(file));
    }

    /** The codes of the seed, in their sort order. */
    public synchronized List<SeedCode> codes() {
        return content().codes();
    }

    /** The defaults of the installation by name. */
    public synchronized Map<String, String> installDefaults() {
        return content().defaults();
    }

    /**
     * One default of the installation.
     *
     * @throws SeedUnavailableException when the bundle has no such default
     */
    public String installDefault(String name) {
        String value = installDefaults().get(name);
        if (value == null) {
            throw new SeedUnavailableException("the seed bundle has no install default named " + name);
        }
        return value;
    }

    /** The digest of the codes ({@link SeedDigest}). */
    public String digest() {
        return SeedDigest.of(codes());
    }

    private Content content() {
        if (content == null) {
            content = source.get();
        }
        return content;
    }

    /** The resource is copied to a temporary directory (H2 opens a file, not a jar entry) that is removed again. */
    private static Content readPackaged(ClassLoader loader, TempDirectoryOpener opener) {
        try (InputStream stream = loader.getResourceAsStream(RESOURCE)) {
            if (stream == null) {
                throw new SeedUnavailableException("the seed bundle " + RESOURCE + " is not on the class path of the program");
            }
            try (TempDirectory temp = opener.open()) {
                Path file = temp.path().resolve(RESOURCE);
                Files.copy(stream, file);
                return read(file);
            }
        } catch (IOException e) {
            throw new SeedUnavailableException("the seed bundle cannot be copied for reading: " + e.getMessage(), e);
        }
    }

    static Path parseTempParent(String configured) throws IOException {
        if (configured == null || configured.isBlank()) {
            throw new IOException("no user-private temporary directory available for reading the seed bundle");
        }
        rejectUnsafePathText(configured);
        return Path.of(configured);
    }

    static Path validateTempParent(Path parent) throws IOException {
        if (parent == null) {
            throw new IOException("temporary parent directory must not be null");
        }
        rejectUnsafePathText(parent.toString());
        Path absolute = parent.toAbsolutePath().normalize();
        rejectUnsafePathText(absolute.toString());
        Path root = absolute.getRoot();
        // Inspect every ancestor segment without following symlinks or NTFS junctions/reparse points.
        Path current = root;
        for (Path part : absolute) {
            current = current.resolve(part);
            BasicFileAttributes attrs = Files.readAttributes(
                    current, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (isNotPlainDirectory(attrs)) {
                throw new IOException("temporary parent contains a symbolic link, junction, or non-directory: " + current);
            }
        }
        Path real = absolute.toRealPath();
        rejectUnsafePathText(real.toString());
        return real;
    }

    private static void rejectUnsafePathText(String text) throws IOException {
        if (SeedDatabase.isUncOrDevicePrefix(text) || SeedDatabase.hasDelimiterOrControl(text)) {
            throw new IOException("temporary directory path is unsafe: " + text);
        }
    }

    private static boolean isNotPlainDirectory(BasicFileAttributes attrs) {
        return !attrs.isDirectory() || attrs.isSymbolicLink() || attrs.isOther();
    }

    private static Content read(Path file) {
        try (Connection connection = SeedDatabase.open(file, READ_ONLY_OPTIONS);
                Statement statement = connection.createStatement()) {
            List<SeedCode> codes = new ArrayList<>();
            try (ResultSet rows = statement.executeQuery(SeedSchema.CODE_SELECT)) {
                while (rows.next()) {
                    codes.add(new SeedCode(rows.getString(1), rows.getString(2), rows.getString(3), rows.getString(4),
                            rows.getString(5), rows.getString(6), rows.getInt(7), rows.getString(8)));
                }
            }
            Map<String, String> defaults = new LinkedHashMap<>();
            try (ResultSet rows = statement.executeQuery(SeedSchema.DEFAULT_SELECT)) {
                while (rows.next()) {
                    defaults.put(rows.getString(1), rows.getString(2));
                }
            }
            return new Content(List.copyOf(codes), Collections.unmodifiableMap(defaults));
        } catch (SQLException e) {
            throw new SeedUnavailableException("the seed bundle " + file + " cannot be read: " + e.getMessage(), e);
        }
    }

    /** Recursively deletes {@code target} without following symbolic links or reparse points. */
    static void removeTree(Path target) throws IOException {
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        BasicFileAttributes attrs = Files.readAttributes(target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!isNotPlainDirectory(attrs)) {
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(target)) {
                for (Path entry : entries) {
                    removeTree(entry);
                }
            }
        }
        Files.deleteIfExists(target);
    }
}
