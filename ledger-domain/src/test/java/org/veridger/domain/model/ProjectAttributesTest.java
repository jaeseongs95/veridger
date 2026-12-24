// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.workrule.RulesEnforce;

/** The attributes of a project. */
@VeridgerKind("UNIT")
class ProjectAttributesTest {

    private static final ActorId AUTHOR = ActorId.ofStored("owner");

    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2220")
    void projectAttributesTestCiGateRequiresBothTestCasesAndTestCiGateEnabled() {
        ProjectAttrDef testCases = ProjectAttrDef.of(ProjectAttrDef.TEST_CASES, "테스트", "Tests",
                AttributeFormat.FLAG, null, false, false, false, true, 1, "N", null, 1, CodeState.ACTIVE, 1, AUTHOR, NOW);
        ProjectAttrDef testCiGate = ProjectAttrDef.of(ProjectAttrDef.TEST_CI_GATE, "CI 게이트", "CI Gate",
                AttributeFormat.FLAG, null, false, false, false, true, 1, "N", ProjectAttrDef.TEST_CASES, 2,
                CodeState.ACTIVE, 1, AUTHOR, NOW);
        List<ProjectAttrDef> defs = List.of(testCases, testCiGate);

        ProjectAttributes ciWithoutTests = new ProjectAttributes("P1", defs,
                List.of(ProjectAttrValue.ofText(ProjectAttrDef.TEST_CI_GATE, "Y")));
        assertThat(ciWithoutTests.testCiGate()).isFalse();

        ProjectAttributes testsWithoutCi = new ProjectAttributes("P1", defs,
                List.of(ProjectAttrValue.ofText(ProjectAttrDef.TEST_CASES, "Y")));
        assertThat(testsWithoutCi.testCiGate()).isFalse();

        ProjectAttributes bothEnabled = new ProjectAttributes("P1", defs, List.of(
                ProjectAttrValue.ofText(ProjectAttrDef.TEST_CASES, "Y"),
                ProjectAttrValue.ofText(ProjectAttrDef.TEST_CI_GATE, "Y")));
        assertThat(bothEnabled.testCiGate()).isTrue();
    }

    private static ProjectAttrDef flag(String name, @Nullable String defaultValue) {
        return ProjectAttrDef.of(name, "깃발", "Flag", AttributeFormat.FLAG, null, false, false, false, true, 1, defaultValue, null, 1,
                CodeState.ACTIVE, 1, AUTHOR, NOW);
    }

    private static final ProjectAttrDef KIND = ProjectAttrDef.of(ProjectAttrDef.KIND, "유형", "Kind", AttributeFormat.CODE,
            CodeGroup.PROJECT_KIND, true, true, false, false, 3, null, null, 2, CodeState.ACTIVE, 1, AUTHOR, NOW);

    private static ProjectAttrValue kind(String code, boolean main) {
        return ProjectAttrValue.ofCode(ProjectAttrDef.KIND, CodeGroup.PROJECT_KIND, CodeValue.of(code), main);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5890")
    @Test
    @DisplayName("the test gate is on only where the test cases and the gate are both on, by value or by default")
    void theTestGate() {
        List<ProjectAttrDef> defaults = List.of(flag(ProjectAttrDef.TEST_CASES, "Y"), flag(ProjectAttrDef.TEST_GATE, "Y"));
        List<ProjectAttrDef> off = List.of(flag(ProjectAttrDef.TEST_CASES, "N"), flag(ProjectAttrDef.TEST_GATE, "N"));

        assertThat(new ProjectAttributes("P1", defaults, List.of()).testGate()).isTrue();
        assertThat(new ProjectAttributes("P1", defaults, List.of(ProjectAttrValue.ofText(ProjectAttrDef.TEST_GATE, "N"))).testGate())
                .isFalse();
        assertThat(new ProjectAttributes("P1", defaults, List.of(ProjectAttrValue.ofText(ProjectAttrDef.TEST_CASES, "N"))).testGate())
                .isFalse();
        assertThat(new ProjectAttributes("P1", off, List.of(ProjectAttrValue.ofText(ProjectAttrDef.TEST_CASES, "Y"))).testGate()).isFalse();
        assertThat(new ProjectAttributes("P1", off, List.of()).testsEnabled()).isFalse();
        assertThat(new ProjectAttributes("P1", List.of(), List.of()).testGate()).as("no definition is off").isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7767")
    @Test
    @DisplayName("tests without a case number are refused only where the test cases and the refusal are both on")
    void theRefusalOfTestsWithoutANumber() {
        List<ProjectAttrDef> defs = List.of(flag(ProjectAttrDef.TEST_CASES, "N"), flag(ProjectAttrDef.TEST_CASE_ID_REQUIRED, "N"));
        ProjectAttrValue tests = ProjectAttrValue.ofText(ProjectAttrDef.TEST_CASES, "Y");
        ProjectAttrValue required = ProjectAttrValue.ofText(ProjectAttrDef.TEST_CASE_ID_REQUIRED, "Y");

        assertThat(new ProjectAttributes("P1", defs, List.of(tests, required)).testCaseIdRequired()).isTrue();
        assertThat(new ProjectAttributes("P1", defs, List.of(tests)).testCaseIdRequired()).isFalse();
        assertThat(new ProjectAttributes("P1", defs, List.of(required)).testCaseIdRequired()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5891")
    @Test
    @DisplayName("the values of an attribute are its stored rows, the main one first; with none, its default; the value of an attribute "
            + "is the first of them")
    void theValuesOfAnAttribute() {
        ProjectAttributes attributes = new ProjectAttributes("P1", List.of(KIND, flag(ProjectAttrDef.TEST_CASES, "N"),
                flag("unset", null)), List.of(kind("WEB", false), ProjectAttrValue.ofText("other", "x"), kind("CLI", true), kind("API", false)));

        assertThat(attributes.storedOf(ProjectAttrDef.KIND)).extracting(ProjectAttrValue::display).containsExactly("CLI", "WEB", "API");
        assertThat(attributes.storedOf("missing")).isEmpty();
        assertThat(attributes.value(ProjectAttrDef.KIND)).contains("CLI");
        assertThat(attributes.value(ProjectAttrDef.TEST_CASES)).contains("N");
        assertThat(attributes.value("unset")).isEmpty();
        assertThat(attributes.value("missing")).isEmpty();
        assertThat(attributes.mainCode(ProjectAttrDef.KIND)).contains("CLI");
        assertThat(attributes.mainCode(ProjectAttrDef.TEST_CASES)).isEmpty();
        assertThat(attributes.definition(ProjectAttrDef.KIND)).contains(KIND);
        assertThat(attributes.definition("missing")).isEmpty();
        assertThat(attributes.effective()).containsExactly(entry(ProjectAttrDef.KIND, List.of("CLI", "WEB", "API")),
                entry(ProjectAttrDef.TEST_CASES, List.of("N")));
        assertThat(attributes.effective()).isUnmodifiable();
        assertThat(attributes.storedOf(ProjectAttrDef.KIND)).isUnmodifiable();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5892")
    @Test
    @DisplayName("the enforcement of the work rules is the stored value of its attribute, none when it is not set")
    void theEnforcementOfTheWorkRules() {
        ProjectAttrDef enforce = ProjectAttrDef.of(ProjectAttrDef.RULES_ENFORCE, "규칙", "Rules", AttributeFormat.TEXT, null, false, false,
                false, true, 1, null, null, 1, CodeState.ACTIVE, 1, AUTHOR, NOW);

        assertThat(new ProjectAttributes("P1", List.of(enforce), List.of()).rulesEnforce()).isEqualTo(RulesEnforce.NONE);
        for (RulesEnforce mode : RulesEnforce.values()) {
            assertThat(new ProjectAttributes("P1", List.of(enforce), List.of(ProjectAttrValue.ofText(ProjectAttrDef.RULES_ENFORCE,
                    mode.token()))).rulesEnforce()).isEqualTo(mode);
        }
    }
}
