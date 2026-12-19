// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.reauth;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import org.jspecify.annotations.Nullable;
import org.springframework.core.MethodParameter;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.veridger.admin.security.OwnerActorResolver;
import org.veridger.application.admin.StepUpState;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Resolves {@link StepUpState} controller arguments from the active owner session so console controllers stay branchless
 * and delegate directly to a single application screen service method ({@code ARC-021}); console services that need the
 * state outside an argument use {@link #resolve(HttpServletRequest)}.
 */
@Component
public final class StepUpReauthResolver implements HandlerMethodArgumentResolver {

    private final OwnerActorResolver owners;
    private final Clock clock;

    public StepUpReauthResolver(OwnerActorResolver owners, Clock clock) {
        this.owners = owners;
        this.clock = clock;
    }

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

    /** The step-up state of {@code request} for its signed-in owner ({@link ReauthSession#resolve}). */
    public StepUpState resolve(HttpServletRequest request) {
        if (!(request.getUserPrincipal() instanceof Authentication authentication)) {
            return StepUpState.unverified(StepUpState.METHOD_UNKNOWN);
        }
        OwnerIdentity actor = owners.of(authentication);
        return ReauthSession.resolve(request, actor, clock);
    }
}
