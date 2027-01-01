// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.gate.AttestationVerifier;
import org.veridger.application.gate.McpCallerResolver.Proof;
import org.veridger.application.gate.ToolCall;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.SaveService;
import org.veridger.domain.context.CallerScope;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.value.AuthorId;
import org.veridger.testplatform.database.StoredRows;

/**
 * OAP-07: the client {@code oauth} of the authors belongs to OAuth connections. An attestation signed by a registered
 * host key that names an {@code oauth:} author is refused as {@code AUTHOR_ID_FORMAT} (writes) and answered as a
 * malformed author (reads); the authors of the hosts ({@code claude}, {@code codex}, {@code gemini}, and any other
 * client, {@code oauth-} prefixed ones included) are unchanged, and an OAuth connection still acts as its author.
 */
@VeridgerKind("INT")
@LedgerServiceTest
@ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
class OAuthAuthorNamespaceTest {

    private static final ToolCall CALL = new ToolCall.Named("ledger_issue_save");

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8398")
    @Test
    @DisplayName("OAP-07: a host attestation that names an oauth: author is refused, for reads and writes, and writes nothing")
    void hostAttestationCannotNameAnOAuthAuthor(Scenario s) throws Exception {
        AttestationVerifier verifier = s.bean(AttestationVerifier.class);
        String oauthAuthor = "oauth:" + Scenario.uuid().substring(0, 12);
        s.grant(oauthAuthor, s.projectId(), "issue");

        LedgerException refused = Expect.failure(() -> verifier.verify(oauthAuthor, CALL, ""),
                TrustCode.AUTHOR_ID_FORMAT);
        assertThat(refused.args()).isEmpty();
        assertThat(verifier.prove(oauthAuthor, CALL, "")).isEqualTo(new Proof.MalformedAuthor(oauthAuthor));
        Expect.fails(() -> verifier.verifyForWrite(oauthAuthor, CALL, ""), TrustCode.AUTHOR_ID_FORMAT);

        Expect.fails(() -> s.bean(SaveService.class).save(oauthAuthor,
                s.create("issue", s.issueId(1), s.issueFields("named by a host"))), TrustCode.AUTHOR_ID_FORMAT);
        assertThat(s.issueCountInProject()).isZero();

        assertThat(CallerScope.callAs(AuthorId.of(oauthAuthor), () -> s.bean(SaveService.class)
                .save(null, s.create("issue", s.issueId(1), s.issueFields("by the OAuth connection")))).author())
                .as("the OAuth connection itself still writes as its author").isEqualTo(oauthAuthor);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8399")
    @Test
    @DisplayName("OAP-07: the authors of the hosts and clients that only start with oauth are proven as before")
    void otherClientsAreUnchanged(Scenario s) {
        AttestationVerifier verifier = s.bean(AttestationVerifier.class);
        for (String author : List.of("claude:session-1", "codex:session-2", "gemini:session-3", "oauth-tool:s-4",
                "oauthx:s-5", "my-oauth:s-6")) {
            assertThat(verifier.verify(author, CALL, "").value()).isEqualTo(author);
            assertThat(verifier.prove(author, CALL, "")).isEqualTo(new Proof.Proven(AuthorId.of(author)));
        }
    }
}
