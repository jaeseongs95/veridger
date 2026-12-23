// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Parallel.Outcome;
import org.veridger.application.support.Scenario;
import org.veridger.database.repository.CodeRevisionRepository;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.repository.ProjectAttrRepository;
import org.veridger.database.repository.VersionedCode;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.value.CodeValue;
import org.veridger.testing.TestOwners;

/**
 * TXF-002: the creation of a code at the same moment as another call. The one place that creates a code is {@code create}
 * (read first, then the insert): the primary key decides, the loser ends with the translated {@code DUPLICATE_KEY} and never
 * with a raw exception, and the winner leaves one row and one {@code added} audit row.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class CommonCodeCreationRaceTest {

    private static final int THREADS = 8;

    private static CodeCommand command(String name) {
        return new CodeCommand("RELATION_KIND", name, "이름", "Name", null, null, 25, null);
    }

    private static long codeRows(Scenario s, String name) {
        return s.ctx().jdbc().sql("SELECT COUNT(*) FROM common_code WHERE code = ?").param(name).query(Long.class).single();
    }

    private static long auditRows(Scenario s, String subject) {
        return s.ownerAuditCountForSubject(subject);
    }

    private static long addedAuditRows(Scenario s, String subject) {
        return s.ctx().jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE subject = ? AND detail LIKE 'added%'").param(subject).query(Long.class).single();
    }

    /** Every outcome is a value or a business failure of one of the allowed codes, never a raw exception. */
    private static void requireOnlyBusinessFailures(List<? extends Outcome<?>> outcomes, ErrorCode... allowed) {
        for (Outcome<?> outcome : outcomes) {
            if (outcome.succeeded()) {
                continue;
            }
            assertThat(outcome.failure()).as("never a raw exception").isInstanceOf(LedgerException.class);
            assertThat(((LedgerException) outcome.failure()).code()).isIn((Object[]) allowed);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8139")
    @Test
    @DisplayName("TXF-002: 8 concurrent addIfAbsent of one new code add one row and one added audit row; exactly one call adds the code, every other call answers empty or ends with DUPLICATE_KEY, never a raw exception")
    void txf002_concurrentAddIfAbsent(Scenario s) {
        CommonCodeService service = s.bean(CommonCodeService.class);
        String name = "TXF2A_" + s.code();
        String subject = "RELATION_KIND/" + name;
        long revision = s.bean(CodeRevisionRepository.class).current();
        List<Callable<Optional<CommonCodeService.CodeResult>>> tasks = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            tasks.add(() -> service.addIfAbsent(command(name), TestOwners.OWNER));
        }

        List<Outcome<Optional<CommonCodeService.CodeResult>>> outcomes = Parallel.all(tasks);

        requireOnlyBusinessFailures(outcomes, ConflictCode.DUPLICATE_KEY);
        long added = outcomes.stream().filter(Outcome::succeeded)
                .filter(o -> Objects.requireNonNull(o.value()).isPresent()).count();
        assertThat(added).as("exactly one call adds the code").isEqualTo(1);
        assertThat(outcomes.stream().filter(Outcome::succeeded)
                .filter(o -> Objects.requireNonNull(o.value()).isEmpty()).count()
                + outcomes.stream().filter(o -> !o.succeeded()).count()).isEqualTo(THREADS - 1);
        assertThat(codeRows(s, name)).isEqualTo(1);
        assertThat(addedAuditRows(s, subject)).isEqualTo(1);
        assertThat(auditRows(s, subject)).isEqualTo(1);
        assertThat(s.bean(CodeRevisionRepository.class).current()).as("one bump for the one creation")
                .isEqualTo(revision + 1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8140")
    @Test
    @DisplayName("TXF-002: 8 concurrent set of one new code leave one row and one added audit row; every call answers or ends with DUPLICATE_KEY or VERSION_CONFLICT, never a raw exception")
    void txf002_concurrentSet(Scenario s) {
        CommonCodeService service = s.bean(CommonCodeService.class);
        String name = "TXF2B_" + s.code();
        String subject = "RELATION_KIND/" + name;
        List<Callable<CommonCodeService.CodeResult>> tasks = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            tasks.add(() -> service.set(command(name), TestOwners.OWNER));
        }

        List<Outcome<CommonCodeService.CodeResult>> outcomes = Parallel.all(tasks);

        requireOnlyBusinessFailures(outcomes, ConflictCode.DUPLICATE_KEY, ConflictCode.VERSION_CONFLICT);
        assertThat(outcomes.stream().filter(Outcome::succeeded).count()).as("the winner answers").isGreaterThanOrEqualTo(1);
        assertThat(codeRows(s, name)).isEqualTo(1);
        assertThat(addedAuditRows(s, subject)).isEqualTo(1);
        assertThat(auditRows(s, subject)).as("the commands are equal: no call changes the code after it was created")
                .isEqualTo(1);
    }

    /** A repository that reads no row for the code: the read of the service saw nothing, the other creation came after it. */
    private static CommonCodeService serviceThatSeesNoRow(Scenario s) {
        CommonCodeRepository blind = new CommonCodeRepository(s.ctx().jdbc()) {
            @Override
            public Optional<VersionedCode> findVersioned(CodeGroup group, CodeValue code) {
                return Optional.empty();
            }
        };
        return new CommonCodeService(blind, s.bean(CodeRevisionRepository.class), s.bean(OwnerAuditWriter.class),
                s.bean(LinkRepository.class), s.bean(ProjectAttrRepository.class));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8141")
    @Test
    @DisplayName("TXF-002: a creation at the very same moment as another call (the read saw no row, the row exists at the insert) breaks the primary key and ends with the translated DUPLICATE_KEY for set and addIfAbsent, with nothing written and no revision bump")
    void txf002_creationBreaksThePrimaryKey(Scenario s) {
        String name = "TXF2C_" + s.code();
        String subject = "RELATION_KIND/" + name;
        s.bean(CommonCodeService.class).set(command(name), TestOwners.OWNER);
        long revision = s.bean(CodeRevisionRepository.class).current();
        long audit = auditRows(s, subject);
        CommonCodeService blind = serviceThatSeesNoRow(s);

        LedgerException viaSet = Expect.failure(() -> s.ctx().tx(() -> blind.set(command(name), TestOwners.OWNER)),
                ConflictCode.DUPLICATE_KEY);
        LedgerException viaAdd = Expect.failure(
                () -> s.ctx().tx(() -> blind.addIfAbsent(command(name), TestOwners.OWNER)), ConflictCode.DUPLICATE_KEY);

        assertThat(viaSet.args()).containsExactly("common code " + subject);
        assertThat(viaAdd.args()).containsExactly("common code " + subject);
        assertThat(codeRows(s, name)).isEqualTo(1);
        assertThat(auditRows(s, subject)).isEqualTo(audit);
        assertThat(s.bean(CodeRevisionRepository.class).current()).isEqualTo(revision);
    }
}
