// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.veridger.admin.console.OverviewService;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.value.VisibleText;

/**
 * Answers a screen asked for a project that is not in the list the same way on every screen, instead of an empty list here and
 * another project there. A blank value, and the value for every project, name no project. A page that is open without a sign-in
 * is left as it is, so it does not tell which projects there are.
 */
@Component
@RequiredArgsConstructor
class KnownProjectInterceptor implements HandlerInterceptor {

    private final ChoiceLists choices;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String project = request.getParameter("project");
        if (HttpMethod.GET.matches(request.getMethod()) && request.getUserPrincipal() != null && handler instanceof HandlerMethod method && screen(method)
                && !VisibleText.token(project).isEmpty() && !OverviewService.ALL_PROJECTS.equals(project)
                && choices.orderedProjects().stream().noneMatch(known -> known.id().equals(project))) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("project", project));
        }
        return true;
    }

    /** A handler that answers with a page; one that answers with a body serves a page that was already let in. */
    private static boolean screen(HandlerMethod method) {
        return !method.hasMethodAnnotation(ResponseBody.class)
                && !AnnotatedElementUtils.hasAnnotation(method.getBeanType(), ResponseBody.class);
    }
}
