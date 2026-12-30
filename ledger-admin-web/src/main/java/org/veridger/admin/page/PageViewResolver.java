// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.page;

import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.core.Ordered;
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
}
