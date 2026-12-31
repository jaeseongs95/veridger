// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.HistoryRedaction.Shown;
import org.veridger.application.support.TestBeans;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.EntityLookupRepository.Found;
import org.veridger.database.repository.EntityLookupRepository.TypedFound;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.ProjectId;
import tools.jackson.databind.json.JsonMapper;

@VeridgerKind("UNIT")
class HistoryRedactionTest {

    private static final Set<ProjectId> READABLE = Set.of(ProjectId.of("here"));

    private final EntityLookupRepository lookup = mock(EntityLookupRepository.class);
    private final HistoryRedaction redaction = TestBeans.assemble(HistoryRedaction.class, List.of(lookup,
            JsonMapper.builder().build()));

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7650")
    @Test
    @DisplayName("the records that a page names are looked up at once, and each row is judged by its own record")
    void oneLookupForAPage() {
        when(lookup.findAny(any())).thenReturn(List.of(found(HistoryEntity.TASK, "H-T-0001", "here"),
                found(HistoryEntity.TASK, "O-T-0001", "other"), found(HistoryEntity.ISSUE, "O-I-0001", "other")));

        Map<Long, Shown> shown = redaction.forReaderOf(READABLE, List.of(
                row(1, HistoryEntity.ISSUE_TASK, "H-I-0001|H-T-0001", "H-I-0001", "{}", null),
                row(2, HistoryEntity.ISSUE_TASK, "H-I-0001|O-T-0001", "H-I-0001", "{}", null),
                row(3, HistoryEntity.ISSUE, "H-I-0001", null, "{\"merged_into\":[null,\"O-I-0001\"]}", null)), true);

        assertThat(shown.get(1L).entityId()).isEqualTo("H-I-0001|H-T-0001");
        assertThat(shown.get(2L).entityId()).isEqualTo("H-I-0001|(hidden)");
        assertThat(shown.get(3L).changes().text()).isEqualTo("{\"merged_into\":[null,\"(hidden)\"]}");
        verify(lookup, times(1)).findAny(Set.of("H-T-0001", "O-T-0001", "O-I-0001"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7651")
    @Test
    @DisplayName("a text that holds the hidden id stays as it was written, in the changes and in before_data")
    void textsStay() {
        when(lookup.findAny(any())).thenReturn(List.of(found(HistoryEntity.ISSUE, "O-I-0001", "other")));

        Shown shown = redaction.forReaderOf(READABLE, List.of(row(1, HistoryEntity.ISSUE, "H-I-0001", null,
                "{\"title\":[\"O-I-0001\",\"see O-I-0001\"],\"merged_into\":[\"O-I-0001\",null]}",
                "{\"title\":\"O-I-0001\",\"merged_into\":\"O-I-0001\"}")), true).get(1L);

        assertThat(shown.changes().text())
                .isEqualTo("{\"title\":[\"O-I-0001\",\"see O-I-0001\"],\"merged_into\":[\"(hidden)\",null]}");
        assertThat(shown.before()).isEqualTo(new JsonDocument("{\"title\":\"O-I-0001\",\"merged_into\":\"(hidden)\"}"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7652")
    @Test
    @DisplayName("a criterion that came from a hidden project hides that project and its milestone there, and keeps every other field")
    void theProjectAndTheMilestoneThatACriterionCameFrom() {
        Shown shown = redaction.forReaderOf(READABLE, List.of(row(1, HistoryEntity.CRITERION, "C-1", null,
                "{\"project_id\":[\"other\",\"here\"]}",
                "{\"id\":\"C-1\",\"project_id\":\"other\",\"goal_label\":null,\"version\":3,\"milestone_id\":\"m-1\"}")), true).get(1L);

        assertThat(shown.changes().text()).isEqualTo("{\"project_id\":[\"(hidden)\",\"here\"]}");
        assertThat(shown.before()).isEqualTo(new JsonDocument("{\"id\":\"C-1\",\"project_id\":\"(hidden)\",\"goal_label\":null,"
                + "\"version\":3,\"milestone_id\":\"(hidden)\"}"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7653")
    @Test
    @DisplayName("a link whose key can be read in two ways, or whose far end is gone, is hidden rather than guessed")
    void whatCannotBeJudgedIsHidden() {
        when(lookup.findAny(any())).thenReturn(List.of());

        Map<Long, Shown> shown = redaction.forReaderOf(READABLE, List.of(
                row(1, HistoryEntity.SPEC_TASK, "a|b|c", null, "{}", null),
                row(2, HistoryEntity.SPEC_TASK, "a|b", null, "{}", null)), false);

        assertThat(shown.get(1L).entityId()).isEqualTo("(hidden)");
        assertThat(shown.get(2L).entityId()).isEqualTo("a|(hidden)");
    }

    private static TypedFound found(HistoryEntity entity, String id, String project) {
        return new TypedFound(entity, new Found(id, project, "OPEN", 1, null));
    }

    private static HistoryEntry row(long id, HistoryEntity entity, String entityId, @Nullable String owner, String changes,
            @Nullable String before) {
        return new HistoryEntry(id, Instant.EPOCH, AuthorId.of("claude:s1"), "ledger_author", ActorAssurance.DECLARED, entity,
                entityId, before == null ? HistoryOp.LINK : HistoryOp.EDIT, null, null, new JsonDocument(changes),
                before == null ? null : new JsonDocument(before), "a reason that is long enough", null, null, null,
                new OperationKey("op"), null, null, owner, "here");
    }
}
