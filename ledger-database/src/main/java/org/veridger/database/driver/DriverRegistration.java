// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import java.nio.file.Path;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * The registered JDBC driver ({@code ledger.jdbc.driver.*}, read from the registration file through
 * {@code spring.config.import}): where the jar is, which class is the driver, and the SHA-256 of the jar at the time
 * it was registered. The product ships no driver; the user supplies and registers one.
 *
 * @param jar          absolute path of the driver jar (one file, not a glob); a value that is not a path stops the
 *                     binding, a relative one is refused when the driver is loaded
 * @param className    the {@code java.sql.Driver} class inside the jar
 * @param sha256       SHA-256 of the jar (64 lower-case hex characters)
 * @param registeredAt when it was registered (UTC), informational
 */
public record DriverRegistration(@Nullable Path jar, @Nullable String className, @Nullable String sha256,
        @Nullable Instant registeredAt) {
}
