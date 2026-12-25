// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.veridger.system.purpose.Session.REASON;
import static org.veridger.system.purpose.Session.operation;
import static org.veridger.system.purpose.Session.with;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.system.InstalledProduct;
import org.veridger.system.purpose.Owner.Input;
import org.veridger.system.purpose.Session.Answer;
import org.veridger.testing.Waits;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** A session reads and does what the owner allowed it on the project that the owner allowed it for, and nothing else. */
@VeridgerKind("E2E")
@ShowsPurpose(Purpose.PERMISSION)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(SharedInstallation.class)
class PermissionPurposeTest {

    private static final String REFUSED = "SESSION_NOT_GRANTED";
    private static final String ABSENT = "NOT_FOUND";
    /**
     * The permissions whose work names a record by its ID and no project: whoever may do nothing on the project of the record is
     * told what an ID that nothing has is told. The work of the others names the project.
     */
    private static final Set<Permission> BY_RECORD = EnumSet.of(Permission.ISSUE_UPDATE, Permission.SPEC_UPDATE,
            Permission.TASK_UPDATE, Permission.CRITERION_UPDATE, Permission.DELIVERABLE_CREATE, Permission.DELIVERABLE_UPDATE,
            Permission.ADR_UPDATE, Permission.VERIFY);
    /** The permissions whose work takes a file of the session as evidence ({@link #workOf} hands it on for these alone). */
    private static final Set<Permission> WITH_EVIDENCE = EnumSet.of(Permission.DELIVERABLE_CREATE, Permission.VERIFY);
    /** The project that sessions are kept out of; nothing else in these tests has its name in it. */
    private static final String VAULT = "vault";
    private static final String SHOP = "permission_shop";
    private static final String MILESTONE = "Spring";
    private static final Pattern OFFERED = Pattern.compile("name=\"scopes\" value=\"(\\w+)\"");
    @AutoClose
    private final Ledger ledger;
    /** A session that may do everything in the vault, and nothing elsewhere. */
    private final Session colleague;
    /** A session that may do everything in the shop, and nothing in the vault. */
    private final Session outsider;
    /** The session whose permissions in the vault the owner changes from one permission to the next. */
    private final Session candidate;
    private final OAuthProgram cloud;

    PermissionPurposeTest(InstalledProduct product) {
        ledger = Ledger.of(product);
        for (String project : List.of(VAULT, SHOP)) {
            ledger.project(project, Map.of("test_cases", "Y"));
            ledger.withoutChecks(project);
        }
        colleague = ledger.session(VAULT, Permission.ALL);
        outsider = ledger.session(SHOP, Permission.ALL);
        candidate = ledger.session(SHOP, Permission.ALL);
        for (Session session : List.of(colleague, outsider)) {
            session.batch(List.of(operation("milestone",
                    Map.of("project_id", session.project(), "name", MILESTONE, "create", true)))).data();
        }
        cloud = OAuthProgram.register(ledger);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0076")
    @ParameterizedTest
    @EnumSource
    @DisplayName("each permission allows its own work on its project, and all the others together do not")
    void eachPermissionAllowsItsOwnWork(Permission permission) {
        BiFunction<Session, String, Answer> work = workOf(permission);
        String evidence = WITH_EVIDENCE.contains(permission) ? candidate.evidence() : "";
        Session inVault = new Session(candidate.product(), candidate.vendor(), candidate.id(), VAULT);

        String toStrangers = BY_RECORD.contains(permission) ? ABSENT : REFUSED;
        assertThat(work.apply(nobody(), evidence).refusal()).as("without any permission").isEqualTo(toStrangers);
        assertThat(work.apply(outsider, WITH_EVIDENCE.contains(permission) ? outsider.evidence() : "").refusal())
                .as("with every permission on another project").isEqualTo(toStrangers);
        ledger.edit(candidate, VAULT, permission.others(), "");
        assertThat(work.apply(inVault, evidence).refusal()).as("with every other permission").isEqualTo(REFUSED);

        ledger.edit(candidate, VAULT, List.of(permission.token()), "");
        work.apply(inVault, evidence).data();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0077")
    @Test
    @DisplayName("the permissions of these tests are all that the owner can give")
    void theOwnerGivesNoOtherPermission() {
        assertThat(OFFERED.matcher(ledger.owner().page("/grants")).results().map(found -> found.group(1)).distinct())
                .containsExactlyInAnyOrderElementsOf(Permission.ALL);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0078")
    @ParameterizedTest
    @EnumSource
    @DisplayName("whoever may only create does not change even what they created")
    void creatingIsNotChanging(Unit unit) {
        Session creator = ledger.session(VAULT, List.of("read", unit.token() + "_create"));
        String record = creator.creates(unit);
        Map<String, Object> edit = Map.of("id", record, "expected_version", 1, "title", "Another title", "reason", REASON);
        String other = unit == Unit.ISSUE ? "DISPUTED" : "ACTIVE";

        assertThat(creator.ask(unit.saveTool(), edit).refusal()).isEqualTo(REFUSED);
        assertThat(creator.batch(List.of(operation("save", Map.of("entity", unit.token(), "id", record, "expected_version", 1,
                "fields", Map.of("title", "Another title"))))).refusal()).isEqualTo(REFUSED);
        assertThat(creator.moves(unit, record, other, Map.of()).refusal()).isEqualTo(REFUSED);

        assertThat(creator.version(record)).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0079")
    @ParameterizedTest
    @EnumSource
    @DisplayName("whoever may only hand in deliverables and checks does not report the work as done")
    void handingInIsNotCompleting(Unit unit) {
        String record = colleague.creates(unit);
        Session helper = ledger.session(VAULT, List.of("read", "deliverable_create", "deliverable_update", "verification_record"));
        String before = helper.state(record);
        Map<String, String> evidence = Map.of("attachment_id", helper.evidence());
        helper.checks(unit, record, "PASS");
        helper.delivers(unit, record, with(evidence, Map.of("mark_done", false))).data();

        assertThat(helper.delivers(unit, record, evidence).refusal()).isEqualTo(REFUSED);
        assertThat(helper.batch(List.of(operation("record_deliverable", with(helper.deliverable(unit, record), evidence)))).refusal())
                .isEqualTo(REFUSED);
        assertThat(helper.moves(unit, record, unit.reported(), evidence).refusal()).isEqualTo(REFUSED);

        assertThat(helper.state(record)).isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0080")
    @Test
    @DisplayName("a look into another project by the ID of something answers the same whether it is there or not")
    void whatIsHiddenLooksLikeNothing() {
        List<Look> secrets = secrets();
        assertThat(secrets).allSatisfy(look -> {
            Answer hidden = outsider.ask(look.tool(), look.input(look.ids().existing()));
            Answer absent = outsider.ask(look.tool(), look.input(look.ids().absent()));
            assertThat(hidden.envelope().toString().replace(look.ids().existing(), "ID")).as("%s of something hidden", look)
                    .isEqualTo(absent.envelope().toString().replace(look.ids().absent(), "ID"));
            assertThat(colleague.ask(look.tool(), look.input(look.ids().existing())).envelope().toString())
                    .as("%s for somebody who may read it", look).isNotEqualTo(hidden.envelope().toString());
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0081")
    @Test
    @DisplayName("lists, search, history and numbers over all projects leave out the projects that a session may not read")
    void overviewsLeaveOutOtherProjects() {
        secrets();
        outsider.creates(Unit.ISSUE);
        Session insider = ledger.session(SHOP, Permission.ALL);
        ledger.grant(insider, VAULT, List.of("read"));
        Map<String, Map<String, ?>> overviews = Map.of("ledger_projects", Map.of("include_milestones", true),
                "ledger_verifications", Map.of(), "ledger_history", Map.of("max_rows", 200), "ledger_stats", Map.of(),
                "ledger_attention", Map.of(), "ledger_search", Map.of("keywords", List.of("discount", "total")));

        overviews.forEach((tool, input) -> {
            assertThat(outsider.does(tool, input).toString()).as(tool).doesNotContainIgnoringCase(VAULT);
            if (!tool.equals("ledger_stats")) {
                assertThat(insider.does(tool, input).toString()).as("%s for somebody who may read both", tool)
                        .containsIgnoringCase(VAULT);
            }
        });
        assertThat(outsider.does("ledger_stats", Map.of())).as("the numbers").isNotEqualTo(insider.does("ledger_stats", Map.of()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0082")
    @Test
    @DisplayName("a link into another project is not shown to a session that may not read it, and not made by it")
    void linksDoNotLeadIntoOtherProjects() {
        Session both = linker("linked");
        String issue = both.creates(Unit.ISSUE);
        String hidden = colleague.creates(Unit.TASK);
        Session neighbour = ledger.session(both.project(), Permission.ALL);

        assertThat(neighbour.ask("ledger_link", link(issue, hidden)).refusal()).isEqualTo(ABSENT);
        both.does("ledger_link", link(issue, hidden));

        assertThat(both.reads(Unit.ISSUE, issue).toString()).contains(hidden);
        assertThat(neighbour.reads(Unit.ISSUE, issue).toString()).doesNotContainIgnoringCase(VAULT);
        assertThat(neighbour.does("ledger_get", Map.of("ids", List.of(issue), "include_details", true)).toString())
                .doesNotContainIgnoringCase(VAULT);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0083")
    @Test
    @DisplayName("the history of a project does not name what it was linked to in a project that a session may not read")
    void theHistoryDoesNotLeadIntoOtherProjects() {
        Session both = linker("retold");
        String hidden = colleague.creates(Unit.TASK);
        both.does("ledger_link", link(both.creates(Unit.ISSUE), hidden));
        Map<String, Object> history = Map.of("project", both.project(), "include_before", true);
        assertThat(both.does("ledger_history", history).toString()).contains(hidden);

        assertThat(ledger.session(both.project(), Permission.ALL).does("ledger_history", history).toString())
                .doesNotContainIgnoringCase(VAULT);
    }

    /** A session that may do everything in a new project and in the vault. */
    private Session linker(String project) {
        ledger.project(project, Map.of());
        Session both = ledger.session(project, Permission.ALL);
        ledger.grant(both, VAULT, Permission.ALL);
        return both;
    }

    private static Map<String, Object> link(String issue, String task) {
        return Map.of("kind", "issue_task", "a", issue, "b", task, "reason", REASON);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0084")
    @ParameterizedTest
    @EnumSource
    @DisplayName("a change of something in another project answers the same whether it is there or not")
    void aRefusedChangeTellsNothing(Unit unit) {
        assertTellsNothing(changes(unit), colleague.creates(unit));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0085")
    @Test
    @DisplayName("a change of a criterion, a decision or an entry of the history of another project tells nothing either")
    void aRefusedChangeOfOtherRecordsTellsNothing() {
        Map<String, Object> created = Map.of("project_id", VAULT, "reason", REASON);
        Map<String, Object> edit = Map.of("expected_version", 1, "reason", REASON);
        String criterion = "criterion-" + UUID.randomUUID();
        colleague.does("ledger_criterion_save", with(created, criterion(criterion)));
        String decision = colleague.does("ledger_adr_save", with(created, decision())).path("id").asString();
        String entry = colleague.history(colleague.creates(Unit.TASK)).get(0).path("id").asString();

        assertAll(
                () -> assertTellsNothing(Map.of("criterion", id -> outsider.ask("ledger_criterion_save", with(edit, Map.of("id", id,
                        "criterion_text", "Every total")))), criterion),
                () -> assertTellsNothing(Map.of("decision", id -> outsider.ask("ledger_adr_save", with(edit, Map.of("id", id,
                        "title", "Round never")))), decision),
                () -> assertTellsNothing(Map.of("correction", id -> outsider.ask("ledger_correct", Map.of("history_id",
                        Long.parseLong(id), "reason", REASON))), entry));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0086")
    @Test
    @DisplayName("work that names a project answers the same whether the project is there or not")
    void aRefusedProjectTellsNothing() {
        String own = outsider.creates(Unit.TASK);
        Map<String, Function<String, Answer>> writes = new LinkedHashMap<>();
        for (Unit unit : Unit.values()) {
            writes.put(unit.saveTool(), project -> outsider.ask(unit.saveTool(), with(unit.fields(), in(project))));
        }
        writes.put("move", project -> outsider.ask("ledger_task_save", with(in(project), Map.of("id", own, "expected_version", 1))));
        writes.put("criterion", project -> outsider.ask("ledger_criterion_save", with(in(project), criterion("asked"))));
        writes.put("decision", project -> outsider.ask("ledger_adr_save", with(in(project), decision())));
        writes.put("check", project -> outsider.ask("ledger_record_verification",
                with(outsider.check(Unit.TASK, own, "PASS"), in(project))));
        writes.put("test case", project -> outsider.ask("ledger_test_case_save", with(in(project), testCase())));
        writes.put("rule", project -> outsider.ask("ledger_rule_propose", with(in(project), rule())));
        writes.put("milestone", project -> outsider.batch(List.of(operation("milestone",
                Map.of("project_id", project, "name", "Autumn", "create", true)))));
        writes.put("batch", project -> outsider.batch(List.of(operation("save", Map.of("entity", "task", "fields",
                with(Unit.TASK.fields(), Map.of("project_id", project)))))));

        assertAll(writes.entrySet().stream().map(write -> () -> assertSameAnswer(write.getKey(), write.getValue(),
                new Ids(VAULT, "nowhere"), REFUSED)));
    }

    /** The ways to change a record, or to use it for a record of one's own, that name it by its ID. */
    private Map<String, Function<String, Answer>> changes(Unit unit) {
        Map<String, String> evidence = Map.of("attachment_id", outsider.evidence());
        String issue = outsider.creates(Unit.ISSUE);
        String task = outsider.creates(Unit.TASK);
        Map<String, Object> title = Map.of("title", "Another title");
        Map<String, Function<String, Answer>> changes = new LinkedHashMap<>();
        changes.put("edit", id -> outsider.ask(unit.saveTool(), with(title, Map.of("id", id, "expected_version", 1,
                "reason", REASON))));
        changes.put("edit in a batch", id -> outsider.batch(List.of(operation("save", Map.of("entity", unit.token(), "id", id,
                "expected_version", 1, "fields", title)))));
        changes.put("change of state", id -> outsider.ask("ledger_transition", with(to(unit, id, unit.reported()), evidence)));
        changes.put("change of state in a batch", id -> outsider.batch(List.of(operation("transition",
                with(to(unit, id, unit.reported()), evidence)))));
        for (boolean done : List.of(false, true)) {
            Map<String, Object> more = with(evidence, Map.of("mark_done", done));
            changes.put("deliverable, done: " + done, id -> outsider.ask("ledger_record_deliverable",
                    with(Session.deliverable(unit, id, 1), more)));
            changes.put("deliverable in a batch, done: " + done, id -> outsider.batch(List.of(operation("record_deliverable",
                    with(Session.deliverable(unit, id, 1), more)))));
        }
        changes.put("check", id -> outsider.ask("ledger_record_verification", outsider.check(unit, id, "PASS")));
        changes.put("check in a batch", id -> outsider.batch(List.of(operation("record_verification",
                outsider.check(unit, id, "PASS")))));
        Function<String, Map<String, Object>> link = id -> switch (unit) {
            case ISSUE -> link(id, task);
            case SPEC -> with(link(issue, id), Map.of("kind", "issue_spec"));
            case TASK -> link(issue, id);
        };
        changes.put("link", id -> outsider.ask("ledger_link", link.apply(id)));
        changes.put("link in a batch", id -> outsider.batch(List.of(operation("link", link.apply(id)))));
        changes.put("milestone", id -> outsider.batch(List.of(operation("milestone", Map.of("project_id", SHOP, "name", MILESTONE,
                "link_items", Map.of(unit.token(), List.of(id)))))));
        changes.put("approval", id -> outsider.ask("ledger_review", with(to(unit, id, "VERIFIED"), evidence)));
        changes.put("return", id -> outsider.ask("ledger_review", with(to(unit, id, unit.working()), evidence)));
        if (unit == Unit.ISSUE) {
            changes.put("merge", id -> outsider.ask("ledger_transition", with(to(unit, issue, "MERGED"), Map.of("merged_into", id))));
            changes.put("observation", id -> outsider.ask("ledger_record_case", Map.of("issue_id", id, "observation", "Again",
                    "reason", REASON)));
        }
        return changes;
    }

    private static Map<String, Object> to(Unit unit, String id, String state) {
        return Map.of("entity", unit.token(), "id", id, "expected_version", 1, "to", state, "reason", REASON);
    }

    private static Map<String, Object> in(String project) {
        return Map.of("project_id", project, "reason", REASON);
    }

    private static void assertTellsNothing(Map<String, Function<String, Answer>> changes, String existing) {
        Ids ids = new Ids(existing, absent(existing));
        assertAll(changes.entrySet().stream().map(change -> () -> assertSameAnswer(change.getKey(), change.getValue(), ids, ABSENT)));
    }

    /** What is there and what is not get the same answer: this refusal, with nothing in it but what the caller sent. */
    private static void assertSameAnswer(String name, Function<String, Answer> call, Ids ids, String refusal) {
        Answer absent = call.apply(ids.absent());
        assertThat(absent.refusal()).as("%s of nothing: %s", name, absent.envelope()).isEqualTo(refusal);
        assertThat(call.apply(ids.existing()).envelope().toString().replace(ids.existing(), "ID")).as("%s of something hidden", name)
                .isEqualTo(absent.envelope().toString().replace(ids.absent(), "ID"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0087")
    @Test
    @DisplayName("nothing is carried into another project, and a batch that tries does none of its operations")
    void nothingIsCarriedIntoAnotherProject() {
        String task = outsider.createsNamedTask("carried-total");
        Map<String, Object> move = Map.of("id", task, "expected_version", 1, "project_id", VAULT, "reason", REASON);

        assertThat(outsider.ask("ledger_task_save", move).refusal()).isEqualTo(REFUSED);
        assertThat(outsider.batch(List.of(
                operation("save", Map.of("entity", "task", "id", task, "expected_version", 1, "fields", Map.of("title", "Mine"))),
                operation("save", Map.of("entity", "task", "fields", with(Unit.TASK.fields(), Map.of("project_id", VAULT))))))
                .refusal()).isEqualTo(REFUSED);

        assertThat(outsider.version(task)).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0088")
    @Test
    @DisplayName("a permission that the owner takes back is gone with the next call, also for work that had begun")
    void aRevokedPermissionIsGoneAtOnce() {
        Session session = ledger.session(VAULT, Permission.ALL);
        byte[] text = "The total of the cart is 90".getBytes(StandardCharsets.UTF_8);
        JsonNode upload = session.begin(text);
        Map<String, Object> done = with(Unit.TASK.fields(), Map.of("project_id", VAULT, "reason", REASON,
                "operationKey", UUID.randomUUID().toString()));
        session.does("ledger_task_save", done);

        ledger.owner().send("/grants", "/grants/revoke", List.of(new Input("author", session.author()), new Input("project", VAULT),
                new Input("scope", "task_create")));
        assertThat(session.ask("ledger_task_save", done).refusal()).as("the same call sent again").isEqualTo(REFUSED);
        session.creates(Unit.ISSUE);

        ledger.owner().send("/grants", "/grants/revoke", List.of(new Input("author", session.author())));
        assertThat(session.ask("ledger_issues", Map.of("project", VAULT)).refusal()).isEqualTo(REFUSED);
        assertThat(session.ask("artifact_chunk", Map.of("uploadId", upload.path("files").get(0).path("uploadId").asString(),
                "sequence", 0, "data", Base64.getEncoder().encodeToString(text), "chunkSha256", Session.sha256(text))).refusal())
                .as("the rest of an upload").isEqualTo(REFUSED);
        assertThat(session.does("ledger_whoami", Map.of()).path("grants")).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0090")
    @Test
    @DisplayName("a program that signs in with OAuth may do what the owner consented to and no more")
    void anOAuthSessionHasWhatWasConsentedTo() throws Exception {
        Session program = cloud.consentedTo("consented", VAULT, List.of("read", "issue_create"));

        assertThat(program.does("ledger_whoami", Map.of()).path("author").asString()).isEqualTo(program.author());
        String issue = program.creates(Unit.ISSUE);
        assertThat(program.reads(Unit.ISSUE, issue).path("id").asString()).isEqualTo(issue);

        assertThat(program.ask("ledger_issue_save", Map.of("id", issue, "expected_version", 1, "title", "Another title",
                "reason", REASON)).refusal()).isEqualTo(REFUSED);
        assertThat(program.ask("ledger_task_save", with(Unit.TASK.fields(), Map.of("project_id", VAULT, "reason", REASON))).refusal())
                .isEqualTo(REFUSED);
        assertThat(program.ask("ledger_issues", Map.of("project", SHOP)).refusal()).isEqualTo(REFUSED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0092")
    @Test
    @DisplayName("the token of the agents opens nothing of the owner, who alone gives permissions")
    void agentsDoNotReachThePagesOfTheOwner() throws Exception {
        InstalledProduct product = ledger.product();
        try (HttpClient http = HttpClient.newHttpClient(); Owner impostor = new Owner(product)) {
            HttpResponse<String> page = http.send(HttpRequest.newBuilder(product.adminAddress().resolve("/grants"))
                    .header("Accept", "text/html").header("Authorization", "Bearer " + product.agentToken()).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(page.statusCode()).isNotEqualTo(200);
            assertThat(impostor.send("/login", "/login", List.of(new Input("username", "owner"),
                    new Input("token", product.agentToken())))).contains("/login");
            assertThat(impostor.follow("/grants")).contains("/login");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0093")
    @Test
    @DisplayName("a session cannot call in the name of another one that may do more")
    void nobodyCallsInTheNameOfAnother() {
        InstalledProduct product = ledger.product();
        Map<String, Object> input = with(Unit.TASK.fields(), Map.of("project_id", VAULT, "reason", REASON,
                "operationKey", UUID.randomUUID().toString()));
        ObjectNode signed = (ObjectNode) product.signed(colleague.vendor(), colleague.id(), "ledger_task_save", input);
        ObjectNode changed = signed.deepCopy().put("title", "Something else");
        Session stranger = nobody();
        ObjectNode renamed = (ObjectNode) product.signed(stranger.vendor(), stranger.id(), "ledger_task_save", input);
        renamed.put("_hostAttestation", renamed.path("_hostAttestation").asString().replace(stranger.id(), colleague.id()));

        assertThat(product.send("ledger_task_save", input).path("ok").asBoolean()).as("an unsigned call").isFalse();
        assertThat(product.send("ledger_task_save", changed).path("ok").asBoolean()).as("a changed call").isFalse();
        assertThat(product.send("ledger_task_save", renamed).path("ok").asBoolean()).as("another name").isFalse();
        assertThat(product.send("ledger_task_save", signed).path("ok").asBoolean()).as("the call of the colleague").isTrue();
    }

    /** Permissions that end at one time: the tests look at their sessions after it, so they wait for it once and together. */
    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class AtTheEnd {

        private static final List<String> READ = List.of("read");
        private final Instant end = Instant.now().plusSeconds(15).truncatedTo(ChronoUnit.SECONDS);
        /** Its permission got its end once, and nobody touched it again. */
        private final Session untouched = ledger.session(SHOP, READ);
        /** It had its permission without an end before. */
        private final Session shortened = ledger.session(VAULT, READ);
        /** The owner set another end after that. */
        private final Session extended = ledger.session(SHOP, READ);
        /** The owner consented to its sign-in once more, to more than before. */
        private final Session consentedAgain;

        AtTheEnd() throws IOException, InterruptedException {
            consentedAgain = cloud.consentedTo("again", VAULT, READ);
            for (Session session : List.of(untouched, shortened, extended, consentedAgain)) {
                ledger.edit(session, VAULT, READ, end.toString());
            }
            ledger.edit(extended, VAULT, READ, end.plus(Duration.ofHours(1)).toString());
            cloud.consentedTo("again", VAULT, List.of("read", "issue_create"));
            workUntilTheEnd(untouched, shortened, consentedAgain);
        }

        @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0089")
        @Test
        @DisplayName("a permission ends at its time, as the owner last set it")
        void aPermissionEndsAtItsTime() {
            assertThat(reads(untouched).refusal()).isEqualTo(REFUSED);
            assertThat(reads(shortened).refusal()).isEqualTo(REFUSED);
            reads(extended).data();
        }

        @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0091")
        @Test
        @DisplayName("a second consent adds what is new and does not prolong what the session had")
        void aSecondConsentProlongsNothing() {
            assertThat(reads(consentedAgain).refusal()).isEqualTo(REFUSED);
            consentedAgain.creates(Unit.ISSUE);
        }

        /**
         * Reads as each session now and shortly before the end, where an answer that comes before it has to be
         * given, and waits for it.
         */
        private void workUntilTheEnd(Session... sessions) throws InterruptedException {
            for (Instant look : List.of(Instant.now(), end.minusSeconds(5))) {
                passes(look);
                for (Session session : sessions) {
                    Answer answer = reads(session);
                    if (Instant.now().isBefore(end)) {
                        answer.data();
                    }
                }
            }
            passes(end);
        }

        private static Answer reads(Session session) {
            return session.ask("ledger_issues", Map.of("project", VAULT));
        }

        private static void passes(Instant time) throws InterruptedException {
            Waits.untilOrFail("the time " + time, Duration.ofMinutes(1), () -> !Instant.now().isBefore(time));
        }
    }

    /** Prepares work in the vault that the permission is for; it is done by a session with evidence of its own. */
    private BiFunction<Session, String, Answer> workOf(Permission permission) {
        Map<String, Object> created = Map.of("project_id", VAULT, "reason", REASON);
        Map<String, Object> edited = Map.of("expected_version", 1, "reason", REASON, "title", "The total subtracts every discount");
        return switch (permission) {
            case READ -> call("ledger_issues", Map.of("project", VAULT));
            case ISSUE_CREATE -> call(Unit.ISSUE.saveTool(), with(Unit.ISSUE.fields(), created));
            case SPEC_CREATE -> call(Unit.SPEC.saveTool(), with(Unit.SPEC.fields(), created));
            case TASK_CREATE -> call(Unit.TASK.saveTool(), with(Unit.TASK.fields(), created));
            case ISSUE_UPDATE -> call(Unit.ISSUE.saveTool(), with(edited, Map.of("id", colleague.creates(Unit.ISSUE))));
            case SPEC_UPDATE -> call(Unit.SPEC.saveTool(), with(edited, Map.of("id", colleague.creates(Unit.SPEC))));
            case TASK_UPDATE -> call(Unit.TASK.saveTool(), with(edited, Map.of("id", colleague.creates(Unit.TASK))));
            case CRITERION_CREATE -> call("ledger_criterion_save", with(created, criterion("created")));
            case CRITERION_UPDATE -> {
                colleague.does("ledger_criterion_save", with(created, criterion("edited")));
                yield call("ledger_criterion_save", Map.of("id", "edited", "expected_version", 1, "criterion_text", "Every total",
                        "reason", REASON));
            }
            case DELIVERABLE_CREATE -> {
                Map<String, Object> handedIn = with(colleague.deliverable(Unit.TASK, colleague.creates(Unit.TASK)),
                        Map.of("mark_done", false));
                yield (session, evidence) -> session.ask("ledger_record_deliverable",
                        with(handedIn, Map.of("attachment_id", evidence)));
            }
            case DELIVERABLE_UPDATE -> {
                Map<String, Object> handedIn = with(colleague.deliverable(Unit.TASK, colleague.creates(Unit.TASK)),
                        Map.of("mark_done", false));
                colleague.does("ledger_record_deliverable", with(handedIn,
                        Map.of("attachment_id", colleague.evidence())));
                yield call("ledger_record_deliverable", with(handedIn, Map.of("check_ref", "build-12", "check_result", "passed",
                        "expected_version", colleague.version(String.valueOf(handedIn.get("target_id"))))));
            }
            case VERIFICATION_RECORD -> call("ledger_record_verification",
                    colleague.check(Unit.TASK, colleague.creates(Unit.TASK), "PASS"));
            case MILESTONE_CREATE -> batch(operation("milestone", Map.of("project_id", VAULT, "name", "Summer", "create", true)));
            case MILESTONE_UPDATE -> batch(operation("milestone", Map.of("project_id", VAULT, "name", MILESTONE,
                    "description", "The totals", "expected_version", colleague.milestoneVersion(MILESTONE))));
            case ADR_CREATE -> call("ledger_adr_save", with(created, decision()));
            case ADR_UPDATE -> call("ledger_adr_save", with(edited, Map.of("id",
                    colleague.does("ledger_adr_save", with(created, decision())).path("id").asString())));
            case VERIFY -> {
                String spec = colleague.creates(Unit.SPEC);
                colleague.finishes(Unit.SPEC, spec);
                Map<String, Object> approval = colleague.transition(Unit.SPEC, spec, "VERIFIED");
                yield (session, evidence) -> session.ask("ledger_review", with(approval, Map.of("attachment_id", evidence)));
            }
            case TEST_SYNC -> call("ledger_test_case_save", with(created, testCase()));
            case TEST_UPLOAD -> call("ledger_test_results", with(created, Map.of("milestone", MILESTONE, "run_key", "run-1",
                    "results", List.of(Map.of("case_id", newCase(colleague), "outcome", "PASS")))));
            case TEST_SCOPE -> {
                String task = colleague.does(Unit.TASK.saveTool(), with(with(Unit.TASK.fields(), created),
                        Map.of("milestone", MILESTONE))).path("id").asString();
                yield batch(operation("test_scope", Map.of("project_id", VAULT, "entity", "task", "id", task, "action", "add",
                        "kind", "CASE", "pattern", newCase(colleague))));
            }
            case RULE_PROPOSE -> call("ledger_rule_propose", with(created, rule()));
            case RULE_PUBLISH -> {
                String proposal = colleague.does("ledger_rule_propose", with(created, rule())).path("proposal_id").asString();
                long version = colleague.does("ledger_rule_drafts", Map.of("project_id", VAULT)).path("pending_proposals")
                        .valueStream().filter(pending -> pending.path("proposal_id").asString().equals(proposal)).findFirst()
                        .orElseThrow().path("version").asLong();
                yield call("ledger_rule_decide", with(created, Map.of("proposal_id", proposal, "decision", "ACCEPT",
                        "expected_version", version)));
            }
        };
    }

    private static BiFunction<Session, String, Answer> call(String tool, Map<String, ?> input) {
        return (session, _) -> session.ask(tool, input);
    }

    private static BiFunction<Session, String, Answer> batch(Map<String, Object> operation) {
        return (session, _) -> session.batch(List.of(operation));
    }

    private static Map<String, Object> criterion(String id) {
        return Map.of("id", id, "code", id, "milestone", MILESTONE, "criterion_text", "The total subtracts the discount");
    }

    private static Map<String, Object> decision() {
        return Map.of("title", "Round the total once", "context", "Two discounts", "decision", "Round at the end",
                "alternatives", "Round each", "consequences", "One cent less");
    }

    private static Map<String, Object> testCase() {
        return Map.of("kind", "UNIT", "title", "The total subtracts the discount", "purpose", "A discounted cart costs less",
                "milestones", List.of(MILESTONE));
    }

    private static Map<String, Object> rule() {
        return Map.of("set_code", "VAULT", "action", "ADD", "phases", List.of("BEFORE_COMPLETE"), "kind", "PROCESS",
                "title", "Look at the cart", "body", "Open the cart before you report", "level", "MUST", "role", "ALL");
    }

    private static String newCase(Session colleague) {
        return colleague.does("ledger_test_case_save", with(testCase(), Map.of("project_id", VAULT, "reason", REASON)))
                .path("id").asString();
    }

    /** One way to ask for a single thing: a tool and the argument that takes its ID, beside the arguments that do not change. */
    private record Look(String tool, String argument, Map<String, ?> more, Ids ids) {

        Map<String, Object> input(String id) {
            return with(more, Map.of(argument, argument.equals("ids") ? List.of(id) : id));
        }
    }

    /** An ID that is there and one of the same form that is not. */
    private record Ids(String existing, String absent) {
    }

    /** One record of each kind in the vault, and all the ways to ask for one of them. */
    private List<Look> secrets() {
        Map<String, Object> created = Map.of("project_id", VAULT, "reason", REASON);
        List<Look> looks = new ArrayList<>();
        for (Unit unit : Unit.values()) {
            String record = colleague.creates(unit);
            colleague.checks(unit, record, "PASS");
            look(looks, "ledger_" + unit.token(), "id", Map.of(), record);
            look(looks, "ledger_get", "ids", Map.of(), record);
            look(looks, "ledger_get", "ids", Map.of("include_details", true), record);
            look(looks, "ledger_history", "entity_id", Map.of(), record);
            look(looks, "ledger_verifications", "target_id", Map.of("target_kind", unit.token()), record);
        }
        String task = colleague.creates(Unit.TASK);
        String evidence = colleague.evidence();
        colleague.delivers(Unit.TASK, task, Map.of("attachment_id", evidence, "mark_done", false)).data();
        look(looks, "artifact_status", "attachmentId", Map.of(), evidence);
        look(looks, "artifact_read", "attachmentId", Map.of("seq", 0), evidence);
        String check = colleague.does("ledger_record_verification", colleague.check(Unit.TASK, task, "PASS")).path("id").asString();
        look(looks, "ledger_verification", "id", Map.of(), check);
        String criterion = "criterion-" + UUID.randomUUID();
        colleague.does("ledger_criterion_save", with(created, criterion(criterion)));
        look(looks, "ledger_criterion", "id", Map.of(), criterion);
        look(looks, "ledger_adr", "id", Map.of(),
                colleague.does("ledger_adr_save", with(created, decision())).path("id").asString());
        for (String tool : List.of("ledger_issues", "ledger_specs", "ledger_tasks", "ledger_criteria", "ledger_adrs",
                "ledger_verifications", "ledger_history", "ledger_stats", "ledger_attention", "ledger_rules", "ledger_tests")) {
            looks.add(new Look(tool, "project", Map.of(), new Ids(VAULT, "nowhere")));
        }
        looks.add(new Look("ledger_search", "project", Map.of("keywords", List.of("discount")), new Ids(VAULT, "nowhere")));
        return looks;
    }

    private static void look(List<Look> looks, String tool, String argument, Map<String, ?> more, String existing) {
        looks.add(new Look(tool, argument, more, new Ids(existing, absent(existing))));
    }

    /** An ID of the same form that nothing has. */
    private static String absent(String existing) {
        return existing.matches("\\d+") ? "999999999" : existing.startsWith("VAULT-") ? existing.replaceAll("\\d+$", "9999")
                : existing.contains("criterion-") ? "criterion-" + UUID.randomUUID() : UUID.randomUUID().toString();
    }

    /** A session that the owner allowed nothing. */
    private Session nobody() {
        return new Session(ledger.product(), "claude", UUID.randomUUID().toString(), VAULT);
    }
}
