// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.support.LedgerDataJdbcTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.CiToken;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.Sha256;

/** The authors a history list offers: everyone who may have written, also those who write without a grant. */
@VeridgerKind("INT")
@LedgerDataJdbcTest
@RequiredArgsConstructor
class PossibleAuthorsTest {

    private final ApplicationContext context;
    private final HistoryQueryRepository history;
    private final SessionGrantRepository grants;
    private final CiTokenRepository ciTokens;
    private final OidcTrustRepository trusts;
    private final IdAllocator ids;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10661")
    @Test
    @DisplayName("the authors of a project are its granted sessions, its CI tokens and trust policies, and the owner, each once")
    void writersWithoutAGrantAreOffered() {
        Seed seed = new Seed(context);
        Project project = seed.project();
        Project other = seed.project();
        String stem = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String session = "claude:" + stem;
        for (Scope scope : new Scope[] {Scope.READ, Scope.ISSUE_CREATE}) {
            grants.insert(SessionGrant.issue(ids.next(Counter.SESSION_GRANT), AuthorId.of(session), project.id(), scope,
                    AuthorId.OWNER, LedgerTestContext.START, null, null));
        }
        CiToken token = new CiToken("ct_" + stem, project.id().value(), null, "nightly", "vdu_" + stem.substring(0, 8),
                Sha256.ofText(stem).hex(), CiToken.UPLOAD_SCOPE, "token:owner", LedgerTestContext.START,
                LedgerTestContext.START.plus(Duration.ofDays(30)), null, null, null);
        ciTokens.insert(token);
        String trust = "tr_" + stem;
        trusts.insert(new OidcTrustRepository.PolicyRow(trust, project.id().value(), "Main CI", "https://idp.example/" + stem,
                "veridger:demo", "repo:acme/*", JsonDocument.of("[]"), 0, 0, "ref", "sha", OidcTrustState.ACTIVE, 0L, "owner",
                LedgerTestContext.START, "owner", LedgerTestContext.START));

        assertThat(history.possibleAuthors(project.id().value())).containsExactly(
                "ci-oidc:" + trust, "ci:" + token.id(), session, AuthorId.OWNER.value());
        assertThat(history.possibleAuthors(other.id().value())).containsExactly(AuthorId.OWNER.value());
        assertThat(history.possibleAuthors(null)).contains("ci-oidc:" + trust, "ci:" + token.id(), session,
                AuthorId.OWNER.value()).doesNotHaveDuplicates();
    }
}
