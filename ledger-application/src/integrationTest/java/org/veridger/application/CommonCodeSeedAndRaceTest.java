// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestBeans;
import org.veridger.database.repository.CodeRevisionRepository;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.repository.ProjectAttrRepository;
import org.veridger.database.repository.VersionedCode;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.value.CodeValue;
import org.veridger.testing.TestOwners;

/**
 * SVC-CC-15 and SVC-CC-16 (TXF-002, TXF-003): the second seed, and a creation whose read saw no row. The other cases of the
 * code lists are in {@link CommonCodeTest}.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class CommonCodeSeedAndRaceTest {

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
    @DisplayName("SVC-CC-16: a creation whose read saw no row meets the primary key and ends with DUPLICATE_KEY "
            + "naming the code, for addIfAbsent and for set, with one row and one added audit row")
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
        CommonCodeService service = TestBeans.assemble(CommonCodeService.class, List.of(blind,
                s.bean(CodeRevisionRepository.class), s.bean(OwnerAuditWriter.class), s.bean(LinkRepository.class),
                s.bean(ProjectAttrRepository.class)));
        long before = revision(s);
        CodeCommand other = command(name, "다른 이름", "Other", 99);

        assertThat(Expect.failure(() -> s.ctx().tx(() -> service.addIfAbsent(other, TestOwners.OWNER)),
                ConflictCode.DUPLICATE_KEY).args()).containsExactly("common_code", subject);
        assertThat(Expect.failure(() -> s.ctx().tx(() -> service.set(other, TestOwners.OWNER)),
                ConflictCode.DUPLICATE_KEY).args()).containsExactly("common_code", subject);

        assertThat(codeRows(s, name)).isEqualTo(1);
        assertThat(addedRows(s, subject)).isEqualTo(1);
        assertThat(auditRows(s, subject)).as("nothing of the two failed calls stays written").isEqualTo(1);
        assertThat(revision(s)).isEqualTo(before);
        assertThat(s.bean(CommonCodeRepository.class).find(CodeGroup.RELATION_KIND, CodeValue.of(name)).orElseThrow()
                .nameEn()).as("the code of the other call is untouched").isEqualTo("Name");
    }
}
