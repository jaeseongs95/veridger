// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.security.KeyPair;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.attestation.ArgumentsDigest;
import org.veridger.attestation.PublicKeys;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.BatchResults;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.KeyRing;
import org.veridger.mcp.support.Ledger;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.Seed;
import org.veridger.mcp.support.WriteCase;
import org.veridger.mcp.tool.WriteOutputs;

/**
 * MCW-041 .. MCW-044: what a captured signed call cannot be used for. The token of the hook is bound to the tool, the
 * operation key and the digest of the arguments; a call sent with other content, another key or an integer that the digest
 * cannot tell apart is refused with the same few answers whatever the tool is, and nothing is written for it.
 */
@McpServerTest
class SignedCallReuseTest {

    private static final String ATTESTATION = "_hostAttestation";
    private static final String OPERATION_KEY = "operationKey";
    private static final String MISMATCH = "ATTESTATION_BINDING_MISMATCH";
    private static final long TWO_TO_THE_53 = 1L << 53;

    /** The call as a hook of {@code signer} sends it: the author of {@code plain} is replaced by the signed token. */
    private static Args signed(Args plain, KeyPair signer, String keyId, String tool, String claimedKey, Instant issuedAt) {
        Map<String, Object> call = new LinkedHashMap<>(plain.values());
        String author = (String) call.get(ATTESTATION);
        String digest = ArgumentsDigest.of(call);
        call.put(ATTESTATION, KeyRing.token(signer, keyId, author, tool, claimedKey, digest, issuedAt));
        return new Args(call);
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

    private static Args opsOf(McpSession session, Calls.Batch batch) {
        return Args.from(session.mapper(), batch);
    }

    private static Args reversed(Args call) {
        List<Map.Entry<String, Object>> entries = new ArrayList<>(call.values().entrySet());
        Collections.reverse(entries);
        Map<String, Object> turned = new LinkedHashMap<>();
        entries.forEach(entry -> turned.put(entry.getKey(), entry.getValue()));
        return new Args(turned);
    }

    /** The same call with one argument of its own changed: its reason, rules_rev (ack), or batch operations. */
    private static Args changed(McpSession session, WriteCase write, Seed seed, Args call) {
        if (call.values().containsKey("reason")) {
            return call.with("reason", call.values().get("reason") + " (changed)");
        }
        if (call.values().containsKey("rules_rev")) {
            return call.with("rules_rev", 999L);
        }
        Calls.Batch other = Calls.Batch.of(write.actor(),
                Calls.Op.save("issue", Calls.Fields.issue(seed.project(), "changed content")));
        return call.with("ops", opsOf(session, other).values().get("ops"));
    }

    @Test
    @DisplayName("MCW-041 (F1) a captured signed ledger_batch sent again with other op content, with an extra op or without its first op is ATTESTATION_BINDING_MISMATCH on arguments without op_index and writes nothing, before and after the legitimate batch; the legitimate batch writes once and its replay is the stored answer")
    void capturedBatchCannotCarryOtherOperations(McpSession session, Scenario scenario) {
        KeyRing keys = scenario.bean(KeyRing.class);
        keys.enroll();
        String author = scenario.actorWith("f1", "issue");
        String project = scenario.projectId();
        Calls.Op one = Calls.Op.save("issue", Calls.Fields.issue(project, "batch one"));
        Calls.Op two = Calls.Op.save("issue", Calls.Fields.issue(project, "batch two"));
        Calls.Op extra = Calls.Op.save("issue", Calls.Fields.issue(project, "batch extra"));
        Calls.Batch legitimate = Calls.Batch.of(author, one, two);
        String batchKey = legitimate.operationKey();
        Args captured = signed(opsOf(session, legitimate), keys.host(), keys.keyId(), "ledger_batch", batchKey,
                keys.clock().instant());
        List<Args> variants = List.of(
                captured.with("ops", opsOf(session, Calls.Batch.of(author, extra)).values().get("ops")),
                captured.with("ops", opsOf(session, Calls.Batch.of(author, one, two, extra)).values().get("ops")),
                captured.with("ops", opsOf(session, Calls.Batch.of(author, two)).values().get("ops")));
        int before = Ledger.history(session, project).size();

        for (Args variant : variants) {
            ToolError error = refused(session, "ledger_batch", variant, MISMATCH);
            assertThat(error.details()).containsEntry("field", List.of("arguments")).doesNotContainKey("op_index");
        }
        assertThat(Ledger.history(session, project)).hasSize(before);
        assertThat(Ledger.receipts(scenario, batchKey)).isZero();

        CallToolResult written = session.callUnsigned("ledger_batch", captured);
        assertThat(written.isError()).as("the legitimate batch: %s", written.content()).isFalse();
        BatchResults first = session.read(written, BatchResults.class);
        assertThat(first.count()).isEqualTo(2);
        assertThat(Ledger.history(session, project)).hasSize(before + 2);

        for (Args variant : variants) {
            ToolError error = refused(session, "ledger_batch", variant, MISMATCH);
            assertThat(error.details()).containsEntry("field", List.of("arguments")).doesNotContainKey("op_index");
        }
        BatchResults again = session.read(session.callUnsigned("ledger_batch", captured), BatchResults.class);
        assertThat(again.count()).isEqualTo(first.count());
        assertThat(again.results()).extracting(BatchResults.Entry::id)
                .containsExactlyElementsOf(first.results().stream().map(BatchResults.Entry::id).toList());
        assertThat(Ledger.history(session, project)).hasSize(before + 2);
        assertThat(Ledger.receipts(scenario, batchKey)).isEqualTo(1);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("org.veridger.mcp.support.WriteCase#keyed")
    @DisplayName("MCW-042 (F3) every keyed write tool: a signed call with one changed argument is ATTESTATION_BINDING_MISMATCH on arguments, one with an operationKey other than the signed one is ATTESTATION_BINDING_MISMATCH on operationKey, nothing is written; the same content with the keys in another order is accepted")
    void changedArgumentsOrOperationKeyAreRefused(WriteCase write, McpSession session, Scenario scenario) {
        KeyRing keys = scenario.bean(KeyRing.class);
        keys.enroll();
        Seed seed = Seed.create(session, scenario);
        Instant now = keys.clock().instant();
        String operationKey = UUID.randomUUID().toString();
        Args plain = write.call(session, seed).with(OPERATION_KEY, operationKey);
        Args good = signed(plain, keys.host(), keys.keyId(), write.tool(), operationKey, now);
        int before = Ledger.history(session, seed.project()).size();

        ToolError content = refused(session, write.tool(), changed(session, write, seed, good), MISMATCH);
        assertThat(content.details()).containsEntry("field", List.of("arguments"));
        Args otherKey = signed(plain, keys.host(), keys.keyId(), write.tool(), "not-the-key-of-the-call", now);
        ToolError key = refused(session, write.tool(), otherKey, MISMATCH);
        assertThat(key.details()).containsEntry("field", List.of("operationKey"));
        assertThat(Ledger.history(session, seed.project())).hasSize(before);
        assertThat(Ledger.receipts(scenario, operationKey)).isZero();

        CallToolResult accepted = session.callUnsigned(write.tool(), reversed(good));
        assertThat(accepted.isError()).as("%s with the keys in another order: %s", write.tool(), accepted.content())
                .isFalse();
    }

    @Test
    @DisplayName("MCW-043 (F5) author without a registered key, author under a registered key id with another key, and a well-formed token with a zero signature: every write tool answers all of them with one identical error body that names no author and no key, and writes nothing")
    void noKeyOracleOnAnyWriteTool(McpSession session, Scenario scenario) {
        KeyRing keys = scenario.bean(KeyRing.class);
        keys.enroll();
        Seed seed = Seed.create(session, scenario);
        Instant now = keys.clock().instant();
        KeyPair stranger = KeyRing.newPair();
        String strangerId = PublicKeys.fingerprint(stranger.getPublic());
        String zeroSignature = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[64]);
        int before = Ledger.history(session, seed.project()).size();
        ToolError reference = null;

        for (WriteCase write : WriteCase.all()) {
            String operationKey = write.hasOperationKey() ? UUID.randomUUID().toString() : "";
            Args plain = write.call(session, seed);
            if (write.hasOperationKey()) {
                plain = plain.with(OPERATION_KEY, operationKey);
            }
            Args unregistered = signed(plain, stranger, strangerId, write.tool(), operationKey, now);
            Args registeredId = signed(plain, stranger, keys.keyId(), write.tool(), operationKey, now);
            Args proper = signed(plain, keys.host(), keys.keyId(), write.tool(), operationKey, now);
            String text = (String) proper.values().get(ATTESTATION);
            Args zero = proper.with(ATTESTATION, text.substring(0, text.lastIndexOf('.') + 1) + zeroSignature);
            for (Args call : List.of(unregistered, registeredId, zero)) {
                ToolError error = refused(session, write.tool(), call, "ATTESTATION_SIGNATURE_INVALID", write.actor(),
                        strangerId, keys.keyId());
                if (reference == null) {
                    reference = error;
                }
                assertThat(error).as("the answer of %s", write.tool()).isEqualTo(reference);
            }
            if (write.hasOperationKey()) {
                assertThat(Ledger.receipts(scenario, operationKey)).isZero();
            }
        }
        assertThat(Ledger.history(session, seed.project())).hasSize(before);
    }

    @Test
    @DisplayName("MCW-044 (audit2 N2) the token of a ledger_issue_save signed for the decimal expected_version 9007199254740992.0 is ATTESTATION_BINDING_MISMATCH on arguments for the integers 9007199254740993 and 9007199254740992 (2**53 is outside the range the digest tells apart), and nothing is written; the call with the decimal itself is not refused as an attestation error")
    void integerBeyondTheSafeRangeIsNotCoveredByASignature(McpSession session, Scenario scenario) {
        KeyRing keys = scenario.bean(KeyRing.class);
        keys.enroll();
        String author = scenario.actorWith("n2", "issue");
        WriteOutputs.Saved issue = session.ok("ledger_issue_save",
                Calls.IssueSave.create(scenario.projectId(), "to edit", author), WriteOutputs.Saved.class);
        Args plain = Args.from(session.mapper(), Calls.IssueSave.editTitle(issue.id(), issue.version(), "edited", author));
        String operationKey = (String) plain.values().get(OPERATION_KEY);
        Args decimal = signed(plain.with("expected_version", (double) TWO_TO_THE_53), keys.host(), keys.keyId(),
                "ledger_issue_save", operationKey, keys.clock().instant());
        int before = Ledger.history(session, scenario.projectId()).size();

        for (long integer : new long[] {TWO_TO_THE_53 + 1, TWO_TO_THE_53}) {
            ToolError error = refused(session, "ledger_issue_save", decimal.with("expected_version", integer), MISMATCH);
            assertThat(error.details()).containsEntry("field", List.of("arguments"));
        }
        assertThat(Ledger.history(session, scenario.projectId())).hasSize(before);
        assertThat(Ledger.receipts(scenario, operationKey)).isZero();

        CallToolResult notRefusedAsAttestation = session.callUnsigned("ledger_issue_save", decimal);
        assertThat(notRefusedAsAttestation.isError()).isTrue();
        assertThat(session.error(notRefusedAsAttestation).code()).doesNotStartWith("ATTESTATION_");
    }
}
