// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.AdrReadService;
import org.veridger.application.write.AdrService;

/** ADR-46: the decision record list of a console that has no active project reads no record and has no page. */
@VeridgerKind("UNIT")
class AdrScreensNoProjectTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6010")
    @Test
    @DisplayName("ADR-46: with no active project the list has the project choice only: no page, no session, and no record is read")
    void noProjectNoPage() {
        ChoiceLists choices = mock(ChoiceLists.class);
        ChoiceLists.ProjectChoice none = new ChoiceLists.ProjectChoice(List.of(), null, null, false);
        when(choices.project(any())).thenReturn(none);
        AdrReadService reads = mock(AdrReadService.class);
        AdrScreens screens = new AdrScreens(choices, reads, mock(AdrService.class), mock(PageSessions.class));

        ListScreens.ListScreen<AdrReadService.AdrItem> screen = screens.list(new AdrScreens.AdrRequest(null, null, null, 50,
                null));

        assertThat(screen.choice()).isSameAs(none);
        assertThat(screen.page()).isNull();
        assertThat(screen.sessions()).isNull();
        verify(reads, never()).list(any());
    }
}
