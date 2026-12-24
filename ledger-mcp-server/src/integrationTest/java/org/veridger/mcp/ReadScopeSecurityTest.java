// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.AttachmentCalls;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.Ledger;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.ReadCase;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.Seed;
import org.veridger.mcp.support.SharedSeed;
import org.veridger.mcp.tool.AttachmentOutputs;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.VerificationOutputs;
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.testing.TestOwners;

/**
 * End-to-end security contract for project-scoped MCP read authorization:
 * <ul>
 * <li>All 21 read tools refuse unattested callers ({@code HOST_ATTESTATION_REQUIRED}), zero-grant callers
 * ({@code SESSION_NOT_GRANTED}), and write-only callers lacking {@code read} ({@code SESSION_NOT_GRANTED}); only
 * {@code ledger_whoami} remains callable with empty grants.</li>
 * <li>Project-scoped reads produce identical {@code SESSION_NOT_GRANTED} refusals for existing ungranted projects and
 * nonexistent projects (no project-existence oracle).</li>
 * <li>Broad queries omit unauthorized projects; entity lookups hide unauthorized IDs as {@code NOT_FOUND} /
 * {@code not_found} and strip cross-project links to unauthorized projects.</li>
 * <li>Read-only sessions are refused on {@code artifact_begin}; linked attachments require {@code read} on a linked
 * project even for their original uploader.</li>
 * </ul>
 */
@VeridgerKind("INT")
@McpServerTest
class ReadScopeSecurityTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9663")
    @ParameterizedTest(name = "{0}")
    @MethodSource("org.veridger.mcp.support.ReadCase#all")
    @DisplayName("Every read tool refuses unsigned calls (HOST_ATTESTATION_REQUIRED), zero-grant calls, and write-only calls without Scope.READ (SESSION_NOT_GRANTED)")
    void everyReadToolEnforcesAttestationAndReadScope(ReadCase read, McpSession session, SharedSeed shared) {
        Seed seed = shared.data();

        CallToolResult unsigned = session.callUnsigned(read.tool(), read.call(seed));
        assertThat(unsigned.isError()).as("%s unsigned must fail", read.tool()).isTrue();
        assertThat(session.error(unsigned).code()).isEqualTo("HOST_ATTESTATION_REQUIRED");

        ToolError noGrantErr = session.failed(read.tool(),
                Args.from(session.mapper(), read.call(seed)).with("_hostAttestation", Scenario.NOGRANT));
        assertThat(noGrantErr.code()).as("%s ungranted must fail", read.tool()).isEqualTo("SESSION_NOT_GRANTED");

        ToolError writeOnlyErr = session.failed(read.tool(),
                Args.from(session.mapper(), read.call(seed)).with("_hostAttestation", shared.writeOnly()));
        assertThat(writeOnlyErr.code()).as("%s write-only must fail", read.tool()).isEqualTo("SESSION_NOT_GRANTED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9515")
    @Test
    @DisplayName("Only ledger_whoami succeeds for a signed caller with zero grants")
    void whoamiAloneSucceedsWithZeroGrants(McpSession session) {
        WriteOutputs.Whoami who = session.ok("ledger_whoami", Calls.Whoami.as(Scenario.NOGRANT),
                WriteOutputs.Whoami.class);
        assertThat(who.author()).isEqualTo(Scenario.NOGRANT);
        assertThat(who.grants()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9664")
    @Test
    @DisplayName("Project-taking read tools return identical SESSION_NOT_GRANTED for an existing ungranted project and a nonexistent project (zero existence oracle)")
    void projectScopedReadsHaveNoExistenceOracle(McpSession session, Scenario projA, SharedSeed ungranted) {
        String readerA = projA.actorWith("readerA", "read");
        String missingProject = "NO_SUCH_PROJECT_" + UUID.randomUUID().toString().substring(0, 8);

        List<String> projectTools = List.of("ledger_projects", "ledger_issues", "ledger_specs", "ledger_tasks",
                "ledger_criteria", "ledger_adrs", "ledger_tests", "ledger_rules", "ledger_attention", "ledger_stats",
                "ledger_history", "ledger_verifications");
        for (String tool : projectTools) {
            ToolError existing = session.failed(tool,
                    Args.of().with("project", ungranted.data().project()).with("_hostAttestation", readerA));
            ToolError nonexistent = session.failed(tool,
                    Args.of().with("project", missingProject).with("_hostAttestation", readerA));
            assertThat(existing.code()).as("%s on existing ungranted project", tool).isEqualTo("SESSION_NOT_GRANTED");
            assertThat(nonexistent.code()).as("%s on nonexistent project", tool).isEqualTo("SESSION_NOT_GRANTED");
        }
        ToolError searchExisting = session.failed("ledger_search", Args.of().with("project", ungranted.data().project())
                .with("keywords", List.of("seed")).with("_hostAttestation", readerA));
        ToolError searchMissing = session.failed("ledger_search", Args.of().with("project", missingProject)
                .with("keywords", List.of("seed")).with("_hostAttestation", readerA));
        assertThat(searchExisting.code()).isEqualTo("SESSION_NOT_GRANTED");
        assertThat(searchMissing.code()).isEqualTo("SESSION_NOT_GRANTED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9516")
    @Test
    @DisplayName("Broad queries isolate projects to allowedProjects; entity detail reads hide unauthorized IDs and strip cross-project links")
    void broadQueriesIsolateAndDetailViewsStripCrossProjectLinks(McpSession session, Scenario projA) {
        Seed seedA = Seed.create(session, projA);
        Scenario projB = projA.anotherProject();
        Seed seedB = Seed.create(session, projB);

        // Create unique shared keyword items in both projects so broad search/stats/attention/history/verifications test isolation
        String token = "isol-" + UUID.randomUUID().toString().substring(0, 8);
        WriteOutputs.Saved issueA = session.ok("ledger_issue_save",
                Calls.IssueSave.create(projA.projectId(), "Item " + token + " A", Scenario.AUTHOR),
                WriteOutputs.Saved.class);
        WriteOutputs.Saved issueB = session.ok("ledger_issue_save",
                Calls.IssueSave.create(projB.projectId(), "Item " + token + " B", Scenario.AUTHOR),
                WriteOutputs.Saved.class);

        // Cross-project links between A and B (created by Scenario.AUTHOR who holds write scopes on both projects)
        session.ok("ledger_link", Calls.Link.of("issue_task", issueA.id(), seedB.task(), Scenario.AUTHOR),
                WriteOutputs.Linked.class);
        session.ok("ledger_link", Calls.Link.of("issue_spec", issueA.id(), seedB.spec(), Scenario.AUTHOR),
                WriteOutputs.Linked.class);
        session.ok("ledger_link", Calls.Link.of("blocks", issueA.id(), issueB.id(), Scenario.AUTHOR),
                WriteOutputs.Linked.class);
        session.ok("ledger_link", Calls.Link.of("spec_task", seedA.spec(), seedB.task(), Scenario.AUTHOR),
                WriteOutputs.Linked.class);
        session.ok("ledger_link", Calls.Link.of("criterion_issue", seedA.criterion(), issueB.id(), Scenario.AUTHOR),
                WriteOutputs.Linked.class);

        String readerA = projA.actorWith("only-a", "read");

        // 1. Broad queries return ONLY Project A
        ReadOutputs.Items<ReadOutputs.ProjectRow> projects = session.readItems(
                session.call("ledger_projects", Args.of().with("_hostAttestation", readerA)),
                ReadOutputs.ProjectRow.class);
        assertThat(projects.items()).extracting(ReadOutputs.ProjectRow::id).containsExactly(projA.projectId());

        ReadOutputs.Items<ReadOutputs.Hit> hits = session.readItems(
                session.call("ledger_search", Args.of().with("keywords", List.of(token))
                        .with("_hostAttestation", readerA)),
                ReadOutputs.Hit.class);
        assertThat(hits.items()).extracting(ReadOutputs.Hit::id).containsExactly(issueA.id());

        ReadOutputs.Items<ReadOutputs.AttentionRow> attention = session.readItems(
                session.call("ledger_attention", Args.of().with("max_rows", 200).with("_hostAttestation", readerA)),
                ReadOutputs.AttentionRow.class);
        assertThat(attention.items()).isNotEmpty().allSatisfy(row -> assertThat(row.projectId()).isEqualTo(projA.projectId()));

        ReadOutputs.Stats broadStats = session.ok("ledger_stats", Args.of().with("_hostAttestation", readerA),
                ReadOutputs.Stats.class);
        ReadOutputs.Stats singleStats = session.ok("ledger_stats",
                Args.of().with("project", projA.projectId()).with("_hostAttestation", readerA),
                ReadOutputs.Stats.class);
        assertThat(broadStats.issues()).isEqualTo(singleStats.issues());
        assertThat(broadStats.specs()).isEqualTo(singleStats.specs());
        assertThat(broadStats.tasks()).isEqualTo(singleStats.tasks());
        assertThat(broadStats.criteria()).isEqualTo(singleStats.criteria());
        assertThat(Objects.requireNonNull(broadStats.projectsByKind()).values().stream()
                .mapToLong(Long::longValue).sum()).isEqualTo(1L);

        ReadOutputs.Items<ReadOutputs.History> history = session.readItems(
                session.call("ledger_history", Args.of().with("max_rows", 500).with("_hostAttestation", readerA)),
                ReadOutputs.History.class);
        assertThat(history.items()).extracting(ReadOutputs.History::entityId)
                .contains(issueA.id())
                .doesNotContain(issueB.id(), seedB.spec(), seedB.task(), seedB.criterion(), seedB.adr(), projB.projectId());

        VerificationOutputs.Page verPage = session.ok("ledger_verifications",
                Args.of().with("max_rows", 100).with("_hostAttestation", readerA), VerificationOutputs.Page.class);
        assertThat(verPage.items()).isNotEmpty()
                .allSatisfy(row -> assertThat(row.projectId()).isEqualTo(projA.projectId()));

        // 2. Direct entity reads hide unauthorized Project B records as NOT_FOUND (zero existence oracle)
        assertThat(session.failed("ledger_issue", Args.of().with("id", issueB.id()).with("_hostAttestation", readerA))
                .code()).isEqualTo("NOT_FOUND");
        assertThat(session.failed("ledger_spec", Args.of().with("id", seedB.spec()).with("_hostAttestation", readerA))
                .code()).isEqualTo("NOT_FOUND");
        assertThat(session.failed("ledger_task", Args.of().with("id", seedB.task()).with("_hostAttestation", readerA))
                .code()).isEqualTo("NOT_FOUND");
        assertThat(session.failed("ledger_criterion",
                Args.of().with("id", seedB.criterion()).with("_hostAttestation", readerA)).code())
                .isEqualTo("NOT_FOUND");
        assertThat(session.failed("ledger_adr", Args.of().with("id", seedB.adr()).with("_hostAttestation", readerA))
                .code()).isEqualTo("NOT_FOUND");
        assertThat(session.failed("ledger_verification",
                Args.of().with("id", seedB.verification()).with("_hostAttestation", readerA)).code())
                .isEqualTo("NOT_FOUND");

        // 3. ledger_get places unauthorized IDs into not_found identically to nonexistent IDs
        ReadOutputs.Got got = session.ok("ledger_get", Args.of()
                .with("ids", List.of(issueA.id(), issueB.id(), seedB.adr(), "NO-SUCH-ID"))
                .with("include_details", true)
                .with("_hostAttestation", readerA), ReadOutputs.Got.class);
        assertThat(got.items()).extracting(ReadOutputs.GotItem::id).containsExactly(issueA.id());
        assertThat(got.notFound()).containsExactly(issueB.id(), seedB.adr(), "NO-SUCH-ID");
        assertThat(got.issueDetails()).singleElement().satisfies(detail -> {
            assertThat(detail.tasks()).extracting(ReadOutputs.TaskRef::task).doesNotContain(seedB.task());
            assertThat(detail.specs()).doesNotContain(seedB.spec());
            assertThat(detail.relations()).noneMatch(rel -> issueB.id().equals(rel.other()));
        });

        // 4. Individual detail reads strip cross-project links to unauthorized Project B
        ReadOutputs.Issue detailA = session.ok("ledger_issue",
                Args.of().with("id", issueA.id()).with("_hostAttestation", readerA), ReadOutputs.Issue.class);
        assertThat(detailA.tasks()).extracting(ReadOutputs.TaskRef::task).doesNotContain(seedB.task());
        assertThat(detailA.specs()).doesNotContain(seedB.spec());
        assertThat(detailA.relations()).noneMatch(rel -> issueB.id().equals(rel.other()));

        ReadOutputs.Spec specDetailA = session.ok("ledger_spec",
                Args.of().with("id", seedA.spec()).with("_hostAttestation", readerA), ReadOutputs.Spec.class);
        assertThat(specDetailA.tasks()).doesNotContain(seedB.task());

        ReadOutputs.Criterion critDetailA = session.ok("ledger_criterion",
                Args.of().with("id", seedA.criterion()).with("_hostAttestation", readerA), ReadOutputs.Criterion.class);
        assertThat(critDetailA.issues()).doesNotContain(issueB.id());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9517")
    @Test
    @DisplayName("Read-only session cannot upload attachments; revoking Scope.READ cuts off linked attachment reads even for the uploader while unlinked bundles stay readable")
    void attachmentReadAndWriteBoundaries(McpSession session, Scenario projA) {
        Scenario projB = projA.anotherProject();
        String readOnly = projA.actorWith("readonly-att", "read");

        // 1. Read-only session is refused on artifact_begin
        byte[] payload = "should not upload".getBytes(StandardCharsets.UTF_8);
        ToolError uploadDenied = session.failed("artifact_begin",
                AttachmentCalls.Begin.of(UUID.randomUUID().toString(), "note.txt", "text/plain", payload, readOnly));
        assertThat(uploadDenied.code()).isEqualTo("SESSION_NOT_GRANTED");

        // 2. Uploader links one attachment to Project A and leaves a second bundle unlinked
        String uploader = projA.actorWith("uploader-att", "read", "issue", "deliverable");
        projB.grant(uploader, "read");
        String linkedAtt = Ledger.uploadEvidence(session, uploader);
        String unlinkedAtt = Ledger.uploadEvidence(session, uploader);
        WriteOutputs.Saved issueA = session.ok("ledger_issue_save",
                Calls.IssueSave.create(projA.projectId(), "Attachment issue", uploader), WriteOutputs.Saved.class);
        session.ok("ledger_record_deliverable",
                Args.from(session.mapper(), Calls.RecordDeliverable.ofIssue(issueA.id(), "rev-att-1", uploader))
                        .with("attachment_id", linkedAtt),
                WriteOutputs.DeliverableRecorded.class);

        // Before revoking read on Project A: uploader reads both linked and unlinked bundles
        assertThat(session.ok("artifact_status", new AttachmentCalls.Status(null, linkedAtt, uploader),
                AttachmentOutputs.Status.class).attachmentId()).isEqualTo(linkedAtt);
        assertThat(session.ok("artifact_status", new AttachmentCalls.Status(null, unlinkedAtt, uploader),
                AttachmentOutputs.Status.class).attachmentId()).isEqualTo(unlinkedAtt);

        // Revoke only Scope.READ on Project A: the uploader still has the write scopes on A and the read scope on B
        projA.bean(GrantService.class).revoke(new RevokeCommand(uploader, projA.projectId(), "read"), TestOwners.OWNER);

        // Linked attachment is now refused even for its uploader
        assertThat(session.failed("artifact_status", new AttachmentCalls.Status(null, linkedAtt, uploader)).code())
                .isEqualTo("ARTIFACT_NOT_FOUND");
        assertThat(session.failed("artifact_read", new AttachmentCalls.Read(linkedAtt, 0, uploader)).code())
                .isEqualTo("ARTIFACT_NOT_FOUND");

        // Unlinked bundle created by uploader stays readable
        assertThat(session.ok("artifact_status", new AttachmentCalls.Status(null, unlinkedAtt, uploader),
                AttachmentOutputs.Status.class).attachmentId()).isEqualTo(unlinkedAtt);
    }
}
