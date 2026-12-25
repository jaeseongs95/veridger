// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.reauth;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.core.MethodParameter;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.veridger.admin.security.BearerOwnerAuthentication;
import org.veridger.admin.security.OwnerActorResolver;
import org.veridger.application.admin.StepUpState;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Resolves {@link StepUpState} controller arguments from the active owner session so console controllers stay branchless
 * and delegate directly to a single application screen service method ({@code ARC-021}); console services that need the
 * state outside an argument use {@link #resolve(HttpServletRequest)}.
 *
 * <p>On a server whose owner signs in with the admin token, a session re-authenticates by presenting that token again
 * ({@link ReauthService#verifyToken}). A request that carries the token itself as {@code Authorization: Bearer} has just done
 * that, so it is its own proof ({@link BearerOwnerAuthentication#writes()}). A session that signed in with the token is not, and
 * neither is the token on a server whose owner signs in another way.
 */
@Component
@RequiredArgsConstructor
public final class StepUpReauthResolver implements HandlerMethodArgumentResolver {

    private final OwnerActorResolver owners;
    private final Clock clock;

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return StepUpState.class.equals(parameter.getParameterType());
    }

    @Override
    public StepUpState resolveArgument(MethodParameter parameter, @Nullable ModelAndViewContainer container,
            NativeWebRequest webRequest, @Nullable WebDataBinderFactory binders) {
        HttpServletRequest request = webRequest.getNativeRequest(HttpServletRequest.class);
        if (request == null) {
            return StepUpState.unverified(StepUpState.METHOD_UNKNOWN);
        }
        return resolve(request);
    }

    /** The step-up state of {@code request} for its signed-in owner: of the bearer token it carries, or {@link ReauthSession#resolve}. */
    public StepUpState resolve(HttpServletRequest request) {
        if (!(request.getUserPrincipal() instanceof Authentication authentication)) {
            return StepUpState.unverified(StepUpState.METHOD_UNKNOWN);
        }
        if (authentication instanceof BearerOwnerAuthentication bearer && bearer.writes()) {
            AtomicBoolean unspent = new AtomicBoolean(true);
            return StepUpState.verified(StepUpState.METHOD_TOKEN, clock.instant(), () -> unspent.getAndSet(false));
        }
        OwnerIdentity actor = owners.of(authentication);
        return ReauthSession.resolve(request, actor, clock);
    }
}
