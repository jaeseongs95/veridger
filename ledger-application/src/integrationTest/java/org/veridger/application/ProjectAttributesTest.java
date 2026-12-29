// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.admin.ProjectAttributeService.DefinitionCommand;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.read.CatalogService;
import org.veridger.application.read.StatsService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.testing.TestOwners;

/**
 * Project attributes: the values of a project (one main kind of several, the test flags and their defaults), the definitions the
 * owner keeps, the attribute columns of a common code, and the count of projects by main kind.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class ProjectAttributesTest {

    private static ProjectAttrInput attr(String name, String... values) {
        return new ProjectAttrInput(name, List.of(values), null);
    }

    private static CatalogService.ProjectView view(Scenario s) {
        return s.bean(CatalogService.class).projects(new CatalogService.ProjectsQuery(10, null, s.projectId(), null))
                .items().getFirst();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8502")
    @Test
    @DisplayName("PAT-01: a project without values reads the defaults (tests off, gate on); set replaces each named attribute, the first kind is main, the version rises and the owner audit names attr=value")
    void valuesAndDefaults(Scenario s) {
        ProjectAttributeService attributes = s.bean(ProjectAttributeService.class);
        CatalogService.ProjectView before = view(s);
        assertThat(before.testsEnabled()).isFalse();
        assertThat(before.attributes()).doesNotContainKey(ProjectAttrDef.KIND);

        assertThat(attributes.set(s.projectId(), List.of(attr("kind", "publishing", "software"), attr("test_cases", "Y")),
                null, TestOwners.OWNER)).isTrue();

        ProjectAttributes stored = attributes.of(s.projectId());
        assertThat(stored.mainCode(ProjectAttrDef.KIND)).contains("publishing");
        assertThat(stored.testsEnabled()).isTrue();
        assertThat(stored.testGate()).isTrue();
        CatalogService.ProjectView after = view(s);
        assertThat(after.version()).isEqualTo(before.version() + 1);
        assertThat(after.attributes().get(ProjectAttrDef.KIND)).containsExactly("publishing", "software");
        assertThat(after.testsEnabled()).isTrue();
        assertThat(after.testGate()).isTrue();
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE operation = 'PROJECT_EDITED' AND subject = ? AND detail LIKE '%test_cases=\"Y\"%'").param(s.projectId()).query(Long.class).single()).isEqualTo(1);

        // the same values again change nothing: no version, no audit row
        assertThat(attributes.set(s.projectId(), List.of(attr("test_cases", "Y")), null, TestOwners.OWNER)).isFalse();
        assertThat(view(s).version()).isEqualTo(after.version());

        // the gate off while tests stay on; an empty input clears the attribute, so the default (N) is back
        attributes.set(s.projectId(), List.of(attr("test_gate", "N")), null, TestOwners.OWNER);
        assertThat(view(s).testGate()).isFalse();
        attributes.set(s.projectId(), List.of(attr("test_cases")), null, TestOwners.OWNER);
        assertThat(view(s).testsEnabled()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10369")
    @Test
    @DisplayName("the least code coverage is a setting of a project that keeps tests: none at first, a percentage from 1 to 100 as a value and as a default, and none again when it is cleared")
    void theLeastCoverageIsAPercentage(Scenario s) {
        ProjectAttributeService attributes = s.bean(ProjectAttributeService.class);
        attributes.set(s.projectId(), List.of(attr("test_cases", "Y")), null, TestOwners.OWNER);
        assertThat(attributes.of(s.projectId()).coverageLineMinimum()).isNull();
        assertThat(attributes.of(s.projectId()).coverageBranchMinimum()).isNull();

        attributes.set(s.projectId(), List.of(attr("coverage_line_min", "80"), attr("coverage_branch_min", "100")), null,
                TestOwners.OWNER);
        assertThat(attributes.of(s.projectId()).coverageLineMinimum()).isEqualTo(80);
        assertThat(attributes.of(s.projectId()).coverageBranchMinimum()).isEqualTo(100);
        for (String wrong : List.of("0", "101")) {
            Expect.refused(() -> attributes.set(s.projectId(), List.of(attr("coverage_line_min", wrong)), null, TestOwners.OWNER),
                    "attributes.coverage_line_min", ValidationReason.OUT_OF_RANGE, "1", "100");
        }
        long version = attributes.definitions().stream().filter(def -> "coverage_line_min".equals(def.name())).findFirst()
                .orElseThrow().version();
        Expect.refused(() -> attributes.define(new DefinitionCommand("coverage_line_min", null, null, null, null, null, null, null,
                null, "101", null, null, null, version), TestOwners.OWNER), "default_val", ValidationReason.OUT_OF_RANGE, "1", "100");

        attributes.set(s.projectId(), List.of(attr("coverage_line_min")), null, TestOwners.OWNER);
        assertThat(attributes.of(s.projectId()).coverageLineMinimum()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8503")
    @Test
    @DisplayName("PAT-02: an unknown attribute or code, a second value of a single attribute, a name given twice and a stale version are refused and write nothing")
    void refusals(Scenario s) {
        ProjectAttributeService attributes = s.bean(ProjectAttributeService.class);
        long version = view(s).version();
        Expect.refused(() -> attributes.set(s.projectId(), List.of(attr("no_such")), null, TestOwners.OWNER),
                "attributes.no_such", ValidationReason.UNKNOWN_VALUE, "no_such");
        Expect.fails(() -> attributes.set(s.projectId(), List.of(attr("kind", "no_such_kind")), null, TestOwners.OWNER),
                ValidationCode.CODE_INVALID);
        Expect.refused(() -> attributes.set(s.projectId(), List.of(attr("test_cases", "Y", "N")), null, TestOwners.OWNER),
                "attributes.test_cases", ValidationReason.MUST_HOLD_ITEMS, "0", "1");
        Expect.refused(() -> attributes.set(s.projectId(), List.of(attr("test_cases", "maybe")), null, TestOwners.OWNER),
                "attributes.test_cases", ValidationReason.MUST_BE_EXACTLY_ONE_OF, "Y", "N");
        Expect.refused(() -> attributes.set(s.projectId(), List.of(attr("test_cases", "Y"), attr("test_cases", "N")),
                null, TestOwners.OWNER), "attributes", ValidationReason.LISTED_TWICE, "test_cases");
        Expect.fails(() -> attributes.set(s.projectId(), List.of(attr("test_cases", "Y")), version - 1,
                TestOwners.OWNER), ConflictCode.CONCURRENT_MODIFICATION);
        assertThat(view(s).version()).isEqualTo(version);
        assertThat(attributes.of(s.projectId()).stored()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8504")
    @Test
    @DisplayName("PAT-03: a new project takes its attributes with the add; the owner defines a text attribute, retires it, and cannot change the format of a system attribute")
    void addAndDefinitions(Scenario s) {
        String id = "pat-" + s.code().toLowerCase(java.util.Locale.ROOT);
        String name = "team_" + s.code().toLowerCase(java.util.Locale.ROOT);
        ProjectAttributeService attributes = s.bean(ProjectAttributeService.class);
        ProjectAttrDef defined = attributes.define(new DefinitionCommand(name, "담당 팀", "Team", "TEXT", null, null, null,
                null, null, null, null, 50, null, null), TestOwners.OWNER);
        assertThat(defined.type().name()).isEqualTo("TEXT");
        assertThat(defined.system()).isFalse();

        // an add of a name that is there changes nothing, whatever it would set
        Expect.fails(() -> attributes.define(new DefinitionCommand(name, "다른 팀", "Other", "TEXT", null, null, null,
                null, null, null, null, 50, null, null), TestOwners.OWNER), ConflictCode.DUPLICATE_KEY);
        assertThat(attributes.definitions()).contains(defined);

        s.bean(ProjectService.class).add(new ProjectCommand(id, "P" + s.code(), "Attributes", null,
                List.of(attr("kind", "data"), attr(name, "platform"))), TestOwners.OWNER);
        ProjectAttributes added = attributes.of(id);
        assertThat(added.mainCode(ProjectAttrDef.KIND)).contains("data");
        assertThat(added.value(name)).contains("platform");

        // the format of a definition in use stays
        Expect.refused(() -> attributes.define(new DefinitionCommand(name, "담당 팀", "Team", "INTEGER", null, null, null,
                null, null, null, null, 50, null, defined.version()), TestOwners.OWNER), "val_type",
                ValidationReason.EXISTS_ONLY_FOR, "unused attribute");
        // a system attribute keeps its format
        long testCasesVersion = attributes.definitions().stream()
                .filter(def -> ProjectAttrDef.TEST_CASES.equals(def.name())).findFirst().orElseThrow().version();
        var refused = Expect.failure(() -> attributes.define(new DefinitionCommand(ProjectAttrDef.TEST_CASES, "테스트",
                "Tests", "TEXT", null, null, null, null, null, null, null, 20, null, testCasesVersion), TestOwners.OWNER),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(refused).reason()).isEqualTo(ValidationReason.SYSTEM_ATTRIBUTE);

        ProjectAttrDef retired = attributes.define(new DefinitionCommand(name, "담당 팀", "Team", null, null, null, null,
                null, null, null, null, null, "INACTIVE", defined.version()), TestOwners.OWNER);
        assertThat(retired.state().name()).isEqualTo("INACTIVE");
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE operation = 'PROJECT_ATTR_DEF' AND subject = ?").param(name).query(Long.class).single())
                .isEqualTo(2);
        // a retired attribute takes no new value
        Expect.refused(() -> attributes.set(id, List.of(attr(name, "other")), null, TestOwners.OWNER), "attributes." + name,
                ValidationReason.UNKNOWN_VALUE, name);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8505")
    @Test
    @DisplayName("PAT-04: the attribute columns of a code: atrb01 of PROJECT_KIND is Y or N, a column the group does not declare takes any text, a blank clears and a missing list keeps")
    void codeAttributes(Scenario s) {
        CommonCodeService codes = s.bean(CommonCodeService.class);
        String kind = "k_" + s.code().toLowerCase(java.util.Locale.ROOT);
        Expect.refused(() -> codes.set(new CodeCommand("PROJECT_KIND", kind, "종류", "Kind", null, null, 90, null, null,
                List.of("maybe")), TestOwners.OWNER), "atrb01", ValidationReason.MUST_BE_EXACTLY_ONE_OF, "Y", "N");
        var set = codes.set(new CodeCommand("PROJECT_KIND", kind, "종류", "Kind", null, null, 90, null, null,
                java.util.Arrays.asList("Y", null, "free text")), TestOwners.OWNER);
        assertThat(set.code().attributes().get(1)).isEqualTo("Y");
        assertThat(set.code().attributes().get(3)).isEqualTo("free text");
        var kept = codes.set(new CodeCommand("PROJECT_KIND", kind, "종류 2", "Kind", null, null, 90, null), TestOwners.OWNER);
        assertThat(kept.code().attributes().get(1)).isEqualTo("Y");
        var cleared = codes.set(new CodeCommand("PROJECT_KIND", kind, "종류 2", "Kind", null, null, 90, null, null,
                java.util.Arrays.asList(null, null, "")), TestOwners.OWNER);
        assertThat(cleared.code().attributes().get(3)).isNull();
        assertThat(cleared.code().attributes().get(1)).isEqualTo("Y");
        Expect.refused(() -> codes.set(new CodeCommand("PROJECT_KIND", kind, "종류", "Kind", null, null, 90, null, null,
                java.util.Collections.nCopies(11, "x")), TestOwners.OWNER), "attributes", ValidationReason.MUST_HOLD_ITEMS,
                "0", "10");
        CatalogService.CodeView view = s.bean(CatalogService.class)
                .codes(new CatalogService.CodesQuery("PROJECT_KIND", true, 1000, null)).items().stream()
                .filter(c -> java.util.Objects.equals(c.code(), kind)).findFirst().orElseThrow();
        assertThat(view.attributes()).isEqualTo(Map.of("atrb01", "Y"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8506")
    @Test
    @DisplayName("PAT-05: the stats of the whole ledger count every project once by its main kind, the projects without one as unspecified; a project's stats have no such count")
    void statsByKind(Scenario s) {
        StatsService stats = s.bean(StatsService.class);
        Map<String, Long> before = Objects.requireNonNull(stats.stats(new StatsService.StatsQuery(null, null))
                .projectsByKind());
        assertThat(before).containsKeys("software", StatsService.UNSPECIFIED_KIND);
        long projects = s.projectCount();
        assertThat(before.values().stream().mapToLong(Long::longValue).sum()).isEqualTo(projects);

        s.bean(ProjectAttributeService.class).set(s.projectId(), List.of(attr("kind", "research", "software")), null,
                TestOwners.OWNER);
        Map<String, Long> after = Objects.requireNonNull(stats.stats(new StatsService.StatsQuery(null, null))
                .projectsByKind());
        assertThat(after.get("research")).isEqualTo(before.get("research") + 1);
        assertThat(after.get("software")).isEqualTo(before.get("software"));
        assertThat(after.get(StatsService.UNSPECIFIED_KIND)).isEqualTo(before.get(StatsService.UNSPECIFIED_KIND) - 1);
        assertThat(stats.stats(new StatsService.StatsQuery(s.projectId(), null)).projectsByKind()).isNull();
    }
}
