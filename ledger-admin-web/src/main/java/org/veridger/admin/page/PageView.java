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
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.View;

/** Answers a handler that named the page {@code component} with that page ({@link PageRenderer}). */
@RequiredArgsConstructor
final class PageView implements View {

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
        response.setContentType(page.type().toString());
        response.getWriter().write(page.body());
    }
}
