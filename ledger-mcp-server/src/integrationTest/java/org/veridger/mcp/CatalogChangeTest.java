// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.mcp.catalog.ToolCatalog;
import org.veridger.mcp.config.BoundedStreamableServerTransportProvider;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.CodeChanges;
import org.veridger.mcp.support.CodeListing;
import org.veridger.mcp.support.McpCatalogServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.McpTestSettings;
import org.veridger.mcp.support.OwnCodes;
import org.veridger.mcp.support.RawHttp;
import org.veridger.mcp.support.RawHttp.Header;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.SchemaView;
import org.veridger.mcp.support.SseStream;
import org.veridger.mcp.support.ToolNames;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.testing.TestHttp;
import org.veridger.testing.TestOwners;
import org.veridger.testing.Waits;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * MCC cases about dynamic common-code updates reflected on {@code ledger_issue_save}, {@code ledger_record_deliverable},
 * and {@code ledger_link} via {@code notifications/tools/list_changed}. A test that changes codes takes the notice of each
 * change before it ends: a notice that comes later would reach the session of the next test.
 */
@VeridgerKind("INT")
@McpCatalogServerTest
class CatalogChangeTest {

    private static final Duration DEADLINE = Duration.ofSeconds(30);
    private static final Header BEARER = Header.bearer(McpTestSettings.TOKEN);

    private final TestHttp http = new TestHttp(DEADLINE);

    private static SchemaView issueSaveField(McpSession session, String path) {
        return SchemaView.of(session.mapper(), session.tool("ledger_issue_save").inputSchema()).at(path).orElseThrow();
    }

    private static CommonCodeService codes(ApplicationContext context) {
        return context.getBean(CommonCodeService.class);
    }

    /** The active categories as the commands that would set each of them as it is now. */
    private static List<CodeCommand> activeCategories(ApplicationContext context) {
        return codes(context).list(CodeGroup.ISSUE_CATEGORY).stream().filter(CommonCode::active)
                .map(row -> CodeCommand.of(CodeChanges.CATEGORY, row.code().value(), row.nameKo(), row.nameEn(),
                        row.descriptionKo(), row.descriptionEn(), row.sortOrder(), row.state().name()))
                .toList();
    }

    /** Looks at the codes three times, as the poll of the server does, without waiting for its interval. */
    private static void lookThreeTimes(ApplicationContext context) {
        ToolCatalog catalog = context.getBean(ToolCatalog.class);
        for (int look = 0; look < 3; look++) {
            catalog.refreshIfChanged();
        }
    }

    /**
     * The data that a session hears on its listening stream while {@code action} runs and the server then looks at the codes
     * three times. The server sends a notice of changed tools before the look returns, so a last notification of the test, which
     * comes after everything that was sent before it, ends the listening: nothing is waited for that does not come.
     */
    private List<String> heardDuring(ApplicationContext context, RawHttp raw, Runnable action) throws InterruptedException {
        BoundedStreamableServerTransportProvider transport = context
                .getBean(BoundedStreamableServerTransportProvider.class);
        int port = context.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
        // a change that another test left is announced before the stream opens
        lookThreeTimes(context);
        String sessionId = raw.openSession(BEARER);
        try {
            BlockingQueue<String> lines = SseStream.listen(http, port, sessionId, McpTestSettings.TOKEN);
            Waits.untilOrFail("the listening stream of the session", DEADLINE, () -> transport.hasListeningStream(sessionId));

            action.run();
            lookThreeTimes(context);
            transport.notifyClients(McpSchema.METHOD_NOTIFICATION_MESSAGE, Map.of("marker", "the-last-one")).block();

            List<String> heard = new ArrayList<>();
            String line = lines.poll(DEADLINE.toSeconds(), TimeUnit.SECONDS);
            while (line != null && !SseStream.END.equals(line) && !line.contains("the-last-one")) {
                if (line.startsWith("data:")) {
                    heard.add(line);
                }
                line = lines.poll(DEADLINE.toSeconds(), TimeUnit.SECONDS);
            }
            assertThat(line).as("the last notification of the test").isNotNull().contains("the-last-one");
            return heard;
        } finally {
            raw.delete("/mcp", BEARER, Header.session(sessionId));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0770")
    @Test
    @DisplayName("MCC-003: a category added by another process is announced and shown in the ledger_issue_save schema without a restart")
    void aNewCategoryIsAnnounced(McpSession session, ApplicationContext context) {
        try (OwnCodes own = new OwnCodes(context)) {
            String uiUx = own.code("UI_UX");
            own.set(CodeChanges.active(CodeChanges.CATEGORY, uiUx));

            List<Tool> announced = session.awaitListChange();

            assertThat(announced).extracting(Tool::name).containsAll(ToolNames.all());
            assertThat(issueSaveField(session, "category").allowed()).contains(uiUx);
            assertThat(issueSaveField(session, "category").description()).contains(uiUx + " (Name " + uiUx + ")");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0772")
    @Test
    @DisplayName("MCC-004: a code set INACTIVE is announced and removed from enumeration and description, and shown again when reactivated")
    void aRetiredCodeLeavesAndComesBack(McpSession session, ApplicationContext context) {
        try (OwnCodes own = new OwnCodes(context)) {
            String code = own.code("COMES_AND_GOES");
            own.set(CodeChanges.active(CodeChanges.CATEGORY, code));
            session.awaitListChange();
            SchemaView shown = issueSaveField(session, "category");

            own.set(CodeChanges.inactive(CodeChanges.CATEGORY, code));
            session.awaitListChange();
            SchemaView retired = issueSaveField(session, "category");

            own.set(CodeChanges.active(CodeChanges.CATEGORY, code));
            session.awaitListChange();
            SchemaView reactivated = issueSaveField(session, "category");

            assertThat(shown.allowed()).contains(code);
            assertThat(retired.allowed()).doesNotContain(code);
            assertThat(retired.description()).doesNotContain(code);
            assertThat(reactivated.allowed()).contains(code);
            assertThat(reactivated.description()).contains(code);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0864")
    @Test
    @DisplayName("MCC-013 / CLI-041: with no active category, as after a fresh installation, the tools are still listed and the category text says how to add one")
    void theEmptyCategoryGroupExplainsItself(McpSession session, ApplicationContext context) {
        TransactionTemplate atOnce = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        List<CodeCommand> kept = activeCategories(context);
        List<String> active = issueSaveField(session, "category").allowed();
        atOnce.executeWithoutResult(_ -> active.forEach(
                code -> codes(context).set(CodeChanges.inactive(CodeChanges.CATEGORY, code), TestOwners.OWNER)));
        List<Tool> announced;
        SchemaView category;
        try {
            announced = session.awaitListChange();
            category = issueSaveField(session, "category");
        } finally {
            // the server is shared: the other tests need the categories whatever happened here
            // with their names, descriptions and order, which the other tests of the server read
            atOnce.executeWithoutResult(_ -> kept.forEach(command -> codes(context).set(command, TestOwners.OWNER)));
        }
        session.awaitListChange();

        assertThat(activeCategories(context)).containsExactlyElementsOf(kept);
        assertThat(active).contains("ARC");
        assertThat(announced).extracting(Tool::name).containsAll(ToolNames.all());
        assertThat(category.allowed()).isEmpty();
        assertThat(category.description()).contains(context.getMessage("catalog.empty", new Object[] {"ISSUE_CATEGORY"},
                Locale.ENGLISH)).contains("ledger-server-tool code-set ISSUE_CATEGORY");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0774")
    @Test
    @DisplayName("MCC-005: a relation kind, a severity, and a deliverable kind added by another process show in the live tool schemas")
    void aRelationKindAndASeverityAreShown(McpSession session, ApplicationContext context) {
        try (OwnCodes own = new OwnCodes(context)) {
            String relation = own.code("BLOCKS_NEW");
            String newSeverity = own.code("P7");
            String newKind = own.code("AUDIO_CUT");
            String perf = own.code("PERF");
            own.set(CodeChanges.active(CodeChanges.RELATION, relation));
            session.awaitListChange();
            List<String> kinds = SchemaView.of(session.mapper(), session.tool("ledger_link").inputSchema())
                    .at("kind").orElseThrow().allowed();

            own.set(CodeChanges.active(CodeChanges.SEVERITY, newSeverity));
            session.awaitListChange();
            SchemaView severity = issueSaveField(session, "severity");

            own.set(CodeChanges.active(CodeChanges.DELIVERABLE, newKind));
            session.awaitListChange();
            SchemaView deliverableKind = SchemaView.of(session.mapper(),
                    session.tool("ledger_record_deliverable").inputSchema()).at("kind").orElseThrow();

            own.set(CodeChanges.active(CodeGroup.TEST_CASE_KIND.name(), perf));
            session.awaitListChange();
            SchemaView testCaseKind = SchemaView.of(session.mapper(),
                    session.tool("ledger_test_case_save").inputSchema()).at("kind").orElseThrow();
            SchemaView testFilterKind = SchemaView.of(session.mapper(),
                    session.tool("ledger_tests").inputSchema()).at("kind").orElseThrow();
            assertThat(testCaseKind.allowed()).contains("UNIT", perf);
            assertThat(testFilterKind.allowed()).contains("UNIT", perf);

            own.set(CodeChanges.inactive(CodeGroup.TEST_CASE_KIND.name(), perf));
            session.awaitListChange();
            assertThat(SchemaView.of(session.mapper(), session.tool("ledger_test_case_save").inputSchema())
                    .at("kind").orElseThrow().allowed()).doesNotContain(perf);

            assertThat(kinds).contains("issue_task", "issue_spec", "spec_task", relation);
            assertThat(severity.allowed()).contains("P1", "P2", "P3", newSeverity);
            assertThat(severity.description()).contains(newSeverity + " (Name " + newSeverity + ")");
            assertThat(deliverableKind.allowed()).contains("code_change", "document", "media", newKind);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9651")
    @Test
    @DisplayName("MCC-013: a test case kind added by another process shows in every place that takes one (ledger_test_case_save, "
            + "the tests of ledger_test_sync, the filter of ledger_tests, the test_case_save operation of ledger_batch) and "
            + "leaves them all when set INACTIVE; the kind of a link operation of the batch never takes it")
    void aTestCaseKindReachesEveryPlaceOfAKind(McpSession session, ApplicationContext context) {
        try (OwnCodes own = new OwnCodes(context)) {
            String load = own.code("LOAD");
            String group = CodeGroup.TEST_CASE_KIND.name();
            own.set(CodeChanges.active(group, load));
            session.awaitListChange();
            List<SchemaView> added = testCaseKinds(session);
            SchemaView linkKind = WriteSchemaTest.opProperty(batch(session), "link", "kind");

            own.set(CodeChanges.inactive(group, load));
            session.awaitListChange();
            List<SchemaView> retired = testCaseKinds(session);

            assertThat(added).hasSize(4).allSatisfy(kind -> {
                assertThat(kind.allowed()).contains("UNIT", load);
                assertThat(kind.description()).contains(load + " (Name " + load + ")");
            });
            assertThat(linkKind.allowed()).doesNotContain(load);
            assertThat(String.valueOf(linkKind.description())).doesNotContain(load);
            assertThat(retired).hasSize(4).allSatisfy(kind -> {
                assertThat(kind.allowed()).contains("UNIT").doesNotContain(load);
                assertThat(kind.description()).doesNotContain(load);
            });
        }
    }

    private static SchemaView batch(McpSession session) {
        return SchemaView.of(session.mapper(), session.tool("ledger_batch").inputSchema());
    }

    /** The kind of ledger_test_case_save, of a test of ledger_test_sync, of the filter of ledger_tests and of a batch test_case_save. */
    private static List<SchemaView> testCaseKinds(McpSession session) {
        SchemaView sync = SchemaView.of(session.mapper(), session.tool("ledger_test_sync").inputSchema());
        SchemaView syncTest = Objects.requireNonNull(sync.properties().get("tests").items());
        if (syncTest.ref() != null) {
            syncTest = sync.defs().get(syncTest.ref().substring("#/$defs/".length()));
        }
        return List.of(
                SchemaView.of(session.mapper(), session.tool("ledger_test_case_save").inputSchema()).at("kind")
                        .orElseThrow(),
                syncTest.properties().get("case_kind"),
                SchemaView.of(session.mapper(), session.tool("ledger_tests").inputSchema()).at("kind").orElseThrow(),
                WriteSchemaTest.opProperty(batch(session), "test_case_save", "kind"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0778")
    @Test
    @DisplayName("MCC-006: without a change there is no notification when the server looks at the codes three times, and a write does not cause one")
    void noChangeNoNotification(McpSession session, Scenario scenario, ApplicationContext context, RawHttp raw)
            throws InterruptedException {
        List<String> heard = heardDuring(context, raw, () -> {
            lookThreeTimes(context);
            WriteOutputs.Saved saved = session.ok("ledger_issue_save",
                    Calls.IssueSave.create(scenario.projectId(), "a write", Scenario.AUTHOR), WriteOutputs.Saved.class);
            assertThat(saved.version()).isEqualTo(1L);
        });

        assertThat(heard).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0771")
    @Test
    @DisplayName("MCC-007: three open sessions are all notified, a fourth opened afterwards sees the new schema")
    void everySessionIsNotified(McpSession first, McpSession second, McpSession third, ApplicationContext context) {
        try (OwnCodes own = new OwnCodes(context)) {
            String code = own.code("FOR_THREE");
            own.set(CodeChanges.active(CodeChanges.CATEGORY, code));

            List<List<Tool>> announced = Stream.of(first, second, third)
                    .map(McpSession::awaitListChange).toList();

            try (McpSession fourth = McpSession.open(context)) {
                assertThat(issueSaveField(fourth, "category").allowed()).contains(code);
            }
            assertThat(announced).hasSize(3).allSatisfy(tools -> assertThat(tools).extracting(Tool::name)
                    .containsAll(ToolNames.all()));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0777")
    @Test
    @DisplayName("MCC-008: a session with the old schema writes the new code, the service reads the database")
    void theOldSchemaDoesNotLimitTheWrite(McpSession session, Scenario scenario, ApplicationContext context) {
        try (OwnCodes own = new OwnCodes(context)) {
            String code = own.code("NOT_LISTED_YET");
            List<String> before = issueSaveField(session, "category").allowed();
            own.set(CodeChanges.active(CodeChanges.CATEGORY, code));

            WriteOutputs.Saved saved = session.ok("ledger_issue_save",
                    Calls.IssueSave.create(scenario.projectId(), "new code", Scenario.AUTHOR)
                            .withCategory(code),
                    WriteOutputs.Saved.class);

            assertThat(before).doesNotContain(code);
            assertThat(session.ok("ledger_issue", new Calls.IdOnly(saved.id()), ReadOutputs.Issue.class).category())
                    .isEqualTo(code);
            session.awaitListChange();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0776")
    @Test
    @DisplayName("MCC-009: a code change whose transaction rolls back is not announced")
    void aRolledBackChangeIsNotAnnounced(McpSession session, ApplicationContext context, RawHttp raw)
            throws InterruptedException {
        TransactionTemplate transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));

        List<String> heard = heardDuring(context, raw, () -> transaction.executeWithoutResult(status -> {
            codes(context).set(CodeChanges.active(CodeChanges.CATEGORY, "NEVER_COMMITTED"), TestOwners.OWNER);
            status.setRollbackOnly();
        }));

        assertThat(heard).isEmpty();
        assertThat(issueSaveField(session, "category").allowed()).doesNotContain("NEVER_COMMITTED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0773")
    @Test
    @DisplayName("MCC-011: a code change keeps every tool at its place of tools/list: a tool whose schema changes is switched in place and never taken out and added again, so no list misses it")
    void aCodeChangeKeepsEveryToolAtItsPlace(McpSession session, ApplicationContext context) {
        try (OwnCodes own = new OwnCodes(context)) {
            String code = own.code("IN_PLACE");
            own.set(CodeChanges.active(CodeChanges.CATEGORY, code));
            session.awaitListChange();
            assertThat(issueSaveField(session, "category").allowed()).contains(code);

            // the catalog adds the tools in the order of their names; the SDK replaces a tool by removing it and adding the
            // new one at the end, so a tool that was replaced is no longer at its place
            assertThat(session.tools()).extracting(Tool::name).containsAll(ToolNames.all()).isSorted();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0775")
    @Test
    @DisplayName("MCC-012: codes with quotes, a backslash and a template marker are listed verbatim (a name is one line), the inactive severity is omitted")
    void specialCharactersArePreserved(McpSession session, Scenario scenario, ApplicationContext context) {
        try (OwnCodes own = new OwnCodes(context)) {
            String quoted = own.code("QUOTED");
            String template = own.code("TEMPLATE");
            String reader = scenario.actorWith("reader", "read");
            own.set(CodeChanges.withTexts(CodeChanges.CATEGORY, quoted, "따옴표 \"quoted\"",
                    "say \"hi\" line\\two", "line one\nline two", "back\\slash"));
            session.awaitListChange();
            own.set(CodeChanges.withTexts(CodeChanges.CATEGORY, template, "@CODES:ISSUE_CATEGORY@",
                    "@CODES:ISSUE_SEVERITY@", "@CODES:ISSUE_CATEGORY@", "@CODES:ISSUE_CATEGORY@"));
            session.awaitListChange();
            SchemaView category = issueSaveField(session, "category");
            SchemaView severity = issueSaveField(session, "severity");
            List<ReadOutputs.CodeRow> active = CodeListing.active(session, reader, CodeChanges.CATEGORY);

            assertThat(active).extracting(ReadOutputs.CodeRow::code).contains(quoted, template);
            assertThat(category.description()).contains(active.stream().map(CodeListing::line)
                    .toArray(String[]::new));
            assertThat(category.description()).contains(quoted + " (say \"hi\" line\\two)");
            assertThat(category.description()).contains(template + " (@CODES:ISSUE_SEVERITY@)");
            assertThat(severity.allowed()).doesNotContain("UNRATED");
            assertThat(severity.description()).doesNotContain("UNRATED");
        }
    }
}
