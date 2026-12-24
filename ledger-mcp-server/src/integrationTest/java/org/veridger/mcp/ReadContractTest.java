// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.schema.JsonSchemaValidator.ValidationResponse;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.MilestoneService;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.ProjectCommand;
import org.veridger.application.admin.ProjectService.RenameCommand;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.ToolContract;
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.CodeListing;
import org.veridger.mcp.support.Ledger;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.McpTestSettings;
import org.veridger.mcp.support.RawHttp;
import org.veridger.mcp.support.RawHttp.Header;
import org.veridger.mcp.support.ReadCase;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.SchemaView;
import org.veridger.mcp.support.Seed;
import org.veridger.mcp.support.SharedSeed;
import org.veridger.mcp.support.ToolNames;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.testing.GrantSets;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.JsonNode;

/** MCR cases common to all 21 read tools: schemas, the removed SQL tools, the bearer. */
@VeridgerKind("INT")
@McpServerTest
@Execution(ExecutionMode.CONCURRENT)
class ReadContractTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0533")
    @Test
    @DisplayName("ReadCase.all() matches ToolContract.READ without omissions")
    void readCaseCoversAllContractReadTools() {
        assertThat(ReadCase.all()).extracting(ReadCase::tool)
                .containsExactlyInAnyOrderElementsOf(ToolContract.READ);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9661")
    @ParameterizedTest(name = "{0}")
    @MethodSource("org.veridger.mcp.support.ReadCase#all")
    @DisplayName("MCR-001: a read tool declares a closed input with _hostAttestation, an output schema that "
            + "its result validates against, and refuses an unknown argument")
    void aReadToolKeepsItsContract(ReadCase read, McpSession session, SharedSeed shared) {
        Tool tool = session.tool(read.tool());
        SchemaView input = SchemaView.of(session.mapper(), tool.inputSchema());
        Seed seed = shared.data();
        // read by an author of this project alone: a read that names no project shows no other, whatever other tests write
        Args call = Args.from(session.mapper(), read.call(seed)).with("_hostAttestation", seed.actors().author());

        CallToolResult result = session.call(read.tool(), call);
        ValidationResponse validation = McpJsonDefaults.getSchemaValidator().validate(tool.outputSchema(),
                result.structuredContent());
        CallToolResult failedResult = session.call(read.tool(), call.with("unknown_argument", 1));
        ValidationResponse failedValidation = McpJsonDefaults.getSchemaValidator().validate(tool.outputSchema(),
                failedResult.structuredContent());
        ToolError unknown = session.error(failedResult);

        assertThat(tool.outputSchema()).isNotNull();
        assertThat(input.propertyNames()).contains("_hostAttestation");
        assertThat(input.closed()).isTrue();
        assertThat(input.objects()).allMatch(SchemaView::closed);
        assertThat(result.isError()).isFalse();
        assertThat(validation.valid()).as("the ok result against the output schema: %s", validation.errorMessage())
                .isTrue();
        assertThat(failedResult.isError()).isTrue();
        assertThat(failedValidation.valid()).as("the error result against the output schema: %s",
                failedValidation.errorMessage()).isTrue();
        assertThat(unknown.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(unknown.issues()).extracting(ToolError.Issue::path).contains("unknown_argument");

        JsonNode fullData = session.mapper().valueToTree(result.structuredContent()).path("data");
        String field = SchemaView.of(session.mapper(), tool.outputSchema()).at("data").orElseThrow()
                .propertyNames().stream().filter(fullData::has).findFirst().orElseThrow();
        Args projectedArgs = call.with("fields", List.of(field)).with("structured_only", true);
        CallToolResult projected = session.call(read.tool(), projectedArgs);
        assertThat(projected.isError()).isFalse();
        assertThat(McpSession.text(projected)).isEqualTo("OK");
        assertThat(McpJsonDefaults.getSchemaValidator().validate(tool.outputSchema(), projected.structuredContent())
                .valid()).isTrue();
        JsonNode selected = session.mapper().valueToTree(projected.structuredContent()).path("data");
        assertThat(selected.get(field)).isEqualTo(fullData.get(field));
        int expectedFields = 1;
        if ("items".equals(field)) {
            if (fullData.has("truncated")) {
                expectedFields++;
            }
            if (fullData.has("next_cursor")) {
                expectedFields++;
            }
        }
        if (fullData.has("not_found") && !"not_found".equals(field)) {
            expectedFields++;
        }
        assertThat(selected.size()).isEqualTo(expectedFields);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0522")
    @Test
    void relatedMilestonesSurviveRenamingAndAppearInOneBatch(McpSession session, Scenario scenario) {
        Seed seed = Seed.onDemand(session, scenario);
        String issue = seed.issue();
        var milestones = scenario.bean(MilestoneService.class);
        String original = "검토본 A";
        String renamed = "운영안 2026년 2차";
        String otherProject = seed.project() + "-other";
        scenario.bean(ProjectService.class).add(new ProjectCommand(otherProject, scenario.code() + "O", "Other"),
                TestOwners.OWNER);
        milestones.add(otherProject, original, null);
        assertThatThrownBy(() -> milestones.changeItemMilestone(HistoryEntity.ISSUE, issue, original, true))
                .isInstanceOfSatisfying(LookupException.class, e -> {
                    assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND);
                    assertThat(e.args()).containsExactly("milestone", original);
                });
        milestones.add(seed.project(), original, null);
        assertThatThrownBy(() -> milestones.add(seed.project(), original, null)).isInstanceOfSatisfying(
                ConflictException.class, e -> assertThat(e.code()).isEqualTo(ConflictCode.DUPLICATE_KEY));
        assertThatThrownBy(() -> milestones.changeItemMilestone(HistoryEntity.ISSUE, issue, "미등록", true))
                .isInstanceOfSatisfying(LookupException.class, e -> {
                    assertThat(e.code()).isEqualTo(LookupCode.NOT_FOUND);
                    assertThat(e.args()).containsExactly("milestone", "미등록");
                });
        milestones.changeItemMilestone(HistoryEntity.ISSUE, seed.issue(), original, true);
        milestones.changeItemMilestone(HistoryEntity.ISSUE, seed.issue(), original, true);
        milestones.update(seed.project(), scenario.bean(MilestoneRepository.class).find(seed.project(), original)
                .orElseThrow().id(), renamed, "운영 검토에 사용");

        List<String> ids = List.of(seed.issue(), seed.spec(), "missing-record", seed.resolved());
        Args lookup = Args.of().with("ids", ids).with("include_details", true);
        CallToolResult response = session.call("ledger_get", lookup);
        assertThat(response.isError()).isFalse();
        ReadOutputs.Got batch = session.read(response, ReadOutputs.Got.class);
        assertThat(McpJsonDefaults.getSchemaValidator().validate(session.tool("ledger_get").outputSchema(),
                response.structuredContent()).valid()).isTrue();
        assertThat(batch.items()).extracting(ReadOutputs.GotItem::id)
                .containsExactly(seed.issue(), seed.spec(), seed.resolved());
        assertThat(batch.notFound()).containsExactly("missing-record");
        assertThat(batch.issueDetails()).extracting(ReadOutputs.Issue::id).containsExactly(seed.issue(), seed.resolved());
        ReadOutputs.Issue single = session.ok("ledger_issue", new Calls.IdOnly(seed.issue()), ReadOutputs.Issue.class);
        // ledger_get carries no verification state (ledger_issue alone reads it); everything else is the same
        List<ReadOutputs.Issue> batchIssues = Objects.requireNonNull(batch.issueDetails());
        assertThat(batchIssues.getFirst()).usingRecursiveComparison().ignoringFields("verification")
                .isEqualTo(single);
        assertThat(batchIssues.getFirst().verification()).isNull();
        assertThat(single.verification()).isNotNull();
        assertThat(single.milestones()).extracting(ReadOutputs.MilestoneRef::name).containsExactly(renamed);
        assertThat(batch.issueDetails().getLast().milestones()).isEmpty();
        assertThat(session.ok("ledger_get", new Calls.Ids(ids), ReadOutputs.Got.class).issueDetails()).isNull();

        var filter = Args.of().with("project", seed.project()).with("milestone", renamed);
        var matching = session.readItems(session.call("ledger_issues", filter), ReadOutputs.IssueRow.class);
        assertThat(matching.items()).extracting(ReadOutputs.IssueRow::id).containsExactly(seed.issue());
        assertThat(matching.items().getFirst().milestones()).containsExactly(renamed);
        var projects = session.readItems(session.call("ledger_projects",
                Args.of().with("project", seed.project()).with("include_milestones", true)), ReadOutputs.ProjectRow.class);
        assertThat(projects.items()).singleElement().satisfies(p -> {
            assertThat(p.id()).isEqualTo(seed.project());
            assertThat(p.milestones()).filteredOn(m -> renamed.equals(m.name())).singleElement().satisfies(m -> {
                assertThat(m.description()).isEqualTo("운영 검토에 사용");
                assertThat(m.status()).isEqualTo("ACTIVE");
                assertThat(m.openIssues()).isEqualTo(1);
            });
        });

        milestones.changeItemMilestone(HistoryEntity.ISSUE, seed.issue(), renamed, false);
        milestones.changeItemMilestone(HistoryEntity.ISSUE, seed.issue(), renamed, false);
        assertThat(session.readItems(session.call("ledger_issues", filter), ReadOutputs.IssueRow.class).items())
                .isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0534")
    @Test
    void theDetailBatchLimitLeavesTheMetadataLimitUnchanged(McpSession session, Scenario scenario) {
        List<String> ids = IntStream.rangeClosed(1, 11).mapToObj(i -> "missing-" + i).toList();
        Args lookup = Args.of().with("ids", ids).with("_hostAttestation", scenario.actorWith("reader", "read"));
        assertThat(session.ok("ledger_get", lookup, ReadOutputs.Got.class).notFound()).containsExactlyElementsOf(ids);
        ToolError tooMany = session.failed("ledger_get", lookup.with("include_details", true));
        assertThat(tooMany.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(tooMany.issues()).extracting(ToolError.Issue::path).containsExactly("ids");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0535")
    @Test
    void projectCatalogShowsTheRenamedDisplayNameAndKeepsItsIdentifiers(McpSession session, Scenario scenario) {
        String id = scenario.projectId() + "-catalog";
        String code = scenario.code() + "C";
        var service = scenario.bean(ProjectService.class);
        var original = service.add(new ProjectCommand(id, code, "Project description", "Old name"), TestOwners.OWNER);
        service.rename(new RenameCommand(id, "Sennard", original.version()), TestOwners.OWNER);

        String otherId = scenario.projectId() + "-spare";
        service.add(new ProjectCommand(otherId, code + "X", "Another project", "Sennard documentation"),
                TestOwners.OWNER);
        // an author of its own: a cursor holds for the projects its author may read, and other classes give the common author more
        String reader = "claude:catalog-" + scenario.projectId();
        var grants = scenario.bean(GrantService.class);
        grants.grant(new GrantCommand(reader, id, List.of("read"), null, null), TestOwners.OWNER);
        grants.grant(new GrantCommand(reader, otherId, List.of("read"), null, null), TestOwners.OWNER);
        var filter = Args.of().with("_hostAttestation", reader).with("project", id).with("display_name", "sEnNaRd").with("include_milestones", true);
        var response = session.call("ledger_projects", filter);
        assertThat(response.isError()).isFalse();
        assertThat(session.readItems(response, ReadOutputs.ProjectRow.class).items())
                .singleElement().satisfies(project -> {
                    assertThat(project.id()).isEqualTo(id);
                    assertThat(project.code()).isEqualTo(code);
                    assertThat(project.displayName()).isEqualTo("Sennard");
                    assertThat(project.title()).isEqualTo("Project description");
                    assertThat(project.milestones()).isEmpty();
                });
        assertThat(session.readItems(session.call("ledger_projects", filter.with("display_name", "Old name")),
                ReadOutputs.ProjectRow.class).items()).isEmpty();
        var paged = Args.of().with("_hostAttestation", reader).with("display_name", "sennard").with("max_rows", 1);
        var first = session.readItems(session.call("ledger_projects", paged), ReadOutputs.ProjectRow.class);
        assertThat(first.items()).extracting(ReadOutputs.ProjectRow::id).containsExactly(id);
        assertThat(first.truncated()).isTrue();
        assertThat(session.readItems(session.call("ledger_projects", paged.with("cursor", Objects.requireNonNull(first.nextCursor()))),
                ReadOutputs.ProjectRow.class).items()).extracting(ReadOutputs.ProjectRow::id).containsExactly(otherId);
        assertThat(session.failed("ledger_projects", paged.with("display_name", "different")
                .with("cursor", first.nextCursor())).code()).isEqualTo("VALIDATION_FAILED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0526")
    @Test
    void anAuthorizedAgentCanManageMilestonesAndIssueLinksInOneBatch(McpSession session, Scenario scenario) {
        Seed seed = Seed.onDemand(session, scenario);
        String name = "운영 검토본";
        var op = Args.of().with("op", "milestone").with("project_id", seed.project()).with("name", name)
                .with("create", true).with("description", "초기 검토에 쓰는 마일스톤")
                .with("link_items", Map.of("issue", List.of(seed.issue(), seed.resolved())));
        var batch = Args.of().with("operationKey", Calls.freshKey()).with("default_reason", Scenario.REASON)
                .with("ops", List.of(op)).with("_hostAttestation", Scenario.AUTHOR);
        assertThat(session.failed("ledger_batch", batch.with("_hostAttestation", Scenario.REVIEWER)).code())
                .isEqualTo("SESSION_NOT_GRANTED");
        var response = session.call("ledger_batch", batch);
        JsonNode result = session.mapper().valueToTree(response.structuredContent()).path("data").path("results").get(0);
        assertThat(result.path("created").asBoolean()).isTrue();
        assertThat(result.path("linked").asInt()).isEqualTo(2);
        assertThat(session.call("ledger_batch", batch).structuredContent()).isEqualTo(response.structuredContent());
        assertThat(session.failed("ledger_batch", batch.with("ops", List.of(op.with("name", "다른 마일스톤")))).code())
                .isEqualTo("OPERATION_CONFLICT");
        assertThat(Ledger.history(session, seed.project()))
                .filteredOn(h -> "LINK".equals(h.op())
                        && h.changes() instanceof Map<?, ?> changes && changes.containsKey("milestone"))
                .hasSize(2);

        String renamed = "운영 검토 확정본";
        var rename = Args.of().with("op", "milestone").with("project_id", seed.project()).with("name", renamed)
                .with("milestone_id", result.path("milestone_id").asString())
                .with("unlink_items", Map.of("issue", List.of(seed.resolved())));
        var edited = session.call("ledger_batch", batch.with("operationKey", Calls.freshKey()).with("ops", List.of(rename)));
        JsonNode changed = session.mapper().valueToTree(edited.structuredContent()).path("data").path("results").get(0);
        assertThat(changed.path("milestone_id")).isEqualTo(result.path("milestone_id"));
        assertThat(changed.path("unlinked").asInt()).isEqualTo(1);
        var data = session.ok("ledger_issue", new Calls.IdOnly(seed.issue()), ReadOutputs.Issue.class);
        assertThat(data.milestones()).extracting(ReadOutputs.MilestoneRef::name).containsExactly(renamed);
        // the detail names the milestone by its id too, which did not change with the rename
        assertThat(data.milestones()).extracting(ReadOutputs.MilestoneRef::milestoneId)
                .containsExactly(result.path("milestone_id").asString());
        assertThat(session.ok("ledger_issue", new Calls.IdOnly(seed.resolved()), ReadOutputs.Issue.class).milestones())
                .isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0523")
    @Test
    void anAgentCanLinkAndUnlinkExistingRecordsAcrossMilestoneItemKinds(McpSession session, Scenario scenario) {
        Seed seed = Seed.onDemand(session, scenario);
        String name = "Existing records";
        scenario.bean(MilestoneService.class).add(seed.project(), name, null);
        Map<String, List<String>> items = Map.of("issue", List.of(seed.issue()),
                "spec", List.of(seed.spec(), seed.spec()), "task", List.of(seed.task()));
        var milestone = Args.of().with("op", "milestone").with("project_id", seed.project()).with("name", name);
        var base = Args.of().with("default_reason", Scenario.REASON);
        var link = base.with("operationKey", Calls.freshKey()).with("ops", List.of(milestone.with("link_items", items)));
        String actor = scenario.actorWith("milestone-links", "issue", "spec", "task");
        String taskOnly = scenario.actorWith("milestone-task-only", "task");
        assertThat(session.failed("ledger_batch", link.with("_hostAttestation", taskOnly)).code())
                .isEqualTo("SESSION_NOT_GRANTED");
        assertThat(session.failed("ledger_batch", link.with("_hostAttestation", Scenario.ISSUE_ONLY)).code())
                .isEqualTo("SESSION_NOT_GRANTED");
        assertThat(session.failed("ledger_batch", base.with("operationKey", Calls.freshKey())
                .with("_hostAttestation", scenario.actorWith("spec-task-links", "spec", "task"))
                .with("ops", List.of(milestone.with("description", "edit milestone").with("link_items", items))))
                .code()).isEqualTo("SESSION_NOT_GRANTED");

        var authorizedLink = link.with("_hostAttestation", actor);
        var response = session.call("ledger_batch", authorizedLink);
        assertThat(response.isError()).isFalse();
        var result = session.mapper().valueToTree(response.structuredContent()).path("data").path("results").get(0);
        assertThat(result.path("linked").asInt()).isEqualTo(3);
        assertThat(session.call("ledger_batch", authorizedLink).structuredContent()).isEqualTo(response.structuredContent());
        assertThat(session.failed("ledger_batch", authorizedLink.with("ops",
                List.of(milestone.with("unlink_items", items)))).code()).isEqualTo("OPERATION_CONFLICT");

        var details = Args.of().with("ids", List.of(seed.issue(), seed.spec(), seed.task()))
                .with("include_details", true);
        var linked = session.ok("ledger_get", details, ReadOutputs.Got.class);
        assertThat(Objects.requireNonNull(linked.issueDetails()).getFirst().milestones()).extracting(ReadOutputs.MilestoneRef::name).containsExactly(name);
        assertThat(Objects.requireNonNull(linked.specDetails()).getFirst().milestones()).extracting(ReadOutputs.MilestoneRef::name).containsExactly(name);
        assertThat(Objects.requireNonNull(linked.taskDetails()).getFirst().milestones()).extracting(ReadOutputs.MilestoneRef::name).containsExactly(name);

        var unlink = authorizedLink.with("operationKey", Calls.freshKey())
                .with("ops", List.of(milestone.with("unlink_items", items)));
        var detached = session.call("ledger_batch", unlink);
        assertThat(detached.isError()).isFalse();
        assertThat(session.mapper().valueToTree(detached.structuredContent())
                .path("data").path("results").get(0).path("unlinked").asInt()).isEqualTo(3);
        var noChange = session.call("ledger_batch", unlink.with("operationKey", Calls.freshKey()));
        assertThat(noChange.isError()).isFalse();
        assertThat(session.mapper().valueToTree(noChange.structuredContent())
                .path("data").path("results").get(0).path("unlinked").asInt()).isZero();
        var unlinked = session.ok("ledger_get", details, ReadOutputs.Got.class);
        assertThat(Objects.requireNonNull(unlinked.issueDetails()).getFirst().milestones()).isEmpty();
        assertThat(Objects.requireNonNull(unlinked.specDetails()).getFirst().milestones()).isEmpty();
        assertThat(Objects.requireNonNull(unlinked.taskDetails()).getFirst().milestones()).isEmpty();

        var changes = Ledger.history(session, seed.project()).stream()
                .filter(row -> ("LINK".equals(row.op()) || "UNLINK".equals(row.op()))
                        && row.changes() instanceof Map<?, ?> data && data.containsKey("milestone"))
                .toList();
        assertThat(changes).hasSize(6).allSatisfy(row -> assertThat(row.authorId()).isEqualTo(actor));
        for (String kind : items.keySet()) {
            assertThat(changes).filteredOn(row -> row.entity().equals(kind)).extracting(ReadOutputs.History::op)
                    .containsExactlyInAnyOrder("LINK", "UNLINK");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0525")
    @Test
    void aMilestoneBatchRejectsInvalidSelectionsAndRollsBackOnOutOfProjectItems(McpSession session, Scenario scenario) {
        Seed seed = Seed.onDemand(session, scenario);
        seed.milestone();
        String other = seed.project() + "-other";
        scenario.bean(ProjectService.class).add(new ProjectCommand(other, scenario.code() + "O", "Other"), TestOwners.OWNER);
        scenario.bean(GrantService.class).grant(new GrantCommand(Scenario.AUTHOR, other, GrantSets.tokens("issue", "task"),
                null, null), TestOwners.OWNER);
        String name = "Roll back";
        var milestone = Args.of().with("op", "milestone").with("project_id", seed.project()).with("name", name);
        var register = milestone.with("create", true).with("link_items", Map.of("spec", List.of(seed.spec())));
        var link = milestone.with("project_id", other).with("create", true)
                .with("link_items", Map.of("task", List.of(seed.task())));
        var base = Args.of().with("default_reason", Scenario.REASON).with("_hostAttestation", Scenario.AUTHOR);
        assertThat(session.failed("ledger_batch", base.with("operationKey", Calls.freshKey())
                .with("ops", List.of(register, link))).code()).isEqualTo("NOT_FOUND");
        var milestones = scenario.bean(MilestoneService.class);
        assertThat(milestones.list(seed.project(), true)).extracting(MilestoneService.Milestone::name)
                .containsExactly("M1");
        assertThat(milestones.list(other, true)).isEmpty();

        for (var invalid : List.of(
                register.with("unlink_items", Map.of("spec", List.of(seed.spec()))),
                register.with("link_items", Map.of("deliverable", List.of(seed.task()))),
                register.with("link_items", Map.of("criterion", List.of(seed.criterion()))),
                register.with("link_items", Map.of("issue", List.of(seed.task()))),
                register.with("link_items", Map.of("spec", Collections.nCopies(201, seed.spec()))))) {
            assertThat(session.failed("ledger_batch", base.with("operationKey", Calls.freshKey())
                    .with("ops", List.of(invalid))).code()).isEqualTo("VALIDATION_FAILED");
        }
        assertThat(session.failed("ledger_batch", base.with("operationKey", Calls.freshKey())
                .with("ops", List.of(register.with("link_items", Map.of("spec", List.of(seed.task()))))))
                .code()).isEqualTo("NOT_FOUND");
        assertThat(milestones.list(seed.project(), true)).extracting(MilestoneService.Milestone::name)
                .containsExactly("M1");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0536")
    @Test
    void anAgentCanCreateReadAndScopeAllFourKindsInOneMilestone(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        Seed.create(session, scenario);
        String name = "운영 검토본";
        var milestone = Args.of().with("op", "milestone").with("project_id", project).with("name", name)
                .with("create", true);
        var save = Args.of().with("op", "save").with("milestone", name);
        var batch = Args.of().with("operationKey", Calls.freshKey()).with("default_reason", Scenario.REASON)
                .with("_hostAttestation", Scenario.AUTHOR).with("ops", List.of(milestone,
                        save.with("entity", "spec").with("fields", Calls.Fields.spec(project, "version spec")),
                        save.with("entity", "issue").with("fields", Calls.Fields.issue(project, "version issue")),
                        save.with("entity", "task").with("fields", Calls.Fields.task(project, "version task")),
                        save.with("entity", "criterion").with("id", scenario.criterionId("VER-01"))
                                .with("fields", Calls.Fields.criterion(project, name, "VER-01"))));

        var response = session.call("ledger_batch", batch);
        assertThat(response.isError()).isFalse();
        assertThat(session.call("ledger_batch", batch).structuredContent()).isEqualTo(response.structuredContent());
        JsonNode results = session.mapper().valueToTree(response.structuredContent()).path("data").path("results");
        List<String> ids = IntStream.range(1, results.size()).mapToObj(i -> results.get(i).path("id").asString()).toList();
        ReadOutputs.Got details = session.ok("ledger_get", Args.of().with("ids", ids).with("include_details", true),
                ReadOutputs.Got.class);
        assertThat(Objects.requireNonNull(details.specDetails()).getFirst().milestones()).extracting(ReadOutputs.MilestoneRef::name).containsExactly(name);
        assertThat(Objects.requireNonNull(details.issueDetails()).getFirst().milestones()).extracting(ReadOutputs.MilestoneRef::name).containsExactly(name);
        assertThat(Objects.requireNonNull(details.taskDetails()).getFirst().milestones()).extracting(ReadOutputs.MilestoneRef::name).containsExactly(name);
        assertThat(Objects.requireNonNull(details.criterionDetails()).getFirst().milestone()).isEqualTo(name);

        var filter = Args.of().with("project", project).with("milestone", name);
        assertThat(session.readItems(session.call("ledger_specs", filter), ReadOutputs.SpecRow.class).items())
                .extracting(ReadOutputs.SpecRow::id).containsExactly(ids.get(0));
        assertThat(session.readItems(session.call("ledger_issues", filter), ReadOutputs.IssueRow.class).items())
                .extracting(ReadOutputs.IssueRow::id).containsExactly(ids.get(1));
        assertThat(session.readItems(session.call("ledger_tasks", filter), ReadOutputs.TaskRow.class).items())
                .extracting(ReadOutputs.TaskRow::id).containsExactly(ids.get(2));
        assertThat(session.readItems(session.call("ledger_criteria", filter), ReadOutputs.CriterionRow.class).items())
                .extracting(ReadOutputs.CriterionRow::id).containsExactly(ids.get(3));

        var stats = session.ok("ledger_stats", filter, ReadOutputs.Stats.class);
        assertThat(stats.issues()).isEqualTo(1);
        assertThat(stats.specs()).isEqualTo(1);
        assertThat(stats.tasks()).isEqualTo(1);
        assertThat(stats.criteria()).isEqualTo(1);
        assertThat(stats.readiness()).isNotNull();
        assertThat(stats.readiness().milestoneId()).isNotBlank();
        assertThat(stats.readiness().name()).isEqualTo(name);
        assertThat(stats.readiness().openIssues()).isEqualTo(1);

        var history = session.readItems(session.call("ledger_history", filter), ReadOutputs.History.class);
        assertThat(history.items()).extracting(ReadOutputs.History::entityId).containsAll(ids);

        var search = filter.with("max_rows", 2);
        var first = session.readItems(session.call("ledger_search", search), ReadOutputs.Hit.class);
        assertThat(first.truncated()).isTrue();
        assertThat(first.nextCursor()).isNotBlank();
        var second = session.readItems(session.call("ledger_search", search.with("cursor", first.nextCursor())),
                ReadOutputs.Hit.class);
        assertThat(second.truncated()).isFalse();
        List<ReadOutputs.Hit> hits = new ArrayList<>(first.items());
        hits.addAll(second.items());
        assertThat(hits).extracting(ReadOutputs.Hit::id).containsExactlyInAnyOrderElementsOf(ids);
        assertThat(session.readItems(session.call("ledger_search", filter.with("keywords", List.of("version task"))),
                ReadOutputs.Hit.class).items()).extracting(ReadOutputs.Hit::id).containsExactly(ids.get(2));
        assertThat(session.failed("ledger_search", search.with("cursor", first.nextCursor())
                .with("milestone", "Another")).code()).isEqualTo("VALIDATION_FAILED");
        assertThat(session.failed("ledger_search", filter.without("project")).code()).isEqualTo("VALIDATION_FAILED");
        for (String tool : List.of("ledger_search", "ledger_specs", "ledger_issues", "ledger_tasks", "ledger_criteria")) {
            // a milestone the project does not have is NOT_FOUND, not an empty page
            assertThat(session.failed(tool, filter.with("milestone", "Unregistered")).code()).as(tool)
                    .isEqualTo("NOT_FOUND");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0537")
    @Test
    @DisplayName("ledger_projects with include_milestones gives each milestone its exact open and total counts of issues, specs and tasks and its criteria counts")
    void projectMilestonesCountTheirItemsExactly(McpSession session, Scenario scenario) {
        Seed seed = Seed.onDemand(session, scenario);
        // items of the project that are linked to no milestone, which no milestone counts, and the criterion of M1
        seed.resolved();
        seed.spec();
        seed.task();
        seed.criterion();
        String name = "Counted Scope";
        scenario.bean(MilestoneService.class).add(seed.project(), name, null);
        var link = Args.of().with("op", "milestone").with("project_id", seed.project()).with("name", name)
                .with("link_items", Map.of("issue", List.of(seed.issue(), seed.verified())));
        assertThat(session.call("ledger_batch", Args.of().with("operationKey", Calls.freshKey())
                .with("default_reason", Scenario.REASON).with("ops", List.of(link))
                .with("_hostAttestation", Scenario.AUTHOR)).isError()).isFalse();
        // issues: 1 open of 2 (the seed's verified issue is closed); specs: 3 open of 4; tasks: 5 open of 6
        List<WriteOutputs.Saved> specs = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            specs.add(session.ok("ledger_spec_save", Args.from(session.mapper(),
                    Calls.SpecSave.create(seed.project(), "counted spec " + i, Scenario.AUTHOR)).with("milestone", name),
                    WriteOutputs.Saved.class));
        }
        List<WriteOutputs.Saved> tasks = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            tasks.add(session.ok("ledger_task_save", Args.from(session.mapper(),
                    Calls.TaskSave.create(seed.project(), "counted task " + i, Scenario.AUTHOR)).with("milestone", name),
                    WriteOutputs.Saved.class));
        }
        session.ok("ledger_transition", Calls.Transition.of("spec", specs.getFirst().id(), specs.getFirst().version(),
                "CANCELLED", Scenario.AUTHOR), WriteOutputs.Transitioned.class);
        session.ok("ledger_transition", Calls.Transition.of("task", tasks.getFirst().id(), tasks.getFirst().version(),
                "CANCELLED", Scenario.AUTHOR), WriteOutputs.Transitioned.class);

        CallToolResult listed = session.call("ledger_projects",
                Args.of().with("project", seed.project()).with("include_milestones", true));
        assertThat(listed.isError()).isFalse();
        Map<String, JsonNode> milestones = new TreeMap<>();
        session.mapper().valueToTree(listed.structuredContent()).path("data").path("items").get(0).path("milestones")
                .forEach(milestone -> milestones.put(milestone.path("name").asString(), milestone));
        assertThat(milestones).containsOnlyKeys("M1", name);
        Map<String, Long> expected = countsOfTheMilestone();
        expected.forEach((field, _) -> assertThat(milestones.get(name).path(field).isNumber()).as(field).isTrue());
        expected.forEach((field, count) -> assertThat(milestones.get(name).path(field).asLong()).as(field).isEqualTo(count));
        // M1 holds the seed's criterion (UNKNOWN) and no item
        expected.replaceAll((field, _) -> "criteria_total".equals(field) ? 1L : 0L);
        expected.forEach((field, count) -> assertThat(milestones.get("M1").path(field).asLong()).as("M1 " + field)
                .isEqualTo(count));
    }

    /** The counts that the items linked above add up to. */
    private static Map<String, Long> countsOfTheMilestone() {
        Map<String, Long> expected = new LinkedHashMap<>();
        expected.put("open_issues", 1L);
        expected.put("total_issues", 2L);
        expected.put("open_specs", 3L);
        expected.put("total_specs", 4L);
        expected.put("open_tasks", 5L);
        expected.put("total_tasks", 6L);
        expected.put("criteria_total", 0L);
        expected.put("criteria_met", 0L);
        expected.put("criteria_not_met", 0L);
        expected.put("criteria_awaiting_verification", 0L);
        expected.put("closed_without_verification", 2L);
        return expected;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0532")
    @Test
    void inactiveMilestonesAreHiddenUnlessRequestedAndRejectNewWorkAndFlatSaveLinks(
            McpSession session, Scenario scenario) {
        Seed seed = Seed.onDemand(session, scenario);
        seed.milestone();
        // items that are linked to no milestone, which no milestone counts
        seed.issue();
        seed.spec();
        seed.task();
        var milestones = scenario.bean(MilestoneService.class);
        String activeName = "Active Scope";
        String closedName = "Closed Scope";
        milestones.add(seed.project(), activeName, null);
        milestones.add(seed.project(), closedName, null);
        String closedId = milestones.list(seed.project(), true).stream()
                .filter(m -> closedName.equals(m.name())).findFirst().orElseThrow().id();
        milestones.changeStatus(seed.project(), closedId, MilestoneStatus.CLOSED, true,
                org.veridger.testing.TestOwners.OWNER);

        var activeOnly = session.readItems(session.call("ledger_projects",
                Args.of().with("project", seed.project()).with("include_milestones", true)), ReadOutputs.ProjectRow.class);
        assertThat(activeOnly.items().getFirst().milestones()).extracting(ReadOutputs.MilestoneSummary::name)
                .containsExactlyInAnyOrder("M1", activeName);
        // no item is linked to either milestone yet (the exact counts of linked items:)
        assertThat(activeOnly.items().getFirst().milestones()).allSatisfy(summary -> {
            assertThat(summary.totalIssues()).as(summary.name()).isZero();
            assertThat(summary.totalSpecs()).as(summary.name()).isZero();
            assertThat(summary.totalTasks()).as(summary.name()).isZero();
        });

        var withInactive = session.readItems(session.call("ledger_projects",
                Args.of().with("project", seed.project()).with("include_milestones", true).with("include_inactive", true)),
                ReadOutputs.ProjectRow.class);
        assertThat(withInactive.items().getFirst().milestones()).extracting(ReadOutputs.MilestoneSummary::name)
                .containsExactlyInAnyOrder("M1", activeName, closedName);

        var flatIssue = Args.from(session.mapper(), Calls.IssueSave.create(seed.project(), "Scoped issue", Scenario.AUTHOR))
                .with("milestone", activeName);
        var created = session.ok("ledger_issue_save", flatIssue, WriteOutputs.Saved.class);
        assertThat(session.ok("ledger_issue", new Calls.IdOnly(created.id()), ReadOutputs.Issue.class).milestones())
                .extracting(ReadOutputs.MilestoneRef::name).containsExactly(activeName);
        var activeStats = session.ok("ledger_stats",
                Args.of().with("project", seed.project()).with("milestone", activeName), ReadOutputs.Stats.class);
        ReadOutputs.ReadinessSummary readiness = Objects.requireNonNull(activeStats.readiness());
        assertThat(readiness.totalIssues()).isEqualTo(1L);
        assertThat(readiness.openIssues()).isEqualTo(1L);

        assertThat(session.failed("ledger_issue_save", Args.from(session.mapper(),
                Calls.IssueSave.create(seed.project(), "Closed issue", Scenario.AUTHOR)).with("milestone", closedName))
                .code()).isEqualTo("MILESTONE_NOT_ACTIVE");
        var attentionCall = session.call("ledger_attention", Args.of().with("project", seed.project())
                .with("kind", "CRITERION_NOT_MET").with("milestone", "M1"));
        assertThat(attentionCall.isError()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0539")
    @Test
    @DisplayName("flat save tools (ledger_issue_save, ledger_spec_save, ledger_task_save) accept milestone_id across renames, reject mismatched milestone+milestone_id, and ledger_stats readiness reports milestone_id")
    void flatSaveToolsAcceptMilestoneIdAndStatsReadinessCarriesMilestoneId(McpSession session, Scenario scenario) {
        Seed seed = Seed.onDemand(session, scenario);
        // items that are linked to no milestone, which the readiness of the milestone does not count
        seed.issue();
        seed.spec();
        seed.task();
        var milestones = scenario.bean(MilestoneService.class);
        String original = "Flat Scope";
        String renamed = "Flat Scope Renamed";
        milestones.add(seed.project(), original, null);
        String milestoneId = milestones.list(seed.project(), true).stream()
                .filter(m -> original.equals(m.name())).findFirst().orElseThrow().id();
        milestones.update(seed.project(), milestoneId, renamed, "renamed scope");

        WriteOutputs.Saved issue = session.ok("ledger_issue_save",
                Args.from(session.mapper(), Calls.IssueSave.create(seed.project(), "issue by mid", Scenario.AUTHOR))
                        .with("milestone_id", milestoneId),
                WriteOutputs.Saved.class);
        WriteOutputs.Saved spec = session.ok("ledger_spec_save",
                Args.from(session.mapper(), Calls.SpecSave.create(seed.project(), "spec by mid", Scenario.AUTHOR))
                        .with("milestone_id", milestoneId),
                WriteOutputs.Saved.class);
        WriteOutputs.Saved task = session.ok("ledger_task_save",
                Args.from(session.mapper(), Calls.TaskSave.create(seed.project(), "task by mid", Scenario.AUTHOR))
                        .with("milestone_id", milestoneId),
                WriteOutputs.Saved.class);

        assertThat(session.ok("ledger_issue", new Calls.IdOnly(issue.id()), ReadOutputs.Issue.class).milestones())
                .containsExactly(new ReadOutputs.MilestoneRef(milestoneId, renamed));
        assertThat(session.ok("ledger_spec", new Calls.IdOnly(spec.id()), ReadOutputs.Spec.class).milestones())
                .containsExactly(new ReadOutputs.MilestoneRef(milestoneId, renamed));
        assertThat(session.ok("ledger_task", new Calls.IdOnly(task.id()), ReadOutputs.Task.class).milestones())
                .containsExactly(new ReadOutputs.MilestoneRef(milestoneId, renamed));

        // Mismatched milestone name + milestone_id is refused with VALIDATION_FAILED on all 3 flat save tools
        assertThat(session.failed("ledger_issue_save",
                Args.from(session.mapper(), Calls.IssueSave.create(seed.project(), "mismatch issue", Scenario.AUTHOR))
                        .with("milestone", original).with("milestone_id", milestoneId)).code())
                .isEqualTo("VALIDATION_FAILED");
        assertThat(session.failed("ledger_spec_save",
                Args.from(session.mapper(), Calls.SpecSave.create(seed.project(), "mismatch spec", Scenario.AUTHOR))
                        .with("milestone", original).with("milestone_id", milestoneId)).code())
                .isEqualTo("VALIDATION_FAILED");
        assertThat(session.failed("ledger_task_save",
                Args.from(session.mapper(), Calls.TaskSave.create(seed.project(), "mismatch task", Scenario.AUTHOR))
                        .with("milestone", original).with("milestone_id", milestoneId)).code())
                .isEqualTo("VALIDATION_FAILED");

        ReadOutputs.Stats stats = session.ok("ledger_stats",
                Args.of().with("project", seed.project()).with("milestone_id", milestoneId), ReadOutputs.Stats.class);
        assertThat(stats.readiness()).isNotNull();
        assertThat(stats.readiness().milestoneId()).isEqualTo(milestoneId);
        assertThat(stats.readiness().name()).isEqualTo(renamed);
        assertThat(stats.readiness().totalIssues()).isEqualTo(1L);
        assertThat(stats.readiness().totalSpecs()).isEqualTo(1L);
        assertThat(stats.readiness().totalTasks()).isEqualTo(1L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0530")
    @Test
    void aMilestoneBatchRollsBackOnAnIssueOutsideItsProject(McpSession session, Scenario scenario) {
        Seed seed = Seed.onDemand(session, scenario);
        seed.milestone();
        String other = seed.project() + "-other";
        scenario.bean(ProjectService.class).add(new ProjectCommand(other, scenario.code() + "O", "Other"), TestOwners.OWNER);
        var first = Args.of().with("op", "milestone").with("project_id", seed.project()).with("name", "A")
                .with("create", true);
        var outside = first.with("name", "B").with("project_id", other)
                .with("link_items", Map.of("issue", List.of(seed.issue())));
        scenario.bean(GrantService.class).grant(new GrantCommand(Scenario.AUTHOR, other, GrantSets.tokens("issue"), null, null),
                TestOwners.OWNER);
        var batch = Args.of().with("operationKey", Calls.freshKey()).with("default_reason", Scenario.REASON)
                .with("ops", List.of(first, outside)).with("_hostAttestation", Scenario.AUTHOR);
        assertThat(session.failed("ledger_batch", batch).code()).isEqualTo("NOT_FOUND");
        assertThat(scenario.bean(MilestoneService.class).list(seed.project(), true))
                .extracting(MilestoneService.Milestone::name).containsExactly("M1");
        assertThat(scenario.bean(MilestoneService.class).list(other, true)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0521")
    @Test
    void rejectsMilestoneSelectionOnEditsAndRollsBackWhenTheSelectedMilestoneIsMissing(
            McpSession session, Scenario scenario) {
        Seed seed = Seed.onDemand(session, scenario);
        seed.milestone();
        var milestones = scenario.bean(MilestoneService.class);
        String name = "Review scope";
        milestones.add(seed.project(), name, null);

        var batch = Args.of().with("default_reason", Scenario.REASON).with("_hostAttestation", Scenario.AUTHOR);
        var edit = Args.of().with("op", "save").with("entity", "issue").with("id", seed.issue()).with("expected_version", 1)
                .with("fields", Args.of().with("title", "Should not replace title"))
                .with("milestone", name);
        assertThat(session.failed("ledger_batch", batch.with("operationKey", Calls.freshKey())
                .with("ops", List.of(edit))).code()).isEqualTo("VALIDATION_FAILED");
        assertThat(session.ok("ledger_issue", new Calls.IdOnly(seed.issue()), ReadOutputs.Issue.class).milestones())
                .isEmpty();

        String id = scenario.criterionId("VERSION-ROLLBACK");
        String title = "Unregistered milestone";
        var milestone = Args.of().with("op", "milestone").with("project_id", seed.project()).with("name", "Transient")
                .with("create", true);
        var criterion = Args.of().with("op", "save").with("entity", "criterion").with("id", id)
                .with("fields", Calls.Fields.criterion(seed.project(), title, "RC-02"));
        assertThat(session.failed("ledger_batch", batch.with("operationKey", Calls.freshKey())
                .with("ops", List.of(milestone, criterion))).code()).isEqualTo("NOT_FOUND");
        assertThat(milestones.list(seed.project(), true)).extracting(MilestoneService.Milestone::name)
                .containsExactlyInAnyOrder("M1", name);
        assertThat(session.ok("ledger_get", new Calls.Ids(List.of(id)), ReadOutputs.Got.class).notFound()).containsExactly(id);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9662")
    @Test
    void mixedDetailSelectionAndPaginationAvoidLargeResponses(McpSession session, SharedSeed shared) {
        Seed seed = shared.data();
        var ids = List.of(seed.issue(), seed.spec(), seed.task(), seed.criterion());
        var all = Args.of().with("ids", ids).with("include_details", true);
        ReadOutputs.Got data = session.ok("ledger_get", all, ReadOutputs.Got.class);
        assertThat(data.issueDetails()).extracting(ReadOutputs.Issue::id).containsExactly(seed.issue());
        assertThat(data.specDetails()).extracting(ReadOutputs.Spec::id).containsExactly(seed.spec());
        assertThat(data.taskDetails()).extracting(ReadOutputs.Task::id).containsExactly(seed.task());
        assertThat(data.criterionDetails()).extracting(ReadOutputs.Criterion::id).containsExactly(seed.criterion());
        var full = session.call("ledger_get", all);
        var picked = session.call("ledger_get", all.with("fields",
                List.of("issue_details.title", "spec_details.title", "task_details.title", "criterion_details.code"))
                .with("structured_only", true));
        assertThat(picked.isError()).isFalse();
        assertThat(McpSession.text(picked)).isEqualTo("OK");
        assertThat(session.mapper().writeValueAsBytes(picked).length)
                .isLessThan(session.mapper().writeValueAsBytes(full).length / 2);

        var pageArgs = Args.of().with("project", seed.project()).with("max_rows", 1)
                .with("fields", List.of("items.id"));
        var page = session.call("ledger_issues", pageArgs);
        JsonNode rows = session.mapper().valueToTree(page.structuredContent()).path("data");
        assertThat(rows.path("truncated").asBoolean()).isTrue();
        assertThat(rows.path("next_cursor").asString()).isNotBlank();
        assertThat(rows.path("items").get(0).size()).isEqualTo(1);
        var next = session.call("ledger_issues", pageArgs.with("cursor", rows.path("next_cursor").asString()));
        JsonNode more = session.mapper().valueToTree(next.structuredContent()).path("data");
        assertThat(more.path("items").get(0).path("id")).isNotEqualTo(rows.path("items").get(0).path("id"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0538")
    @Test
    void malformedResponseOptionsReturnValidationErrors(McpSession session, Scenario scenario) {
        Args call = Args.of().with("_hostAttestation", scenario.actorWith("reader", "read"));
        var badFields = List.of("id", List.of(), List.of(1), List.of("not a field"), List.of("x".repeat(121)),
                java.util.Collections.nCopies(17, "id"));
        for (Object fields : badFields) {
            var error = session.failed("ledger_projects", call.with("fields", fields));
            assertThat(error.code()).isEqualTo("VALIDATION_FAILED");
            assertThat(error.issues()).extracting(ToolError.Issue::path).containsExactly("fields");
        }
        var badMode = session.failed("ledger_projects", call.with("structured_only", "true"));
        assertThat(badMode.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(badMode.issues()).extracting(ToolError.Issue::path).containsExactly("structured_only");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0541")
    @Test
    void everyToolOffersResponseOptionsAndBatchRetriesKeepTheSameReceipt(McpSession session, Scenario scenario) {
        assertThat(session.tools()).hasSize(50).allSatisfy(tool -> {
            SchemaView input = SchemaView.of(session.mapper(), tool.inputSchema());
            assertThat(input.properties().get("fields").type()).isEqualTo("array");
            assertThat(input.properties().get("structured_only").type()).isEqualTo("boolean");
            assertThat(input.required()).doesNotContain("fields", "structured_only");
        });

        Seed seed = Seed.onDemand(session, scenario);
        var op = Map.of("op", "record_case", "issue_id", seed.issue(), "observation", "an observed event");
        var full = Calls.Batch.of(Scenario.AUTHOR, Calls.Op.recordCase(seed.issue(), "an observed event"));
        var args = Args.of().with("ops", List.of(op)).with("operationKey", Objects.requireNonNull(full.operationKey()))
                .with("_hostAttestation", Scenario.AUTHOR).with("default_reason", Scenario.REASON);
        var invalid = session.failed("ledger_batch", args.with("fields", List.of("unknown_field")));
        assertThat(invalid.issues()).extracting(ToolError.Issue::path).containsExactly("fields");
        var projected = session.call("ledger_batch", args.with("fields", List.of("count", "results.history_id")));
        assertThat(projected.isError()).isFalse();
        var data = session.mapper().valueToTree(projected.structuredContent()).path("data");
        assertThat(data.path("count").asInt()).isEqualTo(1);
        assertThat(data.path("results").get(0).size()).isEqualTo(1);
        var replay = session.call("ledger_batch", full);
        assertThat(replay.isError()).isFalse();
        var replayed = session.mapper().valueToTree(replay.structuredContent()).path("data").path("results").get(0);
        assertThat(replayed.path("history_id")).isEqualTo(data.path("results").get(0).path("history_id"));
        var issue = session.ok("ledger_issue", new Calls.IdOnly(seed.issue()), ReadOutputs.Issue.class);
        assertThat(issue.cases()).filteredOn(c -> "an observed event".equals(c.observation())).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0528")
    @Test
    void attentionAndPermissionQueriesCanReturnOnlyTheContextForTheCurrentAction(McpSession session,
            Scenario scenario) {
        Seed seed = Seed.create(session, scenario);
        var attention = Args.of().with("project", seed.project()).with("kind", "OPEN_NO_OWNER");
        var minimal = session.readItems(session.call("ledger_attention", attention), ReadOutputs.AttentionRow.class);
        var contextual = session.readItems(session.call("ledger_attention", attention.with("include_context", true)),
                ReadOutputs.AttentionRow.class);
        assertThat(minimal.items()).extracting(ReadOutputs.AttentionRow::title).containsExactly((String) null);
        assertThat(contextual.items()).singleElement().satisfies(item -> {
            assertThat(item.id()).isEqualTo(seed.issue());
            assertThat(item.title()).isEqualTo("open issue");
            assertThat(item.updatedAt()).isNotNull();
        });

        var whoami = Args.from(session.mapper(), Calls.Whoami.as(Scenario.REVIEWER));
        var project = session.ok("ledger_whoami", whoami.with("project", seed.project()),
                org.veridger.mcp.tool.WriteOutputs.Whoami.class);
        assertThat(project.grants()).extracting(org.veridger.mcp.tool.WriteOutputs.ProjectGrant::project)
                .containsOnly(seed.project());
        var elsewhere = session.ok("ledger_whoami", whoami.with("project", seed.project() + "-elsewhere"),
                org.veridger.mcp.tool.WriteOutputs.Whoami.class);
        assertThat(elsewhere.grants()).isEmpty();
        assertThat(elsewhere.canVerifyLogin()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0540")
    @Test
    @DisplayName("MCR-001: author_id is declared by ledger_history only, as the filter of MCR-H05; no write tool and "
            + "no attachment tool declares it any more (it was the ignored deprecated key of the write tools)")
    void authorIdIsOnlyTheHistoryFilter(McpSession session) {
        List<String> declaring = ToolNames.all().stream()
                .filter(tool -> SchemaView.of(session.mapper(), session.tool(tool).inputSchema()).properties()
                        .containsKey("author_id"))
                .toList();
        SchemaView history = SchemaView.of(session.mapper(), session.tool("ledger_history").inputSchema());

        assertThat(declaring).containsExactly("ledger_history");
        assertThat(history.properties().get("author_id").description()).isEqualTo("Filter history by author ID.");
    }

    static Stream<String> removedSqlTools() {
        return Stream.of("execute_sql_reader", "search_objects_reader");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0527")
    @ParameterizedTest(name = "{0}")
    @MethodSource("removedSqlTools")
    @DisplayName("E-02 / E-31 / MCR-011: the SQL tools of the old server do not exist: the call is a protocol error and changes "
            + "nothing")
    void theSqlToolsAreGone(String tool, McpSession session, SharedSeed shared) {
        Seed seed = shared.data();
        ReadOutputs.Stats before = session.ok("ledger_stats", new Calls.ProjectOnly(seed.project()),
                ReadOutputs.Stats.class);

        assertThatThrownBy(() -> session.call(tool, new Calls.Nothing())).isInstanceOf(McpError.class);

        assertThat(session.ok("ledger_stats", new Calls.ProjectOnly(seed.project()), ReadOutputs.Stats.class))
                .isEqualTo(before);
        assertThat(session.tools()).extracting(Tool::name).doesNotContain(tool);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0524")
    @Test
    @DisplayName("MCR-011: ledger_codes exists and lists the active groups")
    void theCodesToolExists(McpSession session, Scenario scenario) {
        String reader = scenario.actorWith("reader", "read");
        List<ReadOutputs.CodeRow> severities = CodeListing.listed(session, reader, "ISSUE_SEVERITY");
        List<ReadOutputs.CodeRow> deliverableKinds = CodeListing.listed(session, reader, "DELIVERABLE_KIND");

        assertThat(session.tools()).extracting(Tool::name).contains("ledger_codes");
        assertThat(severities).extracting(ReadOutputs.CodeRow::code).contains("P1", "P2", "P3");
        assertThat(deliverableKinds).extracting(ReadOutputs.CodeRow::code)
                .contains("code_change", "document", "media", "design", "dataset", "specification", "artifact");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0529")
    @Test
    @DisplayName("MCR-K02: ledger_codes says how a relation kind keeps its two ends: caused_by and blocks are GIVEN (directed), the other kinds and every other group CANONICAL")
    void theCodesToolNamesTheDirection(McpSession session, Scenario scenario) {
        String reader = scenario.actorWith("reader", "read");
        List<ReadOutputs.CodeRow> kinds = CodeListing.listed(session, reader, "RELATION_KIND");
        List<ReadOutputs.CodeRow> severities = CodeListing.listed(session, reader, "ISSUE_SEVERITY");

        assertThat(kinds).filteredOn(row -> "GIVEN".equals(row.direction())).extracting(ReadOutputs.CodeRow::code)
                .containsExactlyInAnyOrder("caused_by", "blocks");
        assertThat(kinds).filteredOn(row -> "CANONICAL".equals(row.direction())).extracting(ReadOutputs.CodeRow::code)
                .contains("same_site", "same_family", "same_work_unit", "regression_of");
        assertThat(severities).extracting(ReadOutputs.CodeRow::direction).containsOnly("CANONICAL");
    }

    /** A request to a read tool with a bearer that must not be accepted. */
    private record Unauthorized(String tool, String bearer, List<Header> headers) {

        @Override
        public String toString() {
            return tool + " with " + bearer;
        }
    }

    static Stream<Unauthorized> unauthorizedRequests() {
        return ToolNames.read().flatMap(tool -> Stream.of(
                new Unauthorized(tool, "no bearer", List.of()),
                new Unauthorized(tool, "a wrong bearer", List.of(Header.bearer(McpTestSettings.TOKEN + "x")))));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1136")
    @ParameterizedTest(name = "{0}")
    @MethodSource("unauthorizedRequests")
    @DisplayName("MCR-013: without a bearer or with a wrong one every read tool is HTTP 401")
    void aReadToolNeedsTheBearer(Unauthorized request, RawHttp http) {
        RawHttp.Reply reply = http.callToolWithoutSession(request.tool(), new Calls.Nothing(),
                request.headers().toArray(new Header[0]));

        assertThat(reply.status()).isEqualTo(401);
    }
}
