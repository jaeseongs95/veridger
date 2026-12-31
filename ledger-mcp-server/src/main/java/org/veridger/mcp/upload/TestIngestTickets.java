// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.upload;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Qualifier;
import org.veridger.application.attachment.ConditionalOnAttachments;
import org.springframework.stereotype.Component;
import org.veridger.application.LedgerIdConfiguration;
import tools.jackson.databind.json.JsonMapper;

/**
 * Proof that an author staged a file of test results with {@code ledger_test_results}. It is the only credential of
 * {@code POST /tests/ingest-chunk} and {@code GET /tests/ingest-chunk} (header {@code X-Veridger-Upload}), and it is bound to
 * the author, the staged file and its declared size and SHA-256. It expires when the staged file is given up; calling
 * {@code ledger_test_results} again with the same run key and file answers the same file with a new ticket, and the transfer
 * resumes from the chunk the server holds.
 */
@Component
@ConditionalOnAttachments
public class TestIngestTickets {

    private static final String PURPOSE = "test_ingest";

    private final SignedTickets signed;

    public TestIngestTickets(Clock clock, JsonMapper json, @Qualifier(LedgerIdConfiguration.RANDOM) SecureRandom random) {
        this.signed = new SignedTickets(clock, json, random);
    }

    /** A ticket for the staged file {@code ingestId} that holds until {@code until}, the time the file is given up. */
    public Ticket issue(String author, String ingestId, long size, String sha256, Instant until) {
        return issue(author, ingestId, size, sha256, until, null);
    }

    /** Variant binding a CI credential id so chunk transfers re-verify that exact CI credential in the database. */
    public Ticket issue(String author, String ingestId, long size, String sha256, Instant until,
            @Nullable String ciCredentialId) {
        long expiry = until.getEpochSecond();
        return new Ticket(signed.seal(new Claims(PURPOSE, author, ingestId, size, sha256, expiry, ciCredentialId)),
                Instant.ofEpochSecond(expiry));
    }

    public Optional<Claims> verify(@Nullable String ticket) {
        return signed.open(ticket, Claims.class, Claims::expiry).filter(claims -> PURPOSE.equals(claims.purpose()));
    }

    public record Ticket(String value, Instant expiresAt) {

        @Override
        public String toString() {
            return "Ticket[expiresAt=" + expiresAt + "]";
        }
    }

    public record Claims(String purpose, String author, String ingestId, long size, String sha256, long expiry,
            @Nullable String ciCredentialId) {
    }
}
