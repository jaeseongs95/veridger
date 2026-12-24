// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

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
import org.veridger.database.repository.CodeRevisionRepository;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.LinkRepository;
import org.veridger.database.repository.ProjectAttrRepository;
import org.veridger.database.repository.VersionedCode;
import org.veridger.domain.error.ConflictCode;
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

    private static CodeCommand command(String name) {
        return new CodeCommand("RELATION_KIND", name, "이름", "Name", null, null, 25, null);
    }

    private static long codeRows(Scenario s, String name) {
        return s.ctx().jdbc().sql("SELECT COUNT(*) FROM common_code WHERE code = ?").param(name).query(Long.class).single();
    }

    private static long auditRows(Scenario s, String subject) {
        return s.ownerAuditCountForSubject(subject);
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
