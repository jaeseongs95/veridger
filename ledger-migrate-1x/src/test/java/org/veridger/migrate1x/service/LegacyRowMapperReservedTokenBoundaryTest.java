// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.LinkKind;
import org.veridger.migrate1x.database.LegacyRow;
import org.veridger.migrate1x.database.LegacyTable;

/** Boundary tests for {@link LegacyRowMapper} reserved relation token rejection. */
class LegacyRowMapperReservedTokenBoundaryTest {

    @Test
    @DisplayName("Mapping DEFECT_RELATION rejects the reserved issue_rule link token")
    void issueRelationRejectsReservedIssueRuleLinkToken() {
        LegacyRowMapper mapper = new LegacyRowMapper();
        Map<String, @Nullable Object> values = new LinkedHashMap<>();
        values.put("a", "P1-D-0001");
        values.put("b", "P1-D-0002");
        values.put("kind", LinkKind.ISSUE_RULE.token());
        values.put("created_by", "agent:claude:s1");

        Map<String, org.veridger.migrate1x.database.ColumnRule> rules = Map.of(
                "a", new org.veridger.migrate1x.database.ColumnRule(false, 120),
                "b", new org.veridger.migrate1x.database.ColumnRule(false, 120),
                "kind", new org.veridger.migrate1x.database.ColumnRule(false, 64),
                "created_by", new org.veridger.migrate1x.database.ColumnRule(false, 200));

        LegacyRowMapper.Mapped mapped = mapper.map(
                LegacyTable.DEFECT_RELATION, new LegacyRow(values), rules, new ImportCounters());

        assertThat(mapped.violations())
                .anySatisfy(violation -> {
                    assertThat(violation.column()).isEqualTo("kind");
                    assertThat(violation.reason()).isEqualTo(ValidationReason.RESERVED_LINK_TOKEN);
                });
    }
}
