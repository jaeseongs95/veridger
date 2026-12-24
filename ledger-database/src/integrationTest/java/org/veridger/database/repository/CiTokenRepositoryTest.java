// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.CiToken;
import org.veridger.domain.model.Project;
import org.veridger.domain.value.Sha256;

/** The CI upload tokens of a project, as the server stores, finds, lists and ends them. */
@VeridgerKind("INT")
@DatabaseTest
class CiTokenRepositoryTest {

    private static final Instant T0 = Instant.parse("2026-12-10T09:00:00Z");

    private LedgerTestContext ctx;
    private CiTokenRepository tokens;
    private Project project;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        tokens = ctx.bean(CiTokenRepository.class);
        project = new Seed(ctx).project();
    }

    private static CiToken token(String projectId, @Nullable String milestoneId, String label, Instant createdAt) {
        String id = "ct_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        return new CiToken(id, projectId, milestoneId, label, "vdu_" + id.substring(3, 11), Sha256.ofText("vdu-" + id).hex(),
                CiToken.UPLOAD_SCOPE, "token:owner", createdAt, createdAt.plus(Duration.ofDays(30)), null, null, null);
    }

    private void insert(CiToken token) {
        ctx.txVoid(() -> tokens.insert(token));
    }

    private String milestone() {
        String id = project.id().value() + "|1.0";
        ctx.bean(JdbcClient.class).sql("INSERT INTO milestone (id, project_id, name, sort_order, status) VALUES (:id, :project, '1.0', "
                + "1, 'ACTIVE')").param("id", id).param("project", project.id().value()).update();
        return id;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7424")
    @Test
    @DisplayName("a token reads back whole by its id and by its hash, with its milestone and every time in UTC; another id or hash finds "
            + "nothing")
    void aTokenReadsBackWhole() {
        CiToken stored = token(project.id().value(), milestone(), "nightly", T0.plusNanos(123_000));
        insert(stored);

        assertThat(tokens.findById(stored.id())).contains(stored);
        assertThat(tokens.findByTokenHash(stored.tokenHash())).contains(stored);
        assertThat(tokens.findById("ct_unknown")).isEmpty();
        assertThat(tokens.findByTokenHash("0".repeat(64))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7425")
    @Test
    @DisplayName("a used and ended token reads back with its last use, its end and who ended it")
    void anEndedTokenReadsBackWithItsEnd() {
        CiToken stored = token(project.id().value(), null, "release", T0);
        insert(stored);

        assertThat(ctx.tx(() -> tokens.touchLastUsed(stored.id(), T0.plusSeconds(5)))).isTrue();
        assertThat(ctx.tx(() -> tokens.revoke(stored.id(), T0.plusSeconds(9), "token:owner"))).isTrue();

        CiToken read = tokens.findById(stored.id()).orElseThrow();
        assertThat(read.lastUsedAt()).isEqualTo(T0.plusSeconds(5));
        assertThat(read.revokedAt()).isEqualTo(T0.plusSeconds(9));
        assertThat(read.revokedBy()).isEqualTo("token:owner");
        assertThat(read.milestoneId()).isNull();
        assertThat(ctx.tx(() -> tokens.touchLastUsed(stored.id(), T0.plusSeconds(10)))).as("an ended token is not used").isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9844")
    @Test
    @DisplayName("a token that is revoked after the clock was set back is revoked, at the time it was made")
    void aTokenIsRevokedAlthoughTheClockWentBack() {
        CiToken stored = token(project.id().value(), null, "set back", T0);
        insert(stored);

        assertThat(ctx.tx(() -> tokens.revoke(stored.id(), T0.minusSeconds(1), "token:owner"))).isTrue();

        assertThat(tokens.findById(stored.id()).orElseThrow().revokedAt()).isEqualTo(T0);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7426")
    @Test
    @DisplayName("the tokens of a project are listed newest first, a tie by id; the tokens of another project are not among them")
    void theTokensOfAProjectAreListedNewestFirst() {
        Project other = new Seed(ctx).project();
        CiToken old = token(project.id().value(), null, "old", T0);
        CiToken newer = token(project.id().value(), null, "newer", T0.plusSeconds(60));
        CiToken tie = token(project.id().value(), null, "tie", T0.plusSeconds(60));
        CiToken foreign = token(other.id().value(), null, "foreign", T0.plusSeconds(120));
        for (CiToken each : List.of(old, newer, tie, foreign)) {
            insert(each);
        }
        List<String> tiedFirst = Stream.of(newer.id(), tie.id()).sorted().toList();

        assertThat(tokens.listByProject(project.id().value())).extracting(CiToken::id)
                .containsExactly(tiedFirst.get(0), tiedFirst.get(1), old.id());
        assertThat(tokens.listByProject(other.id().value())).extracting(CiToken::id).containsExactly(foreign.id());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7427")
    @Test
    @DisplayName("the list of every token holds at most the rows asked for, newest first")
    void theListOfEveryTokenIsLimited() {
        Instant latest = Instant.parse("2099-01-01T00:00:00Z");
        CiToken first = token(project.id().value(), null, "a", latest);
        CiToken second = token(project.id().value(), null, "b", latest.minusSeconds(1));
        insert(first);
        insert(second);

        assertThat(tokens.listAll(1)).extracting(CiToken::id).containsExactly(first.id());
        assertThat(tokens.listAll(2)).extracting(CiToken::id).containsExactly(first.id(), second.id());
    }
}
