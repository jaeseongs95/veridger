// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.TestBeans;
import org.veridger.application.tests.MilestoneVerdicts;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.DefaultProjectRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.ProjectAttrRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.database.repository.WorkRuleReadRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CodeCatalog;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.StateGroup;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;

/** Which states of records go with a page of the common codes. */
@VeridgerKind("UNIT")
class StateListingTest {

    private static final Map<StateGroup, Enum<?>[]> ENUMS = Map.of(
            StateGroup.ISSUE_STATUS, IssueStatus.values(),
            StateGroup.SPEC_STATUS, SpecStatus.values(),
            StateGroup.TASK_STATE, TaskState.values(),
            StateGroup.ADR_STATUS, AdrStatus.values(),
            StateGroup.MILESTONE_STATUS, MilestoneStatus.values(),
            StateGroup.TEST_CASE_STATE, TestCaseState.values());

    private static CommonCode category(String code, int sortOrder) {
        return new CommonCode(CodeGroup.ISSUE_CATEGORY, CodeValue.of(code), code, code, null, null, sortOrder,
                CodeState.ACTIVE, null, AuthorId.OWNER);
    }

    private static CatalogService.CodesWithStates codes(@Nullable String group, @Nullable Integer maxRows,
            @Nullable String cursor) {
        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        CodeCatalog categories = new CodeCatalog(CodeGroup.ISSUE_CATEGORY,
                List.of(category("FIRST", 1), category("SECOND", 2)));
        when(codes.catalog(CodeGroup.ISSUE_CATEGORY)).thenReturn(categories);
        when(codes.catalogs()).thenReturn(Map.of(CodeGroup.ISSUE_CATEGORY, categories));
        CatalogService catalog = TestBeans.assemble(CatalogService.class, List.of(mock(ProjectRepository.class), codes,
                mock(MilestoneRepository.class),
                mock(VerificationRepository.class), mock(ProjectAttrRepository.class),
                mock(WorkRuleReadRepository.class), mock(DefaultProjectRepository.class), mock(MilestoneVerdicts.class)));
        return catalog.codesWithStates(new CatalogService.CodesQuery(group, null, maxRows, cursor));
    }

    private static List<CatalogService.KindState> states(@Nullable String group) {
        return codes(group, null, null).states();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8848")
    @Test
    @DisplayName("the first page carries every state of every kind, a group filter keeps its own, and later pages none")
    void theStatesGoWithTheFirstPageAndFollowTheGroup() {
        List<CatalogService.KindState> every = states(null);

        assertThat(ENUMS).containsOnlyKeys(StateGroup.values());
        for (StateGroup group : StateGroup.values()) {
            assertThat(every).filteredOn(kindState -> kindState.group() == group)
                    .extracting(kindState -> kindState.state().code())
                    .containsExactlyElementsOf(Arrays.stream(ENUMS.get(group)).map(Enum::name).toList());
        }
        assertThat(states("ISSUE_STATUS")).extracting(CatalogService.KindState::group)
                .containsOnly(StateGroup.ISSUE_STATUS);
        assertThat(states("ISSUE_CATEGORY")).isEmpty();

        String next = codes(null, 1, null).page().nextCursor();
        assertThat(next).isNotNull();
        CatalogService.CodesWithStates later = codes(null, 1, next);
        assertThat(later.page().items()).extracting(CatalogService.CodeView::code).containsExactly("SECOND");
        assertThat(later.states()).isEmpty();
        assertThatThrownBy(() -> codes("ISSUE_STATUS", null, "a-later-page"))
                .isInstanceOfSatisfying(ValidationException.class, refused ->
                        assertThat(refused.issues().getFirst().reason()).isEqualTo(ValidationReason.CURSOR_DAMAGED));
    }
}
