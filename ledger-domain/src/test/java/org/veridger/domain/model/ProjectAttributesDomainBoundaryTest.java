// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.ActorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.TextRule;

class ProjectAttributesDomainBoundaryTest {

    private static final ActorId AUTHOR = ActorId.ofStored("owner");
    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    private static CodeCatalog projectKindCatalog() {
        return new CodeCatalog(CodeGroup.PROJECT_KIND, List.of(
                new CommonCode(CodeGroup.PROJECT_KIND, CodeValue.of("WEB"), "웹", "Web", null, null, 1,
                        CodeState.ACTIVE, CodeDirection.CANONICAL, AUTHOR),
                new CommonCode(CodeGroup.PROJECT_KIND, CodeValue.of("CLI"), "CLI", "CLI", null, null, 2,
                        CodeState.ACTIVE, CodeDirection.CANONICAL, AUTHOR),
                new CommonCode(CodeGroup.PROJECT_KIND, CodeValue.of("API"), "API", "API", null, null, 3,
                        CodeState.ACTIVE, CodeDirection.CANONICAL, AUTHOR)));
    }

    @Test
    void projectAttrDefRejectsInvalidFlagsTypeCombinationsMaxCountAndShowWhen() {
        assertThatThrownBy(() -> new ProjectAttrDef("x", "엑스", "X", AttributeFormat.TEXT, null,
                2, 0, 0, 0, 1, null, null, 1, CodeState.ACTIVE, 1, AUTHOR, NOW))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.OUT_OF_RANGE));
        assertThatThrownBy(() -> new ProjectAttrDef("x", "엑스", "X", AttributeFormat.TEXT, null,
                0, -1, 0, 0, 1, null, null, 1, CodeState.ACTIVE, 1, AUTHOR, NOW))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> new ProjectAttrDef("x", "엑스", "X", AttributeFormat.TEXT, null,
                0, 0, 2, 0, 1, null, null, 1, CodeState.ACTIVE, 1, AUTHOR, NOW))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> new ProjectAttrDef("x", "엑스", "X", AttributeFormat.TEXT, null,
                0, 0, 0, -1, 1, null, null, 1, CodeState.ACTIVE, 1, AUTHOR, NOW))
                .isInstanceOf(ValidationException.class);

        // Blank English name falls back to Korean name; explicit English name is preserved.
        ProjectAttrDef blankEn = ProjectAttrDef.of("note", "메모", "   ", AttributeFormat.TEXT, null,
                false, false, true, false, 1, null, "   ", 1, CodeState.ACTIVE, 1, AUTHOR, NOW);
        assertThat(blankEn.nameEn()).isEqualTo("메모");
        assertThat(blankEn.required()).isTrue();
        assertThat(blankEn.showWhen()).isNull();

        ProjectAttrDef nullEn = ProjectAttrDef.of("note2", "메모2", null, AttributeFormat.TEXT, null,
                false, false, false, false, 99, null, "test_cases", 2, CodeState.ACTIVE, 1, AUTHOR, NOW);
        assertThat(nullEn.nameEn()).isEqualTo("메모2");
        assertThat(nullEn.required()).isFalse();
        assertThat(nullEn.maxCount()).isEqualTo(1);
        assertThat(nullEn.showWhen()).isEqualTo("test_cases");

        // CODE without codeGroup and non-CODE with codeGroup are both rejected.
        assertThatThrownBy(() -> ProjectAttrDef.of("bad_code", "잘못", "Bad", AttributeFormat.CODE, null,
                false, false, false, false, 1, null, null, 1, CodeState.ACTIVE, 1, AUTHOR, NOW))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.EXISTS_ONLY_FOR));
        assertThatThrownBy(() -> ProjectAttrDef.of("bad_text", "잘못", "Bad", AttributeFormat.TEXT, CodeGroup.PROJECT_KIND,
                false, false, false, false, 1, null, null, 1, CodeState.ACTIVE, 1, AUTHOR, NOW))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.EXISTS_ONLY_FOR));

        // multi requires CODE; main requires multi.
        assertThatThrownBy(() -> ProjectAttrDef.of("bad_multi", "다중", "Multi", AttributeFormat.TEXT, null,
                true, false, false, false, 3, null, null, 1, CodeState.ACTIVE, 1, AUTHOR, NOW))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.EXISTS_ONLY_FOR));
        assertThatThrownBy(() -> ProjectAttrDef.of("bad_main", "대표", "Main", AttributeFormat.CODE, CodeGroup.PROJECT_KIND,
                false, true, false, false, 1, null, null, 1, CodeState.ACTIVE, 1, AUTHOR, NOW))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.REQUIRED_WHEN_SET));

        // maxCount bounds [1, 50] on multi CODE attributes.
        assertThatThrownBy(() -> ProjectAttrDef.of("low_max", "최소", "Low", AttributeFormat.CODE, CodeGroup.PROJECT_KIND,
                true, false, false, false, 0, null, null, 1, CodeState.ACTIVE, 1, AUTHOR, NOW))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.OUT_OF_RANGE));
        assertThatThrownBy(() -> ProjectAttrDef.of("high_max", "최대", "High", AttributeFormat.CODE, CodeGroup.PROJECT_KIND,
                true, false, false, false, ProjectAttrDef.MAX_COUNT_LIMIT + 1, null, null, 1, CodeState.ACTIVE, 1, AUTHOR, NOW))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.OUT_OF_RANGE));

        // showWhen cannot reference the attribute itself.
        assertThatThrownBy(() -> ProjectAttrDef.of("self_ref", "자기참조", "Self", AttributeFormat.FLAG, null,
                false, false, false, false, 1, "N", "self_ref", 1, CodeState.ACTIVE, 1, AUTHOR, NOW))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.MUST_DIFFER_FROM));

        // checkedName rejects null and blank.
        assertThatThrownBy(() -> ProjectAttrDef.checkedName("attr_name", null))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.REQUIRED));
        assertThatThrownBy(() -> ProjectAttrDef.checkedName("attr_name", "   "))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.REQUIRED));
    }

    @Test
    void projectAttrDefSameFormDetectsEveryStructuralChange() {
        ProjectAttrDef base = ProjectAttrDef.of("kind", "유형", "Kind", AttributeFormat.CODE, CodeGroup.PROJECT_KIND,
                true, true, false, true, 5, null, null, 1, CodeState.ACTIVE, 1, AUTHOR, NOW);
        ProjectAttrDef sameFormDifferentLabels = ProjectAttrDef.of("kind", "종류", "Type", AttributeFormat.CODE,
                CodeGroup.PROJECT_KIND, true, true, true, true, 5, null, null, 9, CodeState.INACTIVE, 2, AUTHOR, NOW);
        assertThat(base.sameForm(sameFormDifferentLabels)).isTrue();

        ProjectAttrDef diffType = ProjectAttrDef.of("kind", "유형", "Kind", AttributeFormat.TEXT, null,
                false, false, false, true, 1, null, null, 1, CodeState.ACTIVE, 1, AUTHOR, NOW);
        ProjectAttrDef diffGroup = ProjectAttrDef.of("kind", "유형", "Kind", AttributeFormat.CODE, CodeGroup.ISSUE_SEVERITY,
                true, true, false, true, 5, null, null, 1, CodeState.ACTIVE, 1, AUTHOR, NOW);
        ProjectAttrDef diffMulti = ProjectAttrDef.of("kind", "유형", "Kind", AttributeFormat.CODE, CodeGroup.PROJECT_KIND,
                false, false, false, true, 1, null, null, 1, CodeState.ACTIVE, 1, AUTHOR, NOW);
        ProjectAttrDef diffMain = ProjectAttrDef.of("kind", "유형", "Kind", AttributeFormat.CODE, CodeGroup.PROJECT_KIND,
                true, false, false, true, 5, null, null, 1, CodeState.ACTIVE, 1, AUTHOR, NOW);
        ProjectAttrDef diffMax = ProjectAttrDef.of("kind", "유형", "Kind", AttributeFormat.CODE, CodeGroup.PROJECT_KIND,
                true, true, false, true, 10, null, null, 1, CodeState.ACTIVE, 1, AUTHOR, NOW);

        assertThat(base.sameForm(diffType)).isFalse();
        assertThat(base.sameForm(diffGroup)).isFalse();
        assertThat(base.sameForm(diffMulti)).isFalse();
        assertThat(base.sameForm(diffMain)).isFalse();
        assertThat(base.sameForm(diffMax)).isFalse();
    }

    @Test
    void projectAttrInputValidatesEmptyNonCodeTextLengthAndCodeConstraints() {
        ProjectAttrInput fromNulls = new ProjectAttrInput("note", null, "   ");
        assertThat(fromNulls.values()).isEmpty();
        assertThat(fromNulls.main()).isNull();

        ProjectAttrInput filtered = new ProjectAttrInput("kind", Arrays.asList(null, "  ", " WEB "), " WEB ");
        assertThat(filtered.values()).containsExactly("WEB");
        assertThat(filtered.main()).isEqualTo("WEB");

        assertThat(ProjectAttrInput.single("note", null).values()).isEmpty();
        assertThat(ProjectAttrInput.single("note", "hello").values()).containsExactly("hello");

        ProjectAttrDef requiredText = ProjectAttrDef.of("owner_team", "담당팀", "Team", AttributeFormat.TEXT, null,
                false, false, true, false, 1, null, null, 1, CodeState.ACTIVE, 1, AUTHOR, NOW);
        ProjectAttrDef optionalText = ProjectAttrDef.of("memo", "메모", "Memo", AttributeFormat.TEXT, null,
                false, false, false, false, 1, null, null, 2, CodeState.ACTIVE, 1, AUTHOR, NOW);
        ProjectAttrDef multiCodeWithMain = ProjectAttrDef.of("kind", "유형", "Kind", AttributeFormat.CODE,
                CodeGroup.PROJECT_KIND, true, true, false, false, 2, null, null, 3, CodeState.ACTIVE, 1, AUTHOR, NOW);
        ProjectAttrDef multiCodeNoMain = ProjectAttrDef.of("tags", "태그", "Tags", AttributeFormat.CODE,
                CodeGroup.PROJECT_KIND, true, false, false, false, 2, null, null, 4, CodeState.ACTIVE, 1, AUTHOR, NOW);
        CodeCatalog catalog = projectKindCatalog();

        // Empty values: required throws REQUIRED; main without values throws REQUIRED_WHEN_SET.
        assertThatThrownBy(() -> new ProjectAttrInput("owner_team", List.of(), null)
                .rows(requiredText, null, List.of()))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.REQUIRED));
        assertThatThrownBy(() -> new ProjectAttrInput("memo", List.of(), "WEB")
                .rows(optionalText, null, List.of()))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.REQUIRED_WHEN_SET));

        // Non-CODE with main set throws EXISTS_ONLY_FOR; TEXT exceeding max length throws MUST_BE_AT_MOST_CHARS.
        assertThatThrownBy(() -> new ProjectAttrInput("memo", List.of("hello"), "hello")
                .rows(optionalText, null, List.of()))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.EXISTS_ONLY_FOR));
        String tooLong = "a".repeat(TextRule.ATTRIBUTE_TEXT.max() + 1);
        assertThatThrownBy(() -> ProjectAttrInput.single("memo", tooLong)
                .rows(optionalText, null, List.of()))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS));

        // CODE: duplicate values, > maxCount, main on non-main def, main not in selected codes.
        assertThatThrownBy(() -> new ProjectAttrInput("kind", List.of("WEB", "WEB"), null)
                .rows(multiCodeWithMain, catalog, List.of()))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.LISTED_TWICE));
        assertThatThrownBy(() -> new ProjectAttrInput("kind", List.of("WEB", "CLI", "API"), null)
                .rows(multiCodeWithMain, catalog, List.of()))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.MUST_HOLD_ITEMS));
        assertThatThrownBy(() -> new ProjectAttrInput("tags", List.of("WEB"), "WEB")
                .rows(multiCodeNoMain, catalog, List.of()))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.EXISTS_ONLY_FOR));
        assertThatThrownBy(() -> new ProjectAttrInput("kind", List.of("WEB"), "CLI")
                .rows(multiCodeWithMain, catalog, List.of()))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.MUST_MATCH));
    }

    @Test
    void projectAttrValueRejectsMixedCodeTextAndInvalidMainFlag() {
        assertThatThrownBy(() -> new ProjectAttrValue("kind", "WEB", CodeGroup.PROJECT_KIND, null, "text", 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProjectAttrValue("kind", "WEB", null, CodeValue.of("WEB"), null, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProjectAttrValue("kind", "WEB", null, null, null, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProjectAttrValue("kind", "WEB", CodeGroup.PROJECT_KIND, CodeValue.of("WEB"), "both", 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProjectAttrValue("kind", "WEB", CodeGroup.PROJECT_KIND, CodeValue.of("WEB"), null, 2))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProjectAttrValue("kind", "WEB", CodeGroup.PROJECT_KIND, CodeValue.of("WEB"), null, -1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ProjectAttrValue("memo", ProjectAttrValue.SINGLE, null, null, "txt", 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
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
}
