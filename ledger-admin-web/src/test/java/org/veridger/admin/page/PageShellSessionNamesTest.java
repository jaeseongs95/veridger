// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.page;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.info.BuildProperties;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.app.AdminMode;
import org.veridger.admin.app.LedgerSourceProperties;
import org.veridger.admin.console.OAuthUiProperties;
import org.veridger.admin.web.ViewModeService;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.admin.SessionAliasService;
import org.veridger.application.attachment.AttachmentPanels;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.model.LedgerSession.Flag;
import tools.jackson.databind.json.JsonMapper;

/** The names of the session authors that a page is told: those whose IDs the page holds, read together. */
@VeridgerKind("UNIT")
class PageShellSessionNamesTest {

    private static final Instant OPENED = Instant.parse("2026-11-01T00:00:00Z");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7315")
    @Test
    @DisplayName("a page is told the names of the sessions whose IDs stand anywhere in it, read with one query for each ID once; "
            + "an author that is no session is not looked up, and nothing else of the sessions is read")
    void theSessionsOfAPageAreReadTogether() {
        ChoiceLists choices = mock(ChoiceLists.class);
        SessionAliasService sessions = mock(SessionAliasService.class);
        when(sessions.sessionsFor(List.of("claude:s1", "codex:s2"))).thenReturn(List.of(
                new LedgerSession("claude:s1", 1L, "Alpha", Flag.YES, Flag.NO, 0L, OPENED),
                new LedgerSession("codex:s2", 1L, null, Flag.YES, Flag.NO, 0L, null)));
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("choices", choices);
        beans.addBean("sessions", sessions);
        PageShell shell = new PageShell(AdminMode.CONSOLE,
                new LedgerSourceProperties(LedgerSourceProperties.PUBLIC_REPOSITORY),
                new OAuthUiProperties(false, "http://127.0.0.1:8765/mcp"), new ViewModeService(new ServerProperties()),
                beans.getBeanProvider(ChoiceLists.class), beans.getBeanProvider(SessionAliasService.class),
                beans.getBeanProvider(AttachmentPanels.class), new BuildProperties(new Properties()));
        List<Object> page = List.of(Map.of("by", "claude:s1"), Map.of("record", Map.of("owner", "codex:s2")),
                Map.of("by", "claude:s1"), "user:owner");
        try {
            SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated("owner",
                    null, List.of(new SimpleGrantedAuthority("ROLE_OWNER"))));

            Object told = shell.of("issues", JsonMapper.shared().valueToTree(page), new MockHttpServletRequest(),
                    Locale.ENGLISH).get("sessions");

            assertThat(told).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST).containsExactlyInAnyOrder(
                    new PageShell.SessionName("claude:s1", 1L, "Alpha", 0L, OPENED.toString()),
                    new PageShell.SessionName("codex:s2", 1L, null, 0L, null));
        } finally {
            SecurityContextHolder.clearContext();
        }
        verify(sessions).sessionsFor(List.of("claude:s1", "codex:s2"));
        verifyNoMoreInteractions(sessions);
    }
}
