// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.page;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.View;
import org.springframework.web.servlet.view.UrlBasedViewResolver;

/**
 * Every view name of a handler is the name of a React page; the prefixes {@code redirect:} and {@code forward:} keep the meaning
 * that Spring MVC gives them.
 */
@Component
@RequiredArgsConstructor
public class PageViewResolver extends UrlBasedViewResolver {

    private final PageRenderer pages;

    /** Before the resolvers that Spring Boot adds for other kinds of views. */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 1;
    }

    /** The check of the parent for a class of views is left out: {@link #loadView} makes every view. */
    @Override
    protected void initApplicationContext() {
        // nothing to prepare
    }

    /** A page is made for the language of its request, and the cache of the parent keeps one view for each name alone. */
    @Override
    public boolean isCache() {
        return false;
    }

    @Override
    protected View loadView(String viewName, Locale locale) {
        return new PageView(viewName, locale, pages);
    }

    /** Answers a handler that named the page {@code component} with that page ({@link PageRenderer}). */
    @RequiredArgsConstructor
    private static final class PageView implements View {

        private final String component;
        private final Locale locale;
        private final PageRenderer pages;

        /** Named, because the content negotiation of Spring passes over a view that does not tell its type. */
        @Override
        public String getContentType() {
            return MediaType.TEXT_HTML_VALUE;
        }

        @Override
        public void render(@Nullable Map<String, ?> model, HttpServletRequest request, HttpServletResponse response)
                throws IOException {
            if (pages.outdated(request)) {
                response.setStatus(HttpStatus.CONFLICT.value());
                response.setHeader(PageRenderer.INERTIA_LOCATION, PageRenderer.address(request));
                response.addHeader(HttpHeaders.VARY, PageRenderer.VARY);
                return;
            }
            PageRenderer.Rendered page = pages.render(component, model == null ? Map.of() : model, request, locale);
            page.headers().forEach((String name, List<String> values) ->
                    values.forEach(value -> response.addHeader(name, value)));
            String cacheControl = page.headers().getCacheControl();
            if (cacheControl != null) {
                // one value: the error page of the container finds the header of the first answer already there
                response.setHeader(HttpHeaders.CACHE_CONTROL, cacheControl);
            }
            response.setContentType(page.type().toString());
            response.getWriter().write(page.body());
        }
    }
}
