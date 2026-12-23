// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.application.admin.CommonCodeService.CodeResult;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.database.repository.CodeRevisionRepository;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.repository.ProjectAttrRepository;
import org.veridger.database.repository.VersionedCode;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.value.CodeValue;
import org.veridger.testing.TestOwners;

/**
 * SVC-CC-12, SVC-CC-13, SVC-CC-15 and SVC-CC-16 (TXF-002, TXF-003): eight calls that create the same new code at the same
 * time, a creation whose read saw no row, and the second seed. The other cases of the code lists are in
 * {@link CommonCodeTest}.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class CommonCodeSeedAndRaceTest {

    private static final int CALLS = 8;

    private static CodeCommand command(String code, String ko, String en, int order) {
        return new CodeCommand("RELATION_KIND", code, ko, en, null, null, order, null);
    }

    private static long codeRows(Scenario s, String code) {
        return s.ctx().jdbc().sql("SELECT COUNT(*) FROM common_code WHERE code = ?").param(code).query(Long.class).single();
    }

    private static long addedRows(Scenario s, String subject) {
        return s.ctx().jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE subject = ? AND detail LIKE 'added%'").param(subject).query(Long.class).single();
    }

    private static long auditRows(Scenario s, String subject) {
        return s.ownerAuditCountForSubject(subject);
    }

    private static long revision(Scenario s) {
        return s.bean(CodeRevisionRepository.class).current();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8142")
    @Test
    @DisplayName("SVC-CC-12: eight calls that add the same new code at the same time leave one row and one added audit row; one call adds it, the others answer empty or end with DUPLICATE_KEY")
    void cc12_concurrentAddIfAbsent(Scenario s) {
        CommonCodeService service = s.bean(CommonCodeService.class);
        String name = "CC12_" + s.code();
        CodeCommand seed = command(name, "시드", "Seed", 50);
        long before = revision(s);

        List<Callable<Optional<CodeResult>>> calls = IntStream.range(0, CALLS)
                .<Callable<Optional<CodeResult>>>mapToObj(_ -> () -> service.addIfAbsent(seed, TestOwners.OWNER))
                .toList();
        List<Parallel.Outcome<Optional<CodeResult>>> outcomes = Parallel.all(calls);

        assertThat(outcomes).allSatisfy(outcome -> assertThat(outcome.failure()).as("only the translated DUPLICATE_KEY")
                .satisfiesAnyOf(failure -> assertThat(failure).isNull(),
                        failure -> assertThat(failure).isInstanceOfSatisfying(LedgerException.class,
                                refused -> assertThat(refused.code()).isEqualTo(ConflictCode.DUPLICATE_KEY))));
        assertThat(outcomes.stream().filter(outcome -> outcome.succeeded()
                && Objects.requireNonNull(outcome.value()).isPresent()))
                .as("exactly one call adds the code").hasSize(1);
        assertThat(codeRows(s, name)).isEqualTo(1);
        assertThat(revision(s)).as("the code revision moved once").isEqualTo(before + 1);
        String subject = "RELATION_KIND/" + name;
        assertThat(addedRows(s, subject)).isEqualTo(1);
        assertThat(auditRows(s, subject)).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8143")
    @Test
    @DisplayName("SVC-CC-13: eight calls that set the same new code at the same time leave one row and one added audit row; every call that fails ends with DUPLICATE_KEY or VERSION_CONFLICT")
    void cc13_concurrentSetOfANewCode(Scenario s) {
        CommonCodeService service = s.bean(CommonCodeService.class);
        String name = "CC13_" + s.code();
        List<Callable<CodeResult>> calls = IntStream.range(0, CALLS).<Callable<CodeResult>>mapToObj(
                i -> () -> service.set(command(name, "이름 " + i, "Name " + i, 60 + i), TestOwners.OWNER)).toList();

        List<Parallel.Outcome<CodeResult>> outcomes = Parallel.all(calls);

        assertThat(outcomes).allSatisfy(outcome -> assertThat(outcome.failure()).as("no raw exception reaches the caller")
                .satisfiesAnyOf(failure -> assertThat(failure).isNull(),
                        failure -> assertThat(failure).isInstanceOfSatisfying(LedgerException.class,
                                refused -> assertThat(refused.code()).isIn(ConflictCode.DUPLICATE_KEY,
                                        ConflictCode.VERSION_CONFLICT))));
        assertThat(outcomes.stream().filter(Parallel.Outcome::succeeded)).as("at least the call that created it")
                .isNotEmpty();
        assertThat(codeRows(s, name)).isEqualTo(1);
        assertThat(addedRows(s, "RELATION_KIND/" + name)).as("the code was created once").isEqualTo(1);
        CommonCode stored = s.bean(CommonCodeRepository.class).find(CodeGroup.RELATION_KIND, CodeValue.of(name))
                .orElseThrow();
        assertThat(stored.nameEn()).as("the row holds one of the commands").startsWith("Name ");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8144")
    @Test
    @DisplayName("SVC-CC-15: a seed leaves the code that the owner changed as it is, adds the absent code once, and the second seed adds none")
    void cc15_theSecondSeedAddsNone(Scenario s) {
        CommonCodeService service = s.bean(CommonCodeService.class);
        String mine = "CC15A_" + s.code();
        String absent = "CC15B_" + s.code();
        service.set(command(mine, "내 이름", "My name", 77), TestOwners.OWNER);
        List<CodeCommand> seed = List.of(command(mine, "시드 이름", "Seed name", 10),
                command(absent, "빠진 것", "Absent", 11));
        long before = revision(s);

        assertThat(service.seed(seed, TestOwners.OWNER)).as("the first seed adds the absent code only").isEqualTo(1);
        long afterFirst = revision(s);
        assertThat(service.seed(seed, TestOwners.OWNER)).as("the second seed adds none").isZero();

        assertThat(afterFirst).isEqualTo(before + 1);
        assertThat(revision(s)).as("the second seed bumps no revision").isEqualTo(afterFirst);
        CommonCodeRepository codes = s.bean(CommonCodeRepository.class);
        CommonCode kept = codes.find(CodeGroup.RELATION_KIND, CodeValue.of(mine)).orElseThrow();
        assertThat(kept.nameEn()).isEqualTo("My name");
        assertThat(kept.sortOrder()).isEqualTo(77);
        assertThat(codes.find(CodeGroup.RELATION_KIND, CodeValue.of(absent)).orElseThrow().nameEn())
                .isEqualTo("Absent");
        assertThat(codeRows(s, absent)).isEqualTo(1);
        assertThat(addedRows(s, "RELATION_KIND/" + absent)).isEqualTo(1);
        assertThat(auditRows(s, "RELATION_KIND/" + mine)).as("the code of the owner got no audit row from the seed")
                .isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8145")
    @Test
    @DisplayName("SVC-CC-16: a creation whose read saw no row meets the primary key and ends with DUPLICATE_KEY, for addIfAbsent and for set, with one row and one added audit row")
    void cc16_aSimultaneousCreationEndsWithDuplicateKey(Scenario s) {
        CommonCodeService real = s.bean(CommonCodeService.class);
        String name = "CC16_" + s.code();
        String subject = "RELATION_KIND/" + name;
        real.set(command(name, "이름", "Name", 25), TestOwners.OWNER);
        // the repository of the service under test sees no row, as a read that ran before the other call committed would
        CommonCodeRepository blind = new CommonCodeRepository(s.ctx().jdbc()) {
            @Override
            public Optional<VersionedCode> findVersioned(CodeGroup group, CodeValue code) {
                return Optional.empty();
            }
        };
        CommonCodeService service = new CommonCodeService(blind, s.bean(CodeRevisionRepository.class),
                s.bean(OwnerAuditWriter.class), s.bean(LinkRepository.class), s.bean(ProjectAttrRepository.class));
        long before = revision(s);
        CodeCommand other = command(name, "다른 이름", "Other", 99);

        Expect.fails(() -> s.ctx().tx(() -> service.addIfAbsent(other, TestOwners.OWNER)),
                ConflictCode.DUPLICATE_KEY);
        Expect.fails(() -> s.ctx().tx(() -> service.set(other, TestOwners.OWNER)), ConflictCode.DUPLICATE_KEY);

        assertThat(codeRows(s, name)).isEqualTo(1);
        assertThat(addedRows(s, subject)).isEqualTo(1);
        assertThat(auditRows(s, subject)).as("nothing of the two failed calls stays written").isEqualTo(1);
        assertThat(revision(s)).isEqualTo(before);
        assertThat(s.bean(CommonCodeRepository.class).find(CodeGroup.RELATION_KIND, CodeValue.of(name)).orElseThrow()
                .nameEn()).as("the code of the other call is untouched").isEqualTo("Name");
    }
}
