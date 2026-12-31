// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.reauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.veridger.testing.Refusals.refusal;

import com.webauthn4j.util.exception.WebAuthnException;
import jakarta.servlet.http.HttpSession;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.core.MethodParameter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.web.webauthn.api.AuthenticatorAssertionResponse;
import org.springframework.security.web.webauthn.api.AuthenticatorAttachment;
import org.springframework.security.web.webauthn.api.AuthenticatorTransport;
import org.springframework.security.web.webauthn.api.Bytes;
import org.springframework.security.web.webauthn.api.PublicKeyCredential;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialDescriptor;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialRequestOptions;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialType;
import org.springframework.security.web.webauthn.api.UserVerificationRequirement;
import org.springframework.security.web.webauthn.management.RelyingPartyAuthenticationRequest;
import org.springframework.security.web.webauthn.management.WebAuthnRelyingPartyOperations;
import org.springframework.util.SimpleIdGenerator;
import org.springframework.util.unit.DataSize;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.SignInMethod;
import org.veridger.admin.reauth.ReauthService.PasskeyAssertionBody;
import org.veridger.admin.reauth.ReauthService.PasskeyAssertionResponse;
import org.veridger.admin.reauth.ReauthService.PasskeyOptionsBody;
import org.veridger.admin.security.AdminTokenProvider;
import org.veridger.admin.security.LoginAttempts;
import org.veridger.admin.security.LoginDelay;
import org.veridger.admin.security.OwnerActorResolver;
import org.veridger.admin.web.AdminProblems;
import org.veridger.application.admin.StepUpState;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Boundary tests for {@link ReauthSession}, {@link ReauthService}, {@link ReauthController}, and
 * {@link StepUpReauthResolver} across token, passkey, and OIDC step-up re-authentication paths.
 */
@VeridgerKind("UNIT")
class AdminReauthBoundaryTest {

    private static final Instant NOW = Instant.parse("2026-12-13T10:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String OWNER_TOKEN = "owner-secret-token-123456";
    private static final String AGENT_TOKEN = "agent-secret-token-654321";

    private static final LoginDelay NO_DELAY = new LoginDelay() {
        @Override
        public void await(Duration delay) {
            // no-op in deterministic tests
        }
    };

    private static LedgerAdminProperties tokenProperties() {
        return new LedgerAdminProperties(
                OWNER_TOKEN, AGENT_TOKEN, List.of("127.0.0.1"), DataSize.ofKilobytes(64),
                Path.of("/etc/veridger/driver-state/jdbc-driver.yaml"), Path.of("/etc/veridger/drivers"),
                new LedgerAdminProperties.Lockout(Duration.ofMinutes(1), 5, Duration.ofSeconds(1)),
                new LedgerAdminProperties.Oidc(null, null),
                new LedgerAdminProperties.Mcp(null, Duration.ofSeconds(2)),
                SignInMethod.TOKEN,
                new LedgerAdminProperties.Passkey("localhost", List.of("http://localhost:8081"), "Veridger"),
                new LedgerAdminProperties.Update(true, "jaeseongs95/veridger", "https://api.github.com",
                        List.of("github.com"), Path.of("/etc/veridger/update"), Duration.ofSeconds(10), "16.0.0", null));
    }

    private static LoginAttempts freshAttempts() {
        return new LoginAttempts(tokenProperties(), () -> 0L);
    }

    private static AdminTokenProvider tokenProvider(LoginAttempts attempts) {
        return new AdminTokenProvider(tokenProperties(), attempts, NO_DELAY);
    }

    private static <T> ObjectProvider<T> providerOf(@Nullable T instance) {
        return new ObjectProvider<>() {
            @Override
            public @Nullable T getIfAvailable() {
                return instance;
            }
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0405")
    @Test
    @DisplayName("ReauthSession extracts sign-in methods, checks method/future bounds, and sanitizes return paths")
    void reauthSessionMethodExtractionResolveAndSafeReturnTo() {
        assertThat(ReauthSession.methodOf(OwnerIdentity.of("passkey:cred-1"))).isEqualTo(StepUpState.METHOD_PASSKEY);
        assertThat(ReauthSession.methodOf(OwnerIdentity.of("oidc:owner@example.com"))).isEqualTo(StepUpState.METHOD_OIDC);
        assertThat(ReauthSession.methodOf(OwnerIdentity.of("token:owner"))).isEqualTo(StepUpState.METHOD_TOKEN);
        assertThat(ReauthSession.methodOf(OwnerIdentity.of("cli:admin"))).isEqualTo(StepUpState.METHOD_UNKNOWN);

        OwnerIdentity tokenActor = OwnerIdentity.of("token:owner");
        OwnerIdentity unknownActor = OwnerIdentity.of("cli:admin");

        // Null request, unknown method, and missing session all yield unverified
        assertThat(ReauthSession.resolve(null, tokenActor, FIXED_CLOCK).verified()).isFalse();
        assertThat(ReauthSession.resolve(new MockHttpServletRequest(), unknownActor, FIXED_CLOCK).verified()).isFalse();
        assertThat(ReauthSession.resolve(new MockHttpServletRequest(), tokenActor, FIXED_CLOCK).verified()).isFalse();

        // Missing or wrong-typed attributes
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpSession session = new MockHttpSession();
        req.setSession(session);
        assertThat(ReauthSession.resolve(req, tokenActor, FIXED_CLOCK).verified()).isFalse();
        session.setAttribute(ReauthSession.PROOF_ATTR, NOW);
        assertThat(ReauthSession.resolve(req, tokenActor, FIXED_CLOCK).verified()).isFalse();

        // Method mismatch (session stamped with passkey while current actor is token)
        ReauthSession.markVerified(session, StepUpState.METHOD_PASSKEY, NOW);
        assertThat(ReauthSession.resolve(req, tokenActor, FIXED_CLOCK).verified()).isFalse();

        // Future timestamp is rejected
        ReauthSession.markVerified(session, StepUpState.METHOD_TOKEN, NOW.plusSeconds(1));
        assertThat(ReauthSession.resolve(req, tokenActor, FIXED_CLOCK).verified()).isFalse();

        // Within TTL is verified
        Instant recent = NOW.minus(ReauthSession.REAUTH_TTL).plusSeconds(1);
        ReauthSession.markVerified(session, StepUpState.METHOD_TOKEN, recent);
        StepUpState state = ReauthSession.resolve(req, tokenActor, FIXED_CLOCK);
        assertThat(state.verified()).isTrue();
        assertThat(state.signInMethod()).isEqualTo(StepUpState.METHOD_TOKEN);
        assertThat(state.verifiedAt()).isEqualTo(recent);

        // StepUpState null method normalization
        assertThat(StepUpState.unverified(null).signInMethod()).isEqualTo(StepUpState.METHOD_UNKNOWN);
        assertThat(StepUpState.verified(null, NOW, () -> true).signInMethod()).isEqualTo(StepUpState.METHOD_UNKNOWN);

        // safeReturnTo rejects null, blank, overlength, open redirects, backslashes, fragments, and control chars
        assertThat(ReauthSession.safeReturnTo(null)).isEqualTo("/oauth");
        assertThat(ReauthSession.safeReturnTo("   ")).isEqualTo("/oauth");
        assertThat(ReauthSession.safeReturnTo("/" + "a".repeat(512))).isEqualTo("/oauth");
        assertThat(ReauthSession.safeReturnTo("https://evil.example")).isEqualTo("/oauth");
        assertThat(ReauthSession.safeReturnTo("//evil.example")).isEqualTo("/oauth");
        assertThat(ReauthSession.safeReturnTo("/rules\\evil")).isEqualTo("/oauth");
        assertThat(ReauthSession.safeReturnTo("/rules#frag")).isEqualTo("/oauth");
        assertThat(ReauthSession.safeReturnTo("/rules\u0007bell")).isEqualTo("/oauth");
        assertThat(ReauthSession.safeReturnTo("/rules\u007fdel")).isEqualTo("/oauth");
        assertThat(ReauthSession.safeReturnTo(" /rules?tab=global ")).isEqualTo("/rules?tab=global");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0403")
    @Test
    @DisplayName("ReauthService.verifyToken rejects wrong method, blank/null token, and invalid credentials, and stamps valid token")
    void verifyTokenCoversAllPaths() {
        LoginAttempts attempts = freshAttempts();
        AdminTokenProvider provider = tokenProvider(attempts);
        ReauthService service = new ReauthService(provider, attempts, NO_DELAY, providerOf(null), providerOf(null),
                FIXED_CLOCK);

        OwnerIdentity tokenActor = OwnerIdentity.of("token:owner");
        OwnerIdentity passkeyActor = OwnerIdentity.of("passkey:cred-1");
        MockHttpServletRequest request = new MockHttpServletRequest();

        assertThatThrownBy(() -> service.verifyToken(OWNER_TOKEN, "/rules", passkeyActor, request))
                .isInstanceOf(ValidationException.class)
                .satisfies(ex -> assertThat(((ValidationException) ex).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.REAUTH_REQUIRED));

        assertThatThrownBy(() -> service.verifyToken(null, "/rules", tokenActor, request))
                .isInstanceOf(ValidationException.class)
                .satisfies(ex -> assertThat(((ValidationException) ex).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.REQUIRED));

        assertThatThrownBy(() -> service.verifyToken("   ", "/rules", tokenActor, request))
                .satisfies(refusal("token", ValidationReason.REQUIRED));

        assertThatThrownBy(() -> service.verifyToken("wrong-secret-value-0000", "/rules", tokenActor, request))
                .isInstanceOf(AdminException.class).hasCauseInstanceOf(AuthenticationException.class)
                .extracting(ex -> ((AdminException) ex).code())
                .isEqualTo(AdminCode.UNAUTHORIZED);

        String target = service.verifyToken(OWNER_TOKEN, "/rules", tokenActor, request);
        assertThat(target).isEqualTo("/rules");
        assertThat(ReauthSession.resolve(request, tokenActor, FIXED_CLOCK).verified()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8737")
    @Test
    @DisplayName("the redirect after a token step-up writes a return address outside ASCII percent-encoded")
    void theStepUpRedirectEncodesTheReturnAddress() {
        ReauthService service = mock(ReauthService.class);
        OwnerIdentity actor = OwnerIdentity.of("token:owner");
        MockHttpServletRequest request = new MockHttpServletRequest();
        when(service.verifyToken("t", "/history?q=한글", actor, request)).thenReturn("/history?q=한글");

        assertThat(new ReauthController(service).verifyToken("t", "/history?q=한글", actor, request,
                new RedirectAttributesModelMap())).isEqualTo("redirect:/history?q=%ED%95%9C%EA%B8%80");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0401")
    @Test
    @DisplayName("ReauthService.passkeyOptions handles unavailable WebAuthn, null fields, and allowCredentials with transports")
    void passkeyOptionsCoversMissingOperationsAndDescriptorMapping() {
        LoginAttempts attempts = freshAttempts();
        AdminTokenProvider provider = tokenProvider(attempts);
        OwnerIdentity passkeyActor = OwnerIdentity.of("passkey:cred-1");
        MockHttpServletRequest request = new MockHttpServletRequest();

        // Missing WebAuthn bean
        ReauthService noWebAuthn = new ReauthService(provider, attempts, NO_DELAY, providerOf(null), providerOf(null),
                FIXED_CLOCK);
        assertThatThrownBy(() -> noWebAuthn.passkeyOptions(passkeyActor, request))
                .isInstanceOf(AdminException.class)
                .extracting(ex -> ((AdminException) ex).code())
                .isEqualTo(AdminCode.PASSKEY_NONE_REGISTERED);

        // Populated options: two descriptors (one with null transports, one with internal transport)
        WebAuthnRelyingPartyOperations ops = mock(WebAuthnRelyingPartyOperations.class);
        PublicKeyCredentialDescriptor descNoTransport = PublicKeyCredentialDescriptor.builder()
                .id(new Bytes(new byte[] {1, 2, 3}))
                .type(PublicKeyCredentialType.PUBLIC_KEY)
                .build();
        PublicKeyCredentialDescriptor descWithTransport = PublicKeyCredentialDescriptor.builder()
                .id(new Bytes(new byte[] {4, 5, 6}))
                .type(PublicKeyCredentialType.PUBLIC_KEY)
                .transports(Set.of(AuthenticatorTransport.INTERNAL))
                .build();
        PublicKeyCredentialRequestOptions fullOptions = PublicKeyCredentialRequestOptions.builder()
                .challenge(new Bytes(new byte[] {9, 8, 7}))
                .rpId("localhost")
                .timeout(Duration.ofSeconds(45))
                .userVerification(UserVerificationRequirement.PREFERRED)
                .allowCredentials(List.of(descNoTransport, descWithTransport))
                .build();
        when(ops.createCredentialRequestOptions(any())).thenReturn(fullOptions);

        ReauthService service = new ReauthService(provider, attempts, NO_DELAY, providerOf(ops), providerOf(null),
                FIXED_CLOCK);

        PasskeyOptionsBody body = service.passkeyOptions(passkeyActor, request);
        assertThat(body.rpId()).isEqualTo("localhost");
        assertThat(body.timeout()).isEqualTo(45_000L);
        assertThat(body.userVerification()).isEqualTo("preferred");
        assertThat(body.allowCredentials()).hasSize(2);
        assertThat(body.allowCredentials().get(0).transports()).isEmpty();
        assertThat(body.allowCredentials().get(1).transports()).containsExactly("internal");

        // minimal options as the builder of Spring Security makes them: its timeout of five minutes, no allowed
        // credentials, no user verification (the body asks for it)
        PublicKeyCredentialRequestOptions minimalOptions = PublicKeyCredentialRequestOptions.builder()
                .challenge(new Bytes(new byte[] {1, 1, 1})).rpId("localhost").build();
        when(ops.createCredentialRequestOptions(any())).thenReturn(minimalOptions);

        PasskeyOptionsBody defaults = service.passkeyOptions(passkeyActor, request);
        assertThat(defaults.timeout()).isEqualTo(300_000L);
        assertThat(defaults.userVerification()).isEqualTo("required");
        assertThat(defaults.allowCredentials()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0404")
    @Test
    @DisplayName("ReauthService.verifyPasskey validates session, payload, attachments, userHandle, auth failures, and interruption")
    void verifyPasskeyCoversValidationAttachmentsFailuresAndInterrupt() throws Exception {
        LoginAttempts attempts = freshAttempts();
        AdminTokenProvider provider = tokenProvider(attempts);
        OwnerIdentity passkeyActor = OwnerIdentity.of("passkey:cred-1");
        String b64 = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[] {1, 2, 3, 4});
        PasskeyAssertionResponse validResp = new PasskeyAssertionResponse(b64, b64, b64, b64);
        PasskeyAssertionBody platformBody = new PasskeyAssertionBody("cred-1", b64, validResp, "public-key",
                "platform", Map.of());
        PasskeyAssertionBody crossPlatformBody = new PasskeyAssertionBody("cred-1", b64,
                new PasskeyAssertionResponse(b64, b64, b64, "   "), "public-key", "cross-platform", Map.of());
        PasskeyAssertionBody otherAttachmentBody = new PasskeyAssertionBody("cred-1", b64,
                new PasskeyAssertionResponse(b64, b64, b64, null), "public-key", "unknown", Map.of());

        // Missing WebAuthn operations
        ReauthService noWebAuthn = new ReauthService(provider, attempts, NO_DELAY, providerOf(null), providerOf(null),
                FIXED_CLOCK);
        assertThatThrownBy(() -> noWebAuthn.verifyPasskey(platformBody, passkeyActor, new MockHttpServletRequest()))
                .isInstanceOf(AdminException.class)
                .extracting(ex -> ((AdminException) ex).code())
                .isEqualTo(AdminCode.PASSKEY_NONE_REGISTERED);

        WebAuthnRelyingPartyOperations ops = mock(WebAuthnRelyingPartyOperations.class);
        ReauthService service = new ReauthService(provider, attempts, NO_DELAY, providerOf(ops), providerOf(null),
                FIXED_CLOCK);

        // No HTTP session
        assertThatThrownBy(() -> service.verifyPasskey(platformBody, passkeyActor, new MockHttpServletRequest()))
                .isInstanceOf(AdminException.class)
                .extracting(ex -> ((AdminException) ex).code())
                .isEqualTo(AdminCode.PASSKEY_ASSERTION_INVALID);

        // Stored options missing / malformed body fields
        PublicKeyCredentialRequestOptions storedOptions = PublicKeyCredentialRequestOptions.builder()
                .challenge(new Bytes(new byte[] {9, 8, 7}))
                .rpId("localhost")
                .build();
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpSession session = new MockHttpSession();
        req.setSession(session);
        assertThatThrownBy(() -> service.verifyPasskey(platformBody, passkeyActor, req))
                .isInstanceOf(AdminException.class)
                .extracting(ex -> ((AdminException) ex).code())
                .isEqualTo(AdminCode.PASSKEY_ASSERTION_INVALID);

        for (@Nullable PasskeyAssertionBody invalidBody : new @Nullable PasskeyAssertionBody[] {
                null,
                new PasskeyAssertionBody("id", b64, null, "public-key", null, null),
                new PasskeyAssertionBody(null, b64, validResp, "public-key", null, null),
                new PasskeyAssertionBody("id", null, validResp, "public-key", null, null)
        }) {
            session.setAttribute(ReauthSession.PASSKEY_OPTIONS_ATTR, storedOptions);
            assertThatThrownBy(() -> service.verifyPasskey(invalidBody, passkeyActor, req))
                    .isInstanceOf(AdminException.class)
                    .extracting(ex -> ((AdminException) ex).code())
                    .isEqualTo(AdminCode.PASSKEY_ASSERTION_INVALID);
        }

        // Valid platform attachment with userHandle
        session.setAttribute(ReauthSession.PASSKEY_OPTIONS_ATTR, storedOptions);
        Map<String, Object> resultPlatform = service.verifyPasskey(platformBody, passkeyActor, req);
        assertThat(resultPlatform).containsEntry("verified", true).containsEntry("method", StepUpState.METHOD_PASSKEY);
        ArgumentCaptor<RelyingPartyAuthenticationRequest> captor =
                ArgumentCaptor.forClass(RelyingPartyAuthenticationRequest.class);
        verify(ops).authenticate(captor.capture());
        PublicKeyCredential<AuthenticatorAssertionResponse> cred = captor.getValue().getPublicKey();
        assertThat(cred.getAuthenticatorAttachment()).isEqualTo(AuthenticatorAttachment.PLATFORM);
        assertThat(cred.getResponse().getUserHandle()).isNotNull();

        // Valid cross-platform attachment with blank userHandle
        session.setAttribute(ReauthSession.PASSKEY_OPTIONS_ATTR, storedOptions);
        assertThat(service.verifyPasskey(crossPlatformBody, passkeyActor, req)).containsEntry("verified", true);

        // Valid unknown attachment with null userHandle
        session.setAttribute(ReauthSession.PASSKEY_OPTIONS_ATTR, storedOptions);
        assertThat(service.verifyPasskey(otherAttachmentBody, passkeyActor, req)).containsEntry("verified", true);

        // WebAuthn / Authentication / IllegalArgument exceptions translate to PASSKEY_ASSERTION_INVALID
        BadCredentialsException bad = new BadCredentialsException("bad");
        doThrow(bad).when(ops).authenticate(any());
        session.setAttribute(ReauthSession.PASSKEY_OPTIONS_ATTR, storedOptions);
        assertThatThrownBy(() -> service.verifyPasskey(platformBody, passkeyActor, req))
                .isInstanceOf(AdminException.class).hasCause(bad)
                .extracting(ex -> ((AdminException) ex).code())
                .isEqualTo(AdminCode.PASSKEY_ASSERTION_INVALID);

        doThrow(new WebAuthnException("webauthn fail") {
        }).when(ops).authenticate(any());
        session.setAttribute(ReauthSession.PASSKEY_OPTIONS_ATTR, storedOptions);
        assertThatThrownBy(() -> service.verifyPasskey(platformBody, passkeyActor, req))
                .isInstanceOf(AdminException.class)
                .extracting(ex -> ((AdminException) ex).code())
                .isEqualTo(AdminCode.PASSKEY_ASSERTION_INVALID);

        // Interrupted delay throws TOO_MANY_AUTH_FAILURES and restores interrupt flag
        LoginDelay interruptingDelay = new LoginDelay() {
            @Override
            public void await(Duration delay) throws InterruptedException {
                throw new InterruptedException("shutdown");
            }
        };
        ReauthService interruptedService = new ReauthService(provider, attempts, interruptingDelay, providerOf(ops),
                providerOf(null), FIXED_CLOCK);
        session.setAttribute(ReauthSession.PASSKEY_OPTIONS_ATTR, storedOptions);
        // on a thread of its own, so the interrupt that the service restores does not reach the thread of the test
        FutureTask<Boolean> interrupted = new FutureTask<>(() -> {
            assertThatThrownBy(() -> interruptedService.verifyPasskey(platformBody, passkeyActor, req))
                    .isInstanceOf(AdminException.class).hasCauseInstanceOf(InterruptedException.class)
                    .extracting(ex -> ((AdminException) ex).code())
                    .isEqualTo(AdminCode.TOO_MANY_AUTH_FAILURES);
            return Thread.currentThread().isInterrupted();
        });
        Thread.ofVirtual().start(interrupted).join();
        assertThat(interrupted.get()).as("the interrupt is restored").isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7318")
    @Test
    @DisplayName("the sentence of a refused passkey assertion names the part that is missing or wrong, in both languages")
    void aRefusedAssertionNamesThePartThatIsWrong() {
        LoginAttempts attempts = freshAttempts();
        WebAuthnRelyingPartyOperations ops = mock(WebAuthnRelyingPartyOperations.class);
        doThrow(new BadCredentialsException("bad")).when(ops).authenticate(any());
        ReauthService service = new ReauthService(tokenProvider(attempts), attempts, NO_DELAY, providerOf(ops),
                providerOf(null), FIXED_CLOCK);
        String b64 = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[] {1, 2, 3, 4});
        PasskeyAssertionBody whole = new PasskeyAssertionBody("cred-1", b64,
                new PasskeyAssertionResponse(b64, b64, b64, b64), "public-key", "platform", Map.of());
        PasskeyAssertionBody withoutResponse = new PasskeyAssertionBody("cred-1", b64, null, "public-key", null, null);
        MockHttpServletRequest withoutChallenge = new MockHttpServletRequest();
        withoutChallenge.setSession(new MockHttpSession());

        assertThat(refusals(service, whole, new MockHttpServletRequest())).containsExactly(
                "The passkey assertion is not valid (session).", "패스키 서명(assertion)이 올바르지 않습니다(session).");
        assertThat(refusals(service, whole, withoutChallenge)).containsExactly(
                "The passkey assertion is not valid (challenge).", "패스키 서명(assertion)이 올바르지 않습니다(challenge).");
        assertThat(refusals(service, null, challenged())).containsExactly(
                "The passkey assertion is not valid (response).", "패스키 서명(assertion)이 올바르지 않습니다(response).");
        assertThat(refusals(service, withoutResponse, challenged())).containsExactly(
                "The passkey assertion is not valid (response).", "패스키 서명(assertion)이 올바르지 않습니다(response).");
        assertThat(refusals(service, whole, challenged())).containsExactly(
                "The passkey assertion is not valid (signature).", "패스키 서명(assertion)이 올바르지 않습니다(signature).");
    }

    /** A request whose session holds a challenge that waits for its assertion. */
    private static MockHttpServletRequest challenged() {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(ReauthSession.PASSKEY_OPTIONS_ATTR, PublicKeyCredentialRequestOptions.builder()
                .challenge(new Bytes(new byte[] {9, 8, 7})).rpId("localhost").build());
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setSession(session);
        return request;
    }

    /** The English and the Korean sentence of the refusal of {@code body}. */
    private static List<@Nullable String> refusals(ReauthService service, @Nullable PasskeyAssertionBody body,
            MockHttpServletRequest request) {
        AdminException refused = catchThrowableOfType(AdminException.class,
                () -> service.verifyPasskey(body, OwnerIdentity.of("passkey:cred-1"), request));
        ResourceBundleMessageSource messages = new ResourceBundleMessageSource();
        messages.setBasename("messages/ledger-errors");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);
        AdminProblems problems = new AdminProblems(messages, new SimpleIdGenerator());
        return Arrays.asList(problems.problem(refused, Locale.ENGLISH).getDetail(),
                problems.problem(refused, Locale.KOREAN).getDetail());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5999")
    @Test
    @DisplayName("ReauthService.beginOidc and ReauthController.beginOidc handle missing, non-iterable, empty, and active OIDC "
            + "registrations")
    void beginOidcCoversRegistrationDiscoveryAndControllerDelegation() {
        LoginAttempts attempts = freshAttempts();
        AdminTokenProvider provider = tokenProvider(attempts);
        OwnerIdentity oidcActor = OwnerIdentity.of("oidc:owner@example.com");
        MockHttpServletRequest request = new MockHttpServletRequest();

        // 1. Null repository
        ReauthService noOidc = new ReauthService(provider, attempts, NO_DELAY, providerOf(null), providerOf(null),
                FIXED_CLOCK);
        assertThatThrownBy(() -> noOidc.beginOidc("/rules", oidcActor, request))
                .satisfies(refusal("reauth", ValidationReason.REAUTH_REQUIRED));

        // 2. Non-iterable repository
        ClientRegistrationRepository nonIterable = _ -> null;
        ReauthService nonIterableService = new ReauthService(provider, attempts, NO_DELAY, providerOf(null),
                providerOf(nonIterable), FIXED_CLOCK);
        assertThatThrownBy(() -> nonIterableService.beginOidc("/rules", oidcActor, request))
                .satisfies(refusal("reauth", ValidationReason.REAUTH_REQUIRED));

        // 3. Iterable repository with a non-ClientRegistration entry followed by no matching registration
        @RequiredArgsConstructor
        class MixedRepo implements ClientRegistrationRepository, Iterable<Object> {
            private final List<Object> entries;

            @Override
            public @Nullable ClientRegistration findByRegistrationId(String registrationId) {
                return null;
            }

            @Override
            public Iterator<Object> iterator() {
                return entries.iterator();
            }
        }
        ReauthService emptyIterableService = new ReauthService(provider, attempts, NO_DELAY, providerOf(null),
                providerOf(new MixedRepo(List.of("not-a-registration"))), FIXED_CLOCK);
        assertThatThrownBy(() -> emptyIterableService.beginOidc("/rules", oidcActor, request))
                .satisfies(refusal("reauth", ValidationReason.REAUTH_REQUIRED));

        // 4. Active registration via InMemoryClientRegistrationRepository and ReauthController
        ClientRegistration reg = ClientRegistration.withRegistrationId("corp-sso")
                .clientId("cid")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .authorizationUri("https://idp.example/auth")
                .tokenUri("https://idp.example/token")
                .build();
        InMemoryClientRegistrationRepository activeRepo = new InMemoryClientRegistrationRepository(reg);
        ReauthService activeService = new ReauthService(provider, attempts, NO_DELAY, providerOf(null),
                providerOf(activeRepo), FIXED_CLOCK);
        ReauthController controller = new ReauthController(activeService);

        String redirect = controller.beginOidc("/rules", oidcActor, request);
        assertThat(redirect).isEqualTo("redirect:/oauth2/authorization/corp-sso");
        HttpSession pending = Objects.requireNonNull(request.getSession(false));
        assertThat(pending.getAttribute(ReauthSession.OIDC_PENDING_ATTR))
                .isEqualTo(new ReauthSession.PendingOidc("oidc:owner@example.com", "/rules"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7319")
    @Test
    @DisplayName("every step-up state is stored in the session while its mutex is held, so a request that takes it out sees all "
            + "of it or nothing")
    void stepUpStateIsStoredUnderTheMutexOfTheSession() {
        List<String> unguarded = new ArrayList<>();
        MockHttpSession session = new MockHttpSession() {
            @Override
            public void setAttribute(String name, @Nullable Object value) {
                if (!Thread.holdsLock(this)) {
                    unguarded.add(name);
                }
                super.setAttribute(name, value);
            }
        };
        OwnerIdentity actor = OwnerIdentity.of("oidc:owner@example.com");

        ReauthSession.requestOidc(session, actor, "/rules");
        ReauthSession.markVerified(session, StepUpState.METHOD_OIDC, FIXED_CLOCK.instant());

        assertThat(unguarded).isEmpty();
        assertThat(ReauthSession.takeOidc(session)).isEqualTo(new ReauthSession.PendingOidc(actor.value(), "/rules"));
        assertThat(ReauthSession.takeOidc(session)).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0402")
    @Test
    @DisplayName("StepUpReauthResolver returns unverified when principal is absent or not an Authentication")
    void stepUpReauthResolverHandlesMissingAndAuthenticatedPrincipals() throws NoSuchMethodException {
        OwnerActorResolver owners = mock(OwnerActorResolver.class);
        StepUpReauthResolver resolver = new StepUpReauthResolver(owners, FIXED_CLOCK);
        MethodParameter param = new MethodParameter(
                AdminReauthBoundaryTest.class.getDeclaredMethod("stepUpParamHolder", StepUpState.class), 0);
        assertThat(resolver.supportsParameter(param)).isTrue();

        // The resolver reads the principal of the servlet request (as ServletWebRequest does in production).
        NativeWebRequest noPrincipal = mock(NativeWebRequest.class);
        when(noPrincipal.getNativeRequest(jakarta.servlet.http.HttpServletRequest.class))
                .thenReturn(new MockHttpServletRequest());

        StepUpState unverified = resolver.resolveArgument(param, null, noPrincipal, null);
        assertThat(unverified.verified()).isFalse();
        assertThat(unverified.signInMethod()).isEqualTo(StepUpState.METHOD_UNKNOWN);

        MockHttpServletRequest plainPrincipalReq = new MockHttpServletRequest();
        plainPrincipalReq.setUserPrincipal(() -> "owner");
        NativeWebRequest plainPrincipal = mock(NativeWebRequest.class);
        when(plainPrincipal.getNativeRequest(jakarta.servlet.http.HttpServletRequest.class))
                .thenReturn(plainPrincipalReq);
        assertThat(resolver.resolveArgument(param, null, plainPrincipal, null).verified()).isFalse();

        Authentication auth = UsernamePasswordAuthenticationToken.authenticated("owner", null, List.of());
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpSession session = new MockHttpSession();
        ReauthSession.markVerified(session, StepUpState.METHOD_TOKEN, NOW);
        req.setSession(session);
        req.setUserPrincipal(auth);
        NativeWebRequest authedReq = mock(NativeWebRequest.class);
        when(authedReq.getNativeRequest(jakarta.servlet.http.HttpServletRequest.class)).thenReturn(req);
        when(owners.of(auth)).thenReturn(OwnerIdentity.of("token:owner"));

        StepUpState verified = resolver.resolveArgument(param, null, authedReq, null);
        assertThat(verified.verified()).isTrue();
        assertThat(verified.signInMethod()).isEqualTo(StepUpState.METHOD_TOKEN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7320")
    @Test
    @DisplayName("verifyPasskey takes the stored WebAuthn challenge out under the lock of the session: a request that comes while another "
            + "one takes it waits, finds none and is refused, and the challenge is verified once")
    void verifyPasskeyConsumesChallengeOnceConcurrently() throws Exception {
        LoginAttempts attempts = freshAttempts();
        AdminTokenProvider provider = tokenProvider(attempts);
        WebAuthnRelyingPartyOperations ops = mock(WebAuthnRelyingPartyOperations.class);
        ReauthService service = new ReauthService(provider, attempts, NO_DELAY, providerOf(ops), providerOf(null),
                FIXED_CLOCK);
        OwnerIdentity passkeyActor = OwnerIdentity.of("passkey:cred-1");
        String b64 = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[] {1, 2, 3, 4});
        PasskeyAssertionBody body = new PasskeyAssertionBody("cred-1", b64,
                new PasskeyAssertionResponse(b64, b64, b64, null), "public-key", "platform", Map.of());
        HeldSession session = new HeldSession(ReauthSession.PASSKEY_OPTIONS_ATTR);
        PublicKeyCredentialRequestOptions options = PublicKeyCredentialRequestOptions.builder()
                .challenge(new Bytes(new byte[] {4, 5, 6})).rpId("localhost").build();
        session.setAttribute(ReauthSession.PASSKEY_OPTIONS_ATTR, options);
        Callable<Optional<ErrorCode>> attempt = () -> {
            MockHttpServletRequest req = new MockHttpServletRequest();
            req.setSession(session);
            try {
                service.verifyPasskey(body, passkeyActor, req);
                return Optional.empty();
            } catch (AdminException refused) {
                return Optional.of(refused.code());
            }
        };

        List<Optional<ErrorCode>> refusals = session.inTurn(attempt, attempt);

        assertThat(refusals).containsExactly(Optional.empty(), Optional.of(AdminCode.PASSKEY_ASSERTION_INVALID));
        verify(ops).authenticate(any());
        assertThat(session.getAttribute(ReauthSession.PASSKEY_OPTIONS_ATTR)).isNull();
    }

    /** What a controller method with the argument looks like (the holder of the MethodParameter). */
    private static StepUpState stepUpParamHolder(StepUpState state) {
        return state;
    }
}
