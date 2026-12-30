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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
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
import org.veridger.application.admin.MilestoneService.ReadMilestone;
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
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.CodeListing;
import org.veridger.mcp.support.Ledger;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.ReadCase;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.SchemaView;
import org.veridger.mcp.support.Seed;
import org.veridger.mcp.support.SharedSeed;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.testing.GrantSets;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.JsonNode;

/** MCR cases common to all 20 read tools: schemas, the removed SQL tools. */
@VeridgerKind("INT")
@McpServerTest
@Execution(ExecutionMode.CONCURRENT)
class ReadContractTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9661")
    @ParameterizedTest(name = "{0}")
    @MethodSource("org.veridger.mcp.support.ReadCase#all")
    @DisplayName("MCR-001: the answer of a read tool fits its output schema, and fields with structured_only gives the chosen "
            + "field and what says whether the answer is whole")
    void aReadToolKeepsItsContract(ReadCase read, McpSession session, SharedSeed shared) {
        Tool tool = session.tool(read.tool());
        Seed seed = shared.data();
        // read by an actor of this project alone: a read that names no project shows no other, whatever other tests write
        Args call = Args.from(session.mapper(), read.call(seed)).with("_hostAttestation", read.actor(seed));

        CallToolResult result = session.call(read.tool(), call);
        ValidationResponse validation = McpJsonDefaults.getSchemaValidator().validate(tool.outputSchema(),
                result.structuredContent());

        assertThat(result.isError()).isFalse();
        assertThat(validation.valid()).as("the ok result against the output schema: %s", validation.errorMessage())
                .isTrue();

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
        Set<String> expected = new TreeSet<>(List.of("truncated", "next_cursor", "at_from", "at_to", "not_found",
                "review_notice"));
        expected.removeIf(name -> !fullData.has(name));
        expected.add(field);
        assertThat(selected.propertyNames()).as("the chosen field and what says whether the answer is whole")
                .containsExactlyInAnyOrderElementsOf(expected);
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
        milestones.update(seed.project(), new ReadMilestone(scenario.bean(MilestoneRepository.class)
                .find(seed.project(), original).orElseThrow().id(), 0L), renamed, "운영 검토에 사용");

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
    void theDetailsTakeAsManyIdsAsTheRows(McpSession session, Scenario scenario) {
        List<String> ids = IntStream.rangeClosed(1, 11).mapToObj(i -> "missing-" + i).toList();
        Args lookup = Args.of().with("ids", ids).with("_hostAttestation", scenario.actorWith("reader", "read"));
        assertThat(session.ok("ledger_get", lookup, ReadOutputs.Got.class).notFound()).containsExactlyElementsOf(ids);
        assertThat(session.ok("ledger_get", lookup.with("include_details", true), ReadOutputs.Got.class).notFound())
                .containsExactlyElementsOf(ids);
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
        session.refused("ledger_projects", paged.with("display_name", "different")
                .with("cursor", first.nextCursor()), "cursor", "was made for other filters");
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
        assertThat(Ledger.history(session, seed.project()))
                .filteredOn(h -> "LINK".equals(h.op())
                        && h.changes() instanceof Map<?, ?> changes && changes.containsKey("milestone"))
                .hasSize(2);

        String renamed = "운영 검토 확정본";
        var rename = Args.of().with("op", "milestone").with("project_id", seed.project()).with("name", renamed)
                .with("milestone_id", result.path("milestone_id").asString())
                .with("expected_version", result.path("version").asLong())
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

        record Invalid(Args op, String path, String reason) { }
        for (Invalid invalid : List.of(
                new Invalid(register.with("unlink_items", Map.of("spec", List.of(seed.spec()))), "unlink_items",
                        "must differ from link_items"),
                new Invalid(register.with("link_items", Map.of("deliverable", List.of(seed.task()))), "link_items.deliverable",
                        "is not a known argument"),
                new Invalid(register.with("link_items", Map.of("criterion", List.of("PRJ-C-1"))), "link_items.criterion",
                        "is not a known argument"),
                new Invalid(register.with("link_items", Map.of("issue", List.of(seed.task()))), "issue_id",
                        "must match <PROJECT_CODE>-I-"))) {
            session.refused("ledger_batch", base.with("operationKey", Calls.freshKey()).with("ops", List.of(invalid.op())),
                    "ops[0]." + invalid.path(), invalid.reason());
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
                        save.with("entity", "task").with("fields", Calls.Fields.task(project, "version task"))));

        var response = session.call("ledger_batch", batch);
        assertThat(response.isError()).isFalse();
        JsonNode results = session.mapper().valueToTree(response.structuredContent()).path("data").path("results");
        List<String> ids = IntStream.range(1, results.size()).mapToObj(i -> results.get(i).path("id").asString()).toList();
        ReadOutputs.Got details = session.ok("ledger_get", Args.of().with("ids", ids).with("include_details", true),
                ReadOutputs.Got.class);
        assertThat(Objects.requireNonNull(details.specDetails()).getFirst().milestones()).extracting(ReadOutputs.MilestoneRef::name).containsExactly(name);
        assertThat(Objects.requireNonNull(details.issueDetails()).getFirst().milestones()).extracting(ReadOutputs.MilestoneRef::name).containsExactly(name);
        assertThat(Objects.requireNonNull(details.taskDetails()).getFirst().milestones()).extracting(ReadOutputs.MilestoneRef::name).containsExactly(name);

        var filter = Args.of().with("project", project).with("milestone", name);
        assertThat(session.readItems(session.call("ledger_specs", filter), ReadOutputs.SpecRow.class).items())
                .extracting(ReadOutputs.SpecRow::id).containsExactly(ids.get(0));
        assertThat(session.readItems(session.call("ledger_issues", filter), ReadOutputs.IssueRow.class).items())
                .extracting(ReadOutputs.IssueRow::id).containsExactly(ids.get(1));
        assertThat(session.readItems(session.call("ledger_tasks", filter), ReadOutputs.TaskRow.class).items())
                .extracting(ReadOutputs.TaskRow::id).containsExactly(ids.get(2));

        var stats = session.ok("ledger_stats", filter, ReadOutputs.Stats.class);
        assertThat(stats.issues()).isEqualTo(1);
        assertThat(stats.specs()).isEqualTo(1);
        assertThat(stats.tasks()).isEqualTo(1);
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
        session.refused("ledger_search", search.with("cursor", first.nextCursor())
                .with("milestone", "Another"), "cursor", "was made for other filters");
        session.refused("ledger_search", filter.without("project"), "project", "is required when milestone");
        for (String tool : List.of("ledger_search", "ledger_specs", "ledger_issues", "ledger_tasks")) {
            // a milestone the project does not have is NOT_FOUND, not an empty page
            assertThat(session.failed(tool, filter.with("milestone", "Unregistered")).code()).as(tool)
                    .isEqualTo("NOT_FOUND");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0537")
    @Test
    @DisplayName("ledger_projects with include_milestones gives each milestone its exact open and total counts of issues, specs and tasks")
    void projectMilestonesCountTheirItemsExactly(McpSession session, Scenario scenario) {
        Seed seed = Seed.onDemand(session, scenario);
        // items of the project that are linked to no milestone, which no milestone counts
        seed.milestone();
        seed.resolved();
        seed.spec();
        seed.task();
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
        // M1 holds no item
        expected.replaceAll((_, _) -> 0L);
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
        expected.put("closed_without_verification", 2L);
        // no milestone is earlier than this one with items
        expected.put("open_earlier", 0L);
        return expected;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10486")
    @Test
    @DisplayName("ledger_projects and ledger_stats give open_earlier: an open item of an earlier milestone counts for a later one that does not hold it, and not for its own")
    void openWorkOfAnEarlierMilestoneIsReportedAsOpenEarlier(McpSession session, Scenario scenario) {
        Seed seed = Seed.onDemand(session, scenario);
        seed.milestone();
        var milestones = scenario.bean(MilestoneService.class);
        String earlier = "Earlier Scope";
        String later = "Later Scope";
        milestones.add(seed.project(), earlier, null);
        milestones.add(seed.project(), later, null);
        var leftBehind = session.ok("ledger_task_save", Args.from(session.mapper(),
                Calls.TaskSave.create(seed.project(), "left behind", Scenario.AUTHOR)).with("milestone", earlier),
                WriteOutputs.Saved.class);
        // neither a finished item nor one that the asked milestone holds as well is left behind
        var cancelled = session.ok("ledger_task_save", Args.from(session.mapper(),
                Calls.TaskSave.create(seed.project(), "cancelled", Scenario.AUTHOR)).with("milestone", earlier),
                WriteOutputs.Saved.class);
        session.ok("ledger_transition", Calls.Transition.of("task", cancelled.id(), cancelled.version(), "CANCELLED",
                Scenario.AUTHOR), WriteOutputs.Transitioned.class);
        var carried = session.ok("ledger_task_save", Args.from(session.mapper(),
                Calls.TaskSave.create(seed.project(), "carried over", Scenario.AUTHOR)).with("milestone", earlier),
                WriteOutputs.Saved.class);
        var link = Args.of().with("op", "milestone").with("project_id", seed.project()).with("name", later)
                .with("link_items", Map.of("task", List.of(carried.id())));
        assertThat(session.call("ledger_batch", Args.of().with("operationKey", Calls.freshKey())
                .with("default_reason", Scenario.REASON).with("ops", List.of(link))
                .with("_hostAttestation", Scenario.AUTHOR)).isError()).isFalse();

        CallToolResult listed = session.call("ledger_projects",
                Args.of().with("project", seed.project()).with("include_milestones", true));
        assertThat(listed.isError()).isFalse();
        Map<String, Long> openEarlier = new TreeMap<>();
        session.mapper().valueToTree(listed.structuredContent()).path("data").path("items").get(0).path("milestones")
                .forEach(milestone -> {
                    assertThat(milestone.path("open_earlier").isNumber()).isTrue();
                    openEarlier.put(milestone.path("name").asString(), milestone.path("open_earlier").asLong());
                });
        assertThat(openEarlier).containsOnly(Map.entry("M1", 0L), Map.entry(earlier, 0L), Map.entry(later, 1L));
        CallToolResult stats = session.call("ledger_stats",
                Args.of().with("project", seed.project()).with("milestone", later));
        assertThat(stats.isError()).isFalse();
        JsonNode readiness = session.mapper().valueToTree(stats.structuredContent()).path("data").path("readiness");
        assertThat(readiness.path("open_earlier").asLong()).isEqualTo(1L);
        JsonNode items = readiness.path("open_earlier_items");
        assertThat(items.size()).isEqualTo(1);
        assertThat(items.get(0).path("entity").asString()).isEqualTo("task");
        assertThat(items.get(0).path("id").asString()).isEqualTo(leftBehind.id());
        assertThat(items.get(0).path("title").asString()).isEqualTo("left behind");
        assertThat(items.get(0).path("state").asString()).isNotBlank();
        assertThat(items.get(0).path("milestones").size()).isEqualTo(1);
        assertThat(items.get(0).path("milestones").get(0).asString()).isEqualTo(earlier);
        // nothing is earlier than the milestone that holds the work, so the empty list is left out
        CallToolResult ofEarlier = session.call("ledger_stats",
                Args.of().with("project", seed.project()).with("milestone", earlier));
        assertThat(ofEarlier.isError()).isFalse();
        assertThat(session.mapper().valueToTree(ofEarlier.structuredContent()).path("data").path("readiness")
                .has("open_earlier_items")).isFalse();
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
        milestones.changeStatus(seed.project(), new ReadMilestone(closedId, 0L), MilestoneStatus.CLOSED,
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
        assertThat(session.readItems(session.call("ledger_attention", Args.of().with("project", seed.project())
                .with("kind", "OPEN_NO_OWNER").with("milestone", activeName)), ReadOutputs.AttentionRow.class).items())
                .extracting(ReadOutputs.AttentionRow::id).containsExactly(created.id());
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
        milestones.update(seed.project(), new ReadMilestone(milestoneId, 0L), renamed, "renamed scope");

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
        session.refused("ledger_issue_save",
                Args.from(session.mapper(), Calls.IssueSave.create(seed.project(), "mismatch issue", Scenario.AUTHOR))
                        .with("milestone", original).with("milestone_id", milestoneId), "milestone_id", "must match ");
        session.refused("ledger_spec_save",
                Args.from(session.mapper(), Calls.SpecSave.create(seed.project(), "mismatch spec", Scenario.AUTHOR))
                        .with("milestone", original).with("milestone_id", milestoneId), "milestone_id", "must match ");
        session.refused("ledger_task_save",
                Args.from(session.mapper(), Calls.TaskSave.create(seed.project(), "mismatch task", Scenario.AUTHOR))
                        .with("milestone", original).with("milestone_id", milestoneId), "milestone_id", "must match ");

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

    private static long issuesOf(McpSession session, String project) {
        return session.ok("ledger_stats", Args.of().with("project", project), ReadOutputs.Stats.class).issues();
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
        session.refused("ledger_batch", batch.with("operationKey", Calls.freshKey())
                .with("ops", List.of(edit)), "ops[0].milestone", "exists only for create");
        assertThat(session.ok("ledger_issue", new Calls.IdOnly(seed.issue()), ReadOutputs.Issue.class).milestones())
                .isEmpty();

        String title = "Unregistered milestone";
        var milestone = Args.of().with("op", "milestone").with("project_id", seed.project()).with("name", "Transient")
                .with("create", true);
        var orphan = Args.of().with("op", "save").with("entity", "issue")
                .with("fields", Calls.Fields.issue(seed.project(), "of a milestone that is missing")).with("milestone", title);
        long before = issuesOf(session, seed.project());
        assertThat(session.failed("ledger_batch", batch.with("operationKey", Calls.freshKey())
                .with("ops", List.of(milestone, orphan))).code()).isEqualTo("NOT_FOUND");
        assertThat(issuesOf(session, seed.project())).isEqualTo(before);
        assertThat(milestones.list(seed.project(), true)).extracting(MilestoneService.Milestone::name)
                .containsExactlyInAnyOrder("M1", name);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9662")
    @Test
    @DisplayName("chosen fields of the details of several kinds halve the answer, and a page of one row goes on at its cursor")
    void mixedDetailSelectionAndPaginationAvoidLargeResponses(McpSession session, SharedSeed shared) {
        Seed seed = shared.data();
        var ids = List.of(seed.issue(), seed.spec(), seed.task());
        var all = Args.of().with("ids", ids).with("include_details", true);
        ReadOutputs.Got data = session.ok("ledger_get", all, ReadOutputs.Got.class);
        assertThat(data.issueDetails()).extracting(ReadOutputs.Issue::id).containsExactly(seed.issue());
        assertThat(data.specDetails()).extracting(ReadOutputs.Spec::id).containsExactly(seed.spec());
        assertThat(data.taskDetails()).extracting(ReadOutputs.Task::id).containsExactly(seed.task());
        var full = session.call("ledger_get", all);
        var picked = session.call("ledger_get", all.with("fields",
                List.of("issue_details.title", "spec_details.title", "task_details.title"))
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0541")
    @Test
    void theResponseOptionsAreNoPartOfTheReceiptOfABatch(McpSession session, Scenario scenario) {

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
}
