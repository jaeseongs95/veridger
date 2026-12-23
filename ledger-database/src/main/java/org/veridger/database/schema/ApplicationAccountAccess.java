// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.schema;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.InfrastructureException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;

/**
 * Whether the application account can use the ledger schema: the one account of the MCP server, the admin web and the owner
 * commands. {@code setup} runs as the owner account (the DDL account) and makes the schema, so it cannot tell by its own
 * connection whether the application account, which the servers connect as, may use it; this asks the application account
 * itself, over a connection of its own, the question the servers ask at their start ({@link SchemaVerifier}: the history table
 * must be visible and up to date). The account and its password are made by the operator, and its rights are given only when
 * {@code setup} or {@code migrate} is told the account (see {@code db-templates/dml-grants.sql}), so a "no" is the operator's to
 * fix and the answer is a plain boolean; the reason is in the log, never the password.
 */
public final class ApplicationAccountAccess {

    private static final Logger LOG = LoggerFactory.getLogger(ApplicationAccountAccess.class);
    /** What is shown for an account that is not configured. */
    private static final String NOT_CONFIGURED = "(not configured)";

    private final @Nullable String account;
    private final @Nullable SchemaVerifier verifier;

    /**
     * @param account  the name of the application account, or null when none is configured (the answer is then no)
     * @param verifier the verifier over the connections of the application account, not those of the run (its repository
     *                 is made over that account's data source by the configuration that makes this object)
     */
    public ApplicationAccountAccess(@Nullable String account, @Nullable SchemaVerifier verifier) {
        this.account = account == null || account.isBlank() ? null : account;
        this.verifier = verifier;
    }

    /** The answer for a run in which no application account is configured: always no. */
    public static ApplicationAccountAccess notConfigured() {
        return new ApplicationAccountAccess(null, null);
    }

    /** The name of the application account, for a message. */
    public String account() {
        return account == null ? NOT_CONFIGURED : account;
    }

    /** True when the application account can connect and see the schema history table the way the servers do at their start. */
    public boolean canUseSchema() {
        if (account == null) {
            LOG.warn("no application account is configured (ledger.jdbc.username), so it cannot be asked about the schema");
            return false;
        }
        try {
            Objects.requireNonNull(verifier, "verifier").verify();
            return true;
        } catch (InfrastructureException | DataAccessException cannot) {
            LOG.warn("the application account {} cannot use the ledger schema: {}", account, cannot, cannot);
            return false;
        }
    }
}
