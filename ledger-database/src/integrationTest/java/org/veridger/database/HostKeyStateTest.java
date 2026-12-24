// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.HostKeyRepository;
import org.veridger.database.repository.HostKeyStateRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.domain.model.HostKey;

/**
 * REPO-HK-01 to REPO-HK-05 (V26): the host key table (one live key per label and per fingerprint, rows never deleted,
 * the id counter and the owner audit operations of the owner's key commands).
 */
@VeridgerKind("INT")
@DatabaseTest
class HostKeyStateTest {

    private static final Instant REGISTERED = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant CLOSED = Instant.parse("2026-11-05T12:00:00Z");

    private LedgerTestContext ctx;
    private HostKeyRepository store;
    private HostKeyStateRepository state;
    private IdAllocator ids;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        store = ctx.bean(HostKeyRepository.class);
        state = ctx.bean(HostKeyStateRepository.class);
        ids = ctx.bean(IdAllocator.class);
    }

    private static String newLabel() {
        return "host-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static String newFingerprint() {
        return UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "");
    }

    private HostKey register(String label, String fingerprint) {
        return ctx.tx(() -> store.insert(HostKey.register(ids.next(Counter.HOST_KEY), label,
                "MCow" + fingerprint.substring(0, 40), fingerprint, "cli:owner", REGISTERED, "note")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0102")
    @Test
    @DisplayName("REPO-HK-01 a registered key is found as the live key of its fingerprint and of its label; a closed key is found by neither and not in the live list")
    void liveLookups() {
        String label = newLabel();
        String fingerprint = newFingerprint();
        HostKey key = register(label, fingerprint);
        assertThat(state.findLiveByFingerprint(fingerprint)).hasValueSatisfying(found -> {
            assertThat(found.id()).isEqualTo(key.id());
            assertThat(found.label()).isEqualTo(label);
            assertThat(found.registeredBy()).isEqualTo("cli:owner");
            assertThat(found.registeredAt()).isEqualTo(REGISTERED);
            assertThat(found.revokedAt()).isNull();
            assertThat(found.note()).isEqualTo("note");
        });
        assertThat(state.findLiveByLabel(label)).hasValueSatisfying(found -> assertThat(found.id()).isEqualTo(key.id()));
        assertThat(state.findAllLive()).extracting(HostKey::id).contains(key.id());
        assertThat(state.findLiveByFingerprint(newFingerprint())).isEmpty();
        assertThat(state.findLiveByLabel(newLabel())).isEmpty();
        assertThat(ctx.tx(() -> state.close(key.id(), CLOSED))).isTrue();
        assertThat(state.findLiveByFingerprint(fingerprint)).isEmpty();
        assertThat(state.findLiveByLabel(label)).isEmpty();
        assertThat(state.findAllLive()).extracting(HostKey::id).doesNotContain(key.id());
        assertThat(state.findAll()).extracting(HostKey::id).contains(key.id());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0105")
    @Test
    @DisplayName("REPO-HK-02 a second live key under one label, and the same key under a second label, are refused by the database")
    void uniqueLiveKeys() {
        String label = newLabel();
        String fingerprint = newFingerprint();
        register(label, fingerprint);
        assertThatThrownBy(() -> register(label, newFingerprint())).isInstanceOf(DuplicateKeyException.class);
        assertThatThrownBy(() -> register(newLabel(), fingerprint)).isInstanceOf(DuplicateKeyException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0101")
    @Test
    @DisplayName("REPO-HK-03 closing frees both keys: the label for another key and the key for another label work, closed rows pile up and are never deleted")
    void closingFreesTheKeys() {
        String label = newLabel();
        String first = newFingerprint();
        HostKey one = register(label, first);
        assertThat(ctx.tx(() -> state.close(one.id(), CLOSED))).isTrue();
        assertThat(ctx.tx(() -> state.close(one.id(), CLOSED))).as("a closed key cannot be closed again").isFalse();
        HostKey two = register(label, newFingerprint());
        HostKey reused = register(newLabel(), first);
        assertThat(state.findAll().stream().filter(row -> List.of(one.id(), two.id(), reused.id()).contains(row.id())))
                .extracting(HostKey::id).containsExactly(one.id(), two.id(), reused.id());
        HostKey closed = state.findAll().stream().filter(row -> row.id().equals(one.id())).findFirst().orElseThrow();
        assertThat(closed.revokedAt()).isEqualTo(CLOSED);
        assertThat(closed.labelKey()).isEqualTo("revoked:" + one.id());
        assertThat(closed.fingerprintKey()).isEqualTo("revoked:" + one.id());
        assertThat(state.findLiveByFingerprint(first)).hasValueSatisfying(found ->
                assertThat(found.id()).isEqualTo(reused.id()));
        assertThat(state.findLiveByLabel(label)).hasValueSatisfying(found -> assertThat(found.id()).isEqualTo(two.id()));
        assertThat(store.findById(one.id())).isPresent();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0104")
    @Test
    @DisplayName("REPO-HK-04 the live key text of a label never equals the closed key text of a row")
    void liveAndClosedKeysCannotCollide() {
        assertThat(HostKey.isLabel("revoked:1")).as("a colon is not part of a label").isFalse();
        HostKey key = register(newLabel(), newFingerprint());
        assertThat(key.labelKey()).isEqualTo(key.label()).isNotEqualTo(HostKey.closedKey(key.id()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9543")
    @Test
    @DisplayName("REPO-HK-06 a key that is closed after the clock was set back is closed, at the time it was registered")
    void aKeyIsClosedAlthoughTheClockWentBack() {
        HostKey key = register(newLabel(), newFingerprint());

        assertThat(ctx.tx(() -> state.close(key.id(), REGISTERED.minusSeconds(1)))).isTrue();

        assertThat(state.findLiveByFingerprint(key.fingerprint())).isEmpty();
        assertThat(state.findAll()).filteredOn(row -> row.id().equals(key.id())).singleElement()
                .satisfies(row -> assertThat(row.revokedAt()).isEqualTo(REGISTERED));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0103")
    @Test
    @DisplayName("REPO-HK-05 the label format: a letter or digit first, then letters, digits, dot, underscore and hyphen, at most 100 characters, and never the form of a fingerprint")
    void labelFormat() {
        for (String ok : List.of("laptop", "pc-1", "Work.PC_2", "1", "a".repeat(100))) {
            assertThat(HostKey.isLabel(ok)).as(ok).isTrue();
        }
        for (String bad : List.of("", " ", "-a", ".a", "a b", "a:b", "한글", "a".repeat(101), "0".repeat(64),
                "ABCDEF0123456789".repeat(4))) {
            assertThat(HostKey.isLabel(bad)).as(bad).isFalse();
        }
        assertThat(HostKey.isLabel(null)).isFalse();
    }
}
