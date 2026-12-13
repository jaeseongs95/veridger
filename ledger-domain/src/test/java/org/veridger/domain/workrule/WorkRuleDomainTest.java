// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.model.IssueRuleLink;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.model.ProjectAttrValue;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.ProjectCode;

class WorkRuleDomainTest {

    @Test
    @DisplayName("Set code rejects hyphens, rule/proposal IDs format cleanly")
    void idsAndSetCodes() {
        assertThat(WorkRuleSetCode.of("DEMO").value()).isEqualTo("DEMO");
        assertThat(WorkRuleSetCode.of(ProjectCode.of("ALPHA_1")).value()).isEqualTo("ALPHA_1");
        assertThat(WorkRuleSetCode.parse("BAD-CODE")).isEmpty();
        assertThatThrownBy(() -> WorkRuleSetCode.of("BAD-CODE"))
                .isInstanceOf(ValidationException.class);

        WorkRuleId ruleId = WorkRuleId.of(WorkRuleSetCode.of("DEMO"), 1L);
        assertThat(ruleId.value()).isEqualTo("DEMO-R-0001");
        assertThat(ruleId.setCode().value()).isEqualTo("DEMO");
        assertThat(ruleId.number()).isEqualTo(1L);
        assertThat(WorkRuleId.parse("DEMO-R-0001")).contains(ruleId);
        assertThat(WorkRuleId.parse("bad")).isEmpty();
        assertThatThrownBy(() -> WorkRuleId.of("bad")).isInstanceOf(ValidationException.class);

        WorkRuleProposalId propId = WorkRuleProposalId.of(WorkRuleSetCode.of("DEMO"), 12L);
        assertThat(propId.value()).isEqualTo("DEMO-P-0012");
        assertThat(propId.setCode().value()).isEqualTo("DEMO");
        assertThat(propId.number()).isEqualTo(12L);
        assertThat(WorkRuleProposalId.parse("DEMO-P-0012")).contains(propId);
        assertThatThrownBy(() -> WorkRuleProposalId.of("DEMO-R-0012")).isInstanceOf(ValidationException.class);
    }

    @Test
    @DisplayName("Text bounds enforce character counts and normalization")
    void textBounds() {
        assertThat(WorkRuleText.requiredTitle("a".repeat(200))).hasSize(200);
        assertThatThrownBy(() -> WorkRuleText.requiredTitle("a".repeat(201)))
                .isInstanceOf(ValidationException.class);
        assertThat(WorkRuleText.requiredBody("b".repeat(4000))).hasSize(4000);
        assertThatThrownBy(() -> WorkRuleText.requiredBody("b".repeat(4001)))
                .isInstanceOf(ValidationException.class);
        assertThat(WorkRuleText.optionalSourceQuote("c".repeat(4000))).hasSize(4000);
        assertThatThrownBy(() -> WorkRuleText.optionalSourceQuote("c".repeat(4001)))
                .isInstanceOf(ValidationException.class);
        assertThat(WorkRuleText.optionalAdrRef("DEMO-ADR-0001")).isEqualTo("DEMO-ADR-0001");
        assertThat(WorkRuleText.optionalAdrRef("  ")).isNull();
        assertThatThrownBy(() -> WorkRuleText.optionalAdrRef("not-an-adr"))
                .isInstanceOf(ValidationException.class);
        assertThat(WorkRuleText.requiredSetName("Shared Set")).isEqualTo("Shared Set");
        assertThatThrownBy(() -> WorkRuleText.requiredSetName("n".repeat(101)))
                .isInstanceOf(ValidationException.class);
        assertThat(WorkRuleText.requiredReason("reason", "Valid reason text here")).isEqualTo("Valid reason text here");
        assertThatThrownBy(() -> WorkRuleText.requiredReason("reason", "short"))
                .isInstanceOf(ValidationException.class)
                .extracting(e -> ((ValidationException) e).code())
                .isEqualTo(ValidationCode.REASON_INVALID);
        assertThat(WorkRuleText.optionalWaivedReason(null)).isNull();
        assertThat(WorkRuleText.optionalWaivedReason("Waived because offline test host")).isNotNull();
        assertThatThrownBy(() -> WorkRuleText.optionalWaivedReason("short"))
                .isInstanceOf(ValidationException.class)
                .extracting(e -> ((ValidationException) e).code())
                .isEqualTo(ValidationCode.VALIDATION_FAILED);
    }

    @Test
    @DisplayName("RulesEnforce is a closed set that fails closed on unknown stored values")
    void rulesEnforceClosedSet() {
        assertThat(RulesEnforce.parseStored(null)).isEqualTo(RulesEnforce.NONE);
        assertThat(RulesEnforce.parseStored("NONE").requiresAck()).isFalse();
        assertThat(RulesEnforce.parseStored("ACK").requiresAck()).isTrue();
        assertThat(RulesEnforce.parseStored("ACK").requiresCheck()).isFalse();
        assertThat(RulesEnforce.parseStored("CHECK").requiresCheck()).isTrue();
        assertThatThrownBy(() -> RulesEnforce.parseStored("STRICT"))
                .isInstanceOf(ValidationException.class);

        ProjectAttrDef def = ProjectAttrDef.of(ProjectAttrDef.RULES_ENFORCE, "규칙 집행", "Rules enforcement",
                AttributeFormat.CODE, CodeGroup.RULES_ENFORCEMENT, false, false, false, true, 1, "NONE", null, 40,
                CodeState.ACTIVE, 0L, AuthorId.OWNER, null);
        ProjectAttributes defaultAttrs = new ProjectAttributes("P1", List.of(def), List.of());
        assertThat(defaultAttrs.rulesEnforce()).isEqualTo(RulesEnforce.NONE);
        ProjectAttributes invalidAttrs = new ProjectAttributes("P1", List.of(def),
                List.of(ProjectAttrValue.ofCode(ProjectAttrDef.RULES_ENFORCE, CodeGroup.RULES_ENFORCEMENT,
                        CodeValue.of("UNKNOWN"), false)));
        assertThatThrownBy(invalidAttrs::rulesEnforce).isInstanceOf(ValidationException.class);
    }

    @Test
    @DisplayName("RULE_PROPOSE and RULE_PUBLISH are standalone assignable scopes outside all bundles")
    void scopesAreStandalone() {
        assertThat(Scope.assignable()).contains(Scope.RULE_PROPOSE, Scope.RULE_PUBLISH);
        for (Scope bundle : List.of(Scope.ISSUE, Scope.SPEC, Scope.TASK, Scope.DELIVERABLE, Scope.RULE_PROPOSE)) {
            assertThat(bundle.effectiveScopes()).doesNotContain(Scope.RULE_PUBLISH);
        }
        for (Scope bundle : List.of(Scope.ISSUE, Scope.SPEC, Scope.TASK, Scope.DELIVERABLE)) {
            assertThat(bundle.effectiveScopes()).doesNotContain(Scope.RULE_PROPOSE);
        }
        assertThat(CodeGroup.RULES_ENFORCEMENT.alwaysActive()).isTrue();
        assertThat(CodeGroup.WORK_RULE_KIND.alwaysActive()).isFalse();
    }

    @Test
    @DisplayName("Markdown renderer is deterministic, parses lang header, and locates first diff line")
    void markdownDeterminismAndHeader() {
        WorkRuleMarkdown.RuleRow row = new WorkRuleMarkdown.RuleRow(
                "DEMO-R-0001", "DEMO", 1L, WorkRuleLevel.MUST,
                List.of(WorkRulePhase.GENERAL, WorkRulePhase.BEFORE_COMPLETE), WorkRuleRole.ALL,
                "PROCESS", 1, "Test first", "Run all tests.\nRecord VER.", "DEMO-ADR-0001", "Original quote", null);
        WorkRuleMarkdown.Snapshot snap = new WorkRuleMarkdown.Snapshot(
                "DEMO", 1L, "8d757552a0ca2dc2e54e1c0c3534ea45117babf1c3b9f8787e0bf7e2868cd9b3",
                List.of(new WorkRuleCanonical.SetEntry("DEMO", 1L,
                        "21d8bef39d7bab1ecacad29494f5abbc0789b372f8558d3804f395f32aa4f524")),
                List.of(row));

        byte[] en1 = WorkRuleMarkdown.renderBytes(snap, "en");
        byte[] en2 = WorkRuleMarkdown.renderBytes(snap, null);
        byte[] ko = WorkRuleMarkdown.renderBytes(snap, "ko");
        assertThat(en1).isEqualTo(en2);
        assertThat(WorkRuleMarkdown.hasHeader(en1)).isTrue();
        assertThat(WorkRuleMarkdown.headerLang(en1)).contains("en");
        assertThat(WorkRuleMarkdown.headerLang(ko)).contains("ko");
        assertThat(WorkRuleMarkdown.hasHeader("# hand-written".getBytes(StandardCharsets.UTF_8))).isFalse();
        assertThat(WorkRuleMarkdown.render(snap, "en")).contains("Run all tests.", "Original quote", "DEMO-ADR-0001")
                .endsWith("\n").doesNotContain("\r");
        assertThat(WorkRuleMarkdown.firstDiffLine(en1, en2)).isZero();
        byte[] altered = WorkRuleMarkdown.render(snap, "en").replace("Run all tests.", "Run some tests.")
                .getBytes(StandardCharsets.UTF_8);
        assertThat(WorkRuleMarkdown.firstDiffLine(en1, altered)).isGreaterThan(1);
        assertThatThrownBy(() -> WorkRuleMarkdown.parseLang("fr")).isInstanceOf(ValidationException.class);
    }

    @Test
    @DisplayName("IssueRuleLink exposes structural token issue_rule and ISSUE_RULE_LINK history entity")
    void issueRuleLinkContract() {
        IssueRuleLink link = new IssueRuleLink(IssueId.of("DEMO-I-0001"), WorkRuleId.of("DEMO-R-0001"), AuthorId.OWNER);
        assertThat(link.kind()).isEqualTo(LinkKind.ISSUE_RULE);
        assertThat(LinkKind.ofToken("issue_rule")).isEqualTo(LinkKind.ISSUE_RULE);
        assertThat(link.historyEntity()).isEqualTo(HistoryEntity.ISSUE_RULE_LINK);
        assertThat(link.historyId()).isEqualTo("DEMO-I-0001|DEMO-R-0001");
        assertThat(link.historyOwner()).isEqualTo("DEMO-I-0001");
    }
}
