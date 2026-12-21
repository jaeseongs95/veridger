// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.security.KeyPair;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.veridger.application.admin.HostKeyService;
import org.veridger.attestation.ArgumentsDigest;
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
import org.veridger.mcp.support.WriteCase;
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.testing.TestOwners;

/**
 * MCW-030 .. MCW-039: the server verifies {@code _hostAttestation} as the token that the client hook signs with the host
 * key of the PC (registered by the owner): the form of the text, the host key, the binding to the tool, the operation key and
 * the arguments of the call, the time window, and after all of that the {@code session_grant} of the author. A plain
 * {@code <vendor>:<session_id>} is refused on every tool, and nothing is written for a refused call.
 */
@McpServerTest
class AttestationWireTest {

    private static final String WHOAMI = "ledger_whoami";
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
        return refused(session, write.tool(), call, code, mustNotShow);
    }

    private static ToolError refused(McpSession session, String tool, Args call, String code, String... mustNotShow) {
        CallToolResult result = session.callUnsigned(tool, call);
        assertThat(result.isError()).as("%s must be refused with %s", tool, code).isTrue();
        ToolError error = session.error(result);
        assertThat(error.code()).isEqualTo(code);
        for (String secret : mustNotShow) {
            assertThat(error.message()).doesNotContain(secret);
            assertThat(error.details().toString()).doesNotContain(secret);
        }
        return error;
    }

    /**
     * The call as a hook of {@code signer} would send it: {@code plain} carries the author as its {@code _hostAttestation},
     * and the token that replaces it is signed for {@code tool}, {@code operationKey} and the digest of the arguments.
     */
    private static Args signed(Args plain, KeyPair signer, String keyId, String tool, String operationKey, Instant issuedAt) {
        Map<String, @Nullable Object> call = new LinkedHashMap<>(plain.values());
        String author = Objects.requireNonNull((String) call.get(ATTESTATION));
        String digest = ArgumentsDigest.of(call);
        call.put(ATTESTATION, KeyRing.token(signer, keyId, author, tool, operationKey, digest, issuedAt));
        return new Args(call);
    }

    private static Args issueCall(Scenario scenario, String author, String operationKey) {
        return Args.of().with("project_id", scenario.projectId()).with("title", "captured").with("category", "ARC")
                .with("severity", "P2").with("symptom", "symptom of captured").with("root_cause", "cause of captured")
                .with("reason", Scenario.REASON).with("operationKey", operationKey).with(ATTESTATION, author);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("org.veridger.mcp.support.WriteCase#all")
    @DisplayName("MCW-030: missing or blank _hostAttestation is HOST_ATTESTATION_REQUIRED for all 15 write tools and writes nothing")
    void missingOrBlankAttestationIsRefused(WriteCase write, McpSession session, Scenario scenario) {
        Seed seed = Seed.create(session, scenario);
        int before = Ledger.history(session, seed.project()).size();

        refused(session, write, callOf(session, write, seed, operationKeyFor(write), null),
                "HOST_ATTESTATION_REQUIRED");
        refused(session, write, callOf(session, write, seed, operationKeyFor(write), "   "),
                "HOST_ATTESTATION_REQUIRED");

        assertThat(Ledger.history(session, seed.project())).hasSize(before);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("org.veridger.mcp.support.WriteCase#all")
    @DisplayName("MCW-031: a plain <vendor>:<session_id> is ATTESTATION_UNSIGNED for all 15 write tools, whoami included, and writes nothing")
    void plainAuthorIsRefused(WriteCase write, McpSession session, Scenario scenario) {
        Seed seed = Seed.create(session, scenario);
        int before = Ledger.history(session, seed.project()).size();
        Args call = callOf(session, write, seed, operationKeyFor(write), write.actor());

        ToolError error = refused(session, write, call, "ATTESTATION_UNSIGNED", write.actor());

        assertThat(error.details()).isEmpty();
        assertThat(Ledger.history(session, seed.project())).hasSize(before);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("org.veridger.mcp.support.WriteCase#all")
    @DisplayName("MCW-031a: a granted author signed by the registered host key succeeds for all 15 write tools")
    void grantedSignedAuthorSucceeds(WriteCase write, McpSession session, Scenario scenario) {
        Seed seed = Seed.create(session, scenario);
        Args call = callOf(session, write, seed, operationKeyFor(write), write.actor());

        CallToolResult result = session.call(write.tool(), call);

        assertThat(result.isError()).as("%s must succeed: %s", write.tool(), result.content()).isFalse();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("org.veridger.mcp.support.WriteCase#keyed")
    @DisplayName("MCW-032: a signed but ungranted author is SESSION_NOT_GRANTED for all 14 keyed write tools and writes nothing")
    void ungrantedAuthorIsRefused(WriteCase write, McpSession session, Scenario scenario) {
        Seed seed = Seed.create(session, scenario);
        int before = Ledger.history(session, seed.project()).size();
        Args call = callOf(session, write, seed, operationKeyFor(write), Scenario.NOGRANT);

        CallToolResult result = session.call(write.tool(), call);

        assertThat(result.isError()).isTrue();
        assertThat(session.error(result).code()).isEqualTo("SESSION_NOT_GRANTED");
        assertThat(Ledger.history(session, seed.project())).hasSize(before);
    }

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

        ToolError one = refused(session, "ledger_issue_save", unknown, "ATTESTATION_SIGNATURE_INVALID");
        ToolError two = refused(session, "ledger_issue_save", madeUp, "ATTESTATION_SIGNATURE_INVALID");
        ToolError three = refused(session, "ledger_issue_save", revoked, "ATTESTATION_SIGNATURE_INVALID");

        assertThat(two.message()).isEqualTo(one.message());
        assertThat(three.message()).isEqualTo(one.message());
        assertThat(two.details()).isEqualTo(one.details());
        assertThat(three.details()).isEqualTo(one.details());
        assertThat(Ledger.history(session, scenario.projectId())).hasSize(before);
    }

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
        assertThat(refused(session, "ledger_issue_save", otherTool, "ATTESTATION_BINDING_MISMATCH").details())
                .containsEntry("field", List.of("tool"));

        Args otherKey = signed(plain, host, keys.keyId(), "ledger_issue_save", "some-other-key", now);
        assertThat(refused(session, "ledger_issue_save", otherKey, "ATTESTATION_BINDING_MISMATCH").details())
                .containsEntry("field", List.of("operationKey"));

        // signed for these arguments, sent with a changed title
        Args changed = signed(plain, host, keys.keyId(), "ledger_issue_save", operationKey, now).with("title", "changed");
        assertThat(refused(session, "ledger_issue_save", changed, "ATTESTATION_BINDING_MISMATCH").details())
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
        assertThat(refused(session, "ledger_batch", otherOps, "ATTESTATION_BINDING_MISMATCH").details())
                .containsEntry("field", List.of("arguments"));

        assertThat(Ledger.history(session, scenario.projectId())).hasSize(before);
    }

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
            ToolError error = refused(session, "ledger_issue_save", call, "ATTESTATION_TIME_WINDOW");
            assertThat(error.details()).containsEntry("window_seconds", List.of("300"));
        }
        assertThat(Ledger.history(session, scenario.projectId())).hasSize(before);
        String operationKey = UUID.randomUUID().toString();
        Args inside = signed(issueCall(scenario, author, operationKey), keys.host(), keys.keyId(), "ledger_issue_save",
                operationKey, now.minus(Duration.ofMinutes(4)));
        assertThat(session.callUnsigned("ledger_issue_save", inside).isError()).isFalse();
    }

    @Test
    @DisplayName("MCW-036: the same signed call sent again is answered with the stored response and adds no history row")
    void resendingTheSameCall(McpSession session, Scenario scenario, @Autowired KeyRing keys) {
        String author = scenario.actorWith("hk", "issue");
        keys.enroll();
        String operationKey = UUID.randomUUID().toString();
        Args call = signed(issueCall(scenario, author, operationKey), keys.host(), keys.keyId(), "ledger_issue_save",
                operationKey, keys.clock().instant());

        CallToolResult first = session.callUnsigned("ledger_issue_save", call);
        CallToolResult again = session.callUnsigned("ledger_issue_save", call);

        assertThat(first.isError()).isFalse();
        assertThat(again.isError()).isFalse();
        assertThat(session.read(again, WriteOutputs.Saved.class)).isEqualTo(session.read(first, WriteOutputs.Saved.class));
        assertThat(Ledger.history(session, scenario.projectId())).hasSize(1);
    }

    @Test
    @DisplayName("MCW-037: replaying a write with the same operationKey returns the stored response; changing payload under the same operationKey is OPERATION_CONFLICT")
    void idempotentReplayAndOperationConflict(McpSession session, Scenario scenario) {
        String author = scenario.actorWith("rp", "issue");
        String operationKey = UUID.randomUUID().toString();
        Args call = issueCall(scenario, author, operationKey);

        WriteOutputs.Saved first = session.ok("ledger_issue_save", call, WriteOutputs.Saved.class);
        WriteOutputs.Saved again = session.ok("ledger_issue_save", call, WriteOutputs.Saved.class);
        assertThat(again).isEqualTo(first);

        ToolError conflict = session.failed("ledger_issue_save", call.with("title", "different content"));
        assertThat(conflict.code()).isEqualTo("OPERATION_CONFLICT");
        assertThat(Ledger.history(session, scenario.projectId())).hasSize(1);
    }

    @Test
    @DisplayName("MCW-038: whoami lists grants for a signed valid author, empty grants for an ungranted author, author_format_ok=false for malformed text, and is ATTESTATION_UNSIGNED for a plain author")
    void whoami(McpSession session, Scenario scenario) {
        String author = scenario.actorWith("who", "issue", "task");
        WriteOutputs.Whoami who = session.ok(WHOAMI, Args.of().with(ATTESTATION, author), WriteOutputs.Whoami.class);
        assertThat(who.author()).isEqualTo(author);
        assertThat(who.authorFormatOk()).isTrue();
        assertThat(who.grants()).containsExactly(
                new WriteOutputs.ProjectGrant(scenario.projectId(), List.of("issue", "task"), Map.of()));

        WriteOutputs.Whoami ungranted = session.ok(WHOAMI, Args.of().with(ATTESTATION, Scenario.NOGRANT),
                WriteOutputs.Whoami.class);
        assertThat(ungranted.author()).isEqualTo(Scenario.NOGRANT);
        assertThat(ungranted.authorFormatOk()).isTrue();
        assertThat(ungranted.grants()).isEmpty();

        assertThat(session.ok(WHOAMI, Args.of().with(ATTESTATION, "claude"), WriteOutputs.Whoami.class)
                .authorFormatOk()).isFalse();

        refused(session, WHOAMI, Args.of().with(ATTESTATION, author), "ATTESTATION_UNSIGNED", author);
    }

    @Test
    @DisplayName("MCC-028: no tool registers, revokes or lists keys, tokens or grants: the owner does that with the owner commands of the CLI only")
    void noKeyOrGrantTool(McpSession session) {
        assertThat(session.tools()).extracting(io.modelcontextprotocol.spec.McpSchema.Tool::name)
                .noneMatch(name -> name.contains("key") || name.contains("grant") || name.contains("register")
                        || name.contains("revoke") || name.contains("attest") || name.contains("token"));
    }

    @Test
    @DisplayName("MCW-039: the retired pgla1.* token format and any other malformed token are ATTESTATION_MALFORMED, the older ala3.* and ala4.* formats are CLIENT_VERSION_UNSUPPORTED (a hook before 15.0.0, CMP-08), other malformed values are AUTHOR_ID_FORMAT, and none is echoed")
    void malformedValuesAreRefused(McpSession session, Scenario scenario) {
        Seed seed = Seed.create(session, scenario);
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
