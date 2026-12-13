// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.GetPromptRequest;
import io.modelcontextprotocol.spec.McpSchema.GetPromptResult;
import io.modelcontextprotocol.spec.McpSchema.Prompt;
import io.modelcontextprotocol.spec.McpSchema.ReadResourceRequest;
import io.modelcontextprotocol.spec.McpSchema.ReadResourceResult;
import io.modelcontextprotocol.spec.McpSchema.ResourceTemplate;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.TextResourceContents;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.workrule.WorkRuleDraftService;
import org.veridger.application.workrule.WorkRuleModels.DraftInput;
import org.veridger.application.workrule.WorkRulePublishService;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.mcp.catalog.WorkRuleMcpFeatures;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.BatchResults;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.Ledger;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.WorkRuleOutputs;
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.JsonNode;

/**
 * End-to-end MCP wire tests for project work rules: delivery ({@code ledger_rules} JSON/Markdown, {@code ledger_projects},
 * MCP resource template and prompt), independent canonical SHA-256 verification, signed {@code ledger_rules_ack},
 * dynamic {@code rules_notice} (including multi-project batch and replay recomputation), {@code rules_enforce}
 * ACK/CHECK gates and VER {@code rule_id}, {@code issue_rule} link, and delegated {@code rule_publish} tools.
 */
@McpServerTest
class WorkRuleMcpTest {

    private static final List<String> PHASE_ORDER = List.of(
            "GENERAL", "BEFORE_COMPLETE", "BEFORE_REVIEW", "BEFORE_RELEASE");

    @Test
    @DisplayName("ledger_rules JSON/Markdown, independent SHA-256 verification (with overrides & source_quote), since_rev diff, markdown conflicts, MCP resource & prompt")
    void deliveryIndependentSha256MarkdownResourceAndPrompt(McpSession session, Scenario scenario) throws Exception {
        String projectId = scenario.projectId();
        String projectCode = scenario.code();
        WorkRuleSetService sets = scenario.bean(WorkRuleSetService.class);
        WorkRuleDraftService drafts = scenario.bean(WorkRuleDraftService.class);
        WorkRulePublishService publisher = scenario.bean(WorkRulePublishService.class);

        // Rev 0 baseline via ledger_projects and ledger_rules
        ReadOutputs.ProjectRow proj0 = readProject(session, projectId);
        assertThat(proj0.rulesRev()).isZero();
        assertThat(proj0.rulesSha256()).isNull();
        assertThat(proj0.rulesEnforce()).isEqualTo("NONE");

        // Shared set + linked to project + published
        String sharedCode = "SHR" + projectCode;
        sets.addSharedSet(sharedCode, "Shared Standards", TestOwners.OWNER);
        String sharedRuleId = drafts.saveDraftAsOwner(sharedCode, new DraftInput(null, WorkRuleDraftAction.ADD,
                "MUST", List.of("BEFORE_COMPLETE", "GENERAL"), "AUTHOR", "QUALITY", null,
                "All public APIs must document nullability.", null, 10, "Document API contracts",
                "Every exported method must declare nullability and invariants."), TestOwners.OWNER).ruleId();
        sets.linkSharedSet(projectId, sharedCode, 10, TestOwners.OWNER);
        publisher.publishAsOwner(sharedCode, "Initial shared set publish", null, TestOwners.OWNER);

        // Project set with a rule overriding the shared rule + a second project rule with quote
        String projRule1 = drafts.saveDraftAsOwner(projectCode, new DraftInput(null, WorkRuleDraftAction.ADD,
                "MUST", List.of("BEFORE_COMPLETE"), "ALL", "SECURITY", null,
                "Quoted from security review.", sharedRuleId, 5, "Strict API validation",
                "Validate every incoming boundary payload strictly."), TestOwners.OWNER).ruleId();
        String projRule2 = drafts.saveDraftAsOwner(projectCode, new DraftInput(null, WorkRuleDraftAction.ADD,
                "SHOULD", List.of("GENERAL"), "REVIEWER", "DOCS", null, null, null, 20, "Keep docs bilingual",
                "Update English and Korean docs together."), TestOwners.OWNER).ruleId();
        publisher.publishAsOwner(projectCode, "Initial project rules publish", null, TestOwners.OWNER);

        // Verify ledger_projects carries rev/sha/enforce
        ReadOutputs.ProjectRow projNow = readProject(session, projectId);
        assertThat(projNow.rulesRev()).isEqualTo(2L);
        assertThat(projNow.rulesSha256()).isNotBlank();
        assertThat(projNow.rulesEnforce()).isEqualTo("NONE");

        // Default ledger_rules omits body and source_quote
        WorkRuleOutputs.Rules defaultResp = session.ok("ledger_rules", Map.of("project", projectId),
                WorkRuleOutputs.Rules.class);
        assertThat(defaultResp.rulesRev()).isEqualTo(2L);
        assertThat(defaultResp.rulesSha256()).isEqualTo(projNow.rulesSha256());
        assertThat(defaultResp.composition()).hasSize(2);
        assertThat(defaultResp.rules()).hasSize(3);
        assertThat(defaultResp.rules()).allSatisfy(r -> {
            assertThat(r.body()).isNull();
            assertThat(r.sourceQuote()).isNull();
        });

        // Unfiltered include_text=true JSON allows completely independent SHA-256 recomputation
        CallToolResult fullCall = session.call("ledger_rules",
                Map.of("project", projectId, "include_text", true));
        assertThat(fullCall.isError()).isFalse();
        String fullText = McpSession.text(fullCall);
        // Verify vendor-neutral response (no vendor branching or vendor names)
        assertThat(fullText.toLowerCase()).doesNotContain("claude").doesNotContain("codex")
                .doesNotContain("antigravity");
        JsonNode data = session.mapper().readTree(fullText).path("data");
        verifyIndependentCanonicalHashes(projectId, data);

        // since_rev=1 diff shows only project set additions
        WorkRuleOutputs.Rules diffResp = session.ok("ledger_rules",
                Map.of("project", projectId, "since_rev", 1L), WorkRuleOutputs.Rules.class);
        assertThat(diffResp.changes()).isNotNull();
        assertThat(diffResp.changes().added()).extracting(WorkRuleOutputs.RuleItem::id)
                .containsExactlyInAnyOrder(projRule1, projRule2);
        assertThat(diffResp.changes().changed()).isEmpty();
        assertThat(diffResp.changes().retired()).isEmpty();

        // Markdown format (en & ko) includes body + source_quote and matches MCP resource & prompt byte-for-byte
        WorkRuleOutputs.Rules mdEn = session.ok("ledger_rules",
                Map.of("project", projectId, "format", "markdown", "lang", "en"), WorkRuleOutputs.Rules.class);
        assertThat(mdEn.markdown()).contains("lang=en", "Strict API validation",
                "Validate every incoming boundary payload strictly.", "Quoted from security review.",
                "Document API contracts", "All public APIs must document nullability.");

        WorkRuleOutputs.Rules mdKo = session.ok("ledger_rules",
                Map.of("project", projectId, "format", "markdown", "lang", "ko"), WorkRuleOutputs.Rules.class);
        assertThat(mdKo.markdown()).contains("lang=ko", "Strict API validation");

        // format=markdown combined with phase, role, since_rev, or fields -> VALIDATION_FAILED
        for (Map<String, Object> bad : List.of(
                Map.<String, Object>of("project", projectId, "format", "markdown", "phase", "GENERAL"),
                Map.<String, Object>of("project", projectId, "format", "markdown", "role", "AUTHOR"),
                Map.<String, Object>of("project", projectId, "format", "markdown", "since_rev", 1L),
                Map.<String, Object>of("project", projectId, "format", "markdown", "fields", List.of("markdown")))) {
            ToolError err = session.failed("ledger_rules", bad);
            assertThat(err.code()).as("conflict args %s", bad).isEqualTo("VALIDATION_FAILED");
        }

        // MCP Resource template & Prompt return identical Markdown snapshot
        List<ResourceTemplate> templates = session.client().listResourceTemplates().resourceTemplates();
        assertThat(templates).extracting(ResourceTemplate::uriTemplate)
                .contains(WorkRuleMcpFeatures.RESOURCE_URI_TEMPLATE);
        String uri = "veridger://projects/" + projectId + "/rules";
        ReadResourceResult res = session.client().readResource(ReadResourceRequest.builder(uri).build());
        assertThat(res.contents()).hasSize(1);
        TextResourceContents resText = (TextResourceContents) res.contents().getFirst();
        assertThat(resText.mimeType()).isEqualTo(WorkRuleMcpFeatures.RESOURCE_MIME);
        assertThat(resText.text()).isEqualTo(mdEn.markdown());

        List<Prompt> prompts = session.client().listPrompts().prompts();
        assertThat(prompts).extracting(Prompt::name).contains(WorkRuleMcpFeatures.PROMPT_NAME);
        GetPromptResult promptRes = session.client().getPrompt(
                GetPromptRequest.builder(WorkRuleMcpFeatures.PROMPT_NAME)
                        .arguments(Map.of("project", projectId)).build());
        assertThat(promptRes.messages()).hasSize(1);
        TextContent promptText = (TextContent) promptRes.messages().getFirst().content();
        assertThat(promptText.text()).isEqualTo(mdEn.markdown());

        // Unknown project on resource throws MCP error
        assertThatThrownBy(() -> session.client().readResource(
                ReadResourceRequest.builder("veridger://projects/NO_SUCH_PROJ/rules").build()))
                .isInstanceOf(McpError.class);
    }

    @Test
    @DisplayName("Work rules ack, min_hook_version, dynamic rules_notice on writes/batch/replay, ACK & CHECK gates, VER rule_id, issue_rule link")
    void ackNoticesReplayAndEnforcementGates(McpSession session, Scenario scenario) {
        String p1 = scenario.projectId();
        String c1 = scenario.code();
        Scenario other = scenario.anotherProject();
        String p2 = other.projectId();
        other.grant(Scenario.AUTHOR, "issue", "spec", "task", "deliverable", "verify");

        WorkRuleDraftService drafts = scenario.bean(WorkRuleDraftService.class);
        WorkRulePublishService publisher = scenario.bean(WorkRulePublishService.class);
        ProjectAttributeService attrs = scenario.bean(ProjectAttributeService.class);

        // Rev 0 write produces NO rules_notice
        WriteOutputs.Saved rev0Save = session.ok("ledger_issue_save",
                Calls.IssueSave.create(p1, "before rules", Scenario.AUTHOR), WriteOutputs.Saved.class);
        assertThat(rev0Save.rulesNotice()).isNull();

        // Publish 1 MUST BEFORE_COMPLETE rule on p1 (p2 stays at rev 0)
        String mustRuleId = drafts.saveDraftAsOwner(c1, new DraftInput(null, WorkRuleDraftAction.ADD,
                "MUST", List.of("BEFORE_COMPLETE"), "AUTHOR", "QUALITY", null, null, null, 10,
                "Verify every fix", "Run targeted regression checks before completing."), TestOwners.OWNER).ruleId();
        publisher.publishAsOwner(c1, "Publish first MUST rule", null, TestOwners.OWNER);

        WorkRuleOutputs.Rules rules1 = session.ok("ledger_rules", Map.of("project", p1), WorkRuleOutputs.Rules.class);
        assertThat(rules1.rulesRev()).isEqualTo(1L);

        // Unsigned ledger_rules_ack fails with HOST_ATTESTATION_REQUIRED + min_hook_version=15.4.0
        ToolError unsignedAck = session.failed("ledger_rules_ack",
                Calls.RulesAck.of(p1, 1L, rules1.rulesSha256(), null));
        assertThat(unsignedAck.code()).isEqualTo("HOST_ATTESTATION_REQUIRED");
        assertThat(unsignedAck.details()).containsEntry("min_hook_version", List.of("15.4.0"));

        // Mismatched rev/sha -> RULES_REV_MISMATCH with current_rev & rules_sha256
        ToolError mismatch = session.failed("ledger_rules_ack",
                Calls.RulesAck.of(p1, 99L, rules1.rulesSha256(), Scenario.AUTHOR));
        assertThat(mismatch.code()).isEqualTo("RULES_REV_MISMATCH");
        assertThat(mismatch.details()).containsEntry("current_rev", List.of("1"))
                .containsEntry("rules_sha256", List.of(rules1.rulesSha256()));

        // Multi-project batch (p1 unacked with active rules, p2 at rev 0) -> rules_notice contains ONLY p1
        BatchResults multiBatch = session.ok("ledger_batch", Calls.Batch.of(Scenario.AUTHOR,
                Calls.Op.save("issue", Calls.Fields.issue(p1, "in p1")),
                Calls.Op.save("issue", Calls.Fields.issue(p2, "in p2"))), BatchResults.class);
        assertThat(multiBatch.rulesNotice()).isNotNull().hasSize(1);
        assertThat(multiBatch.rulesNotice().getFirst().projectId()).isEqualTo(p1);
        assertThat(multiBatch.rulesNotice().getFirst().rev()).isEqualTo(1L);
        assertThat(multiBatch.rulesNotice().getFirst().ackedRev()).isNull();

        // Acknowledge rev 1; idempotent across distinct operationKeys
        WorkRuleOutputs.RulesAcked ack1 = session.ok("ledger_rules_ack",
                Calls.RulesAck.of(p1, 1L, rules1.rulesSha256(), Scenario.AUTHOR), WorkRuleOutputs.RulesAcked.class);
        assertThat(ack1.ackedRev()).isEqualTo(1L);
        assertThat(ack1.newlyRecorded()).isTrue();

        WorkRuleOutputs.RulesAcked ackAgain = session.ok("ledger_rules_ack",
                Calls.RulesAck.of(p1, 1L, rules1.rulesSha256(), Scenario.AUTHOR), WorkRuleOutputs.RulesAcked.class);
        assertThat(ackAgain.ackedRev()).isEqualTo(1L);
        assertThat(ackAgain.newlyRecorded()).isFalse();

        // Write after ack has NO rules_notice
        String replayKey = Calls.freshKey();
        Calls.IssueSave ackedSaveCall = Calls.IssueSave.create(p1, "acked issue", Scenario.AUTHOR)
                .withOperationKey(replayKey);
        WriteOutputs.Saved ackedSave = session.ok("ledger_issue_save", ackedSaveCall, WriteOutputs.Saved.class);
        assertThat(ackedSave.rulesNotice()).isNull();

        // Enable ACK enforcement, publish rev 2 -> new write blocked with RULES_NOT_ACKNOWLEDGED,
        // but REPLAY of pre-publish operationKey succeeds AND gets freshly computed rules_notice
        attrs.set(p1, List.of(new ProjectAttrInput("rules_enforce", List.of("ACK"), null)), null, TestOwners.OWNER);
        drafts.saveDraftAsOwner(c1, new DraftInput(null, WorkRuleDraftAction.ADD,
                "SHOULD", List.of("GENERAL"), "ALL", "DOCS", null, null, null, 20,
                "Document changes", "Keep release notes accurate."), TestOwners.OWNER);
        publisher.publishAsOwner(c1, "Publish rev 2", null, TestOwners.OWNER);

        ToolError blockedAck = session.failed("ledger_issue_save",
                Calls.IssueSave.create(p1, "unacked under ACK", Scenario.AUTHOR));
        assertThat(blockedAck.code()).isEqualTo("RULES_NOT_ACKNOWLEDGED");
        assertThat(blockedAck.details()).containsEntry("min_hook_version", List.of("15.4.0"));

        WriteOutputs.Saved replayed = session.ok("ledger_issue_save", ackedSaveCall, WriteOutputs.Saved.class);
        assertThat(replayed.id()).isEqualTo(ackedSave.id());
        assertThat(replayed.rulesNotice()).isNotNull().hasSize(1);
        assertThat(replayed.rulesNotice().getFirst().projectId()).isEqualTo(p1);
        assertThat(replayed.rulesNotice().getFirst().rev()).isEqualTo(2L);
        assertThat(replayed.rulesNotice().getFirst().ackedRev()).isEqualTo(1L);

        // Ack rev 2, enable verification_required + rules_enforce=CHECK
        WorkRuleOutputs.Rules rules2 = session.ok("ledger_rules", Map.of("project", p1), WorkRuleOutputs.Rules.class);
        session.ok("ledger_rules_ack", Calls.RulesAck.of(p1, 2L, rules2.rulesSha256(), Scenario.AUTHOR),
                WorkRuleOutputs.RulesAcked.class);
        scenario.requireVerification();
        attrs.set(p1, List.of(new ProjectAttrInput("rules_enforce", List.of("CHECK"), null)), null, TestOwners.OWNER);

        // issue_rule violation link succeeds
        WriteOutputs.Linked ruleLink = session.ok("ledger_link",
                Calls.Link.of("issue_rule", ackedSave.id(), mustRuleId, Scenario.AUTHOR), WriteOutputs.Linked.class);
        assertThat(ruleLink.entity()).isEqualTo("issue_rule_link");

        // Record VER without rule_id -> completion fails RULES_UNCHECKED
        String att = Ledger.uploadEvidence(session, Scenario.AUTHOR);
        session.ok("ledger_record_verification",
                Calls.RecordVerification.of(p1, "issue", ackedSave.id(), Scenario.AUTHOR),
                WriteOutputs.VerificationRecorded.class);
        ToolError unchecked = session.failed("ledger_record_deliverable",
                Args.from(session.mapper(), Calls.RecordDeliverable.ofIssue(ackedSave.id(), "rev-chk-1", Scenario.AUTHOR))
                        .with("attachment_id", att));
        assertThat(unchecked.code()).isEqualTo("RULES_UNCHECKED");

        // Record VER checking mustRuleId -> completion succeeds and verification read shows rule_ver_no & rule_checks
        Args verWithRule = Args.of()
                .with("project_id", p1)
                .with("targets", List.of(Map.of("entity", "issue", "id", ackedSave.id())))
                .with("method_summary", "Checked work rules")
                .with("items", List.of(Map.of("what", "Verify fix", "how", "unit suite", "expected", "pass",
                        "actual", "pass", "outcome", "PASS", "rule_id", mustRuleId)))
                .with("result", "PASS")
                .with("reason", Scenario.REASON)
                .with("operationKey", Calls.freshKey())
                .with("_hostAttestation", Scenario.AUTHOR);
        WriteOutputs.VerificationRecorded verRec = session.ok("ledger_record_verification", verWithRule,
                WriteOutputs.VerificationRecorded.class);
        ReadOutputs.Issue issueRead = session.ok("ledger_issue", new Calls.IdOnly(ackedSave.id()),
                ReadOutputs.Issue.class);
        assertThat(issueRead.verification().ruleChecks()).anySatisfy(rc -> {
            assertThat(rc.ruleId()).isEqualTo(mustRuleId);
            assertThat(rc.status()).isEqualTo("PASS");
            assertThat(rc.checkedVerNo()).isEqualTo(1L);
        });
        assertThat(verRec.id()).isNotBlank();

        WriteOutputs.DeliverableRecorded resolved = session.ok("ledger_record_deliverable",
                Args.from(session.mapper(), Calls.RecordDeliverable.ofIssue(ackedSave.id(), "rev-chk-2", Scenario.AUTHOR))
                        .with("attachment_id", att),
                WriteOutputs.DeliverableRecorded.class);
        assertThat(resolved.targetState()).isEqualTo("RESOLVED");
    }

    @Test
    @DisplayName("Delegated rule_publish E2E (propose, signed drafts read, decide, publish, self-approval block, external override block)")
    void delegatedRulePublishEndToEnd(McpSession session, Scenario scenario) throws Exception {
        String p1 = scenario.projectId();
        String c1 = scenario.code();
        WorkRuleSetService sets = scenario.bean(WorkRuleSetService.class);
        WorkRuleDraftService drafts = scenario.bean(WorkRuleDraftService.class);
        WorkRulePublishService publisher = scenario.bean(WorkRulePublishService.class);

        // Create and publish a shared rule linked to p1
        String sharedCode = "DEL" + c1;
        sets.addSharedSet(sharedCode, "Shared Delegated Test", TestOwners.OWNER);
        String sharedRuleId = drafts.saveDraftAsOwner(sharedCode, new DraftInput(null, WorkRuleDraftAction.ADD,
                "MUST", List.of("GENERAL"), "ALL", "SECURITY", null, null, null, 10, "Shared secret policy",
                "Never commit credentials."), TestOwners.OWNER).ruleId();
        sets.linkSharedSet(p1, sharedCode, 10, TestOwners.OWNER);
        publisher.publishAsOwner(sharedCode, "Publish shared rule", null, TestOwners.OWNER);

        // Unauthorized session calling ledger_rule_drafts -> SESSION_NOT_GRANTED; unsigned -> HOST_ATTESTATION_REQUIRED
        assertThat(session.failed("ledger_rule_drafts", Calls.RuleDrafts.of(p1, Scenario.AUTHOR)).code())
                .isEqualTo("SESSION_NOT_GRANTED");
        assertThat(session.failed("ledger_rule_drafts", Calls.RuleDrafts.of(p1, null)).code())
                .isEqualTo("HOST_ATTESTATION_REQUIRED");

        // Proposer proposes a normal PROJECT-set rule AND a rule overriding the shared rule
        WorkRuleOutputs.RuleProposed normalProp = session.ok("ledger_rule_propose",
                Calls.RulePropose.add(p1, c1, "Delegated test rule", Scenario.RULE_PROPOSER),
                WorkRuleOutputs.RuleProposed.class);
        Calls.RulePropose overrideCall = new Calls.RulePropose(p1, c1, "ADD", null, "Override shared rule",
                "Attempt to weaken shared rule.", "MAY", List.of("GENERAL"), "ALL", "SECURITY", null, null,
                sharedRuleId, Scenario.REASON, Calls.freshKey(), Scenario.RULE_PROPOSER);
        WorkRuleOutputs.RuleProposed overrideProp = session.ok("ledger_rule_propose", overrideCall,
                WorkRuleOutputs.RuleProposed.class);

        // Delegated reviewer reads ledger_rule_drafts (signed read, untrusted_content=true, no operationKey)
        WorkRuleOutputs.RuleDrafts draftsView = session.ok("ledger_rule_drafts",
                Calls.RuleDrafts.of(p1, Scenario.RULE_PUBLISHER), WorkRuleOutputs.RuleDrafts.class);
        assertThat(draftsView.untrustedContent()).isTrue();
        assertThat(draftsView.draftRev()).isZero();
        assertThat(draftsView.pendingProposals()).hasSize(2);
        assertThat(draftsView.pendingProposals()).anySatisfy(p -> {
            assertThat(p.proposalId()).isEqualTo(overrideProp.proposalId());
            assertThat(p.ownerOnlyOverride()).isTrue();
            assertThat(p.overrides()).isEqualTo(sharedRuleId);
        });

        // Delegated reviewer cannot decide proposal overriding shared rule -> SESSION_NOT_GRANTED
        assertThat(session.failed("ledger_rule_decide", new Calls.RuleDecide(p1, overrideProp.proposalId(),
                "ACCEPT", Scenario.REASON, 0L, Calls.freshKey(), Scenario.RULE_PUBLISHER)).code())
                .isEqualTo("SESSION_NOT_GRANTED");

        // Delegated reviewer accepts normal proposal -> draft_rev becomes 1, login is ledger_reviewer
        WorkRuleOutputs.RuleDecided decided = session.ok("ledger_rule_decide",
                new Calls.RuleDecide(p1, normalProp.proposalId(), "ACCEPT", Scenario.REASON, 0L, Calls.freshKey(),
                        Scenario.RULE_PUBLISHER),
                WorkRuleOutputs.RuleDecided.class);
        assertThat(decided.state()).isEqualTo("ACCEPTED");
        assertThat(decided.draftRev()).isEqualTo(1L);
        assertThat(decided.login()).isEqualTo("ledger_reviewer");

        // Stale expected_draft_rev=0 -> VERSION_CONFLICT
        assertThat(session.failed("ledger_rules_publish",
                Calls.RulesPublish.of(p1, 0L, Scenario.RULE_PUBLISHER)).code())
                .isEqualTo("VERSION_CONFLICT");

        // Publish with expected_draft_rev=1 -> succeeds, independent SHA-256 matches, login is ledger_reviewer
        WorkRuleOutputs.RulesPublished published = session.ok("ledger_rules_publish",
                Calls.RulesPublish.of(p1, 1L, Scenario.RULE_PUBLISHER), WorkRuleOutputs.RulesPublished.class);
        assertThat(published.setRevNo()).isEqualTo(1L);
        assertThat(published.rulesRev()).isEqualTo(2L);
        assertThat(published.login()).isEqualTo("ledger_reviewer");
        assertThat(published.newVersions()).hasSize(1);

        // Verify ledger_rules returns the newly published revision and matches independent canonical SHA-256
        CallToolResult afterPub = session.call("ledger_rules", Map.of("project", p1, "include_text", true));
        assertThat(afterPub.isError()).isFalse();
        JsonNode afterData = session.mapper().readTree(McpSession.text(afterPub)).path("data");
        assertThat(afterData.path("rules_rev").longValue()).isEqualTo(2L);
        assertThat(afterData.path("rules_sha256").stringValue()).isEqualTo(published.rulesSha256());
        verifyIndependentCanonicalHashes(p1, afterData);
    }

    private static ReadOutputs.ProjectRow readProject(McpSession session, String projectId) {
        return session.readItems(session.call("ledger_projects", Map.of("project", projectId)),
                ReadOutputs.ProjectRow.class).items().getFirst();
    }

    /**
     * Independent canonical hash implementation computed solely from the wire JSON returned by
     * {@code ledger_rules(include_text=true)}, proving agents can verify hashes without internal code.
     */
    private static void verifyIndependentCanonicalHashes(String projectId, JsonNode data) throws Exception {
        Map<String, List<JsonNode>> rulesBySet = new LinkedHashMap<>();
        for (JsonNode r : data.path("rules")) {
            rulesBySet.computeIfAbsent(r.path("set").stringValue(), k -> new java.util.ArrayList<>()).add(r);
        }

        ByteArrayOutputStream projBuf = new ByteArrayOutputStream();
        projBuf.write("VWP1".getBytes(StandardCharsets.UTF_8));
        writeFrame(projBuf, projectId);
        JsonNode comp = data.path("composition");
        projBuf.write(("[" + comp.size() + "]").getBytes(StandardCharsets.UTF_8));

        for (JsonNode setEntry : comp) {
            String setCode = setEntry.path("set_code").stringValue();
            long setRevNo = setEntry.path("set_rev_no").longValue();
            String wireSetSha = setEntry.path("set_sha256").stringValue();

            List<JsonNode> setRules = new java.util.ArrayList<>(rulesBySet.getOrDefault(setCode, List.of()));
            setRules.sort(Comparator.comparingInt((JsonNode r) -> r.path("sort_order").intValue())
                    .thenComparing(r -> r.path("id").stringValue(), WorkRuleMcpTest::compareUtf8Bytes));

            ByteArrayOutputStream setBuf = new ByteArrayOutputStream();
            setBuf.write("VWR1".getBytes(StandardCharsets.UTF_8));
            writeFrame(setBuf, setCode);
            setBuf.write(("[" + setRules.size() + "]").getBytes(StandardCharsets.UTF_8));
            for (JsonNode r : setRules) {
                setBuf.write('R');
                writeFrame(setBuf, r.path("id").stringValue());
                writeFrame(setBuf, Long.toString(r.path("ver_no").longValue()));
                writeFrame(setBuf, r.path("level").stringValue());
                writeFrame(setBuf, r.path("role").stringValue());
                writeFrame(setBuf, r.path("kind_code").stringValue());
                writeFrame(setBuf, nullableText(r.path("adr_ref")));
                writeFrame(setBuf, nullableText(r.path("source_quote")));
                writeFrame(setBuf, nullableText(r.path("overrides")));
                writeFrame(setBuf, Integer.toString(r.path("sort_order").intValue()));
                List<String> phases = new java.util.ArrayList<>();
                for (JsonNode p : r.path("phases")) {
                    phases.add(p.stringValue());
                }
                phases.sort(Comparator.comparingInt(PHASE_ORDER::indexOf));
                setBuf.write(("[" + phases.size() + "]").getBytes(StandardCharsets.UTF_8));
                for (String p : phases) {
                    writeFrame(setBuf, p);
                }
                writeFrame(setBuf, r.path("title").stringValue());
                writeFrame(setBuf, r.path("body").stringValue());
            }
            String recomputedSetSha = sha256Hex(setBuf.toByteArray());
            assertThat(recomputedSetSha).as("set %s hash", setCode).isEqualTo(wireSetSha);

            writeFrame(projBuf, setCode);
            writeFrame(projBuf, Long.toString(setRevNo));
            writeFrame(projBuf, wireSetSha);
        }
        String recomputedProjSha = sha256Hex(projBuf.toByteArray());
        assertThat(recomputedProjSha).as("project %s hash", projectId)
                .isEqualTo(data.path("rules_sha256").stringValue());
    }

    private static String nullableText(JsonNode node) {
        return node == null || node.isMissingNode() || node.isNull() ? null : node.stringValue();
    }

    private static void writeFrame(ByteArrayOutputStream out, String text) throws Exception {
        if (text == null) {
            out.write('-');
            return;
        }
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        out.write((bytes.length + ":").getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
    }

    private static int compareUtf8Bytes(String a, String b) {
        return java.util.Arrays.compareUnsigned(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Hex(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
