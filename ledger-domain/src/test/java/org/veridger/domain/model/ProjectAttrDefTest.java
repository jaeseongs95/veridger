// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.time.Instant;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.ActorId;

/** The definitions of the attributes of a project. */
class ProjectAttrDefTest {

    private static final ActorId AUTHOR = ActorId.ofStored("owner");

    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.model.ProjectAttributesDomainBoundaryTest.projectAttrDefRejectsInvalidFlagsTypeCombinationsMaxCountAndShowWhen()")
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
    @VeridgerCase(testRef = "org.veridger.domain.model.ProjectAttributesDomainBoundaryTest.projectAttrDefSameFormDetectsEveryStructuralChange()")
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

    private static ProjectAttrDef def(String name, AttributeFormat type, @Nullable CodeGroup group, boolean multi,
            boolean main, boolean required, boolean system, int maxCount, @Nullable String showWhen,
            @Nullable CodeState state) {
        return ProjectAttrDef.of(name, "이름", null, type, group, multi, main, required, system, maxCount, null, showWhen, 1, state, 1, AUTHOR,
                NOW);
    }

    private static ValidationIssue refusal(ThrowingCallable call) {
        return catchThrowableOfType(ValidationException.class, call).issues().getFirst();
    }

    @Test
    @DisplayName("the flags read back as booleans, an absent English name is the Korean one, an absent state is active, and only an "
            + "active definition is active")
    void theFlagsReadBack() {
        ProjectAttrDef all = def("kind", AttributeFormat.CODE, CodeGroup.PROJECT_KIND, true, true, true, true, 3, null, null);
        ProjectAttrDef none = def("memo", AttributeFormat.TEXT, null, false, false, false, false, 7, null, CodeState.INACTIVE);

        assertThat(List.of(all.multi(), all.marksMainCode(), all.required(), all.system(), all.active())).containsOnly(true);
        assertThat(List.of(none.multi(), none.marksMainCode(), none.required(), none.system(), none.active())).containsOnly(false);
        assertThat(all.nameEn()).isEqualTo("이름");
        assertThat(all.state()).isEqualTo(CodeState.ACTIVE);
        assertThat(all.maxCount()).isEqualTo(3);
        assertThat(none.maxCount()).as("a single value holds one").isEqualTo(1);
    }

    @Test
    @DisplayName("a multi-use attribute holds 1 to 50 values; multiple values are for codes only; a definition may not show only when it "
            + "is set itself; a flag is 0 or 1")
    void theShapeOfADefinition() {
        assertThat(def("kind", AttributeFormat.CODE, CodeGroup.PROJECT_KIND, true, false, false, false, 50, null, null).maxCount()).isEqualTo(50);
        assertThat(def("kind", AttributeFormat.CODE, CodeGroup.PROJECT_KIND, true, false, false, false, 1, null, null).maxCount()).isEqualTo(1);
        for (int outside : new int[] {0, 51}) {
            ValidationIssue issue = refusal(() -> def("kind", AttributeFormat.CODE, CodeGroup.PROJECT_KIND, true, false, false, false, outside,
                    null, null));
            assertThat(issue.path()).isEqualTo("max_count");
            assertThat(issue.reasonArgs()).containsExactly("1", "50");
        }
        assertThat(refusal(() -> def("memo", AttributeFormat.TEXT, null, true, false, false, false, 2, null, null)).path())
                .isEqualTo("multi_use");
        assertThat(refusal(() -> def("memo", AttributeFormat.TEXT, null, false, false, false, false, 1, "memo", null)).reason())
                .isEqualTo(ValidationReason.MUST_DIFFER_FROM);
        assertThat(def("memo", AttributeFormat.TEXT, null, false, false, false, false, 1, " kind ", null).showWhen()).isEqualTo("kind");
        assertThat(refusal(() -> new ProjectAttrDef("memo", "메모", null, AttributeFormat.TEXT, null, 2, 0, 0, 0, 1, null, null, 1, null, 1,
                AUTHOR, NOW)).path()).isEqualTo("multi_use");
        assertThat(refusal(() -> new ProjectAttrDef("memo", "메모", null, AttributeFormat.TEXT, null, 0, 0, 0, -1, 1, null, null, 1, null, 1,
                AUTHOR, NOW)).path()).isEqualTo("system_flag");
    }
}
