// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.mcp.support.KeyRing.signed;

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.security.KeyPair;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.HostKeyService;
import org.veridger.attestation.PublicKeys;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.KeyRing;
import org.veridger.mcp.support.Ledger;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.Seed;
import org.veridger.mcp.support.SharedSeed;
import org.veridger.mcp.support.WriteCase;
import org.veridger.testing.TestOwners;

/**
 * MCW-030 to MCW-039: the server verifies {@code _hostAttestation} as the token that the client hook signs with the host
 * key of the PC (registered by the owner): the form of the text, the host key, the binding to the tool, the operation key and
 * the arguments of the call, the time window, and, after all of these, the {@code session_grant} of the author. That every
 * tool asks for it is checked in {@link EveryToolTest}. Nothing is written for a refused call (the calls of a test that are
 * all refused go to the {@link SharedSeed}, which must be unchanged after it).
 */
@VeridgerKind("INT")
@McpServerTest
@Execution(ExecutionMode.CONCURRENT)
class AttestationWireTest {

    /** The write tools whose case names what it writes to by the id of a record, and not by the project. */
    private static final Set<String> NAMES_A_RECORD = Set.of("ledger_transition", "ledger_record_deliverable",
            "ledger_record_case", "ledger_link", "ledger_correct", "ledger_review", "ledger_review_correct");

    private static final String ATTESTATION = "_hostAttestation";

    private static Args argsOf(McpSession session, WriteCase write, Seed seed, String operationKey) {
        Args call = write.call(session, seed);
        if (write.hasOperationKey()) {
            call = call.with("operationKey", operationKey);
        }
        return call;
    }

    private static Args callOf(McpSession session, WriteCase write, Seed seed, String operationKey,
            @Nullable String attestation) {
        Args base = argsOf(session, write, seed, operationKey);
        return attestation == null ? base.without(ATTESTATION) : base.with(ATTESTATION, attestation);
    }

    private static String operationKeyFor(WriteCase write) {
        return write.hasOperationKey() ? UUID.randomUUID().toString() : "";
    }

    private static ToolError refused(McpSession session, WriteCase write, Args call, String code, String... mustNotShow) {
        return session.refusedUnsigned(write.tool(), call, code, mustNotShow);
    }

    private static Args issueCall(Scenario scenario, String author, String operationKey) {
        return Args.of().with("project_id", scenario.projectId()).with("title", "captured").with("category", "ARC")
                .with("severity", "P2").with("symptom", "symptom of captured").with("root_cause", "cause of captured")
                .with("reason", Scenario.REASON).with("operationKey", operationKey).with(ATTESTATION, author);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0767")
    @ParameterizedTest(name = "{0}")
    @MethodSource("org.veridger.mcp.support.WriteCase#keyed")
    @DisplayName("MCW-032: a signed but ungranted author is refused by every keyed write tool and writes nothing: SESSION_NOT_GRANTED where the call names the project, NOT_FOUND where it names a record by its id")
    void ungrantedAuthorIsRefused(WriteCase write, McpSession session, SharedSeed shared) {
        Args call = callOf(session, write, shared.data(), operationKeyFor(write), Scenario.NOGRANT);

        CallToolResult result = session.call(write.tool(), call);

        assertThat(result.isError()).isTrue();
        assertThat(session.error(result).code())
                .isEqualTo(NAMES_A_RECORD.contains(write.tool()) ? "NOT_FOUND" : "SESSION_NOT_GRANTED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0763")
    @Test
    @DisplayName("MCW-033: a token of a key that is not registered, of a made-up key pair under a registered key id, and of a key that was revoked is ATTESTATION_SIGNATURE_INVALID with one answer; nothing is written")
    void unregisteredMadeUpAndRevokedKeys(McpSession session, Scenario scenario, @Autowired KeyRing keys,
            @Autowired HostKeyService hostKeys) {
        String author = scenario.actorWith("hk", "issue");
        keys.enroll();
        Instant now = keys.clock().instant();
        String operationKey = UUID.randomUUID().toString();
        Args plain = issueCall(scenario, author, operationKey);

        KeyPair stranger = KeyRing.newPair();
        Args unknown = signed(plain, stranger, PublicKeys.fingerprint(stranger.getPublic()), "ledger_issue_save",
                operationKey, now);
        Args madeUp = signed(plain, stranger, keys.keyId(), "ledger_issue_save", operationKey, now);

        KeyPair revokedPair = KeyRing.newPair();
        String revokedId = PublicKeys.fingerprint(revokedPair.getPublic());
        String label = "wire-" + revokedId.substring(0, 10);
        hostKeys.register(new HostKeyService.RegisterCommand(label, PublicKeys.encode(revokedPair.getPublic()), null),
                TestOwners.OWNER);
        // the key works while it is live (the claim's operation key must be the one of the call, so sign it properly)
        String liveKey = UUID.randomUUID().toString();
        Args live = signed(plain.with("operationKey", liveKey), revokedPair, revokedId, "ledger_issue_save", liveKey, now);
        CallToolResult accepted = session.callUnsigned("ledger_issue_save", live);
        assertThat(accepted.isError()).as("a live registered key signs: %s", accepted.content()).isFalse();
        hostKeys.revoke(label, TestOwners.OWNER);
        String revokedKey = UUID.randomUUID().toString();
        Args revoked = signed(plain.with("operationKey", revokedKey), revokedPair, revokedId, "ledger_issue_save",
                revokedKey, now);
        int before = Ledger.history(session, scenario.projectId()).size();

        ToolError one = session.refusedUnsigned("ledger_issue_save", unknown, "ATTESTATION_SIGNATURE_INVALID");
        ToolError two = session.refusedUnsigned("ledger_issue_save", madeUp, "ATTESTATION_SIGNATURE_INVALID");
        ToolError three = session.refusedUnsigned("ledger_issue_save", revoked, "ATTESTATION_SIGNATURE_INVALID");

        assertThat(two.message()).isEqualTo(one.message());
        assertThat(three.message()).isEqualTo(one.message());
        assertThat(two.details()).isEqualTo(one.details());
        assertThat(three.details()).isEqualTo(one.details());
        assertThat(Ledger.history(session, scenario.projectId())).hasSize(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0764")
    @Test
    @DisplayName("MCW-034: a token signed for another tool, operationKey or arguments is ATTESTATION_BINDING_MISMATCH with details.field; the token of one batch cannot be used for other operations")
    void bindingMismatch(McpSession session, Scenario scenario, @Autowired KeyRing keys) {
        String author = scenario.actorWith("hk", "issue");
        keys.enroll();
        Instant now = keys.clock().instant();
        String operationKey = UUID.randomUUID().toString();
        Args plain = issueCall(scenario, author, operationKey);
        KeyPair host = keys.host();
        int before = Ledger.history(session, scenario.projectId()).size();

        Args otherTool = signed(plain, host, keys.keyId(), "ledger_spec_save", operationKey, now);
        assertThat(session.refusedUnsigned("ledger_issue_save", otherTool, "ATTESTATION_BINDING_MISMATCH").details())
                .containsEntry("field", List.of("tool"));

        Args otherKey = signed(plain, host, keys.keyId(), "ledger_issue_save", "some-other-key", now);
        assertThat(session.refusedUnsigned("ledger_issue_save", otherKey, "ATTESTATION_BINDING_MISMATCH").details())
                .containsEntry("field", List.of("operationKey"));

        // signed for these arguments, sent with a changed title
        Args changed = signed(plain, host, keys.keyId(), "ledger_issue_save", operationKey, now).with("title", "changed");
        assertThat(session.refusedUnsigned("ledger_issue_save", changed, "ATTESTATION_BINDING_MISMATCH").details())
                .containsEntry("field", List.of("arguments"));

        // a token that was signed for a batch of one operation list is refused for another operation list
        Calls.Batch first = Calls.Batch.of(author,
                Calls.Op.save("issue", Calls.Fields.issue(scenario.projectId(), "one")));
        Args batch = Args.from(session.mapper(), first);
        Args signedBatch = signed(batch, host, keys.keyId(), "ledger_batch",
                Objects.requireNonNull(first.operationKey()), now);
        Calls.Batch second = Calls.Batch.of(author,
                Calls.Op.save("issue", Calls.Fields.issue(scenario.projectId(), "two")));
        Args otherOps = signedBatch.with("ops", Args.from(session.mapper(), second).values().get("ops"));
        assertThat(session.refusedUnsigned("ledger_batch", otherOps, "ATTESTATION_BINDING_MISMATCH").details())
                .containsEntry("field", List.of("arguments"));

        assertThat(Ledger.history(session, scenario.projectId())).hasSize(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0768")
    @Test
    @DisplayName("MCW-035: a token issued more than the 5 minute window before or after the server time is ATTESTATION_TIME_WINDOW; a token inside the window is accepted")
    void timeWindow(McpSession session, Scenario scenario, @Autowired KeyRing keys) {
        String author = scenario.actorWith("hk", "issue");
        keys.enroll();
        Instant now = keys.clock().instant();
        int before = Ledger.history(session, scenario.projectId()).size();
        for (Instant issued : List.of(now.minus(Duration.ofMinutes(6)), now.plus(Duration.ofMinutes(6)))) {
            String operationKey = UUID.randomUUID().toString();
            Args call = signed(issueCall(scenario, author, operationKey), keys.host(), keys.keyId(), "ledger_issue_save",
                    operationKey, issued);
            ToolError error = session.refusedUnsigned("ledger_issue_save", call, "ATTESTATION_TIME_WINDOW");
            assertThat(error.details()).containsEntry("window_seconds", List.of("300"));
        }
        assertThat(Ledger.history(session, scenario.projectId())).hasSize(before);
        String operationKey = UUID.randomUUID().toString();
        Args inside = signed(issueCall(scenario, author, operationKey), keys.host(), keys.keyId(), "ledger_issue_save",
                operationKey, now.minus(Duration.ofMinutes(4)));
        assertThat(session.callUnsigned("ledger_issue_save", inside).isError()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0759")
    @Test
    @DisplayName("MCC-028: no tool registers, revokes or lists keys, tokens or grants: the owner does that with the owner commands of the CLI only")
    void noKeyOrGrantTool(McpSession session) {
        assertThat(session.tools()).extracting(io.modelcontextprotocol.spec.McpSchema.Tool::name)
                .noneMatch(name -> name.contains("key") || name.contains("grant") || name.contains("register")
                        || name.contains("revoke") || name.contains("attest") || name.contains("token"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0758")
    @Test
    @DisplayName("MCW-039: the retired pgla1.* token format and any other malformed token are ATTESTATION_MALFORMED, the older ala3.* and ala4.* formats are CLIENT_VERSION_UNSUPPORTED (a hook before 15.0.0, CMP-08), other malformed values are AUTHOR_ID_FORMAT, and none is echoed")
    void malformedValuesAreRefused(McpSession session, SharedSeed shared) {
        Seed seed = shared.data();
        WriteCase save = WriteCase.all().getFirst();
        for (String text : List.of("pgla1.", "pgla1.a.b.c.1.AAAA", "ala5.a.b.c.d.e.f.g.h", "ALA5.x")) {
            refused(session, save, callOf(session, save, seed, UUID.randomUUID().toString(), text),
                    "ATTESTATION_MALFORMED", text);
        }
        for (String text : List.of("ala3.", "ala3.a.b.c.d.e", "ala3." + "A".repeat(200), "ala4.a.b.c.d.e.f.g")) {
            ToolError error = refused(session, save, callOf(session, save, seed, UUID.randomUUID().toString(), text),
                    "CLIENT_VERSION_UNSUPPORTED", text);
            assertThat(error.message()).contains("<15.0.0");
        }
        for (String text : List.of("claude", "no-colon", "Claude:abc", "claude:a b")) {
            refused(session, save, callOf(session, save, seed, UUID.randomUUID().toString(), text),
                    "AUTHOR_ID_FORMAT", text);
        }
    }
}
