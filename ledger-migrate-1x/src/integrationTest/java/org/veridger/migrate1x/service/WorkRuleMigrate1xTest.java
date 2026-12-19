// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.migrate1x.fixture.LegacyFixtures;
import org.veridger.migrate1x.fixture.LegacyLedger;
import org.veridger.migrate1x.support.ImportRunners;
import org.veridger.testing.TestOwners;

/**
 * Verifies work-rule backfill and pre-import guards during 1.x import:
 * <ul>
 *   <li>Every imported project receives a {@code code_namespace}, PROJECT {@code work_rule_set}, and rev-0
 *       {@code project_rules_head}, and creating a shared set with an imported project's code fails
 *       {@code DUPLICATE_KEY}.</li>
 *   <li>Pre-existing rows in {@code code_namespace} (or any work-rule data table) refuse the import with
 *       {@code DUPLICATE_KEY}.</li>
 *   <li>A legacy database containing {@code RELATION_KIND/issue_rule} refuses import with
 *       {@code VALIDATION_FAILED} ({@code RESERVED_LINK_TOKEN}).</li>
 * </ul>
 */
class WorkRuleMigrate1xTest {

    @Test
    @DisplayName("importLegacy backfills code_namespace, PROJECT work_rule_set, and rev-0 head for every imported project")
    void importLegacyBackfillsWorkRulesAndEnforcesNamespace() {
        try (LegacyLedger legacy = LegacyFixtures.rich()) {
            ImportRunners.importing(legacy, legacy.reader(), ctx -> {
                ctx.bean(LegacyImportService.class).importLegacy(TestOwners.OWNER);

                List<String> projectIds = ctx.jdbc()
                        .sql("SELECT id FROM project ORDER BY id").query((rs, _) -> rs.getString("id")).list();
                List<String> projectCodes = ctx.jdbc()
                        .sql("SELECT code FROM project ORDER BY code").query((rs, _) -> rs.getString("code")).list();
                assertThat(projectIds).isNotEmpty();

                long nsCount = ctx.jdbc().sql("SELECT COUNT(*) FROM code_namespace WHERE kind = 'PROJECT'")
                        .query(Long.class).single();
                long setCount = ctx.jdbc().sql("SELECT COUNT(*) FROM work_rule_set WHERE kind = 'PROJECT'")
                        .query(Long.class).single();
                long headCount = ctx.jdbc().sql("SELECT COUNT(*) FROM project_rules_head WHERE rev_no = 0")
                        .query(Long.class).single();

                assertThat(nsCount).isEqualTo(projectIds.size());
                assertThat(setCount).isEqualTo(projectIds.size());
                assertThat(headCount).isEqualTo(projectIds.size());

                // Shared set colliding with an imported project code must fail DUPLICATE_KEY
                String importedCode = projectCodes.getFirst();
                assertThatThrownBy(() -> ctx.bean(WorkRuleSetService.class)
                        .addSharedSet(importedCode, "Colliding Set", TestOwners.OWNER))
                        .isInstanceOfSatisfying(ConflictException.class,
                                e -> assertThat(e.code()).isEqualTo(ConflictCode.DUPLICATE_KEY));
            });
        }
    }

    @Test
    @DisplayName("importLegacy refuses when code_namespace already contains a row")
    void importLegacyRefusesWhenCodeNamespaceOccupied() {
        try (LegacyLedger legacy = LegacyFixtures.rich()) {
            ImportRunners.importing(legacy, legacy.reader(), ctx -> {
                ctx.jdbc().sql("INSERT INTO code_namespace (code, kind) VALUES ('EXIST', 'SHARED')").update();
                assertThatThrownBy(() -> ctx.bean(LegacyImportService.class).importLegacy(TestOwners.OWNER))
                        .isInstanceOfSatisfying(ConflictException.class, e -> {
                            assertThat(e.code()).isEqualTo(ConflictCode.DUPLICATE_KEY);
                            assertThat(e.args().getFirst()).contains("code_namespace");
                        });
            });
        }
    }

    @Test
    @DisplayName("importLegacy refuses a legacy database containing RELATION_KIND/issue_rule")
    void importLegacyRefusesReservedIssueRuleRelationKind() {
        try (LegacyLedger legacy = LegacyFixtures.rich()) {
            legacy.insert("common_code",
                    "code_group", "RELATION_KIND",
                    "code", "issue_rule",
                    "name_ko", "규칙",
                    "name_en", "Issue Rule",
                    "description_ko", "",
                    "description_en", "",
                    "sort_order", 99,
                    "active", true,
                    "created_by", "user:owner");
            ImportRunners.importing(legacy, legacy.reader(), ctx -> assertThatThrownBy(
                    () -> ctx.bean(LegacyImportService.class).importLegacy(TestOwners.OWNER))
                    .isInstanceOfSatisfying(ValidationException.class, e -> {
                        assertThat(e.code()).isEqualTo(ValidationCode.VALIDATION_FAILED);
                        assertThat(e.issues()).anyMatch(i -> i.reason() == ValidationReason.RESERVED_LINK_TOKEN);
                    }));
        }
    }
}
