// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import org.junit.jupiter.api.AutoClose;
import org.springframework.beans.factory.BeanFactory;
import org.veridger.admin.AdminTestBeans;
import org.veridger.domain.value.FilterValues;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.console.ProjectCiController.IssueTokenForm;
import org.veridger.admin.console.ProjectCiController.RevokeTokenForm;
import org.veridger.admin.console.ProjectCiController.TrustPolicyForm;
import org.veridger.admin.console.ProjectCiController.TrustStateForm;
import org.veridger.admin.reauth.StepUpReauthResolver;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.StepUpState;
import org.veridger.application.ci.ProjectCiScreens;
import org.veridger.application.ci.ProjectCiScreens.CreatedCiToken;
import org.veridger.application.oauth.OAuthScreens;
import org.veridger.application.oauth.OAuthSettingService;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Unit boundary tests for Admin Web CI & OAuth console components: {@link ProjectCiController},
 * {@link OAuthConsoleFilter}, {@link OAuthPages}, {@link OAuthCeiling}, and {@link ProjectCiPages}.
 */
@VeridgerKind("UNIT")
class CiAndOAuthWebUnitBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");
    private static final OwnerIdentity ACTOR = OwnerIdentity.of("passkey:owner");
    private static final StepUpState VERIFIED = StepUpState.verified(StepUpState.METHOD_PASSKEY, NOW, () -> true);

    @AutoClose
    private final AdminTestBeans beans = new AdminTestBeans();

    /** The console on the audit tab, at the audit cursor {@code auditAfter}. */
    private static OAuthConsoleFilter auditCursor(String auditAfter) {
        return new OAuthConsoleFilter(null, null, null, null, null, null, 25, "audit", null, null, null, null,
                auditAfter, null, null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5992")
    @Test
    @DisplayName("ProjectCiController delegates page, issueToken, revokeToken, saveTrustPolicy, and setTrustPolicyState with flash attributes")
    void projectCiControllerDelegation() {
        ProjectCiScreens screens = mock(ProjectCiScreens.class);
        OAuthUiProperties oauthProps = new OAuthUiProperties(true, "https://mcp.example/mcp");
        Pages pages = mock(Pages.class);
        StepUpReauthResolver stepUps = mock(StepUpReauthResolver.class);
        BeanFactory console = ciAndOAuthPages(screens, oauthProps, pages, stepUps);
        ProjectCiPages ciPages = console.getBean(ProjectCiPages.class);
        ProjectCiController controller = console.getBean(ProjectCiController.class);

        PageModel emptyModel = PageModel.of(Map.of());
        when(screens.page("DEMO", "https://mcp.example/mcp")).thenReturn(emptyModel);
        FailurePage<PageModel> noOpFailure = _ -> {
        };
        when(pages.failure(any(), eq("project-ci"), any(), any())).thenReturn(noOpFailure);
        ModelAndView shown = new ModelAndView("project-ci");
        when(pages.page(eq("project-ci"), any())).thenReturn(shown);

        // GET /projects/DEMO/ci
        assertThat(controller.page("DEMO", VERIFIED)).isSameAs(shown);
        // ProjectCiPages shows an unverified step-up as unverified
        PageModel unverifiedPage = ciPages.page("DEMO", emptyModel, StepUpState.unverified(StepUpState.METHOD_UNKNOWN));
        assertThat(unverifiedPage.attributes().get("stepUpVerified")).isEqualTo(false);
        assertThat(unverifiedPage.attributes().get("returnTo")).isEqualTo("/projects/DEMO/ci");

        // POST issueToken
        CreatedCiToken created = new CreatedCiToken("ct_1", "nightly", "vdu_12345678", null, "vdu_secret");
        when(screens.issueToken(eq("DEMO"), any(), eq("https://mcp.example/mcp"), eq(ACTOR), any())).thenReturn(created);
        RedirectAttributesModelMap issueFlash = new RedirectAttributesModelMap();
        assertThat(controller.issueToken("DEMO", new IssueTokenForm("nightly", "", "30"), ACTOR,
                new MockHttpServletRequest(), issueFlash)).isEqualTo("redirect:/projects/{id}/ci");
        assertThat(issueFlash.getAttribute("id")).isEqualTo("DEMO");
        assertThat(issueFlash.getFlashAttributes().get("flashKey")).isEqualTo("flash.ciTokenIssued");

        // POST revokeToken
        RedirectAttributesModelMap revokeFlash = new RedirectAttributesModelMap();
        assertThat(controller.revokeToken("DEMO", new RevokeTokenForm("ct_1"), ACTOR,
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7300")
    @Test
    @DisplayName("the page of a refused CI or OAuth action reads the step-up state when it is rendered: an action that spent the "
            + "proof and was refused after it shows the session as not verified, never the state the request started with")
    void theRefusalPageShowsTheStepUpOfTheSessionAfterTheAction() {
        Pages pages = mock(Pages.class);
        StepUpReauthResolver stepUps = mock(StepUpReauthResolver.class);
        MockHttpServletRequest request = new MockHttpServletRequest();
        // the action spent the proof: the session has none when the page is rendered
        when(stepUps.resolve(request)).thenReturn(StepUpState.unverified(StepUpState.METHOD_PASSKEY));
        PageModel screen = PageModel.of(Map.of());

        BeanFactory console = ciAndOAuthPages(mock(ProjectCiScreens.class),
                new OAuthUiProperties(true, "https://mcp.example/mcp"), pages, stepUps);
        ArgumentCaptor<UnaryOperator<PageModel>> ciPage = pageOf(pages, "project-ci");
        console.getBean(ProjectCiController.class).saveTrustPolicy("DEMO", new TrustPolicyForm("", "", "Main",
                "https://idp.example", "veridger:demo", "repo:acme/*", "", false, false, null, null, "ACTIVE"), ACTOR,
                VERIFIED, request, new RedirectAttributesModelMap());
        assertThat(ciPage.getValue().apply(screen).attributes()).containsEntry("stepUpVerified", false);

        ArgumentCaptor<UnaryOperator<PageModel>> oauthPage = pageOf(pages, "oauth");
        console.getBean(OAuthClientsController.class)
                .updateSetting(new OAuthClientsController.SettingForm("RUNNING", null, null, null, null, null, null), ACTOR,
                        VERIFIED, request, new RedirectAttributesModelMap());
        assertThat(oauthPage.getValue().apply(screen).attributes()).containsEntry("stepUpVerified", false);
    }

    /** The CI and OAuth controllers as Spring connects them, the OAuth server of the MCP server switched on. */
    private BeanFactory ciAndOAuthPages(ProjectCiScreens screens, OAuthUiProperties ui, Pages pages,
            StepUpReauthResolver stepUps) {
        return beans.open(givens -> {
            givens.registerBean(ProjectCiScreens.class, () -> screens);
            givens.registerBean(OAuthScreens.class, () -> mock(OAuthScreens.class));
            givens.registerBean(OAuthUiProperties.class, () -> ui);
            givens.registerBean(McpOAuthProperties.class, () -> new McpOAuthProperties(true, true, null, null));
            givens.registerBean(McpOAuthTokenProperties.class, () -> new McpOAuthTokenProperties(null, null));
            givens.registerBean(Pages.class, () -> pages);
            givens.registerBean(StepUpReauthResolver.class, () -> stepUps);
        }, AdminTestBeans.CiAndOAuthPages.class);
    }

    /** Captures the page that {@code pages} renders for a refusal of {@code view}. */
    private static ArgumentCaptor<UnaryOperator<PageModel>> pageOf(Pages pages, String view) {
        ArgumentCaptor<UnaryOperator<PageModel>> page = ArgumentCaptor.captor();
        FailurePage<PageModel> none = _ -> {
        };
        when(pages.failure(any(), eq(view), any(), page.capture())).thenReturn(none);
        return page;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8612")
    @Test
    @DisplayName("the audit records are narrowed to one action of the tab and to a period it offers, the next page keeps both, "
            + "and anything else is refused")
    void auditFiltersAreReadKeptAndChecked() {
        OAuthConsoleFilter narrowed = new OAuthConsoleFilter(null, null, null, null, null, null, 25, "audit", null, null,
                null, null, null, List.of(" OAUTH_GRANT_REVOKED "), " 30 ");
        assertThat(narrowed.query().auditAction()).containsExactly(OwnerAction.OAUTH_GRANT_REVOKED);
        assertThat(narrowed.query().auditDays()).isEqualTo(30);
        assertThat(narrowed.auditNextHref(7L)).contains("auditAction=OAUTH_GRANT_REVOKED").contains("auditDays=30")
                .contains("auditAfter=7");
        assertThat(OAuthConsoleFilter.returnedTo("/oauth?tab=audit&auditAction=OAUTH_GRANT_REVOKED&auditDays=7").query())
                .extracting(OAuthScreens.ConsoleQuery::auditAction, OAuthScreens.ConsoleQuery::auditDays)
                .containsExactly(List.of(OwnerAction.OAUTH_GRANT_REVOKED), 7);
        assertThat(OAuthConsoleFilter.NONE.query().auditAction()).isEmpty();
        assertThat(OAuthConsoleFilter.NONE.query().auditDays()).isNull();

        // an action that the tab does not show, and a period it does not offer, are refused rather than read as all
        for (String action : List.of("PROJECT_ADDED", "nothing")) {
            assertRefused(auditNarrowed(action, null), "auditAction", action);
        }
        for (String days : List.of("5", "week")) {
            assertRefused(auditNarrowed(null, days), "auditDays", days);
        }
    }

    private static OAuthConsoleFilter auditNarrowed(@Nullable String action, @Nullable String days) {
        return new OAuthConsoleFilter(null, null, null, null, null, null, 25, "audit", null, null, null, null, null, FilterValues.one(action),
                days);
    }

    private static void assertRefused(OAuthConsoleFilter filter, String path, String value) {
        assertThatThrownBy(filter::query).as(value).isInstanceOfSatisfying(ValidationException.class,
                error -> assertThat(error.issues()).singleElement().satisfies(issue -> {
                    assertThat(issue.path()).isEqualTo(path);
                    assertThat(issue.reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE);
                }));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0123")
    @Test
    @DisplayName("OAuthConsoleFilter, OAuthPages, and OAuthCeiling cover an unknown tab, the audit cursor (read, or refused "
            + "when it is no id), an unverified step-up, and ceiling narrowing")
    void consoleFilterPagesAndCeilingBoundaries() {
        // OAuthConsoleFilter: valid tab, unknown tab -> null, valid auditAfter, no auditAfter -> the first page; an
        // auditAfter that is no id of an audit row is refused, never read as the first page
        OAuthConsoleFilter unknownTabNoCursor = new OAuthConsoleFilter(null, null, null, null, null, null, 25,
                "unknown-tab", null, null, null, null, "  ", null, null);
        assertThat(unknownTabNoCursor.normalizedTab()).isNull();
        assertThat(unknownTabNoCursor.query().auditAfterId()).isNull();
        for (String cursor : List.of("not-a-long", "9223372036854775808", "1.5")) {
            assertThatThrownBy(() -> auditCursor(cursor).query()).as(cursor)
                    .isInstanceOfSatisfying(ValidationException.class, refused -> assertThat(refused.issues())
                            .singleElement().satisfies(issue -> {
                                assertThat(issue.path()).isEqualTo("auditAfter");
                                assertThat(issue.reason()).isEqualTo(ValidationReason.NOT_AN_INTEGER);
                            }))
                    .hasCauseInstanceOf(NumberFormatException.class);
        }
        for (String cursor : List.of("0", "-1")) {
            assertThatThrownBy(() -> auditCursor(cursor).query()).as(cursor)
                    .isInstanceOfSatisfying(ValidationException.class, refused -> assertThat(refused.issues())
                            .singleElement().satisfies(issue -> {
                                assertThat(issue.path()).isEqualTo("auditAfter");
                                assertThat(issue.reason()).isEqualTo(ValidationReason.OUT_OF_RANGE);
                            }));
        }
        assertThat(auditCursor("1").query().auditAfterId()).isEqualTo(1L);

        OAuthConsoleFilter validTabGoodCursor = new OAuthConsoleFilter("all", null, null, "all", null, null, 25,
                " ci ", null, null, null, null, " 42 ", null, null);
        assertThat(validTabGoodCursor.normalizedTab()).isEqualTo("ci");
        assertThat(validTabGoodCursor.query().auditAfterId()).isEqualTo(42L);

        // OAuthPages: an unverified step-up shows as unverified
        OAuthPages oauthPages = new OAuthPages(new OAuthUiProperties(true, "https://mcp.example/mcp"), new McpOAuthTokenProperties(null, null));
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
        McpOAuthProperties bound = new Binder(List.of(source), null, null, _ -> { })
                .bind("ledger.mcp.oauth", McpOAuthProperties.class).get();
        assertThat(bound).isEqualTo(new McpOAuthProperties(false, true, 5, Duration.ofDays(2)));
    }
}
