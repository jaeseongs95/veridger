// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.history.HistoryKey;
import org.veridger.domain.model.CriterionLink;
import org.veridger.domain.model.SpecTaskLink;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/**
 * The history page links a composite row (a link or a deliverable) to the record that the row's {@code owner_key} names, or,
 * for a row without one, to the record its key names in exactly one way; a key that can be read more ways gets no link. The
 * keys are built by {@link HistoryKey}, as the writes build them.
 */
@VeridgerKind("UNIT")
class HistoryItemHrefTest {

    private final Links links = new Links();

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7305")
    @Test
    @DisplayName("a link row of a spec or criterion whose id holds '|' links to that spec or criterion through its owner_key")
    void linkRowOfIdWithBarLinksToItsOwner() {
        SpecTaskLink specTask = new SpecTaskLink(SpecId.of("S|1"), TaskId.of("T"));
        assertThat(links.historyItemHref("spec_task", HistoryKey.entityId(specTask), HistoryKey.owner(specTask)))
                .isEqualTo("/specs/detail?id=S%7C1");

        CriterionLink toIssue = CriterionLink.toIssue(CriterionId.of("C|1"), IssueId.of("P-I-0001"));
        assertThat(links.historyItemHref("criterion_link", HistoryKey.entityId(toIssue), HistoryKey.owner(toIssue)))
                .isEqualTo("/criteria/detail?id=C%7C1");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7306")
    @Test
    @DisplayName("a deliverable row of a spec or task whose id holds '@' links to that spec or task, with or without owner_key")
    void deliverableRowOfIdWithAtLinksToItsTarget() {
        String specKey = HistoryKey.deliverableEntityId("spec", "S@pr:1", "commit", "abc");
        assertThat(links.historyItemHref("deliverable", specKey, "S@pr:1")).isEqualTo("/specs/detail?id=S%40pr%3A1");

        // a key whose only '@' followed by a kind and ':' ends the task id is read one way without the owner too
        String taskKey = HistoryKey.deliverableEntityId("task", "T@x", "commit", "abc");
        assertThat(links.historyItemHref("deliverable", taskKey, null)).isEqualTo("/tasks/detail?id=T%40x");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7307")
    @Test
    @DisplayName("a composite row without owner_key whose key can be read more than one way gets no link")
    void ambiguousRowWithoutOwnerGetsNoLink() {
        // spec "S" and task "1|T", or spec "S|1" and task "T"
        assertThat(links.historyItemHref("spec_task", "S|1|T", null)).isNull();
        // criterion "C" and task "1|P-I-0001", or criterion "C|1" and issue "P-I-0001": the key does not say which kind
        assertThat(links.historyItemHref("criterion_link", "C|1|P-I-0001", null)).isNull();
        // spec "S" with the reference "pr:1@commit:abc", or spec "S@pr:1" with the reference "abc"
        assertThat(links.historyItemHref("deliverable", "spec:S@pr:1@commit:abc", null)).isNull();
        // the two-argument form is the same reading without an owner
        assertThat(links.historyItemHref("spec_task", "S|1|T")).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7308")
    @Test
    @DisplayName("a row whose key does not start with its owner_key gets no link")
    void ownerThatTheKeyDoesNotStartWithGetsNoLink() {
        assertThat(links.historyItemHref("spec_task", "S|1|T", "X")).isNull();
        assertThat(links.historyItemHref("deliverable", "spec:S@pr:1@commit:abc", "X")).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7309")
    @Test
    @DisplayName("a link row of a decision record links to the record, from its owner_key or from the key of fixed syntax")
    void adrLinkRowLinksToTheRecord() {
        assertThat(links.historyItemHref("adr_link", "P-ADR-0001|spec:S|1", "P-ADR-0001")).isEqualTo("/adrs/P-ADR-0001");
        assertThat(links.historyItemHref("adr_link", "P-ADR-0001|spec:S|1", null)).isEqualTo("/adrs/P-ADR-0001");
    }
}
