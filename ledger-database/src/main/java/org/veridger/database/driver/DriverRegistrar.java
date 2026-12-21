// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The checks of a driver registration that the admin web and the CLI share, so that both refuse exactly the same jars.
 * Checking a jar runs code of it ({@link DriverLoader#describe} loads the class and creates the driver), so the jar may
 * come from one allowed directory only: the path is resolved with {@link Path#toRealPath} (symbolic links and {@code ..}
 * resolved) and must be inside the real allowed directory ({@link Path#startsWith}) before any class is loaded. Then the
 * jar and the driver class are checked exactly as the products load them (absolute path, regular readable file, archive that
 * opens, the class is a {@code java.sql.Driver} that accepts the configured JDBC URL) and the SHA-256 of the jar is taken.
 * Writing the registration (and the audit row of the owner's trail) is the business of the caller; this class changes
 * nothing.
 *
 * <p>A jar path that contains a dollar sign followed by a left brace is refused: Spring would resolve it as a property
 * placeholder when the registration file is read back through the configuration.
 *
 * <p>Every refusal about the jar or the class (not in the allowed directory, missing, unreadable, not an archive, wrong
 * class, any failure of the loader) is the one {@link #REFUSED_REASON}, so that a web client learns nothing about which
 * files exist or why one is refused. The specific reason goes to the server log only.
 *
 * <p>Standard API: {@link Path#toRealPath} and {@link Path#startsWith}
 * (<a href="https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/nio/file/Path.html">https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/nio/file/Path.html</a>).
 */
public final class DriverRegistrar {

    /** The one reason a client gets for a jar or class that cannot be used, whatever the cause is. */
    public static final String REFUSED_REASON = "the jar or the class cannot be used for a driver";

    private static final Logger LOG = LoggerFactory.getLogger(DriverRegistrar.class);

    /** A Spring property placeholder start. */
    private static final String PLACEHOLDER_START = "${";

    /** Control characters of user input are not written to the log as they are (they would forge log lines). */
    private static final Pattern CONTROL_CHARACTER = Pattern.compile("\\p{Cntrl}");

    /** Windows DOS reserved device names that must be rejected before any filesystem resolution. */
    private static final Set<String> RESERVED_DEVICE_NAMES = Set.of(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");

    private final DriverLoader loader;
    private final @Nullable String jdbcUrl;
    private final Path allowedDirectory;

    /**
     * @param loader           the loader that loads the class of a jar to check it
     * @param jdbcUrl          the configured JDBC URL the driver has to accept (may be absent when none is configured)
     * @param allowedDirectory the one directory a driver jar must be in
     */
    public DriverRegistrar(DriverLoader loader, @Nullable String jdbcUrl, Path allowedDirectory) {
        this.loader = loader;
        this.jdbcUrl = jdbcUrl;
        this.allowedDirectory = allowedDirectory;
    }

    /**
     * Checks the jar and the class and describes the registration (nothing is stored).
     *
     * @throws InfrastructureException DRIVER_INVALID with the jar or the class missing (naming the field), with
     *         {@link EmbeddedDatabaseRefusal#REASON} when the JDBC URL or the class names the embedded database H2, or with
     *         {@link #REFUSED_REASON} when the jar or the class cannot be used
     */
    public DriverRegistration check(@Nullable String jar, @Nullable String className, Instant registeredAt) {
        // the embedded database is never the ledger database: decided before any file is looked at (and so before any code runs)
        EmbeddedDatabaseRefusal.require(jdbcUrl, className);
        if (jar == null || jar.isBlank()) {
            throw new InfrastructureException(InfrastructureCode.DRIVER_INVALID, List.of("the jar path is missing"));
        }
        if (className == null || className.isBlank()) {
            throw new InfrastructureException(InfrastructureCode.DRIVER_INVALID,
                    List.of("the driver class name is missing"));
        }
        Path real = insideTheAllowedDirectory(jar.strip());
        try {
            return loader.describe(real, className.strip(), jdbcUrl, registeredAt);
        } catch (InfrastructureException e) {
            LOG.warn("the driver registration of {} was refused by the loader", printable(real.toString()), e);
            throw refused();
        }
    }

    /** Text that is safe for a log line (control characters replaced). */
    public static String printable(String text) {
        return CONTROL_CHARACTER.matcher(text).replaceAll("?");
    }

    /**
     * The real path of the jar, which is inside the real allowed directory.
     *
     * @throws InfrastructureException DRIVER_INVALID with {@link #REFUSED_REASON} otherwise
     */
    private Path insideTheAllowedDirectory(String jar) {
        if (jar.contains(PLACEHOLDER_START) || jar.indexOf('\0') >= 0) {
            LOG.warn("the driver registration of {} was refused: the jar path contains a placeholder or NUL byte",
                    printable(jar));
            throw refused();
        }
        if (isUncOrDevicePrefix(jar)) {
            LOG.warn("the driver registration of {} was refused: UNC or device paths are forbidden", printable(jar));
            throw refused();
        }
        try {
            Path path = Path.of(jar);
            if (!path.isAbsolute()) {
                LOG.warn("the driver registration of {} was refused: the jar path is not absolute", printable(jar));
                throw refused();
            }
            Path normalized = path.normalize();
            if (containsReservedDeviceName(normalized)) {
                LOG.warn("the driver registration of {} was refused: reserved Windows device name",
                        printable(jar));
                throw refused();
            }
            Path allowed = allowedDirectory.toRealPath();
            Path allowedNormalized = allowedDirectory.toAbsolutePath().normalize();
            if (!normalized.startsWith(allowed) && !normalized.startsWith(allowedNormalized)) {
                LOG.warn("the driver registration of {} was refused: the jar is not inside the allowed directory {}",
                        printable(normalized.toString()), printable(allowed.toString()));
                throw refused();
            }
            Path real = path.toRealPath();
            if (!real.startsWith(allowed)) {
                LOG.warn("the driver registration of {} was refused: the jar is not inside the allowed directory {}",
                        printable(real.toString()), printable(allowed.toString()));
                throw refused();
            }
            if (real.toString().contains(PLACEHOLDER_START)) {
                LOG.warn("the driver registration of {} was refused: the real jar path contains a placeholder",
                        printable(real.toString()));
                throw refused();
            }
            return real;
        } catch (InvalidPathException | IOException e) {
            LOG.warn("the driver registration of {} was refused: the jar or the allowed directory cannot be resolved",
                    printable(jar), e);
            throw refused();
        }
    }

    private static boolean isUncOrDevicePrefix(String rawPath) {
        return rawPath.length() >= 2 && isSlash(rawPath.charAt(0)) && isSlash(rawPath.charAt(1));
    }

    private static boolean isSlash(char ch) {
        return ch == '\\' || ch == '/';
    }

    static boolean containsReservedDeviceName(Path normalized) {
        for (Path segment : normalized) {
            String name = segment.toString();
            int dot = name.indexOf('.');
            String base = (dot >= 0 ? name.substring(0, dot) : name).stripTrailing().toUpperCase(Locale.ROOT);
            if (RESERVED_DEVICE_NAMES.contains(base)) {
                return true;
            }
        }
        return false;
    }

    private static InfrastructureException refused() {
        return new InfrastructureException(InfrastructureCode.DRIVER_INVALID, List.of(REFUSED_REASON));
    }
}
