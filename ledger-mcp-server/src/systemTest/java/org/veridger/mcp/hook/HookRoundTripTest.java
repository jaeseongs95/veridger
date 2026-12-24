// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.application.admin.HostKeyService;
import org.veridger.attestation.AttestationClaims;
import org.veridger.attestation.AttestationToken;
import org.veridger.attestation.KeyBlock;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.Ledger;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.testing.TestOwners;
import org.springframework.beans.factory.annotation.Autowired;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * MCW-040, MCW-046: end-to-end round trips with the built hook jar. The hook prints the host key of the test PC for the
 * server. The owner registers it (the service that the owner command {@code host-key-register} calls) and grants the
 * session. The hook jar signs {@code _hostAttestation} with the host key and denies any {@code _hostAttestation} that the
 * model supplies. The MCP Java SDK client sends exactly what the hook returned.
 */
@VeridgerKind("E2E")
@McpServerTest
class HookRoundTripTest {

    private static final String SERVER = "ledger";
    private static final TypeReference<LinkedHashMap<String, Object>> OBJECT = new TypeReference<>() {
    };

    private @Nullable Path residentWork;
    private @Nullable Path residentKeys;

    @AfterEach
    void endTheResidentProgram() throws IOException {
        if (residentWork != null && residentKeys != null) {
            HookProcess.stop(residentWork, residentKeys);
        }
    }

    private static Args hooked(JsonMapper mapper, Path work, Path keys, String tool, String hostId, Object input)
            throws IOException {
        String event = mapper.writeValueAsString(Map.of("tool_name", "mcp__" + SERVER + "__" + tool, "tool_input", input,
                "session_id", hostId));
        HookProcess.Result run = HookProcess.run(work, keys, event, "claude");
        assertThat(run.exit()).as(run.err()).isZero();
        assertThat(run.err()).isEmpty();
        JsonNode updated = mapper.readTree(run.out()).path("hookSpecificOutput").path("updatedInput");
        assertThat(updated.isObject()).as("the hook answered %s", run.out()).isTrue();
        return new Args(mapper.convertValue(updated, OBJECT));
    }

    /** What the owner reads from the output of the hook command host-key: the block of the host key of this PC. */
    private static KeyBlock printed(Path work, Path keys) throws IOException {
        HookProcess.Result printed = HookProcess.run(work, keys, "", "host-key", SERVER);
        assertThat(printed.exit()).as(printed.err()).isZero();
        assertThat(printed.err()).isEmpty();
        return KeyBlock.parse(printed.out());
    }

    private static void register(HostKeyService hostKeys, KeyBlock block, String label) {
        hostKeys.register(new HostKeyService.RegisterCommand(label, block.publicKey(), null), TestOwners.OWNER);
    }

    /** The arguments of a call of an Antigravity subagent as the host sends them after it merged the answer of the hook. */
    private static Args hookedSubagent(JsonMapper mapper, Path work, Path keys, String tool, String conversation, String root,
            Object input) throws IOException {
        String event = mapper.writeValueAsString(Map.of(
                "toolCall", Map.of("name", "mcp:" + SERVER + ":" + tool, "args", input),
                "conversationId", conversation, "rootConversationId", root));
        HookProcess.Result run = HookProcess.run(work, keys, event, "antigravity");
        assertThat(run.exit()).as(run.err()).isZero();
        JsonNode answer = mapper.readTree(run.out());
        assertThat(answer.path("decision").asString()).as("the hook answered %s", run.out()).isEqualTo("allow");
        return Args.from(mapper, input)
                .with("_hostAttestation", answer.path("overwrite").path("_hostAttestation").asString());
    }

    private static void assertNotGranted(McpSession session, String tool, Args call, String author) {
        ToolError error = session.failed(tool, call);
        assertThat(error.code()).as(tool).isEqualTo("SESSION_NOT_GRANTED");
        assertThat(error.details()).as(tool).containsEntry("author", List.of(author));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0040")
    @Test
    @DisplayName("a subagent of Antigravity has the grants of its root conversation and no others: it reads, writes and reviews where the root may, and the ledger names the root as the author")
    void subagentHasTheGrantsOfItsRoot(McpSession session, Scenario scenario, @Autowired JsonMapper mapper,
            @Autowired HostKeyService hostKeys, @TempDir Path work) throws IOException {
        Path keys = work.resolve("keys");
        residentWork = work;
        residentKeys = keys;
        HookProcess.start(work, keys);
        KeyBlock block = printed(work, keys);
        register(hostKeys, block, "sa-" + block.fingerprint().substring(0, 12));
        String root = "root" + UUID.randomUUID().toString().substring(0, 8);
        String child = "child" + UUID.randomUUID().toString().substring(0, 8);
        String project = scenario.projectId();
        String otherProject = scenario.anotherProject().projectId();
        WriteOutputs.Saved issue = session.ok("ledger_issue_save",
                Calls.IssueSave.create(project, "seen by a subagent", Scenario.AUTHOR), WriteOutputs.Saved.class);
        Map<String, Object> list = Map.of("project", project);

        // the root may write and review but not read: neither may the subagent
        scenario.grant("gemini:" + root, "issue", "verify");
        assertNotGranted(session, "ledger_issues",
                hookedSubagent(mapper, work, keys, "ledger_issues", child, root, list), "gemini:" + root);

        // the root may read this project: so may the subagent, and only this one
        scenario.grant("gemini:" + root, "issue", "verify", "read");
        ReadOutputs.Items<ReadOutputs.IssueRow> issues = session.readItems(session.call("ledger_issues",
                hookedSubagent(mapper, work, keys, "ledger_issues", child, root, list)), ReadOutputs.IssueRow.class);
        assertThat(issues.items()).extracting(ReadOutputs.IssueRow::id).contains(issue.id());
        assertNotGranted(session, "ledger_issues", hookedSubagent(mapper, work, keys, "ledger_issues", child, root,
                Map.of("project", otherProject)), "gemini:" + root);

        // it writes and reviews with the grants of the root too, and the root is the author of what it wrote
        WriteOutputs.Saved written = session.ok("ledger_issue_save", hookedSubagent(mapper, work, keys, "ledger_issue_save",
                child, root, Calls.IssueSave.create(project, "written by a subagent", null)), WriteOutputs.Saved.class);
        assertThat(Ledger.history(session, project)).filteredOn(entry -> written.id().equals(entry.entityId()))
                .extracting(ReadOutputs.History::authorId).containsOnly("gemini:" + root);
        assertThat(session.failed("ledger_review", hookedSubagent(mapper, work, keys, "ledger_review", child, root,
                Calls.Review.of("issue", issue.id(), issue.version(), "VERIFIED", null))).code())
                .as("the grant is there, so the state of the issue is what refuses the verdict").isEqualTo("TRANSITION_INVALID");
        assertNotGranted(session, "ledger_issue_save", hookedSubagent(mapper, work, keys, "ledger_issue_save", child, root,
                Calls.IssueSave.create(otherProject, "written elsewhere", null)), "gemini:" + root);
        WriteOutputs.Whoami who = session.ok("ledger_whoami",
                hookedSubagent(mapper, work, keys, "ledger_whoami", child, root, Map.of()), WriteOutputs.Whoami.class);
        assertThat(who.author()).isEqualTo("gemini:" + root);
        assertThat(who.grants()).isNotEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0041")
    @Test
    @DisplayName("MCW-040: host-key printed -> owner registers it and grants the session -> hook signs the call -> MCP write & whoami succeed; forged _hostAttestation is denied by the hook")
    void roundTrip(McpSession session, Scenario scenario, @Autowired JsonMapper mapper, @Autowired HostKeyService hostKeys,
            @TempDir Path work) throws IOException {
        Path keys = work.resolve("keys");
        residentWork = work;
        residentKeys = keys;
        HookProcess.start(work, keys);
        String hostId = "rt" + UUID.randomUUID().toString().substring(0, 8);
        String author = "claude:" + hostId;

        // 1. the hook prints the host key of this PC for the server; the owner registers it and grants the session
        KeyBlock block = printed(work, keys);
        assertThat(block.server()).isEqualTo(SERVER);
        register(hostKeys, block, "rt-" + block.fingerprint().substring(0, 12));
        scenario.grant(author, "issue");

        // 2. model write call signed by the real hook jar
        Calls.IssueSave call = Calls.IssueSave.create(scenario.projectId(), "round trip", null);
        Args stamped = hooked(mapper, work, keys, "ledger_issue_save", hostId, call);
        assertThat(stamped.values()).containsKeys("_hostAttestation", "operationKey");
        assertThat(stamped.values().get("operationKey")).isEqualTo(call.operationKey());
        assertThat(stamped.without("_hostAttestation").values())
                .isEqualTo(Args.from(mapper, call).values());
        AttestationClaims claims = AttestationToken.parse((String) stamped.values().get("_hostAttestation")).claims();
        assertThat(claims.author()).isEqualTo(author);
        assertThat(claims.tool()).isEqualTo("ledger_issue_save");
        assertThat(claims.operationKey()).isEqualTo(call.operationKey());
        assertThat(claims.keyId()).isEqualTo(block.fingerprint());

        WriteOutputs.Saved saved = session.ok("ledger_issue_save", stamped, WriteOutputs.Saved.class);
        assertThat(saved.author()).isEqualTo(author);
        assertThat(saved.version()).isEqualTo(1);
        assertThat(Ledger.history(session, scenario.projectId())).hasSize(1);

        // 3. whoami signed by the hook jar
        Args whoami = hooked(mapper, work, keys, "ledger_whoami", hostId, Map.of());
        assertThat(whoami.values()).containsOnlyKeys("_hostAttestation");
        WriteOutputs.Whoami who = session.ok("ledger_whoami", whoami, WriteOutputs.Whoami.class);
        assertThat(who.author()).isEqualTo(author);
        assertThat(who.grants()).hasSize(1);

        // 4. the same signed call again is the stored answer; the signature does not cover another payload, and the same
        // operation key with another payload (signed by the hook) is OPERATION_CONFLICT
        assertThat(session.ok("ledger_issue_save", stamped, WriteOutputs.Saved.class)).isEqualTo(saved);
        assertThat(session.failed("ledger_issue_save", stamped.with("title", "other content")).code())
                .isEqualTo("ATTESTATION_BINDING_MISMATCH");
        Args other = hooked(mapper, work, keys, "ledger_issue_save", hostId,
                Calls.IssueSave.create(scenario.projectId(), "other content", null)
                        .withOperationKey(Objects.requireNonNull(call.operationKey())));
        assertThat(session.failed("ledger_issue_save", other).code()).isEqualTo("OPERATION_CONFLICT");

        // 5. anti-spoofing: a model-supplied _hostAttestation is denied by the hook before reaching the server
        String forgedEvent = mapper.writeValueAsString(Map.of(
                "tool_name", "mcp__ledger__ledger_issue_save",
                "tool_input", Map.of("_hostAttestation", "claude:other-session"),
                "session_id", hostId));
        HookProcess.Result denied = HookProcess.run(work, keys, forgedEvent, "claude");
        assertThat(denied.exit()).isZero();
        assertThat(mapper.readTree(denied.out()).path("hookSpecificOutput").path("permissionDecision").asString())
                .isEqualTo("deny");
        assertThat(Ledger.history(session, scenario.projectId())).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0042")
    @Test
    @DisplayName("MCW-046: the hook of a PC whose host key is not registered is ATTESTATION_SIGNATURE_INVALID, the same PC is accepted once the owner registers its key and refused again after it is revoked; the grants stay")
    void registrationAndRevocation(McpSession session, Scenario scenario, @Autowired JsonMapper mapper,
            @Autowired HostKeyService hostKeys, @TempDir Path work) throws IOException {
        Path keys = work.resolve("keys");
        residentWork = work;
        residentKeys = keys;
        HookProcess.start(work, keys);
        String hostId = "rg" + UUID.randomUUID().toString().substring(0, 8);
        String author = "claude:" + hostId;
        scenario.grant(author, "issue");
        int before = Ledger.history(session, scenario.projectId()).size();

        // not registered: the hook signs, the server cannot verify
        Args unregistered = hooked(mapper, work, keys, "ledger_issue_save", hostId,
                Calls.IssueSave.create(scenario.projectId(), "not registered", null));
        assertThat(session.failed("ledger_issue_save", unregistered).code()).isEqualTo("ATTESTATION_SIGNATURE_INVALID");
        assertThat(Ledger.history(session, scenario.projectId())).hasSize(before);

        // registered: the same PC writes (a new call is signed with the same key)
        KeyBlock block = printed(work, keys);
        String label = "rg-" + block.fingerprint().substring(0, 12);
        register(hostKeys, block, label);
        Args registered = hooked(mapper, work, keys, "ledger_issue_save", hostId,
                Calls.IssueSave.create(scenario.projectId(), "registered", null));
        assertThat(session.ok("ledger_issue_save", registered, WriteOutputs.Saved.class).author()).isEqualTo(author);

        // revoked: refused again with the same answer as for a key that was never registered
        hostKeys.revoke(label, TestOwners.OWNER);
        Args revoked = hooked(mapper, work, keys, "ledger_issue_save", hostId,
                Calls.IssueSave.create(scenario.projectId(), "revoked", null));
        assertThat(session.failed("ledger_issue_save", revoked).code()).isEqualTo("ATTESTATION_SIGNATURE_INVALID");
        assertThat(Ledger.history(session, scenario.projectId())).hasSize(before + 1);
    }
}
