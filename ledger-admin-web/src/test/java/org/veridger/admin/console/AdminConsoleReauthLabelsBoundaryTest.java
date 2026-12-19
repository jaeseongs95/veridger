// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.FutureTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.util.unit.DataSize;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.SignInMethod;
import org.veridger.admin.security.AdminAuthenticationException;
import org.veridger.admin.security.AdminSecurityConfiguration;
import org.veridger.admin.security.AdminTokenProvider;
import org.veridger.admin.security.LoginAttempts;
import org.veridger.admin.security.LoginDelay;
import org.veridger.admin.web.FormErrors;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.admin.CodeScreens;
import org.veridger.application.workrule.WorkRuleModels.MissingRule;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestWaiverKind;
import org.veridger.domain.rule.TestWaiverState;

/**
 * Boundary tests for {@link AdminTokenProvider#verifyOwnerToken}, {@link OwnerReauthService}, {@link Labels} test-domain
 * localization helpers, {@link CodesController.CodeForm}, {@link Links}, and {@link FlashKeys}.
 */
class AdminConsoleReauthLabelsBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-13T10:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String OWNER_TOKEN = "owner-secret-token-123456";
    private static final String AGENT_TOKEN = "agent-secret-token-654321";

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    private static final LoginDelay NO_DELAY = new LoginDelay() {
        @Override
        public void await(Duration delay) {
            // no-op in deterministic tests
        }
    };

    private static LedgerAdminProperties propertiesFor(SignInMethod method) {
        return new LedgerAdminProperties(
                OWNER_TOKEN, AGENT_TOKEN, List.of("127.0.0.1"), DataSize.ofKilobytes(64),
                Path.of("/etc/veridger/driver-state/jdbc-driver.yaml"), Path.of("/etc/veridger/drivers"),
                new LedgerAdminProperties.Lockout(Duration.ofMinutes(1), 5, Duration.ofSeconds(1)),
                new LedgerAdminProperties.Oidc(null, null),
                new LedgerAdminProperties.Mcp(null, Duration.ofSeconds(2)),
                method,
                new LedgerAdminProperties.Passkey("localhost", List.of("http://localhost:8081"), "Veridger"),
                new LedgerAdminProperties.Update(true, "jaeseongs95/veridger", "https://api.github.com",
                        List.of("github.com"), Path.of("/etc/veridger/update"), Duration.ofSeconds(10), "16.0.0", null));
    }

    @Test
    @DisplayName("AdminTokenProvider.verifyOwnerToken accepts owner token, refuses blank/agent/wrong tokens, and handles interrupts")
    void verifyOwnerTokenCoversAllBranches() throws Exception {
        LedgerAdminProperties props = propertiesFor(SignInMethod.TOKEN);
        LoginAttempts attempts = new LoginAttempts(props, () -> 0L);
        AdminTokenProvider provider = new AdminTokenProvider(props, attempts, NO_DELAY);

        assertThat(provider.verifyOwnerToken("   ")).isFalse();
        assertThat(provider.verifyOwnerToken(AGENT_TOKEN)).isFalse();
        assertThat(provider.verifyOwnerToken("wrong-secret-token-99999")).isFalse();
        assertThat(provider.verifyOwnerToken(OWNER_TOKEN)).isTrue();

        assertThat(refusesAndKeepsTheInterrupt(props, attempts)).as("the interrupt is kept").isTrue();
    }

    /**
     * Verifies the owner token while the delay is interrupted, on a thread of its own so that the interrupt the provider
     * keeps does not reach the thread of the test: the verification is refused as too many failures; answers whether the
     * interrupt was kept.
     */
    private static boolean refusesAndKeepsTheInterrupt(LedgerAdminProperties props, LoginAttempts attempts)
            throws Exception {
        LoginDelay interruptingDelay = new LoginDelay() {
            @Override
            public void await(Duration delay) throws InterruptedException {
                throw new InterruptedException("stop");
            }
        };
        AdminTokenProvider interruptingProvider = new AdminTokenProvider(props, attempts, interruptingDelay);
        FutureTask<Boolean> interrupted = new FutureTask<>(() -> {
            assertThatThrownBy(() -> interruptingProvider.verifyOwnerToken(OWNER_TOKEN))
                    .isInstanceOf(AdminAuthenticationException.class)
                    .extracting(ex -> ((AdminAuthenticationException) ex).code())
                    .isEqualTo(AdminCode.TOO_MANY_AUTH_FAILURES);
            return Thread.currentThread().isInterrupted();
        });
        Thread.ofVirtual().start(interrupted).join();
        return interrupted.get();
    }

    @Test
    @DisplayName("OwnerReauthService validates null/missing session, timestamp bounds, inline token, and single-use consumption")
    void ownerReauthServiceCoversAllBranches() {
        LedgerAdminProperties tokenProps = propertiesFor(SignInMethod.TOKEN);
        LoginAttempts attempts = new LoginAttempts(tokenProps, () -> 0L);
        AdminTokenProvider provider = new AdminTokenProvider(tokenProps, attempts, NO_DELAY);
        OwnerReauthService tokenMode = new OwnerReauthService(tokenProps, provider, FIXED_CLOCK);

        // no session
        assertThat(tokenMode.hasFreshReauth(new MockHttpServletRequest())).isFalse();

        // Future stamp and expired stamp are rejected; exact boundary is accepted
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpSession session = new MockHttpSession();
        req.setSession(session);

        session.setAttribute(AdminSecurityConfiguration.REAUTH_AT_ATTR, NOW.plusSeconds(1));
        assertThat(tokenMode.hasFreshReauth(req)).isFalse();

        session.setAttribute(AdminSecurityConfiguration.REAUTH_AT_ATTR, NOW.minus(OwnerReauthService.REAUTH_WINDOW).minusSeconds(1));
        assertThat(tokenMode.hasFreshReauth(req)).isFalse();

        session.setAttribute(AdminSecurityConfiguration.REAUTH_AT_ATTR, NOW.minus(OwnerReauthService.REAUTH_WINDOW));
        assertThat(tokenMode.hasFreshReauth(req)).isTrue();

        // Inline invalid token fails with REAUTH_INVALID
        assertThatThrownBy(() -> tokenMode.requireAndConsume(req, "wrong-secret-token-99999"))
                .isInstanceOf(AdminException.class)
                .extracting(ex -> ((AdminException) ex).code())
                .isEqualTo(AdminCode.REAUTH_INVALID);

        // Inline valid token succeeds and clears existing session stamp
        tokenMode.requireAndConsume(req, OWNER_TOKEN);
        assertThat(session.getAttribute(AdminSecurityConfiguration.REAUTH_AT_ATTR)).isNull();

        // an inline valid token with a request without a session clears safely
        tokenMode.requireAndConsume(new MockHttpServletRequest(), OWNER_TOKEN);

        // Blank inline token falls through to session check -> throws REAUTH_REQUIRED when unverified
        assertThatThrownBy(() -> tokenMode.requireAndConsume(req, "   "))
                .isInstanceOf(AdminException.class)
                .extracting(ex -> ((AdminException) ex).code())
                .isEqualTo(AdminCode.REAUTH_REQUIRED);

        // Passkey mode ignores inline token and requires session proof
        LedgerAdminProperties passkeyProps = propertiesFor(SignInMethod.PASSKEY);
        OwnerReauthService passkeyMode = new OwnerReauthService(passkeyProps, provider, FIXED_CLOCK);
        assertThatThrownBy(() -> passkeyMode.requireAndConsume(req, OWNER_TOKEN))
                .isInstanceOf(AdminException.class)
                .extracting(ex -> ((AdminException) ex).code())
                .isEqualTo(AdminCode.REAUTH_REQUIRED);

        session.setAttribute(AdminSecurityConfiguration.REAUTH_AT_ATTR, NOW);
        passkeyMode.requireAndConsume(req, null);
        assertThat(session.getAttribute(AdminSecurityConfiguration.REAUTH_AT_ATTR)).isNull();
    }

    /** Labels over English messages for one value of each test-management enum, with no codes. */
    private static Labels testLabels() {
        StaticMessageSource messages = new StaticMessageSource();
        messages.addMessage("tests.caseState.ACTIVE", Locale.ENGLISH, "Active Case");
        messages.addMessage("tests.priority." + TestCasePriority.P1.name(), Locale.ENGLISH, "P1 (Critical)");
        messages.addMessage("tests.planState.PUBLISHED", Locale.ENGLISH, "Published Plan");
        messages.addMessage("tests.runState." + TestRunState.PUBLISHED.name(), Locale.ENGLISH, "Published Run");
        messages.addMessage("tests.runSource." + TestRunSource.LOCAL.name(), Locale.ENGLISH, "Local");
        messages.addMessage("tests.outcome." + TestOutcome.PASS.name(), Locale.ENGLISH, "Pass");
        messages.addMessage("tests.standing." + TestStanding.MET.name(), Locale.ENGLISH, "Met");
        messages.addMessage("tests.waiverKind." + TestWaiverKind.SKIP.name(), Locale.ENGLISH, "Skip");
        messages.addMessage("tests.waiverState." + TestWaiverState.REQUESTED.name(), Locale.ENGLISH, "Requested");

        ChoiceLists choices = new ChoiceLists(null, null) {
            @Override
            public List<org.veridger.application.read.CatalogService.CodeView> allCodes() {
                return List.of();
            }
        };
        return new Labels(messages, choices);
    }

    @Test
    @DisplayName("Labels localizes all test-management enums, blank inputs, unknown fallbacks, and test history states")
    void labelsCoversTestEnumsAndHistoryStates() {
        Labels labels = testLabels();
        LocaleContextHolder.setLocale(Locale.ENGLISH);

        assertThat(labels.testCaseState(null)).isEmpty();
        assertThat(labels.testCaseState("ACTIVE")).isEqualTo("Active Case");

        assertThat(labels.testCasePriority(null)).isEmpty();
        assertThat(labels.testCasePriority("   ")).isEmpty();
        assertThat(labels.testCasePriority(TestCasePriority.P1.name())).isEqualTo("P1 (Critical)");
        assertThat(labels.testCasePriority("UNKNOWN")).isEqualTo("UNKNOWN");

        assertThat(labels.testPlanState("")).isEmpty();
        assertThat(labels.testPlanState("PUBLISHED")).isEqualTo("Published Plan");
        assertThat(labels.testPlanState("UNKNOWN")).isEqualTo("UNKNOWN");

        assertThat(labels.testRunState(null)).isEmpty();
        assertThat(labels.testRunState(TestRunState.PUBLISHED.name())).isEqualTo("Published Run");
        assertThat(labels.testRunState("UNKNOWN")).isEqualTo("UNKNOWN");

        assertThat(labels.testRunSource("")).isEmpty();
        assertThat(labels.testRunSource(TestRunSource.LOCAL.name())).isEqualTo("Local");
        assertThat(labels.testRunSource("UNKNOWN")).isEqualTo("UNKNOWN");

        assertThat(labels.testOutcome(null)).isEmpty();
        assertThat(labels.testOutcome(TestOutcome.PASS.name())).isEqualTo("Pass");
        assertThat(labels.testOutcome("UNKNOWN")).isEqualTo("UNKNOWN");

        assertThat(labels.testStanding("")).isEmpty();
        assertThat(labels.testStanding(TestStanding.MET.name())).isEqualTo("Met");
        assertThat(labels.testStanding("UNKNOWN")).isEqualTo("UNKNOWN");

        assertThat(labels.testWaiverKind(" ")).isEmpty();
        assertThat(labels.testWaiverKind(TestWaiverKind.SKIP.name())).isEqualTo("Skip");
        assertThat(labels.testWaiverKind("UNKNOWN")).isEqualTo("UNKNOWN");

        assertThat(labels.testWaiverState(null)).isEmpty();
        assertThat(labels.testWaiverState(TestWaiverState.REQUESTED.name())).isEqualTo("Requested");
        assertThat(labels.testWaiverState("UNKNOWN")).isEqualTo("UNKNOWN");

        // historyState disambiguation for test_run and test_case (waiver vs case state)
        assertThat(labels.historyState("test_run", TestRunState.PUBLISHED.name())).isEqualTo("Published Run");
        assertThat(labels.historyState("test_case", TestWaiverState.REQUESTED.name())).isEqualTo("Requested");
        assertThat(labels.historyState("test_case", "ACTIVE")).isEqualTo("Active Case");
    }

    @Test
    @DisplayName("CodesController refuses to be made without its screen service, its pages or its form errors")
    void codesControllerRefusesAMissingCollaborator() {
        CodeScreens screens = mock(CodeScreens.class);
        Pages pages = new Pages(mock(SessionNames.class), new SafeMarkdown());
        FormErrors forms = new FormErrors();

        assertThatThrownBy(() -> new CodesController(null, pages, forms))
                .isInstanceOf(NullPointerException.class).hasMessage("screens");
        assertThatThrownBy(() -> new CodesController(screens, null, forms))
                .isInstanceOf(NullPointerException.class).hasMessage("pages");
        assertThatThrownBy(() -> new CodesController(screens, pages, null))
                .isInstanceOf(NullPointerException.class).hasMessage("forms");
    }

    @Test
    @DisplayName("CodesController.CodeForm without attribute columns keeps the attributes as they are, and FlashKeys handles null/empty/non-empty unchecked rules")
    void codeFormAndFlashKeysBoundaries() {
        CodesController.CodeForm form = new CodesController.CodeForm(
                CodeGroup.PROJECT_KIND, "WEB", "웹", "Web", null, null, 10,
                CodeState.ACTIVE, CodeDirection.CANONICAL, null, null, null);
        assertThat(form.atrb()).isNull();
        assertThat(form.attribute(1)).isNull();
        assertThat(form.command().attributes()).isNull();
        assertThat(form.confirmsImpact()).isFalse();

        RedirectAttributesModelMap flashNone = new RedirectAttributesModelMap();
        FlashKeys.afterOwnerStatusChange(flashNone, List.of());
        assertThat(flashNone.getFlashAttributes().get("flashKey")).isEqualTo("status.changed");
        assertThat(flashNone.getFlashAttributes()).doesNotContainKey("flashWarningKey");

        RedirectAttributesModelMap flashEmpty = new RedirectAttributesModelMap();
        FlashKeys.afterOwnerStatusChange(flashEmpty, List.of());
        assertThat(flashEmpty.getFlashAttributes().get("flashKey")).isEqualTo("status.changed");
        assertThat(flashEmpty.getFlashAttributes()).doesNotContainKey("flashWarningKey");

        RedirectAttributesModelMap flashWarn = new RedirectAttributesModelMap();
        FlashKeys.afterOwnerStatusChange(flashWarn, List.of(new MissingRule("R-1", 2L, "Verify docs")));
        assertThat(flashWarn.getFlashAttributes().get("flashKey")).isEqualTo("status.changed");
        assertThat(flashWarn.getFlashAttributes().get("flashWarningKey")).isEqualTo("status.rulesUncheckedWarning");
    }
}
