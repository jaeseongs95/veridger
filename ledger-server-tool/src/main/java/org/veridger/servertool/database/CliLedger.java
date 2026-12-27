// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.database;

import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.veridger.commandline.FailureException;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.servertool.ServerErrorCode;

/**
 * The door of the owner commands to the ledger: the actor of the audit trail and the door that turns a refusal of the ledger into the CLI's refusal ({@link LedgerRefusals}). A command
 * asks for the service that it needs itself, so that none is made that the command does not use. It exists only when a usable JDBC driver is registered (see {@link CliLedgerConfiguration}, which imports it as a component under its
 * condition), so a command that asks for it and finds none reports DRIVER_NOT_CONFIGURED.
 */
@RequiredArgsConstructor
public final class CliLedger {

    private final CliActor actor;
    private final SchemaReadiness readiness;
    private final LedgerRefusals refusals;

    /** The audit actor {@code cli:<process user>}. */
    public OwnerIdentity actor() {
        return actor.current();
    }

    /**
     * Runs the work on the ledger after the schema was checked. A business refusal of the ledger is the CLI refusal
     * LEDGER_REFUSED (its code and, for a validation failure, the first field and reason; never an input value); a database
     * failure is DATABASE_FAILED (the cause is in the log).
     */
    public <T> T call(Supplier<T> work) {
        return call(LedgerRefusals.Context.GENERIC, work);
    }

    /** As {@link #call(Supplier)}, with a refusal of the ledger translated for what the owner was doing ({@code context}). */
    public <T> T call(LedgerRefusals.Context context, Supplier<T> work) {
        readiness.require();
        try {
            return work.get();
        } catch (LedgerException refused) {
            throw refusals.translate(refused, context);
        } catch (DataAccessException failure) {
            throw new FailureException(ServerErrorCode.DATABASE_FAILED, failure);
        }
    }
}
