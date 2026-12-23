// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrValue;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.ProjectId;

/** The attribute definitions and the attribute values of projects. Some reads count over every project, so the tests of this class share a database of their own and clear the values before each test. */
@VeridgerKind("INT")
class ProjectAttrRepositoryTest {

    private static final Instant T0 = Instant.parse("2026-12-10T09:00:00Z");

    private static @Nullable LedgerTestContext ctx;
    private static @Nullable ProjectAttrRepository attrs;
    private static @Nullable Seed seed;

    private static void txVoid(Runnable work) {
        LedgerTestContext current = ctx;
        if (current == null) {
            throw new IllegalStateException("ctx");
        }
        current.txVoid(work);
    }

    private static ProjectAttrRepository attrs() {
        return Objects.requireNonNull(attrs, "attrs");
    }

    private static Seed seed() {
        return Objects.requireNonNull(seed, "seed");
    }

    @BeforeAll
    static void openDatabase() {
        LedgerTestContext created = LedgerTestContext.create();
        ctx = created;
        attrs = created.bean(ProjectAttrRepository.class);
        seed = new Seed(created);
    }

    @AfterAll
    static void closeDatabase() {
        if (ctx != null) {
            ctx.close();
        }
    }

    @BeforeEach
    void clearValues() {
        LedgerTestContext current = ctx;
        if (current == null) {
            throw new IllegalStateException("ctx");
        }
        current.tx(() -> current.bean(JdbcClient.class).sql("DELETE FROM project_attr WHERE created_by = :author")
                .param("author", AuthorId.OWNER.value()).update());
    }

    private static void kinds(Project project, String main, String... others) {
        List<ProjectAttrValue> values = new ArrayList<>();
        values.add(ProjectAttrValue.ofCode(ProjectAttrDef.KIND, CodeGroup.PROJECT_KIND, CodeValue.of(main), true));
        for (String other : others) {
            values.add(ProjectAttrValue.ofCode(ProjectAttrDef.KIND, CodeGroup.PROJECT_KIND, CodeValue.of(other), false));
        }
        txVoid(() -> attrs().replace(project.id().value(), ProjectAttrDef.KIND, values, AuthorId.OWNER, T0));
    }

    private static long projects() {
        LedgerTestContext current = ctx;
        if (current == null) {
            throw new IllegalStateException("ctx");
        }
        return current.bean(JdbcClient.class).sql("SELECT COUNT(*) FROM project").query(Long.class).single();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7456")
    @Test
    @DisplayName("the definitions are listed in their display order and found by name; an unknown name finds none")
    void theDefinitions() {
        assertThat(attrs().definitions()).extracting(ProjectAttrDef::name).startsWith(ProjectAttrDef.KIND, "test_cases", "test_gate");
        assertThat(attrs().findDefinition(ProjectAttrDef.KIND)).get().satisfies(def -> {
            assertThat(def.codeGroup()).isEqualTo(CodeGroup.PROJECT_KIND);
            assertThat(def.mainUse()).isEqualTo(1);
            assertThat(def.maxCount()).isEqualTo(10);
        });
        assertThat(attrs().findDefinition("no_such_attr")).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7457")
    @Test
    @DisplayName("the values of a project are by attribute, its main code first; the values of every project are by project; a "
            + "replacement with none removes them")
    void theValuesOfProjects() {
        Project first = seed().project();
        Project second = seed().project();
        kinds(first, "media", "data", "research");
        kinds(second, "software");
        txVoid(() -> attrs().replace(first.id().value(), "test_cases",
                List.of(ProjectAttrValue.ofText("test_cases", "Y")), AuthorId.OWNER, T0));

        assertThat(attrs().values(first.id().value())).extracting(ProjectAttrValue::attr, ProjectAttrValue::key,
                ProjectAttrValue::mainFlag).containsExactly(tuple(ProjectAttrDef.KIND, "media", 1), tuple(ProjectAttrDef.KIND, "data", 0),
                tuple(ProjectAttrDef.KIND, "research", 0), tuple("test_cases", ProjectAttrValue.SINGLE, 0));
        assertThat(attrs().allValues()).containsOnlyKeys(first.id().value(), second.id().value());
        assertThat(attrs().allValues().get(second.id().value())).singleElement()
                .isEqualTo(ProjectAttrValue.ofCode(ProjectAttrDef.KIND, CodeGroup.PROJECT_KIND, CodeValue.of("software"), true));

        txVoid(() -> attrs().replace(first.id().value(), ProjectAttrDef.KIND, List.of(), AuthorId.OWNER, T0));
        assertThat(attrs().values(first.id().value())).extracting(ProjectAttrValue::attr).containsExactly("test_cases");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7458")
    @Test
    @DisplayName("the projects are counted by their main code, each once, and under no code those without one; narrowed to some "
            + "projects, only those count, and none count nothing")
    void projectsAreCountedByTheirMainCode() {
        Project first = seed().project();
        Project second = seed().project();
        Project third = seed().project();
        Project bare = seed().project();
        kinds(first, "software", "data");
        kinds(second, "software");
        kinds(third, "data", "software");
        long all = projects();

        Map<@Nullable String, Long> everywhere = new HashMap<>(attrs().countByMainCode(ProjectAttrDef.KIND));
        assertThat(everywhere).containsEntry("software", 2L).containsEntry("data", 1L).containsEntry(null, all - 3);

        List<ProjectId> some = List.of(first.id(), third.id(), bare.id());
        assertThat(attrs().countByMainCode(ProjectAttrDef.KIND, some)).containsExactly(entry("data", 1L), entry("software", 1L),
                entry(null, 1L));
        assertThat(attrs().countByMainCode(ProjectAttrDef.KIND, List.of())).containsExactly(entry(null, 0L));
        assertThat(attrs().countProjectsUsingCode(CodeGroup.PROJECT_KIND, CodeValue.of("data"))).isEqualTo(2);
        assertThat(attrs().countProjectsByCodeInGroup(CodeGroup.PROJECT_KIND)).containsExactly(entry("data", 2L), entry("software", 3L));
        assertThat(attrs().inUse(ProjectAttrDef.KIND)).isTrue();
        assertThat(attrs().inUse("test_gate")).isFalse();
    }
}
