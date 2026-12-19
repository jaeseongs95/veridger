// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.core.convert.ConversionService;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.ui.ConcurrentModel;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;
import org.veridger.admin.console.ProjectCiController.IssueTokenForm;
import org.veridger.admin.console.ProjectCiController.RevokeTokenForm;
import org.veridger.admin.console.ProjectCiController.TrustPolicyForm;
import org.veridger.admin.console.ProjectCiController.TrustStateForm;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.StepUpState;
import org.veridger.application.ci.ProjectCiScreens;
import org.veridger.application.ci.ProjectCiScreens.CreatedCiToken;
import org.veridger.application.oauth.OAuthSettingService;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Unit boundary tests for Admin Web CI & OAuth console components: {@link ProjectCiController},
 * {@link OAuthConsoleFilter}, {@link OAuthPages}, {@link OAuthCeiling}, and {@link ProjectCiPages}.
 */
class CiAndOAuthWebUnitBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");
    private static final OwnerIdentity ACTOR = OwnerIdentity.of("passkey:owner");
    private static final StepUpState VERIFIED = StepUpState.verified(StepUpState.METHOD_PASSKEY, NOW, () -> true);

    @Test
    @DisplayName("ProjectCiController delegates page, issueToken, revokeToken, saveTrustPolicy, and setTrustPolicyState with flash attributes")
    void projectCiControllerDelegation() {
        ProjectCiScreens screens = mock(ProjectCiScreens.class);
        OAuthUiProperties oauthProps = new OAuthUiProperties(true, "https://mcp.example/mcp");
        ProjectCiPages ciPages = new ProjectCiPages();
        Pages pages = mock(Pages.class);
        ProjectCiController controller = new ProjectCiController(screens, oauthProps, ciPages, pages);

        PageModel emptyModel = PageModel.of(Map.of());
        when(screens.page("DEMO", "https://mcp.example/mcp")).thenReturn(emptyModel);
        FailurePage<PageModel> noOpFailure = _ -> {
        };
        when(pages.failure(any(), eq("project-ci"), any(), any())).thenReturn(noOpFailure);

        // GET /projects/DEMO/ci
        assertThat(controller.page("DEMO", VERIFIED, new ConcurrentModel())).isEqualTo("project-ci");
        // ProjectCiPages shows an unverified step-up as unverified
        PageModel unverifiedPage = ciPages.page("DEMO", emptyModel, StepUpState.unverified(StepUpState.METHOD_UNKNOWN));
        assertThat(unverifiedPage.attributes().get("stepUpVerified")).isEqualTo(false);
        assertThat(unverifiedPage.attributes().get("returnTo")).isEqualTo("/projects/DEMO/ci");

        // POST issueToken
        CreatedCiToken created = new CreatedCiToken("ct_1", "nightly", "vdu_12345678", null, "vdu_secret");
        when(screens.issueToken(eq("DEMO"), any(), eq("https://mcp.example/mcp"), eq(ACTOR), any())).thenReturn(created);
        RedirectAttributesModelMap issueFlash = new RedirectAttributesModelMap();
        assertThat(controller.issueToken("DEMO", new IssueTokenForm("nightly", "", "30"), ACTOR, VERIFIED,
                new MockHttpServletRequest(), issueFlash)).isEqualTo("redirect:/projects/{id}/ci");
        assertThat(issueFlash.getAttribute("id")).isEqualTo("DEMO");
        assertThat(issueFlash.getFlashAttributes().get("flashKey")).isEqualTo("flash.ciTokenIssued");

        // POST revokeToken
        RedirectAttributesModelMap revokeFlash = new RedirectAttributesModelMap();
        assertThat(controller.revokeToken("DEMO", new RevokeTokenForm("ct_1"), ACTOR, VERIFIED,
                new MockHttpServletRequest(), revokeFlash)).isEqualTo("redirect:/projects/{id}/ci");
        assertThat(revokeFlash.getAttribute("id")).isEqualTo("DEMO");
        assertThat(revokeFlash.getFlashAttributes().get("flashKey")).isEqualTo("flash.ciTokenRevoked");
        verify(screens).revokeToken(eq("DEMO"), eq("ct_1"), eq("https://mcp.example/mcp"), eq(ACTOR), any());

        // POST saveTrustPolicy
        RedirectAttributesModelMap saveFlash = new RedirectAttributesModelMap();
        assertThat(controller.saveTrustPolicy("DEMO", new TrustPolicyForm("", "", "Main", "https://idp.example",
                "veridger:demo", "repo:acme/*", "", false, false, null, null, "ACTIVE"), ACTOR, VERIFIED,
                new MockHttpServletRequest(), saveFlash)).isEqualTo("redirect:/projects/{id}/ci");
        assertThat(saveFlash.getAttribute("id")).isEqualTo("DEMO");
        assertThat(saveFlash.getFlashAttributes().get("flashKey")).isEqualTo("flash.ciTrustSaved");

        // POST setTrustPolicyState
        RedirectAttributesModelMap stateFlash = new RedirectAttributesModelMap();
        assertThat(controller.setTrustPolicyState("DEMO", new TrustStateForm("tp_1", "PAUSED", "1"), ACTOR, VERIFIED,
                new MockHttpServletRequest(), stateFlash)).isEqualTo("redirect:/projects/{id}/ci");
        assertThat(stateFlash.getAttribute("id")).isEqualTo("DEMO");
        assertThat(stateFlash.getFlashAttributes().get("flashKey")).isEqualTo("flash.ciTrustUpdated");
        verify(screens).setTrustPolicyState(eq("DEMO"), eq("tp_1"), eq("PAUSED"), eq("1"),
                eq("https://mcp.example/mcp"), eq(ACTOR), eq(VERIFIED), any());
    }

    @Test
    @DisplayName("OAuthConsoleFilter, OAuthPages, and OAuthCeiling cover invalid tab/cursor parsing, 2-arg page overload, null stepUp, and ceiling narrowing")
    void consoleFilterPagesAndCeilingBoundaries() {
        // OAuthConsoleFilter: valid tab, unknown tab -> null, valid auditAfter, malformed auditAfter -> null
        OAuthConsoleFilter unknownTabBadCursor = new OAuthConsoleFilter(null, null, null, null, null, null, 25,
                "unknown-tab", null, null, null, null, "not-a-long");
        assertThat(unknownTabBadCursor.normalizedTab()).isNull();
        assertThat(unknownTabBadCursor.query().auditAfterId()).isNull();

        OAuthConsoleFilter validTabGoodCursor = new OAuthConsoleFilter("all", null, null, "all", null, null, 25,
                " ci ", null, null, null, null, " 42 ");
        assertThat(validTabGoodCursor.normalizedTab()).isEqualTo("ci");
        assertThat(validTabGoodCursor.query().auditAfterId()).isEqualTo(42L);

        // OAuthPages: an unverified step-up shows as unverified
        OAuthPages oauthPages = new OAuthPages(new OAuthUiProperties(true, "https://mcp.example/mcp"));
        PageModel screen = PageModel.of(Map.of("clients", List.of()));
        PageModel unverified = oauthPages.page(OAuthConsoleFilter.NONE, screen,
                StepUpState.unverified(StepUpState.METHOD_UNKNOWN));
        assertThat(unverified.attributes().get("stepUpVerified")).isEqualTo(false);

        // OAuthCeiling: UI true + MCP false -> enabled false; UI false -> enabled false; both true -> enabled true
        OAuthCeiling narrowed = new OAuthCeiling(new OAuthUiProperties(true, "https://mcp.example/mcp"),
                new McpOAuthProperties(false, false, null, null));
        assertThat(narrowed.current().enabled()).isFalse();

        OAuthCeiling uiOff = new OAuthCeiling(new OAuthUiProperties(false, "https://mcp.example/mcp"),
                new McpOAuthProperties(true, false, null, null));
        assertThat(uiOff.current().enabled()).isFalse();

        OAuthCeiling bothOn = new OAuthCeiling(new OAuthUiProperties(true, "https://mcp.example/mcp"),
                new McpOAuthProperties(true, true, null, null));
        assertThat(bothOn.current().enabled()).isTrue();
        assertThat(bothOn.current().dcrEnabled()).isTrue();

        // absent settings of the MCP server take the defaults of the console
        OAuthCeiling uiOnly = new OAuthCeiling(new OAuthUiProperties(true, "https://mcp.example/mcp"),
                new McpOAuthProperties(null, false, null, null));
        assertThat(uiOnly.current()).isEqualTo(new OAuthSettingService.YamlCeiling(true, false,
                OAuthSettingService.DEFAULT_DCR_MAX_CLIENTS, OAuthSettingService.DEFAULT_PRUNE_RETENTION));

        // the keys of the MCP server bind to the record by their names
        // a converter of this Binder alone (an editor initializer makes one): the shared one of Boot fills its editors
        // lazily without a lock, test classes run concurrently, and a lost race leaves "no converter" (for example
        // String -> Path) cached for the whole JVM
        MapConfigurationPropertySource source = new MapConfigurationPropertySource(Map.of("ledger.mcp.oauth.enabled", "false",
                "ledger.mcp.oauth.dcr-enabled", "true", "ledger.mcp.oauth.dcr-max-clients", "5",
                "ledger.mcp.oauth.prune-retention", "2d"));
        McpOAuthProperties bound = new Binder(List.of(source), null, (ConversionService) null, editors -> { })
                .bind("ledger.mcp.oauth", McpOAuthProperties.class).get();
        assertThat(bound).isEqualTo(new McpOAuthProperties(false, true, 5, Duration.ofDays(2)));
    }
}
