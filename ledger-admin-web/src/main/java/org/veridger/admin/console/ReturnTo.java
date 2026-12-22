// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriUtils;

/**
 * The place a form of a list page goes back to after it was sent: the page it was sent from, with the narrowing, the page and
 * the selection the owner had. The form carries it as text; only the path of the list itself, with parameters the list knows,
 * is read from it, and the address the answer goes to is made again from the values read (never the text as it came), so a
 * form can only lead back to its own list.
 */
final class ReturnTo {

    /** The longest return address that is read; a longer one is not a page of the list. */
    static final int MAX_LENGTH = 8192;

    /** A page size as the links of a list write it. */
    private static final Pattern PAGE_SIZE = Pattern.compile("[0-9]{1,9}");

    private ReturnTo() {
    }

    /**
     * The parameters of {@code text} when it is the address of the page {@code path} (exactly that path, then nothing or a
     * query), every parameter is one of {@code names}, and the text holds no fragment, no backslash and no control
     * character; empty otherwise. Values are decoded; a blank one is left out.
     */
    static Optional<Map<String, List<String>>> parameters(@Nullable String text, String path, Set<String> names) {
        if (text == null || text.length() > MAX_LENGTH || !text.startsWith(path)) {
            return Optional.empty();
        }
        String rest = text.substring(path.length());
        if (!rest.isEmpty() && rest.charAt(0) != '?') {
            return Optional.empty();
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 || c == 0x7f || c == '#' || c == '\\') {
                return Optional.empty();
            }
        }
        Map<String, List<String>> parameters = new LinkedHashMap<>();
        if (rest.length() <= 1) {
            return Optional.of(parameters);
        }
        for (String pair : rest.substring(1).split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int equals = pair.indexOf('=');
            String name;
            String value;
            try {
                name = decode(equals < 0 ? pair : pair.substring(0, equals));
                value = equals < 0 ? "" : decode(pair.substring(equals + 1));
            } catch (IllegalArgumentException damaged) {
                return Optional.empty();
            }
            if (!names.contains(name)) {
                return Optional.empty();
            }
            if (StringUtils.hasText(value)) {
                parameters.computeIfAbsent(name, ignored -> new ArrayList<>()).add(value);
            }
        }
        return Optional.of(parameters);
    }

    /** The first value of a parameter, or null. */
    static @Nullable String first(Map<String, List<String>> parameters, String name) {
        List<String> values = parameters.get(name);
        return values == null ? null : values.getFirst();
    }

    /** The page size of the parameters ({@code limit}), or null (the page size of the list) when it is absent or no page size. */
    static @Nullable Integer limit(Map<String, List<String>> parameters) {
        String value = first(parameters, "limit");
        return value != null && PAGE_SIZE.matcher(value).matches() ? Integer.valueOf(value) : null;
    }

    private static String decode(String text) {
        return UriUtils.decode(text.replace("+", " "), StandardCharsets.UTF_8);
    }
}
