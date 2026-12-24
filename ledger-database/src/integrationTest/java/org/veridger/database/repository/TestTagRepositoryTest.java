// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.TestTagRepository.CaseTag;
import org.veridger.database.repository.TestTagRepository.Tag;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.database.support.TestCaseRows;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.TestTagState;

/** The tags of a project and of its cases: found by code and by name, changed under their version, given to cases and taken away. */
@VeridgerKind("INT")
@DatabaseTest
class TestTagRepositoryTest {

    private static final Instant T0 = Instant.parse("2026-12-23T00:00:00.375000Z");

    private TestTagRepository tags;
    private String project;
    private String other;
    private List<String> cases;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        tags = context.bean(TestTagRepository.class);
        Project created = new Seed(context).project();
        project = created.id().value();
        other = new Seed(context).project().id().value();
        cases = new TestCaseRows(context.bean(JdbcClient.class), created, T0).cases(3);
    }

    private Tag tag(String code, String name, TestTagState state) {
        Tag tag = new Tag(project, code, name, state, 0, "user:owner", T0);
        tags.insert(tag);
        return tag;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9993")
    @Test
    @DisplayName("a tag is found by its code and by its name in its own project only; the tags are listed by code and the active ones by themselves")
    void tagsAreFound() {
        Tag slow = tag("SLOW", "느린 시험", TestTagState.RETIRED);
        Tag auth = tag("AUTH", "auth", TestTagState.ACTIVE);
        Tag smoke = tag("SMOKE", "smoke", TestTagState.ACTIVE);

        assertThat(tags.find(project, "SLOW")).contains(slow);
        assertThat(tags.find(other, "SLOW")).isEmpty();
        assertThat(tags.findByName(project, "느린 시험")).contains(slow);
        assertThat(tags.findByName(project, "SLOW")).isEmpty();
        assertThat(tags.findByName(other, "auth")).isEmpty();
        assertThat(tags.tags(project, List.of("AUTH", "NONE", "SLOW"))).isEqualTo(Map.of("AUTH", auth, "SLOW", slow));
        assertThat(tags.page(project, "", 2)).containsExactly(auth, slow);
        assertThat(tags.page(project, "SLOW", 2)).containsExactly(smoke);
        assertThat(tags.active(project)).containsExactly(auth, smoke);
        assertThat(tags.active(other)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9994")
    @Test
    @DisplayName("the name and the state of a tag change under its version, once, and two tags of a project never have the same name")
    void aTagIsChangedUnderItsVersion() {
        Tag auth = tag("AUTH", "auth", TestTagState.ACTIVE);
        Tag renamed = new Tag(project, "AUTH", "sign-in", TestTagState.RETIRED, 1, auth.createdBy(), T0);

        assertThat(tags.update(renamed, 0)).isTrue();
        assertThat(tags.update(renamed, 0)).isFalse();
        assertThat(tags.find(project, "AUTH")).contains(renamed);

        assertThatThrownBy(() -> tag("OTHER", "sign-in", TestTagState.ACTIVE)).isInstanceOf(DuplicateKeyException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9995")
    @Test
    @DisplayName("the tags of a case are listed by name and the cases of a tag by its code, and a tag that is taken away is gone from both")
    void tagsOfCases() {
        Tag first = tag("Z1", "a", TestTagState.ACTIVE);
        Tag second = tag("A1", "b", TestTagState.RETIRED);
        tags.attach(List.of(new CaseTag(project, cases.get(0), "A1"), new CaseTag(project, cases.get(0), "Z1"),
                new CaseTag(project, cases.get(1), "A1")));

        assertThat(tags.tagsOfCases(project, cases)).isEqualTo(Map.of(cases.get(0), List.of(first, second),
                cases.get(1), List.of(second)));
        assertThat(tags.tagsOfCases(other, cases)).isEmpty();
        assertThat(tags.casesOfTags(project, List.of("A1", "Z1"))).isEqualTo(Map.of(cases.get(0), Set.of("A1", "Z1"),
                cases.get(1), Set.of("A1")));
        assertThat(tags.casesOfTags(project, List.of())).isEmpty();

        tags.detach(List.of(new CaseTag(project, cases.get(0), "A1")));

        assertThat(tags.tagsOfCases(project, cases)).isEqualTo(Map.of(cases.get(0), List.of(first),
                cases.get(1), List.of(second)));
        assertThat(tags.casesOfTags(project, List.of("A1"))).isEqualTo(Map.of(cases.get(1), Set.of("A1")));
    }
}
