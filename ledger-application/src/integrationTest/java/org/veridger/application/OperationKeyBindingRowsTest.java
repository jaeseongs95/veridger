// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.KeyPair;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.gate.SignedAttestationVerifier;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.LogCapture;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.apptest.SigningAttestationVerifier;
import org.veridger.apptest.TestKeyRing;
import org.veridger.attestation.PublicKeys;
import org.veridger.domain.context.ToolScope;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;

/**
 * SVC-GATE-26 and SVC-GATE-28: the attestation of a save is bound to the operation key of the call, and an author with grants
 * whose host key is not registered is refused with the one answer of every failed signature. The calls are made "as a tool",
 * the way the tool binding of the MCP server makes them: the tool name and the digest of the arguments are bound around the
 * call. The test makes the tokens one by one.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class OperationKeyBindingRowsTest {

    private static final String SAVE_TOOL = "ledger_issue_save";

    private static TestKeyRing host(Scenario s) {
        s.bean(SigningAttestationVerifier.class).enroll();
        return s.ctx().keys();
    }

    private static Instant now(Scenario s) {
        return s.ctx().clock().instant();
    }

    private static void asTool(Runnable call) {
        ScopedValue.where(ToolScope.TOOL_NAME, SAVE_TOOL).where(ToolScope.ARGUMENTS_DIGEST,
                TestKeyRing.DIRECT_DIGEST).run(call);
    }

    private static SaveCommand create(Scenario s, @Nullable String operationKey) {
        return new SaveCommand(operationKey, "issue", null, 0L, Fields.of(s.issueFields("bound")), Scenario.REASON);
    }

    private static void save(Scenario s, String token, @Nullable String operationKey) {
        asTool(() -> s.bean(SaveService.class).save(token, create(s, operationKey)));
    }

    private static long issues(Scenario s) {
        return s.issueCountInProject();
    }

    private static long receipts(Scenario s, String operationKey) {
        return s.requestReceiptCountForKey(operationKey);
    }

    private static void assertMismatchAtOperationKey(Scenario s, String token, @Nullable String operationKey) {
        LedgerException failure = Expect.failure(() -> save(s, token, operationKey), TrustCode.ATTESTATION_BINDING_MISMATCH);
        assertThat(failure.details()).containsEntry("field", List.of("operationKey"));
        if (operationKey != null) {
            assertThat(receipts(s, operationKey)).as("no receipt of the refused key").isZero();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8463")
    @Test
    @DisplayName("SVC-GATE-26: a token for operation key A used with B, a token for the empty key used with a key, a token for a key used with none and another spelling (upper case) are ATTESTATION_BINDING_MISMATCH at operationKey and write no receipt; a call with no key and a token for the empty key is VALIDATION_FAILED at operationKey")
    void gate26_theTokenIsBoundToTheOperationKey(Scenario s) {
        TestKeyRing keys = host(s);
        String keyA = "op-key-" + Scenario.uuid();
        String keyB = "op-key-" + Scenario.uuid();

        assertMismatchAtOperationKey(s, keys.token(Scenario.AUTHOR, SAVE_TOOL, keyA, now(s)), keyB);
        assertMismatchAtOperationKey(s, keys.token(Scenario.AUTHOR, SAVE_TOOL, "", now(s)), keyB);
        assertMismatchAtOperationKey(s, keys.token(Scenario.AUTHOR, SAVE_TOOL, keyA, now(s)), null);
        assertMismatchAtOperationKey(s, keys.token(Scenario.AUTHOR, SAVE_TOOL, keyA, now(s)), keyA.toUpperCase(Locale.ROOT));
        assertMismatchAtOperationKey(s, keys.token(Scenario.AUTHOR, SAVE_TOOL, keyA.toUpperCase(Locale.ROOT), now(s)), keyA);
        assertThat(issues(s)).as("nothing was written").isZero();

        // changed by opkey (OPK-001, OPK-010): the token for the empty key is no longer a way to call without a key
        LedgerException required = Expect.failure(
                () -> save(s, keys.token(Scenario.AUTHOR, SAVE_TOOL, "", now(s)), null), ValidationCode.VALIDATION_FAILED);
        assertThat(required.args()).containsExactly("operationKey");
        assertThat(Expect.firstIssue(required).path()).isEqualTo("operationKey");
        assertThat(Expect.firstIssue(required).reason()).isEqualTo(ValidationReason.REQUIRED);
        assertThat(issues(s)).isZero();

        // the token of the key itself writes, once
        save(s, keys.token(Scenario.AUTHOR, SAVE_TOOL, keyA, now(s)), keyA);
        assertThat(issues(s)).isEqualTo(1);
        assertThat(receipts(s, keyA)).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8464")
    @Test
    @DisplayName("SVC-GATE-28: an author with grants whose host key is not registered is ATTESTATION_SIGNATURE_INVALID with no argument; neither the answer nor its message names the author, the message names the hook command host-key, and the precise reason (no live host key) is in the server log only")
    void gate28_aHostKeyThatIsNotRegisteredIsRefusedWithoutTheAuthor(Scenario s) {
        host(s);
        KeyPair unregistered = TestKeyRing.newPair();
        String keyId = PublicKeys.fingerprint(unregistered.getPublic());
        String key = "op-key-" + Scenario.uuid();
        String token = TestKeyRing.token(unregistered, keyId, Scenario.AUTHOR, SAVE_TOOL, key, now(s));
        LedgerException failure;
        List<String> logged;
        try (LogCapture log = LogCapture.of(SignedAttestationVerifier.class)) {
            failure = Expect.failure(() -> save(s, token, key), TrustCode.ATTESTATION_SIGNATURE_INVALID);
            logged = log.lines();
        }

        assertThat(failure.args()).isEmpty();
        assertThat(failure.getMessage() == null ? "" : failure.getMessage()).doesNotContain(Scenario.AUTHOR);
        assertThat(failure.details().toString()).doesNotContain(Scenario.AUTHOR);
        String message = Expect.message(failure);
        assertThat(message).doesNotContain(Scenario.AUTHOR).contains("host-key").doesNotContain("session-key");
        assertThat(logged).anySatisfy(line -> assertThat(line).contains("no live host key"));
        assertThat(issues(s)).isZero();
        assertThat(receipts(s, key)).isZero();
    }
}
