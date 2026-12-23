// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.KeyPair;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.HostKeyService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Parallel.Outcome;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.apptest.TestKeyRing;
import org.veridger.attestation.PublicKeys;
import org.veridger.domain.context.ToolScope;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.TrustCode;
import org.veridger.testing.TestOwners;

/**
 * SVC-RACE-10 (F9): a save and the revocation of the host key that signed it, at the same time. The key is read by the
 * save and not locked (principle 4.4), so the close of the key never waits for the transaction of a save that verified
 * before it, and a save that verifies after the close is refused.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class HostKeyRevokeRaceTest {

    private static final String SAVE_TOOL = "ledger_issue_save";
    private static final String DIGEST = TestKeyRing.DIRECT_DIGEST;
    private static final int ROUNDS = 100;

    private record Host(KeyPair pair, String keyId, String label) {

        String token(String author, String operationKey, Instant issuedAt) {
            return TestKeyRing.token(pair, keyId, author, SAVE_TOOL, operationKey, DIGEST, issuedAt);
        }
    }

    private static Host register(Scenario s) {
        KeyPair pair = TestKeyRing.newPair();
        String keyId = PublicKeys.fingerprint(pair.getPublic());
        String label = "race-" + keyId.substring(0, 10);
        s.bean(HostKeyService.class).register(
                new HostKeyService.RegisterCommand(label, PublicKeys.encode(pair.getPublic()), null), TestOwners.OWNER);
        return new Host(pair, keyId, label);
    }

    private static <T> T asSave(Supplier<T> call) {
        return ScopedValue.where(ToolScope.TOOL_NAME, SAVE_TOOL).where(ToolScope.ARGUMENTS_DIGEST, DIGEST)
                .call(call::get);
    }

    private static SaveResult save(Scenario s, String token, String operationKey, String title) {
        SaveCommand command = new SaveCommand(operationKey, "issue", null, 0L, Fields.of(s.issueFields(title)),
                Scenario.REASON);
        return asSave(() -> s.bean(SaveService.class).save(token, command));
    }

    private static long issues(Scenario s) {
        return s.issueCountInProject();
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8305")
    @Test
    @DisplayName("SVC-RACE-10 (a): the close of a key does not wait for a write that verified under it and is not committed; the write commits afterwards, and a write that verifies after the close is ATTESTATION_SIGNATURE_INVALID")
    void race10_closeDoesNotWaitForTheWrite(Scenario s) throws Exception {
        Host host = register(s);
        String author = s.actorWith("issue");
        String key = newKey();
        String token = host.token(author, key, s.ctx().clock().instant());

        // tx A: the save has passed the gate (the key was live) and holds its transaction open
        HeldTransaction<SaveResult> writing = HeldTransaction.start(s.ctx(), () -> save(s, token, key, "in flight"));
        writing.awaitHeld();

        // tx B: the owner closes the key; it commits at once, with A still open
        Future<HostKeyService.Revoked> closing = Parallel
                .start(() -> s.bean(HostKeyService.class).revoke(host.label(), TestOwners.OWNER));
        assertThat(closing.get(60, TimeUnit.SECONDS).label()).isEqualTo(host.label());

        // A commits afterward: the window is the time of the transaction of the save
        SaveResult written = writing.release();
        assertThat(written.author()).isEqualTo(author);
        assertThat(issues(s)).isEqualTo(1);

        // every write that verifies after the close is refused and leaves nothing
        String lateKey = newKey();
        Expect.fails(() -> save(s, host.token(author, lateKey, s.ctx().clock().instant()), lateKey, "late"),
                TrustCode.ATTESTATION_SIGNATURE_INVALID);
        assertThat(issues(s)).isEqualTo(1);
        assertThat(s.requestReceiptCountForKey(lateKey)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8306")
    @Test
    @DisplayName("SVC-RACE-10 (b): when the close committed first, the write is ATTESTATION_SIGNATURE_INVALID and leaves nothing")
    void race10_closeCommittedFirst(Scenario s) {
        Host host = register(s);
        String author = s.actorWith("issue");
        String key = newKey();
        String token = host.token(author, key, s.ctx().clock().instant());

        s.bean(HostKeyService.class).revoke(host.label(), TestOwners.OWNER);

        Expect.fails(() -> save(s, token, key, "after the close"), TrustCode.ATTESTATION_SIGNATURE_INVALID);
        assertThat(issues(s)).isZero();
        assertThat(s.requestReceiptCountForKey(key)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8307")
    @Test
    @DisplayName("SVC-RACE-10 (c): in 100 rounds with a write and a revoke in parallel, the write is either written or refused with ATTESTATION_SIGNATURE_INVALID and left nothing, and every write after the close is refused")
    void race10_hundredRoundsInParallel(Scenario s) {
        String author = s.actorWith("issue");
        int written = 0;
        for (int round = 0; round < ROUNDS; round++) {
            Host host = register(s);
            String key = newKey();
            String token = host.token(author, key, s.ctx().clock().instant());
            String title = "round " + round;
            List<Callable<Object>> tasks = List.of(() -> save(s, token, key, title),
                    () -> s.bean(HostKeyService.class).revoke(host.label(), TestOwners.OWNER));

            List<Outcome<Object>> outcomes = Parallel.all(tasks);

            Outcome<Object> write = outcomes.get(0);
            if (write.succeeded()) {
                written++;
                assertThat(s.requestReceiptCountForKey(key)).isEqualTo(1);
            } else {
                assertThat(write.failure()).isInstanceOf(LedgerException.class);
                assertThat(((LedgerException) write.failure()).code()).isEqualTo(TrustCode.ATTESTATION_SIGNATURE_INVALID);
                assertThat(s.requestReceiptCountForKey(key)).isZero();
            }
            assertThat(outcomes.get(1).succeeded()).as("the close commits in every round").isTrue();
            assertThat(issues(s)).isEqualTo(written);

            String lateKey = newKey();
            String lateToken = host.token(author, lateKey, s.ctx().clock().instant());
            Expect.fails(() -> save(s, lateToken, lateKey, "after the close"), TrustCode.ATTESTATION_SIGNATURE_INVALID);
        }
        assertThat(issues(s)).isEqualTo(written);
    }
}
