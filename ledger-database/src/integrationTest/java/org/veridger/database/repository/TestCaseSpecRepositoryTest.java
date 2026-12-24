// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.TestCaseSpecRepository.Link;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Parallel;
import org.veridger.database.support.Seed;
import org.veridger.database.support.TestCaseRows;
import org.veridger.domain.model.Project;

/** The specifications that the test cases check, read from both sides. */
@VeridgerKind("INT")
@DatabaseTest
class TestCaseSpecRepositoryTest {

    private static final Instant T0 = Instant.parse("2026-12-10T09:00:00.123456Z");

    private LedgerTestContext ctx;
    private TestCaseSpecRepository links;
    private String project;
    private List<String> cases;
    private String login;
    private String logout;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        links = context.bean(TestCaseSpecRepository.class);
        Seed seed = new Seed(context);
        Project created = seed.project();
        project = created.id().value();
        cases = new TestCaseRows(context.bean(JdbcClient.class), created, T0).cases(3);
        login = seed.spec(created, 1, "login", T0).id().value();
        logout = seed.spec(created, 2, "logout", T0).id().value();
    }

    private Link link(int caseIndex, String spec) {
        return new Link(project, cases.get(caseIndex), spec, "claude:a", T0);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9979")
    @Test
    @DisplayName("a link is made once, read from the case and from the specification, and taken away once")
    void aLinkIsReadFromBothSides() {
        for (Link each : List.of(link(1, logout), link(0, logout), link(0, login))) {
            assertThat(links.link(each)).isTrue();
        }
        assertThat(links.link(new Link(project, cases.getFirst(), login, "claude:b", T0.plusSeconds(1)))).isFalse();

        assertThat(links.specsOfCases(project, cases)).containsOnly(
                Map.entry(cases.get(0), List.of(link(0, login), link(0, logout))), Map.entry(cases.get(1), List.of(link(1, logout))));
        assertThat(links.casesOfSpec(logout)).containsExactly(link(0, logout), link(1, logout));
        assertThat(links.specsOfCases("other", cases)).isEmpty();
        assertThat(links.casesOfSpecs(project, List.of(login, logout, "none"))).containsOnly(
                Map.entry(login, List.of(link(0, login))), Map.entry(logout, List.of(link(0, logout), link(1, logout))));
        assertThat(links.casesOfSpecs("other", List.of(login, logout))).isEmpty();

        assertThat(links.unlink(project, cases.getFirst(), logout)).isTrue();
        assertThat(links.unlink(project, cases.getFirst(), logout)).isFalse();
        assertThat(links.casesOfSpec(logout)).containsExactly(link(1, logout));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9980")
    @Test
    @DisplayName("a specification that leaves its project gives back the links it had, and the other specification keeps its own")
    void aSpecificationLeavesItsProject() {
        for (Link each : List.of(link(2, login), link(0, login), link(0, logout))) {
            links.link(each);
        }

        assertThat(ctx.tx(() -> links.unlinkSpec(login))).containsExactly(link(0, login), link(2, login));

        assertThat(links.casesOfSpec(login)).isEmpty();
        assertThat(links.casesOfSpec(logout)).containsExactly(link(0, logout));
        assertThat(ctx.tx(() -> links.unlinkSpec(login))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9981")
    @Test
    @DisplayName("a link to a case of another project or to an unknown specification is refused by the database")
    void aLinkToNothingIsRefused() {
        String other = new Seed(ctx).project().id().value();

        assertThatExceptionOfType(DataIntegrityViolationException.class)
                .isThrownBy(() -> links.link(new Link(other, cases.getFirst(), login, "claude:a", T0)))
                .withMessageContaining("fk_tcsp_case");
        assertThatExceptionOfType(DataIntegrityViolationException.class)
                .isThrownBy(() -> links.link(link(0, "none"))).withMessageContaining("fk_tcsp_spec");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9982")
    @Test
    @DisplayName("of several writers of one link at the same time exactly one makes it")
    void oneLinkFromSeveralWriters() {
        List<Boolean> made = Parallel.all(List.of(() -> ctx.tx(() -> links.link(link(0, login))),
                () -> ctx.tx(() -> links.link(link(0, login))), () -> ctx.tx(() -> links.link(link(0, login)))));

        assertThat(made).containsExactlyInAnyOrder(true, false, false);
        assertThat(links.casesOfSpec(login)).hasSize(1);
    }
}
