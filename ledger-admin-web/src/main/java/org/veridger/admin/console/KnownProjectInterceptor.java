// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.value.VisibleText;

/**
 * Answers a screen asked for a project that is not in the list the same way on every screen that takes a project, instead of an
 * empty list here and another project there. A page that takes none ignores the parameter, as the authorization endpoint of
 * OAuth has to ignore one that it does not know. A blank value, and the value for every project, name no project. A page that is
 * open without a sign-in
 * is left as it is, so it does not tell which projects there are. It is part of the console: without a ledger database there
 * is no list of projects to check against. A list whose {@code project} only narrows it says so with {@link NarrowsByProject}.
 */
@Component
@RequiredArgsConstructor
class KnownProjectInterceptor implements HandlerInterceptor, WebMvcConfigurer {

    /**
     * The {@code project} of this page narrows a list, also by a part of a name, as links of earlier editions do. It does not
     * name the project of the page, so a text that fits none leaves the list empty.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    @interface NarrowsByProject {
    }

    private static final String PROJECT = "project";

    private final ChoiceLists choices;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String project = request.getParameter(PROJECT);
        if (HttpMethod.GET.matches(request.getMethod()) && request.getUserPrincipal() != null && handler instanceof HandlerMethod method
                && screen(method) && takesProject(method)
                && !VisibleText.token(project).isEmpty() && !OverviewService.ALL_PROJECTS.equals(project)
                && choices.orderedProjects().stream().noneMatch(known -> Objects.equals(known.id(), project))) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of(PROJECT, project));
        }
        return true;
    }

    /** A handler takes a project as a request parameter of that name, or as a part of the parameters that it binds to a record. */
    private static boolean takesProject(HandlerMethod method) {
        return Arrays.stream(method.getMethod().getParameters()).anyMatch(parameter -> {
            RequestParam named = AnnotatedElementUtils.findMergedAnnotation(parameter, RequestParam.class);
            if (named != null) {
                return PROJECT.equals(named.name().isEmpty() ? parameter.getName() : named.name());
            }
            return parameter.getType().isRecord()
                    && Arrays.stream(parameter.getType().getRecordComponents()).anyMatch(part -> PROJECT.equals(part.getName()));
        });
    }

    /** A handler that answers with a page; one that answers with a body serves a page that was already let in. */
    private static boolean screen(HandlerMethod method) {
        return !method.hasMethodAnnotation(ResponseBody.class) && !method.hasMethodAnnotation(NarrowsByProject.class)
                && !AnnotatedElementUtils.hasAnnotation(method.getBeanType(), ResponseBody.class);
    }
}
