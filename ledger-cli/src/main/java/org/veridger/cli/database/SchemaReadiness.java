// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.database;

import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.schema.SchemaVerifier;
import org.veridger.database.schema.UtcSessionCheck;

/**
 * The startup guard of the server applications, run by the command instead of at startup: the schema must be up to date
 * ({@link SchemaVerifier}, it only looks) and the JVM and the database session must run in UTC ({@link UtcSessionCheck}).
 * It cannot run at startup, because the command {@code migrate} has to start on a database that is not up to date. A
 * failure is the CLI refusal SCHEMA_NOT_READY (the reason names files and versions, never a secret). It exists only when
 * the CLI has its database.
 */
public final class SchemaReadiness {

    private final SchemaVerifier verifier;
    private final UtcSessionCheck utcCheck;
    private final SchemaProperties properties;
    private boolean verified;

    public SchemaReadiness(SchemaVerifier verifier, UtcSessionCheck utcCheck, SchemaProperties properties) {
        this.verifier = verifier;
        this.utcCheck = utcCheck;
        this.properties = properties;
    }

    /** The schema of the ledger as configured ({@code ledger.schema.name}), or {@code null} for the default schema of the account. */
    public String schemaName() {
        return properties.name();
    }

    /** Checks once per process; a failed check is repeated by the next call. */
    public synchronized void require() {
        if (verified) {
            return;
        }
        try {
            verifier.verify();
            if (properties.requireUtc()) {
                utcCheck.verify();
            }
        } catch (InfrastructureException notReady) {
            throw new FailureException(ErrorCode.SCHEMA_NOT_READY, notReady, notReady.getMessage());
        }
        verified = true;
    }
}
