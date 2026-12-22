// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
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
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.Ledger;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.testing.TestOwners;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * MCW-040, MCW-046: end-to-end round trips with the built hook jar. The hook prints the host key of the test PC for the
 * server, the owner registers it (the service that the owner command {@code host-key-register} calls) and grants the
 * session, the hook jar signs {@code _hostAttestation} with the host key (and denies any model-supplied
 * {@code _hostAttestation}), and the MCP Java SDK client sends exactly what the hook returned.
 */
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
