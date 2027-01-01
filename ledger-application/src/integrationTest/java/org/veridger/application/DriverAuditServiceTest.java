// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.DriverAuditService;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.TestBeans;
import org.veridger.database.repository.DriverAuditKeyRepository;
import org.veridger.database.repository.OwnerAuditRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Sha256;

/**
 * TXD-001 and TXD-002 (principle 4.4): the audit rows of a driver registration are written by a service method that opens and
 * commits its own transaction. The caller (the admin web driver page, the command line tool) holds no transaction and the file
 * of the registration is replaced after the call has returned.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class DriverAuditServiceTest {

    private static final OwnerIdentity OWNER = OwnerIdentity.of("token:owner");
    private static final Instant WHEN = Instant.parse("2026-11-05T10:00:00Z");

    private static String newDriverClass() {
        return "org.example.Driver" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static List<String> audit(LedgerAppContext ctx, String subject) {
        List<@Nullable String> rows = ctx.jdbc()
                .sql("SELECT operation || ' ' || actor || ' ' || COALESCE(detail, '') FROM owner_audit "
                + "WHERE subject = :subject ORDER BY id").param("subject", subject).query(String.class).list();
        List<String> out = new ArrayList<>(rows.size());
        for (String row : rows) {
            out.add(Objects.requireNonNull(row));
        }
        return out;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8225")
    @Test
    @DisplayName("TXD-001: recordRegistered called with no transaction of the caller writes one committed DRIVER_REGISTERED row")
    void txd001_theRowIsCommittedByTheServiceItself(LedgerAppContext ctx) {
        String driver = newDriverClass();

        ctx.bean(DriverAuditService.class).recordRegistered(OWNER, driver, "jar=/drivers/a.jar sha256=aa");

        assertThat(audit(ctx, driver)).containsExactly("DRIVER_REGISTERED token:owner jar=/drivers/a.jar sha256=aa");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8226")
    @Test
    @DisplayName("TXD-002: recordIfMissing writes the row of a registration once, and only when no row starts with its jar and digest")
    void txd002_aMissingRowIsWrittenOnce(LedgerAppContext ctx) {
        DriverAuditService service = ctx.bean(DriverAuditService.class);
        String driver = newDriverClass();
        service.recordRegistered(OWNER, driver, "jar=/drivers/a.jar sha256=aa");

        assertThat(service.recordIfMissing(OWNER, driver, "jar=/drivers/a.jar sha256=aa", WHEN))
                .as("the row of exactly this registration is there").isFalse();
        assertThat(service.recordIfMissing(OWNER, driver, "jar=/drivers/b.jar sha256=bb", WHEN)).isTrue();
        assertThat(service.recordIfMissing(OWNER, driver, "jar=/drivers/b.jar sha256=bb", WHEN))
                .as("a second call writes nothing").isFalse();

        assertThat(audit(ctx, driver)).containsExactly("DRIVER_REGISTERED token:owner jar=/drivers/a.jar sha256=aa",
                "DRIVER_REGISTERED token:owner jar=/drivers/b.jar sha256=bb registered_at=2026-11-05T10:00:00Z");
    }

    /** A trail that never shows a row: what a run sees that looked before the other run committed. */
    private static final OwnerAuditRepository BLIND_TRAIL = mock(OwnerAuditRepository.class, call -> {
        if (!List.class.equals(call.getMethod().getReturnType())) {
            throw new UnsupportedOperationException("the blind trail is read only");
        }
        return List.of();
    });

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8227")
    @Test
    @DisplayName("TXF-004 (TX-03, principle 4.4): a run that looked at the trail before the other run committed (it sees no row) writes nothing: the key of the registration is unique, the claim breaks it and recordIfMissing ends with the translated DUPLICATE_KEY (not a raw exception, not 'already recorded, continue'); a registration with another time is another registration")
    void txf004_theUniqueKeyDecidesWhenTheReadMissedTheRow(LedgerAppContext ctx) {
        DriverAuditService first = ctx.bean(DriverAuditService.class);
        DriverAuditService blind = TestBeans.assemble(DriverAuditService.class,
                List.of(ctx.bean(OwnerAuditWriter.class), BLIND_TRAIL, ctx.bean(DriverAuditKeyRepository.class)));
        String driver = newDriverClass();
        String known = "jar=/drivers/c.jar sha256=cc";

        assertThat(first.recordIfMissing(OWNER, driver, known, WHEN)).isTrue();
        Expect.fails(() -> ctx.tx(() -> blind.recordIfMissing(OWNER, driver, known, WHEN)),
                ConflictCode.DUPLICATE_KEY);

        assertThat(audit(ctx, driver)).containsExactly(
                "DRIVER_REGISTERED token:owner jar=/drivers/c.jar sha256=cc registered_at=2026-11-05T10:00:00Z");
        assertThat(ctx.jdbc().sql("SELECT COUNT(*) FROM driver_audit_key WHERE registration_key = ?")
                .param(Sha256.ofText(driver + "\n" + known + "\n" + WHEN).hex()).query(Long.class).single())
                .as("the key of this registration").isEqualTo(1);
        // another time of registration is another registration: its row is written
        assertThat(ctx.tx(() -> blind.recordIfMissing(OWNER, driver, known, WHEN.plusSeconds(1)))).isTrue();
        assertThat(audit(ctx, driver)).hasSize(2);
    }
}
