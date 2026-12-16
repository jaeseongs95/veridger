// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/**
 * Exposes {@link SafeMarkdown} as a normal Thymeleaf model variable ({@code ${markdown.render(...)}}) across all
 * console views so {@code th:utext} can invoke it safely under Thymeleaf 3.1+ restricted expression mode.
 */
@ControllerAdvice(basePackageClasses = ConsoleConfiguration.class)
public class ConsoleMarkdownAdvice {

    private final SafeMarkdown markdown;

    public ConsoleMarkdownAdvice(SafeMarkdown markdown) {
        this.markdown = markdown;
    }

    @ModelAttribute("markdown")
    public SafeMarkdown markdown() {
        return markdown;
    }
}
