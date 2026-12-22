// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.web.util.HtmlUtils;

/**
 * An input that the page of a refused form marks as the one to change.
 *
 * @param id       the id of the input
 * @param sentence what is wrong with it: the error that the input names in {@code aria-describedby}, or an empty text when the
 *                 page has no such element
 */
public record RefusedInput(String id, String sentence) {

    private static final Pattern MARKED = Pattern.compile("<(?:input|select|textarea)\\b(?=[^>]*\\baria-invalid=\"true\")([^>]*)>");
    private static final Pattern ID = Pattern.compile("\\bid=\"([^\"]*)\"");
    private static final Pattern DESCRIBED_BY = Pattern.compile("\\baria-describedby=\"([^\"]*)\"");
    private static final Pattern ERROR = Pattern.compile("<p\\b(?=[^>]*\\bclass=\"field-error\")([^>]*)>([^<]*)</p>");

    /** The marked inputs of the page, in their order. */
    public static List<RefusedInput> of(String html) {
        return MARKED.matcher(html).results()
                .map(input -> new RefusedInput(first(ID, input.group(1)),
                        sentence(html, List.of(first(DESCRIBED_BY, input.group(1)).split(" ")))))
                .toList();
    }

    private static String sentence(String html, List<String> describedBy) {
        return ERROR.matcher(html).results().filter(error -> describedBy.contains(first(ID, error.group(1))))
                .map(error -> HtmlUtils.htmlUnescape(error.group(2).strip())).findFirst().orElse("");
    }

    private static String first(Pattern attribute, String attributes) {
        Matcher found = attribute.matcher(attributes);
        return found.find() ? found.group(1) : "";
    }
}
