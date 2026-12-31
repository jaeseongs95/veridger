// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.reauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;
import org.springframework.util.unit.DataSize;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.AdminTestBeans;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.SignInMethod;
import org.veridger.admin.console.WorkRuleConsoleService;
import org.veridger.admin.security.AdminTokenProvider;
import org.veridger.admin.security.LoginDelay;
import org.veridger.admin.security.OwnerActorResolver;
import org.veridger.application.admin.FailurePage;
import org.veridger.application.admin.PageModel;
import org.veridger.application.admin.StepUpState;
import org.veridger.application.admin.WorkRuleScreens;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.veridger.domain.value.OwnerIdentity;

/**
 * The policy of step-up re-authentication across every sensitive action of the console: one re-authentication is one
 * proof in the session ({@link ReauthSession}), every sensitive action spends it through
 * {@link StepUpState#requireAndConsume()} (the all-projects rule-set actions through {@link WorkRuleConsoleService}, the
 * OAuth and CI actions through the {@link StepUpState} argument of their controllers), and the proof expires after
 * {@link ReauthSession#REAUTH_TTL} on the injected clock.
 */
@VeridgerKind("UNIT")
class StepUpReauthPolicyTest {

    private static final Instant NOW = Instant.parse("2026-12-13T10:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String OWNER_TOKEN = "owner-secret-token-123456";
    private static final String AGENT_TOKEN = "agent-secret-token-654321";
    private static final String SET = "SEC";
    private static final FailurePage<PageModel> NO_RECOVERY = _ -> {
    };
    private static final LoginDelay NO_DELAY = new LoginDelay() {
        @Override
        public void await(Duration delay) {
            // no wait in deterministic tests
        }
    };

    private final Authentication authentication = UsernamePasswordAuthenticationToken.authenticated("owner", null,
            List.of());
    private final OwnerActorResolver owners = mock(OwnerActorResolver.class);
    private final WorkRuleScreens screens = mock(WorkRuleScreens.class);
    @AutoClose
    private final AdminTestBeans beans = new AdminTestBeans();

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7331")
    @Test
    @DisplayName("publishing an all-projects rule set spends the re-authentication: a step-up action of another kind (the OAuth and CI argument) in the same five minutes is refused with REAUTH_REQUIRED")
    void ruleSetPublishSpendsTheProofForEveryOtherSensitiveAction() {
        OwnerIdentity owner = OwnerIdentity.of("token:owner");
        MockHttpServletRequest request = signedIn(owner);
        BeanFactory console = console(screens);
        StepUpReauthResolver stepUps = console.getBean(StepUpReauthResolver.class);
        WorkRuleConsoleService rules = console.getBean(WorkRuleConsoleService.class);
        when(screens.isGlobalSet(SET)).thenReturn(true);
        doAnswer(inv -> {
            inv.getArgument(5, Runnable.class).run();
            return null;
        }).when(screens).publishSharedSet(eq(SET), eq(3L), eq("Publish the security rules"), eq(owner), any(),
                any(Runnable.class));
        ReauthSession.markVerified(request.getSession(true), StepUpState.METHOD_TOKEN, NOW);

        rules.publishSharedSet(SET, 3L, "Publish the security rules", null, owner, request, NO_RECOVERY);
        verify(screens).publishSharedSet(eq(SET), eq(3L), eq("Publish the security rules"), eq(owner), any(),
                any(Runnable.class));

        StepUpState oauthArgument = stepUps.resolve(request);
        assertThat(oauthArgument.verified()).as("the page no longer shows a fresh re-authentication").isFalse();
        assertRefused(oauthArgument::requireAndConsume);

        // When the locked set is not global (callback skipped), the proof stays unspent and blank inline token is ignored.
        WorkRuleScreens localScreens = mock(WorkRuleScreens.class);
        BeanFactory local = console(localScreens);
        StepUpReauthResolver localStepUps = local.getBean(StepUpReauthResolver.class);
        WorkRuleConsoleService localRules = local.getBean(WorkRuleConsoleService.class);
        ReauthSession.markVerified(request.getSession(true), StepUpState.METHOD_TOKEN, NOW);
        localRules.publishSharedSet(SET, 4L, "Publish project-linked rules", "", owner, request, NO_RECOVERY);
        verify(localScreens).publishSharedSet(eq(SET), eq(4L), eq("Publish project-linked rules"), eq(owner), any(),
                any(Runnable.class));
        assertThat(localStepUps.resolve(request).verified()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7332")
    @Test
    @DisplayName("a step-up action (the OAuth and CI argument) spends the re-authentication: toggling all-projects right after it is refused with REAUTH_REQUIRED")
    void stepUpActionSpendsTheProofForTheRuleSetActions() {
        OwnerIdentity owner = OwnerIdentity.of("passkey:cred-1");
        MockHttpServletRequest request = signedIn(owner);
        BeanFactory console = console(screens);
        StepUpReauthResolver stepUps = console.getBean(StepUpReauthResolver.class);
        WorkRuleConsoleService rules = console.getBean(WorkRuleConsoleService.class);
        ReauthSession.markVerified(request.getSession(true), StepUpState.METHOD_PASSKEY, NOW);

        StepUpState ciArgument = stepUps.resolve(request);
        assertThat(ciArgument.verified()).isTrue();
        ciArgument.requireAndConsume();
        theChangeSpendsTheProof();

        assertRefused(() -> rules.toggleAllProjects(SET, true, 0L, "Promote the rules to every project", null, owner,
                request, NO_RECOVERY));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7333")
    @Test
    @DisplayName("one proof is spent once: the same step-up state cannot authorize two actions, and two requests of one session that both saw the proof spend it only once; only the request that spent it says so")
    void oneProofIsSpentOnce() {
        OwnerIdentity owner = OwnerIdentity.of("oidc:https://idp.example#owner");
        MockHttpSession session = new MockHttpSession();
        MockHttpServletRequest first = signedIn(owner);
        first.setSession(session);
        MockHttpServletRequest second = signedIn(owner);
        second.setSession(session);
        ReauthSession.markVerified(session, StepUpState.METHOD_OIDC, NOW);

        StepUpState firstState = ReauthSession.resolve(first, owner, FIXED_CLOCK);
        StepUpState secondState = ReauthSession.resolve(second, owner, FIXED_CLOCK);
        assertThat(firstState.verified()).isTrue();
        assertThat(secondState.verified()).isTrue();

        firstState.requireAndConsume();
        assertRefused(firstState::requireAndConsume);
        assertRefused(secondState::requireAndConsume);
        assertThat(session.getAttribute(ReauthSession.PROOF_ATTR)).isNull();
        assertThat(ReauthSession.spentIn(first)).isTrue();
        assertThat(ReauthSession.spentIn(second)).as("the request that found the proof spent").isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7334")
    @Test
    @DisplayName("the proof lasts REAUTH_TTL on the injected clock: one second before the end it is spent, at the end it is refused and kept out of the page")
    void theProofExpiresOnTheInjectedClock() {
        OwnerIdentity owner = OwnerIdentity.of("token:owner");
        MockHttpServletRequest request = signedIn(owner);
        Instant verifiedAt = NOW.minus(ReauthSession.REAUTH_TTL);

        ReauthSession.markVerified(request.getSession(true), StepUpState.METHOD_TOKEN, verifiedAt);
        Clock lastSecond = Clock.fixed(verifiedAt.plus(ReauthSession.REAUTH_TTL).minusSeconds(1), ZoneOffset.UTC);
        StepUpState inTime = console(lastSecond, SignInMethod.TOKEN, screens).getBean(StepUpReauthResolver.class)
                .resolve(request);
        assertThat(inTime.verified()).isTrue();
        assertThat(inTime.verifiedAt()).isEqualTo(verifiedAt);
        inTime.requireAndConsume();

        ReauthSession.markVerified(request.getSession(true), StepUpState.METHOD_TOKEN, verifiedAt);
        BeanFactory end = console(screens);
        StepUpReauthResolver atTheEnd = end.getBean(StepUpReauthResolver.class);
        StepUpState expired = atTheEnd.resolve(request);
        assertThat(expired.verified()).isFalse();
        assertRefused(expired::requireAndConsume);
        when(screens.isGlobalSet(SET)).thenReturn(true);
        doAnswer(inv -> {
            inv.getArgument(5, Runnable.class).run();
            return null;
        }).when(screens).publishSharedSet(eq(SET), eq(3L), eq("Publish after the window"), eq(owner), any(),
                any(Runnable.class));
        assertRefused(() -> end.getBean(WorkRuleConsoleService.class).publishSharedSet(SET, 3L, "Publish after the window", null, owner,
                request, NO_RECOVERY));
        verify(screens).publishSharedSet(eq(SET), eq(3L), eq("Publish after the window"), eq(owner), any(),
                any(Runnable.class));

        // A valid inline token is verified before locking and spent when the locked set is global.
        ReauthSession.markVerified(request.getSession(true), StepUpState.METHOD_TOKEN, NOW.minusSeconds(600));
        BeanFactory inline = console(screens);
        StepUpReauthResolver inlineStepUps = inline.getBean(StepUpReauthResolver.class);
        inline.getBean(WorkRuleConsoleService.class).publishSharedSet(SET, 3L, "Publish after the window", OWNER_TOKEN, owner, request,
                NO_RECOVERY);
        assertThat(inlineStepUps.resolve(request).verified()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7335")
    @Test
    @DisplayName("the admin token typed into a rule-set form is checked like /reauth/token and spent at once: a right token authorizes this one action only, a wrong one is UNAUTHORIZED (as on /reauth/token), and a passkey owner cannot use a token")
    void inlineTokenIsOneReauthenticationOfTheSameService() {
        OwnerIdentity owner = OwnerIdentity.of("token:owner");
        MockHttpServletRequest request = signedIn(owner);
        BeanFactory console = console(screens);
        StepUpReauthResolver stepUps = console.getBean(StepUpReauthResolver.class);
        WorkRuleConsoleService rules = console.getBean(WorkRuleConsoleService.class);

        assertThatThrownBy(() -> rules.toggleAllProjects(SET, true, 0L, "Promote the rules to every project",
                "wrong-secret-token-99999", owner, request, NO_RECOVERY))
                .isInstanceOf(AdminException.class)
                .extracting(ex -> ((AdminException) ex).code())
                .isEqualTo(AdminCode.UNAUTHORIZED);
        verify(screens, never()).toggleAllProjects(anyString(), anyBoolean(), anyLong(), any(), any(), any(), any());

        theChangeSpendsTheProof();
        rules.toggleAllProjects(SET, true, 0L, "Promote the rules to every project", OWNER_TOKEN, owner, request,
                NO_RECOVERY);
        verify(screens).toggleAllProjects(eq(SET), eq(true), eq(0L), eq("Promote the rules to every project"), eq(owner),
                any(), any());
        assertThat(stepUps.resolve(request).verified()).as("the typed token left no proof behind").isFalse();
        assertRefused(stepUps.resolve(request)::requireAndConsume);

        OwnerIdentity passkeyOwner = OwnerIdentity.of("passkey:cred-1");
        MockHttpServletRequest passkeyRequest = signedIn(passkeyOwner);
        assertRefused(() -> rules.toggleAllProjects(SET, true, 0L, "Promote the rules to every project", OWNER_TOKEN,
                passkeyOwner, passkeyRequest, NO_RECOVERY));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7924")
    @ParameterizedTest
    @EnumSource(value = SignInMethod.class, names = "TOKEN", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("where the owner signs in with a passkey or OpenID Connect, the admin token as a bearer is never the proof of a re-authentication")
    void theBearerTokenProvesNothingWhereItIsNotTheSignIn(SignInMethod signIn) {
        BeanFactory console = console(FIXED_CLOCK, signIn, screens);
        Authentication bearer = console.getBean(AdminTokenProvider.class)
                .authenticate(new BearerTokenAuthenticationToken(OWNER_TOKEN));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setUserPrincipal(bearer);
        when(owners.of(bearer)).thenReturn(OwnerIdentity.of("token:owner"));

        StepUpState state = console.getBean(StepUpReauthResolver.class).resolve(request);

        assertThat(state.verified()).isFalse();
        assertRefused(state::requireAndConsume);
    }

    /** As the service does: the change of the set runs the check it is given. */
    private void theChangeSpendsTheProof() {
        doAnswer(change -> {
            change.getArgument(6, Runnable.class).run();
            return List.of();
        }).when(screens).toggleAllProjects(eq(SET), eq(true), eq(0L), eq("Promote the rules to every project"), any(), any(), any());
    }

    private MockHttpServletRequest signedIn(OwnerIdentity owner) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setUserPrincipal(authentication);
        when(owners.of(authentication)).thenReturn(owner);
        return request;
    }

    /** The token console on the fixed clock over {@code rules}, with a re-authentication of its own. */
    private BeanFactory console(WorkRuleScreens rules) {
        return console(FIXED_CLOCK, SignInMethod.TOKEN, rules);
    }

    private BeanFactory console(Clock clock, SignInMethod signIn, WorkRuleScreens rules) {
        return beans.open(givens -> {
            givens.registerBean(LedgerAdminProperties.class, () -> properties(signIn));
            givens.registerBean(LongSupplier.class, () -> () -> 0L);
            givens.registerBean(LoginDelay.class, () -> NO_DELAY);
            givens.registerBean(Clock.class, () -> clock);
            givens.registerBean(OwnerActorResolver.class, () -> owners);
            givens.registerBean(WorkRuleScreens.class, () -> rules);
        }, AdminTestBeans.RuleConsole.class);
    }

    private static void assertRefused(Runnable sensitiveAction) {
        assertThatThrownBy(sensitiveAction::run)
                .isInstanceOf(AdminException.class)
                .extracting(ex -> ((AdminException) ex).code())
                .isEqualTo(AdminCode.REAUTH_REQUIRED);
    }

    private static LedgerAdminProperties properties(SignInMethod signIn) {
        return new LedgerAdminProperties(
                OWNER_TOKEN, AGENT_TOKEN, List.of("127.0.0.1"), DataSize.ofKilobytes(64),
                Path.of("/etc/veridger/driver-state/jdbc-driver.yaml"), Path.of("/etc/veridger/drivers"),
                new LedgerAdminProperties.Lockout(Duration.ofMinutes(1), 5, Duration.ofSeconds(1)),
                new LedgerAdminProperties.Oidc(null, null),
                new LedgerAdminProperties.Mcp(null, Duration.ofSeconds(2)),
                signIn,
                new LedgerAdminProperties.Passkey("localhost", List.of("http://localhost:8081"), "Veridger"),
                new LedgerAdminProperties.Update(true, "jaeseongs95/veridger", "https://api.github.com",
                        List.of("github.com"), Path.of("/etc/veridger/update"), Duration.ofSeconds(10), "16.0.0", null));
    }
}
