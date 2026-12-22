// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.web.util.HtmlUtils;

/**
 * A copy button of a page as its reader meets it, whatever the order of its attributes and the line breaks between them.
 *
 * @param look  the value of the {@code class} attribute
 * @param value the text that the button copies
 * @param name  the accessible name: the {@code aria-label}, or the shown text without one
 * @param text  the shown text
 */
public record CopyButton(String look, String value, String name, String text) {

    /** The look of a copy button beside a value. */
    public static final String LOOK = "secondary btn-sm";

    private static final Pattern BUTTON = Pattern.compile("<button\\b((?:[^>\"]|\"[^\"]*\")*)>(.*?)</button>", Pattern.DOTALL);
    private static final Pattern ATTRIBUTE = Pattern.compile("([\\w-]+)=\"([^\"]*)\"");

    /** The copy buttons of the page, in their order. */
    public static List<CopyButton> of(String html) {
        return BUTTON.matcher(html).results()
                .filter(button -> !attribute(button.group(1), "data-copy", "").isEmpty())
                .map(button -> {
                    String text = HtmlUtils.htmlUnescape(button.group(2).strip());
                    return new CopyButton(attribute(button.group(1), "class", ""), attribute(button.group(1), "data-copy", ""),
                            attribute(button.group(1), "aria-label", text), text);
                })
                .toList();
    }

    private static String attribute(String attributes, String name, String otherwise) {
        Matcher attribute = ATTRIBUTE.matcher(attributes);
        while (attribute.find()) {
            if (name.equals(attribute.group(1))) {
                return HtmlUtils.htmlUnescape(attribute.group(2));
            }
        }
        return otherwise;
    }
}
