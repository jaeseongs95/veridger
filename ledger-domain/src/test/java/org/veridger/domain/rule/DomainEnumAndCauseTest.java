// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CodeAttributes;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.workrule.RuleProposalDecision;
import org.veridger.domain.workrule.WorkRuleCheckStatus;
import org.veridger.domain.workrule.WorkRuleFormat;

/** Boundary tests for closed-set domain enums and preserved exception causes in attribute parsing. */
class DomainEnumAndCauseTest {

    @Test
    @DisplayName("Closed-set enums parse valid wire tokens and reject unknown inputs")
    void closedSetEnumsParseAndReject() {
        assertThat(TestCaseState.parse("state", " active ")).isEqualTo(TestCaseState.ACTIVE);
        assertThat(TestCaseState.parse("state", "RETIRED")).isEqualTo(TestCaseState.RETIRED);
        assertThat(TestCaseState.ACTIVE.token()).isEqualTo("ACTIVE");
        assertThatThrownBy(() -> TestCaseState.parse("state", "UNKNOWN"))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> TestCaseState.parse("state", null))
                .isInstanceOf(ValidationException.class);

        assertThat(TestIngestKind.parseOrDefault("kind", null)).isEqualTo(TestIngestKind.RESULTS);
        assertThat(TestIngestKind.parseOrDefault("kind", "   ")).isEqualTo(TestIngestKind.RESULTS);
        assertThat(TestIngestKind.parseOrDefault("kind", "MANIFEST")).isEqualTo(TestIngestKind.MANIFEST);
        assertThat(TestIngestKind.parseOrDefault("kind", " results ")).isEqualTo(TestIngestKind.RESULTS);
        assertThat(TestIngestKind.MANIFEST.token()).isEqualTo("manifest");
        assertThatThrownBy(() -> TestIngestKind.parseOrDefault("kind", "bogus"))
                .isInstanceOfSatisfying(ValidationException.class,
                        e -> assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE));

        assertThat(RuleProposalDecision.parse("decision", " accept ")).isEqualTo(RuleProposalDecision.ACCEPT);
        assertThat(RuleProposalDecision.parse("decision", "REJECT")).isEqualTo(RuleProposalDecision.REJECT);
        assertThat(RuleProposalDecision.ACCEPT.token()).isEqualTo("ACCEPT");
        assertThatThrownBy(() -> RuleProposalDecision.parse("decision", "MAYBE"))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> RuleProposalDecision.parse("decision", null))
                .isInstanceOf(ValidationException.class);

        assertThat(WorkRuleFormat.parseOrDefault("format", null)).isEqualTo(WorkRuleFormat.JSON);
        assertThat(WorkRuleFormat.parseOrDefault("format", "  ")).isEqualTo(WorkRuleFormat.JSON);
        assertThat(WorkRuleFormat.parseOrDefault("format", "MARKDOWN")).isEqualTo(WorkRuleFormat.MARKDOWN);
        assertThat(WorkRuleFormat.parseOrDefault("format", " json ")).isEqualTo(WorkRuleFormat.JSON);
        assertThat(WorkRuleFormat.MARKDOWN.token()).isEqualTo("markdown");
        assertThatThrownBy(() -> WorkRuleFormat.parseOrDefault("format", "yaml"))
                .isInstanceOf(ValidationException.class);

        assertThat(WorkRuleCheckStatus.values()).extracting(WorkRuleCheckStatus::token)
                .containsExactly("PASS", "NA", "WAIVED", "STALE_VER", "MISSING");
    }

    @Test
    @DisplayName("AttributeFormat, CodeAttributes, and ProjectAttrInput preserve underlying exception causes")
    void attributeParsersPreserveUnderlyingCause() {
        assertThatThrownBy(() -> AttributeFormat.INTEGER.normalize("atrb01", "not-a-number"))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.NOT_AN_INTEGER);
                    assertThat(e.getCause()).isInstanceOf(NumberFormatException.class);
                });

        assertThatThrownBy(() -> AttributeFormat.DATE.normalize("atrb02", "2026-99-99"))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.NOT_A_DATE);
                    assertThat(e.getCause()).isInstanceOf(DateTimeParseException.class);
                });

        String tooLongCodeAttr = "x".repeat(TextRule.CODE_ATTRIBUTE.max() + 1);
        assertThatThrownBy(() -> CodeAttributes.of(tooLongCodeAttr))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);
                    assertThat(e.getCause()).isInstanceOf(ValidationException.class);
                });

        ProjectAttrDef textDef = new ProjectAttrDef("notes", "메모", "Notes", AttributeFormat.TEXT, null,
                0, 0, 0, 0, 1, null, null, 10, CodeState.ACTIVE, 0L, AuthorId.OWNER, Instant.EPOCH);
        String tooLongProjAttr = "y".repeat(TextRule.ATTRIBUTE_TEXT.max() + 1);
        assertThatThrownBy(() -> ProjectAttrInput.single("notes", tooLongProjAttr).rows(textDef, null, List.of()))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);
                    assertThat(e.getCause()).isInstanceOf(ValidationException.class);
                });
    }
}
