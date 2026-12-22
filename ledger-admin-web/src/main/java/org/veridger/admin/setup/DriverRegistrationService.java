// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.setup;

import java.nio.file.Path;
import java.time.Clock;
import java.util.Objects;
import org.veridger.application.admin.DriverAuditService;
import org.veridger.database.driver.DriverRegistrar;
import org.veridger.database.driver.DriverRegistration;
import org.veridger.database.driver.DriverRegistrationFile;
import org.veridger.database.driver.LedgerJdbcProperties;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.OwnerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * Registers the JDBC driver the user supplies. Checking a jar runs code of it ({@link DriverRegistrar} loads the
 * class and creates the driver), so the jar may come from one directory only, {@code ledger.admin.driver-directory}:
 * the path is resolved with {@link Path#toRealPath} (symbolic links and {@code ..} resolved) and must be inside the real
 * allowed directory ({@link Path#startsWith}) before any class is loaded. Then the jar and the driver class are checked
 * exactly as the products load them: absolute path, regular readable file, archive that opens, the class is a
 * {@code java.sql.Driver} that accepts the configured JDBC URL. Only after that, and after the SHA-256 of the jar is
 * taken, is the registration file replaced. A refused registration leaves the file as it was. The running pool does not
 * change: the new driver is used after the next start.
 *
 * <p>A jar path that contains a dollar sign followed by a left brace is refused: Spring would resolve it as a property
 * placeholder when the registration file is read back through the configuration.
 *
 * <p>Every refusal about the jar or the class (not in the allowed directory, missing, unreadable, not an archive, wrong
 * class, any failure of the loader) is the one {@link DriverRegistrar#REFUSED_REASON}. The web client so learns nothing
 * about which files exist or why one is refused. The specific reason goes to the server log only.
 *
 * <p>Standard API: {@link Path#toRealPath} and {@link Path#startsWith}.
 */
@Service
public class DriverRegistrationService {

    private static final Logger LOG = LoggerFactory.getLogger(DriverRegistrationService.class);

    /** Whether a driver is registered: the file holds one ({@link Present}) or nothing is registered yet ({@link None}). */
    public sealed interface Registration {

        /** The driver the registration file holds. */
        record Present(DriverRegistrationFile.Entry entry) implements Registration {
        }

        /** Nothing is registered yet. */
        record None() implements Registration {
        }
    }

    /** The driver in use, the registered one, and whether they differ (the products have to be restarted). */
    public record State(DriverRegistration effective, Registration registered, boolean restartRequired) {
    }

    private final DriverRegistrationFile file;
    private final DriverRegistrar registrar;
    private final Clock clock;
    private final ObjectProvider<DriverAuditService> audit;
    private final LedgerJdbcProperties jdbc;

    /**
     * @param audit the audit rows of a registration, a service of its own transaction; absent in setup mode, where there is
     *              no database
     */
    public DriverRegistrationService(DriverRegistrationFile file, DriverRegistrar registrar, LedgerJdbcProperties jdbc,
            Clock clock, ObjectProvider<DriverAuditService> audit) {
        this.file = file;
        this.registrar = registrar;
        this.jdbc = jdbc;
        this.clock = clock;
        this.audit = audit;
    }

    /**
     * Registers the driver for the signed-in owner. The file is a thing a transaction cannot roll back, so it is not
     * written inside one (principle 4.4): after the checks, {@link DriverRegistrationFile#register} writes the new file
     * next to the old one outside any transaction, the audit row of the owner's trail is written and committed by a method
     * of {@link DriverAuditService} (its own transaction), and the old file is replaced by the new one only after that
     * commit. A commit that fails leaves the registration file as it was (and no row); a replacement that fails after the
     * commit is an error to the caller and the row stays, it records the attempt. In setup mode there is no database and so
     * no trail: the registration is logged at WARN with the owner and the digest instead, and the file is replaced at once.
     *
     * <p>Not to be called inside a transaction: the file registration refuses that. This method opens none.
     *
     * @param actor the owner who registers it ({@code token:owner}, or the OpenID Connect identity)
     * @throws InfrastructureException DRIVER_INVALID with the jar or the class missing from the form (naming the
     *         field), or with {@link DriverRegistrar#REFUSED_REASON} when the jar or the class cannot be used; INTERNAL_ERROR when the
     *         file cannot be written or cannot replace the old one
     */
    public DriverRegistration register(String jar, String className, OwnerIdentity actor) {
        DriverRegistration registration = registrar.check(jar, className, clock.instant());
        DriverAuditService writer = audit.getIfAvailable();
        String detail = "jar=" + registration.jar() + " sha256=" + registration.sha256();
        if (writer == null) {
            LOG.warn("driver registered by {}: {} {} (setup mode has no database, so there is no row of the owner's audit "
                    + "trail)", actor.value(), registration.className(), DriverRegistrar.printable(detail));
            file.register(registration, () -> { });
            return registration;
        }
        String registeredClass = Objects.requireNonNull(registration.className(), "className");
        file.register(registration, () -> writer.recordRegistered(actor, registeredClass, detail));
        return registration;
    }

    public State state() {
        Registration registered = file.read().<Registration>map(Registration.Present::new)
                .orElseGet(Registration.None::new);
        DriverRegistration effective = jdbc.driver();
        boolean restartRequired = switch (registered) {
            case Registration.Present present -> !sameDriver(present.entry(), effective);
            case Registration.None _ -> false;
        };
        return new State(effective, registered, restartRequired);
    }

    private static boolean sameDriver(DriverRegistrationFile.Entry registered, DriverRegistration effective) {
        return effective.jar() != null && Objects.equals(registered.jar(), effective.jar().toString())
                && Objects.equals(registered.className(), effective.className())
                && Objects.equals(registered.sha256(), effective.sha256());
    }
}
