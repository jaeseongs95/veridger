// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Injectable boundary for the database steps executed by {@link HostUpdateApplyService}, defaulting to
 * {@link HostDatabaseUpdate}.
 */
public interface HostUpdateDatabaseOperations {

    /** What an update needs: a schema migration, or only the jars. */
    enum Plan {
        MIGRATE,
        JARS_ONLY
    }

    /**
     * Plans whether candidate JARs require a schema migration or only JAR replacement. A database server that the migration
     * would refuse is refused here, before the services stop.
     */
    Plan plan(Path lib, Path candidate, Path etc) throws IOException;

    /** Creates a database backup inside {@code backup} before schema migration begins. */
    void backup(Path lib, Path backup) throws IOException, InterruptedException;

    /** Applies schema migrations for {@code candidate}, recording logs inside {@code backup}. */
    void migrate(Path lib, Path candidate, Path backup) throws IOException, InterruptedException;
}
