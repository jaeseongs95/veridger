// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.database;

import org.veridger.cli.CliException;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.OperatorStepException;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.schema.SchemaVerifier;
import org.veridger.database.schema.UtcSessionCheck;

/**
 * The startup guard of the server applications, run by the command instead of at startup: the schema must be up to date
 * ({@link SchemaVerifier}, it only looks) and the JVM and the database session must run in UTC ({@link UtcSessionCheck}).
 * It cannot run at startup, because the command {@code migrate} has to start on a database that is not up to date. A
 * failure is the CLI refusal SCHEMA_NOT_READY (the reason names files and versions, never a secret). It exists only when
 * the CLI has its database. A configured schema that the account may not use is the operator's step instead
 * ({@code SCHEMA_NOT_USABLE}).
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
            throw refusal(notReady);
        }
        verified = true;
    }

    /**
     * The refusal of a command for a schema that is not ready: a configured schema that the account may not use is the
     * operator's step ({@code SCHEMA_NOT_USABLE}, exit code 3, naming the account and the schema, as setup does for the
     * application account); any other failure is {@code SCHEMA_NOT_READY}.
     */
    public static CliException refusal(InfrastructureException notReady) {
        if (notReady.code() == InfrastructureCode.SCHEMA_NOT_USABLE) {
            return new OperatorStepException(ErrorCode.SCHEMA_NOT_USABLE, notReady.args().toArray(String[]::new));
        }
        return new FailureException(ErrorCode.SCHEMA_NOT_READY, notReady, notReady.getMessage());
    }
}
