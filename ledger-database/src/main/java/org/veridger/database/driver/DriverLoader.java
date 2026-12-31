// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.sql.Driver;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;
import org.veridger.files.FileModes;
import org.springframework.stereotype.Component;
import org.veridger.files.PinnedDirectory;

/**
 * The driver boundary: the only place of the product that loads classes from a path and uses reflection. It checks
 * the registered jar (path, kind, digest, archive), loads the named class in an isolated class loader, and creates the
 * driver. The user supplies the jar; no database driver is on the product's class path.
 *
 * <p>Who may write the jar or its directory, who owns them, and whether the jar is reached through a link are <b>not</b>
 * checked: the personal edition trusts the whole PC, even against another operating system account of it, so a jar in a
 * folder that other accounts may change (the default of a folder on a data volume on Windows) loads, and a link to a jar is
 * followed. What is checked is that the file is what it is registered as: an absolute, normalized path without a
 * placeholder, a regular file (the target of a link) that is readable, an archive that opens, the bytes of one open
 * channel, and the digest of the registration.
 *
 * <p>The jar is opened once and copied piece by piece, whatever its size, from that open channel to a private
 * copy (a temporary file; on a file system with POSIX permissions it is created with {@code rw-------} through
 * {@link FileModes#creation} of {@code ledger-files}, elsewhere with the default of {@link Files#createTempFile}, which the
 * documentation says may be more restrictive than {@code File.createTempFile} but does not fix). The digest is taken of the
 * copy, and the class loader opens the copy only after the digest is the registered one. A swap of the
 * registered file between the check and the load (a time-of-check to time-of-use race) therefore cannot change what
 * runs. The copy is deleted when the {@link RegisteredDriver} is closed, and only then: it is not handed to
 * {@link java.io.File#deleteOnExit}, whose list the JDK keeps until the JVM ends and offers no way to shorten, so a process
 * that loads and closes a driver again and again (a read of a backup copy, a check of a registration) would grow that list
 * by one path for every load. A {@link URLClassLoader} opens an URL, not a byte array, so the copy is the file it opens.
 *
 * <p>Standard API used: {@link Files#newByteChannel(Path, Set, java.nio.file.attribute.FileAttribute[])},
 * {@link Channels#newInputStream}
 * (<a href="https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/nio/channels/Channels.html">Channels</a>) and
 * {@link Files#createTempFile(String, String, java.nio.file.attribute.FileAttribute[])}
 * (<a href="https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/nio/file/Files.html">Files</a>), and
 * {@link URLClassLoader}
 * (<a href="https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/net/URLClassLoader.html">URLClassLoader</a>).
 *
 * <p>Why this is code of ours and not Spring Boot's (principle 8.2, "a reflection that must be written is confined to
 * one place"): Boot's {@code DataSource} autoconfiguration creates the driver by class name from the application class
 * path ({@code spring.datasource.driver-class-name}), and the product ships no driver on that class path. The driver is
 * a jar that the user registers at run time, which has to be opened in a class loader of its own so that nothing of the
 * driver is visible to the rest of the product. Loading a class from a path ({@link URLClassLoader}), asking whether it is
 * a {@code java.sql.Driver} and creating it ({@code Class.forName}, {@code Constructor.newInstance}) are therefore all
 * done here, and nowhere else. The class is a {@code @Component} so that the registration checks and the data source are
 * made with an injected loader; a {@code Condition}, which runs before any bean exists, makes one with {@code new}.
 */
@Component
@Slf4j
public class DriverLoader {

    /** The name of the private copy; the jar suffix is what a class path entry looks like. */
    private static final String COPY_PREFIX = "veridger-driver-";
    private static final String COPY_SUFFIX = ".jar";

    /** A Spring property placeholder: it would be resolved when the registration file is read back. */
    private static final String PLACEHOLDER_START = "${";

    /** The loaded driver and the digest of the bytes it was loaded from. */
    private record Opened(RegisteredDriver driver, Sha256 digest) {
    }

    /**
     * The folder of the private copies; {@code null}, the answer of the loader of the product, is the default
     * temporary-file directory of the JVM. Only a test of this package answers a folder of its own: a test that counts the
     * copies of its own loader cannot count them in the temporary-file directory, which every test JVM of a build and
     * every other process of the account share. The method is package-private, so no class outside this package changes
     * where the copies go.
     */
    @Nullable Path copyDirectory() {
        return null;
    }

    /**
     * Loads the registered driver.
     *
     * @throws InfrastructureException DRIVER_NOT_CONFIGURED when nothing is registered, DRIVER_INVALID when what is
     *         registered cannot be used (missing or changed jar, not an archive, wrong class)
     */
    public RegisteredDriver load(DriverRegistration registration) {
        Path jar = registration.jar();
        String className = registration.className();
        String sha256 = registration.sha256();
        boolean hasJar = jar != null;
        boolean hasClass = className != null && !className.isBlank();
        if (!hasJar && !hasClass) {
            throw new InfrastructureException(InfrastructureCode.DRIVER_NOT_CONFIGURED,
                    List.of("no ledger.jdbc.driver.jar and ledger.jdbc.driver.class-name are set; "
                            + "register a driver with the driver-register command"));
        }
        if (jar == null || className == null || className.isBlank()) {
            throw invalid(ErrorPhrase.DRIVER_SETTING_MISSING
                    .text(hasJar ? "ledger.jdbc.driver.class-name" : "ledger.jdbc.driver.jar"));
        }
        if (sha256 == null) {
            throw invalid(ErrorPhrase.DRIVER_SETTING_MISSING.text("ledger.jdbc.driver.sha256"));
        }
        return open(jar, className, sha256).driver();
    }

    /**
     * Checks a jar and a class for registration (before anything is stored) and returns the registration with the
     * digest of the jar. It loads the class exactly as {@link #load} does and closes the loader again.
     */
    public DriverRegistration describe(Path jar, String className, @Nullable String url, Instant registeredAt) {
        Opened opened = open(jar, className, null);
        try (RegisteredDriver driver = opened.driver()) {
            driver.requireAccepts(url);
        }
        return new DriverRegistration(jar, className, opened.digest().hex(), registeredAt);
    }

    /**
     * The one way a jar is opened: path checks, a private copy made first, the jar opened once and copied ({@link #copyJar}),
     * digest of the copy (against {@code expectedDigest} when it is given), load. Whatever fails after the copy was made removes it.
     */
    private Opened open(Path jar, String className, @Nullable String expectedDigest) {
        requireUsablePath(jar);
        Path copy = createPrivateCopy();
        boolean handedOver = false;
        try {
            copyJar(jar, copy);
            Sha256 actual = digestOf(copy);
            if (expectedDigest != null && !Objects.equals(actual.hex(), expectedDigest)) {
                throw invalid(ErrorPhrase.DRIVER_DIGEST_MISMATCH.text(jar, expectedDigest, actual.hex()));
            }
            RegisteredDriver driver = instantiate(copy, jar, className);
            handedOver = true;
            return new Opened(driver, actual);
        } finally {
            if (!handedOver) {
                deleteCopy(copy);
            }
        }
    }

    private static void requireUsablePath(Path jar) {
        if (!jar.isAbsolute()) {
            throw invalid(ErrorPhrase.DRIVER_PATH_NOT_ABSOLUTE.text(jar));
        }
        if (!Objects.equals(jar, jar.normalize())) {
            throw invalid(ErrorPhrase.DRIVER_PATH_DOT_SEGMENTS.text(jar));
        }
        if (jar.toString().contains(PLACEHOLDER_START)) {
            throw invalid(ErrorPhrase.DRIVER_PATH_PLACEHOLDER.text(jar));
        }
        if (Files.isDirectory(jar)) {
            throw invalid(ErrorPhrase.DRIVER_PATH_IS_DIRECTORY.text(jar));
        }
        if (!Files.isRegularFile(jar)) {
            throw invalid(ErrorPhrase.DRIVER_JAR_MISSING.text(jar));
        }
        if (!Files.isReadable(jar)) {
            throw invalid(ErrorPhrase.DRIVER_JAR_UNREADABLE.text(jar));
        }
    }

    /**
     * Opens the jar once (a link is followed to the file it points at) and copies the bytes from that open channel
     * ({@link Files#newByteChannel(Path, Set, java.nio.file.attribute.FileAttribute[])}, {@link Channels#newInputStream}).
     * There is no second open of the path, so a file that is swapped for another after the open is not the one that is read.
     * Who may write the jar or its directory, and who owns them, is not looked at (see the class comment).
     *
     * <p>The JDK gives the attributes of a path and not of an open channel, so they are read by path right after the open,
     * before a byte is read, and again after the read: the file must still be the same one (the file key where the file
     * system has one, the size and the modification time), or the jar is refused as changed while it was read.
     */
    private static void copyJar(Path jar, Path copy) {
        try (SeekableByteChannel channel = Files.newByteChannel(jar, StandardOpenOption.READ)) {
            BasicFileAttributes opened = Files.readAttributes(jar, BasicFileAttributes.class);
            if (!opened.isRegularFile()) {
                throw invalid(ErrorPhrase.DRIVER_JAR_NOT_REGULAR.text(jar));
            }
            long length = 0;
            byte[] piece = new byte[8192];
            try (InputStream in = Channels.newInputStream(channel); OutputStream out = openCopy(copy)) {
                for (int read = in.read(piece); read >= 0; read = in.read(piece)) {
                    write(out, piece, read);
                    length += read;
                }
            }
            BasicFileAttributes after = Files.readAttributes(jar, BasicFileAttributes.class);
            boolean same = Objects.equals(opened.fileKey(), after.fileKey()) && opened.size() == after.size()
                    && length == after.size() && Objects.equals(opened.lastModifiedTime(), after.lastModifiedTime());
            if (!same) {
                throw invalid(ErrorPhrase.DRIVER_JAR_CHANGED.text(jar));
            }
        } catch (IOException e) {
            throw new InfrastructureException(InfrastructureCode.DRIVER_INVALID,
                    List.of(ErrorPhrase.DRIVER_CANNOT_READ.text(jar)), e);
        }
    }

    /**
     * An empty temporary file that only its owner can read and write (on a file system with POSIX permissions the
     * permissions are given at creation, so the file never exists with wider ones). The bytes are written later,
     * after the checks.
     */
    private Path createPrivateCopy() {
        Path copyDirectory = copyDirectory();
        try {
            Path copy = copyDirectory == null
                    ? Files.createTempFile(COPY_PREFIX, COPY_SUFFIX,
                            FileModes.creation(defaultTempDirectory(), FileModes.PRIVATE))
                    : Files.createTempFile(copyDirectory, COPY_PREFIX, COPY_SUFFIX,
                            FileModes.creation(copyDirectory, FileModes.PRIVATE));
            // by its real path, so that a link that takes the place of a folder of it later is not followed when it is deleted
            return PinnedDirectory.real(copy);
        } catch (IOException e) {
            throw new InfrastructureException(InfrastructureCode.DRIVER_INVALID,
                    List.of(ErrorPhrase.DRIVER_COPY_NOT_MADE.text()), e);
        }
    }

    private static Path defaultTempDirectory() {
        String configured = System.getProperty("java.io.tmpdir");
        return Path.of(configured == null || configured.isBlank() ? "." : configured);
    }

    private static OutputStream openCopy(Path copy) {
        try {
            return Files.newOutputStream(copy);
        } catch (IOException e) {
            throw notWritten(e);
        }
    }

    private static void write(OutputStream copy, byte[] piece, int length) {
        try {
            copy.write(piece, 0, length);
        } catch (IOException e) {
            throw notWritten(e);
        }
    }

    private static InfrastructureException notWritten(IOException cause) {
        return new InfrastructureException(InfrastructureCode.DRIVER_INVALID,
                List.of(ErrorPhrase.DRIVER_COPY_NOT_WRITTEN.text()), cause);
    }

    private static Sha256 digestOf(Path copy) {
        try (InputStream in = Files.newInputStream(copy)) {
            return Sha256.ofStream(in);
        } catch (IOException e) {
            throw new InfrastructureException(InfrastructureCode.DRIVER_INVALID,
                    List.of(ErrorPhrase.DRIVER_COPY_NOT_READ.text()), e);
        }
    }

    /** Loads {@code className} from the private copy; {@code registered} is the jar the messages name. */
    private static RegisteredDriver instantiate(Path copy, Path registered, String className) {
        try (ZipFile archive = new ZipFile(copy.toFile())) {
            if (archive.size() == 0) {
                throw invalid(ErrorPhrase.DRIVER_ARCHIVE_EMPTY.text(registered));
            }
        } catch (ZipException e) {
            throw new InfrastructureException(InfrastructureCode.DRIVER_INVALID,
                    List.of(ErrorPhrase.DRIVER_NOT_ARCHIVE.text(registered)), e);
        } catch (IOException e) {
            throw new InfrastructureException(InfrastructureCode.DRIVER_INVALID,
                    List.of(ErrorPhrase.DRIVER_CANNOT_READ.text(registered)), e);
        }
        URLClassLoader loader = null;
        try {
            URL url = copy.toUri().toURL();
            // an isolated loader whose parent is the platform loader: the driver sees the JDK and its own jar, never the
            // classes of the product (and the product never sees the driver's classes except through java.sql.Driver)
            loader = new URLClassLoader(new URL[] {url}, ClassLoader.getPlatformClassLoader());
            Class<?> type = Class.forName(className, false, loader);
            if (!Driver.class.isAssignableFrom(type)) {
                throw invalid(ErrorPhrase.DRIVER_CLASS_NOT_DRIVER.text(className));
            }
            Constructor<?> constructor = type.getConstructor();
            return new RegisteredDriver((Driver) constructor.newInstance(), loader, copy);
        } catch (ClassNotFoundException e) {
            closeQuietly(loader);
            throw new InfrastructureException(InfrastructureCode.DRIVER_INVALID,
                    List.of(ErrorPhrase.DRIVER_CLASS_NOT_IN_JAR.text(className, registered)), e);
        } catch (NoSuchMethodException e) {
            closeQuietly(loader);
            throw new InfrastructureException(InfrastructureCode.DRIVER_INVALID,
                    List.of(ErrorPhrase.DRIVER_CLASS_NO_CONSTRUCTOR.text(className)), e);
        } catch (InvocationTargetException | InstantiationException | IllegalAccessException
                | LinkageError | MalformedURLException e) {
            closeQuietly(loader);
            throw new InfrastructureException(InfrastructureCode.DRIVER_INVALID,
                    List.of(ErrorPhrase.DRIVER_CLASS_NOT_INSTANTIABLE.text(className, e)), e);
        } catch (InfrastructureException e) {
            closeQuietly(loader);
            throw e;
        }
    }

    /** Deletes the private copy of a jar (the class loader that opened it must be closed first: Windows holds it). */
    static void deleteCopy(Path copy) {
        try {
            PinnedDirectory.discard(copy);
        } catch (IOException e) {
            LOG.warn("cannot delete the private copy {} of a driver jar; it is left in the temporary-file directory", copy,
                    e);
        }
    }

    private static void closeQuietly(@Nullable URLClassLoader loader) {
        if (loader == null) {
            return;
        }
        try {
            loader.close();
        } catch (IOException e) {
            LOG.warn("cannot close the class loader of the driver jar; the original failure follows", e);
        }
    }

    private static InfrastructureException invalid(String reason) {
        return new InfrastructureException(InfrastructureCode.DRIVER_INVALID, List.of(reason));
    }
}
