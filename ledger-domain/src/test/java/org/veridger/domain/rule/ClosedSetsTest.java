// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.Expect;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CodeAttributes;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.workrule.RuleProposalDecision;
import org.veridger.domain.workrule.WorkRuleCheckStatus;
import org.veridger.domain.workrule.WorkRuleFormat;

/** DOM-020: the closed sets of the ledger and their tokens. */
class ClosedSetsTest {

    private static <E extends Enum<E>> Set<String> names(Class<E> type) {
        return Set.copyOf(Arrays.stream(type.getEnumConstants()).map(Enum::name).toList());
    }

    @DisplayName("DOM-020: enums cover all universal ledger states")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.EnumsAndCodesTest.dom020_enumsCoverAllUniversalLedgerStates()")
    void dom020_enumsCoverAllUniversalLedgerStates() {
        assertThat(names(IssueStatus.class)).containsExactlyInAnyOrder("OPEN", "RESOLVED", "VERIFIED",
                "NOT_AN_ISSUE", "DISPUTED", "MERGED");
        assertThat(names(SpecStatus.class)).containsExactlyInAnyOrder("DRAFT", "PLANNED", "ACTIVE", "BLOCKED",
                "COMPLETED", "VERIFIED", "CANCELLED");
        assertThat(names(TaskState.class)).containsExactlyInAnyOrder("UNKNOWN", "PLANNED", "ACTIVE", "BLOCKED",
                "COMPLETED", "VERIFIED", "CANCELLED");
        assertThat(names(CriterionState.class)).containsExactlyInAnyOrder("UNKNOWN", "PLANNED", "ACTIVE",
                "COMPLETED", "MET", "NOT_MET");
        assertThat(Scope.assignable()).extracting(Scope::token).containsExactly(
                "read", "issue_create", "issue_update", "spec_create", "spec_update", "task_create", "task_update",
                "criterion_create", "criterion_update", "deliverable_create", "deliverable_update",
                "milestone_create", "milestone_update", "adr_create", "adr_update", "verification_record", "verify",
                "test_sync", "test_upload", "test_scope", "test_review", "rule_propose", "rule_publish");
        assertThat(Scope.READ.isWriteScope()).isFalse();
        assertThat(Scope.ISSUE_CREATE.isWriteScope()).isTrue();
        assertThat(names(MilestoneStatus.class)).containsExactlyInAnyOrder("ACTIVE", "CLOSED", "ARCHIVED");
        assertThat(MilestoneStatus.ACTIVE.acceptsWork()).isTrue();
        assertThat(MilestoneStatus.CLOSED.acceptsWork()).isFalse();
        assertThat(MilestoneStatus.ARCHIVED.acceptsWork()).isFalse();
        assertThat(names(Channel.class)).containsExactlyInAnyOrder("AUTHOR", "REVIEWER", "ADMIN");
        assertThat(Tokens.allowed(CheckResult.values())).containsExactly("passed", "failed", "cancelled");
        assertThat(Tokens.allowed(DeliverableTarget.values())).containsExactly("issue", "spec", "task");
        assertThat(Tokens.allowed(CodeState.values())).containsExactly("ACTIVE", "INACTIVE");
        assertThat(Tokens.allowed(CodeGroup.values())).containsExactly("ISSUE_CATEGORY", "ISSUE_SEVERITY",
                "DELIVERABLE_KIND", "RELATION_KIND", "PROJECT_KIND", "WORK_RULE_KIND", "RULES_ENFORCEMENT",
                "TEST_CASE_KIND");
        assertThat(Tokens.parse("scope", "verify", Scope.values())).isEqualTo(Scope.VERIFY);
        assertThat(Tokens.parse("check_result", "passed", CheckResult.values())).isEqualTo(CheckResult.PASSED);
    }

    @DisplayName("DOM-020: unknown tokens fail with the allowed list")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.EnumsAndCodesTest.dom020_unknownTokensFailWithTheAllowedList()")
    void dom020_unknownTokensFailWithTheAllowedList() {
        ValidationException e = org.assertj.core.api.Assertions.catchThrowableOfType(ValidationException.class,
                () -> Tokens.parse("scope", "FIXED", Scope.values()));
        assertThat(e.code()).isEqualTo(ValidationCode.VALIDATION_FAILED);
        assertThat(e.issues().getFirst().allowed()).containsExactlyElementsOf(Tokens.allowed(Scope.values()));
        Expect.assertInvalid(() -> Tokens.parse("check_result", "unknown", CheckResult.values()));
        Expect.assertInvalid(() -> Tokens.parse("scope", null, Scope.values()));
        // structural link kinds vs common-code relation kinds
        assertThat(LinkKind.ofToken("issue_task")).isEqualTo(LinkKind.ISSUE_TASK);
        assertThat(LinkKind.ofToken("issue_spec")).isEqualTo(LinkKind.ISSUE_SPEC);
        assertThat(LinkKind.ofToken("spec_task")).isEqualTo(LinkKind.SPEC_TASK);
        assertThat(LinkKind.ofToken("criterion_issue")).isEqualTo(LinkKind.CRITERION_ISSUE);
        assertThat(LinkKind.ofToken("criterion_spec")).isEqualTo(LinkKind.CRITERION_SPEC);
        assertThat(LinkKind.ofToken("test_case_spec")).isEqualTo(LinkKind.TEST_CASE_SPEC);
        assertThat(LinkKind.ofToken("related")).isEqualTo(LinkKind.RELATION);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.rule.DomainEnumAndCauseTest.closedSetEnumsParseAndReject()")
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
    @DisplayName("a token of a closed set is read without its invisible edges, invisible characters alone are blank, and a control or format "
            + "character makes an unknown value")
    void closedSetsFollowTheVisibleTextPolicy() {
        String filler = Character.toString(0x3164);
        assertThat(TestCaseState.parse("state", "\u00A0active" + filler)).isEqualTo(TestCaseState.ACTIVE);
        assertThat(RuleProposalDecision.parse("decision", filler + "accept")).isEqualTo(RuleProposalDecision.ACCEPT);
        assertThat(TestIngestKind.parseOrDefault("kind", filler)).isEqualTo(TestIngestKind.RESULTS);
        assertThat(TestIngestKind.parseOrDefault("kind", "\u00A0manifest")).isEqualTo(TestIngestKind.MANIFEST);
        assertThat(WorkRuleFormat.parseOrDefault("format", "\u00A0")).isEqualTo(WorkRuleFormat.JSON);
        assertThat(AdminSignInMethod.parse("\u00A0oidc")).contains(AdminSignInMethod.OIDC);
        assertThat(AdminSignInMethod.parse("\toidc")).isEmpty();
        assertThat(AdminSessionTtlUnit.fromWireValue(filler + "days")).contains(AdminSessionTtlUnit.DAYS);
        assertThat(AdminSessionTtlUnit.fromWireValue("days\n")).isEmpty();
        assertThatThrownBy(() -> TestCaseState.parse("state", "\tactive")).isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> RuleProposalDecision.parse("decision", "accept\n")).isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> TestIngestKind.parseOrDefault("kind", "\u202Emanifest")).isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> WorkRuleFormat.parseOrDefault("format", "json\t")).isInstanceOf(ValidationException.class);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.rule.DomainEnumAndCauseTest.attributeParsersPreserveUnderlyingCause()")
    @DisplayName("AttributeFormat and CodeAttributes preserve underlying exception causes, and ProjectAttrInput names the attribute")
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
                    assertThat(e.issues().getFirst().path()).isEqualTo("attributes.notes");
                });
    }

    @Test
    @DisplayName("the views of the tests, the states of runs, waivers and tags, the kinds of waivers and the ends of a relation have their tokens")
    void theTokensOfTheTestSets() {
        assertThat(TestView.values()).extracting(TestView::token).containsExactly("catalog", "case", "runs", "run", "gaps", "scope",
                "waivers", "tags");
        assertThat(TestTagState.values()).extracting(TestTagState::token).containsExactly("ACTIVE", "RETIRED");
        assertThat(TestRunState.values()).extracting(TestRunState::token).containsExactly("OPEN", "SEALED", "PUBLISHED", "FAILED_IMPORT",
                "ABANDONED");
        assertThat(TestWaiverState.values()).extracting(TestWaiverState::token).containsExactly("REQUESTED", "APPROVED", "REJECTED",
                "EXPIRED", "WITHDRAWN");
        assertThat(TestWaiverKind.values()).extracting(TestWaiverKind::token).containsExactly("FAIL", "SKIP", "FLAKY", "NOT_RUN");
        assertThat(RelationEnd.values()).extracting(RelationEnd::token).containsExactly("a", "b");
    }
}
