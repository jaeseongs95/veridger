// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The calls of the template fragments that have no parameter list. Such a fragment takes its values as named arguments and
 * declares them with the {@code @thymesVar} hints that open its element: the IDE types a parameter of a parameter list as
 * {@code Object}, so a fragment whose values are typed declares them by hints instead. Thymeleaf checks nothing for a fragment
 * without a parameter list: a call that leaves a value out would silently read a model attribute of the same name, and a
 * misspelt name would pass unnoticed. This class finds those fragments and their calls and names every call that does not pass
 * exactly the declared names as named arguments.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class TemplateFragmentCalls {

    /** A {@code th:fragment}, {@code data-th-fragment} attribute; group 1 or 2 is its value. */
    private static final Pattern FRAGMENT_ATTRIBUTE =
            Pattern.compile("(?<![\\w:-])(?:th:|data-th-)fragment\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')");
    /** The value of a fragment attribute: the name, then an optional parameter list (group 2). */
    private static final Pattern FRAGMENT_SIGNATURE = Pattern.compile("\\s*([\\w-]+)\\s*(\\((.*)\\))?\\s*", Pattern.DOTALL);
    /** An inclusion attribute; group 1 or 2 is its value. */
    private static final Pattern CALL_ATTRIBUTE =
            Pattern.compile("(?<![\\w:-])(?:th:|data-th-)(?:replace|insert|include)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')");
    /** The text of a hint comment once its comment markers are removed, as the IDE plugin matches it. */
    private static final Pattern HINT = Pattern.compile("@thymesVar id=\"(.+?)\" type=\"(.*)\"", Pattern.DOTALL);
    /** A named argument: a name, then a single equals sign (not the comparison {@code ==}). */
    private static final Pattern NAMED_ARGUMENT = Pattern.compile("([A-Za-z_]\\w*)\\s*=(?!=)(.*)", Pattern.DOTALL);
    /** A comment, but not one whose content Thymeleaf reads as a part of the template. */
    private static final Pattern COMMENT = Pattern.compile("<!--(?!/\\*/).*?-->", Pattern.DOTALL);

    /** A fragment without a parameter list and the names its opening hints declare, in their order. */
    record Fragment(String template, String name, List<String> declared) {
    }

    /** One fragment expression of an inclusion attribute; {@code arguments} is empty when it has no parentheses. */
    record Call(String template, int line, String targetTemplate, String fragment, List<String> arguments) {
    }

    /** What a scan saw: how many calls of fragments without a parameter list it checked, and what is wrong with them. */
    record Result(int checkedCalls, List<String> violations) {
    }

    /**
     * Checks every call of a fragment without a parameter list in the given templates.
     *
     * @param templates the template name (the path under the templates folder, without {@code .html}) to its text
     */
    static Result check(Map<String, String> templates) {
        Map<String, Fragment> fragments = new LinkedHashMap<>();
        templates.forEach((template, html) -> fragments(template, html)
                .forEach(fragment -> fragments.put(key(template, fragment.name()), fragment)));
        int checked = 0;
        List<String> violations = new ArrayList<>();
        for (Map.Entry<String, String> entry : templates.entrySet()) {
            for (Call call : calls(entry.getKey(), entry.getValue())) {
                Fragment fragment = fragments.get(key(call.targetTemplate(), call.fragment()));
                if (fragment == null) {
                    continue;
                }
                checked++;
                String problem = problem(call, fragment);
                if (!problem.isEmpty()) {
                    violations.add(call.template() + ".html:" + call.line() + " " + call.targetTemplate() + " :: "
                            + call.fragment() + " - " + problem);
                }
            }
        }
        return new Result(checked, violations);
    }

    /**
     * The elements that a call of a fragment takes with it by mistake. The name of a fragment in a call is a selector of
     * Thymeleaf: it means the fragment of that name and every element with that tag. An element inside the fragment comes with
     * it anyway; one elsewhere in the template is put out by each call, too.
     *
     * @param templates the template name (the path under the templates folder, without {@code .html}) to its text
     */
    static List<String> elementsTakenForFragments(Map<String, String> templates) {
        Set<String> called = new LinkedHashSet<>();
        templates.forEach((template, html) -> calls(template, html)
                .forEach(call -> called.add(key(call.targetTemplate(), call.fragment()))));
        List<String> taken = new ArrayList<>();
        templates.forEach((template, source) -> {
            String html = COMMENT.matcher(source).replaceAll(comment -> comment.group().replaceAll("[^\\n]", " "));
            Matcher attribute = FRAGMENT_ATTRIBUTE.matcher(html);
            while (attribute.find()) {
                Matcher signature = FRAGMENT_SIGNATURE.matcher(value(attribute));
                if (!signature.matches() || !called.contains(key(template, signature.group(1)))) {
                    continue;
                }
                int start = html.lastIndexOf('<', attribute.start());
                int end = endOfElement(html, start);
                Matcher element = openingTag(signature.group(1)).matcher(html);
                while (element.find()) {
                    if (element.start() < start || element.start() >= end) {
                        taken.add(template + ".html:" + lineOf(html, element.start()) + " <" + signature.group(1)
                                + "> is taken for the fragment of line " + lineOf(html, start));
                    }
                }
            }
        });
        return taken;
    }

    /** The fragments of a template that have no parameter list (or an empty one), each with the hints that open it. */
    static List<Fragment> fragments(String template, String html) {
        List<Fragment> fragments = new ArrayList<>();
        Matcher attribute = FRAGMENT_ATTRIBUTE.matcher(html);
        while (attribute.find()) {
            Matcher signature = FRAGMENT_SIGNATURE.matcher(value(attribute));
            if (!signature.matches() || (signature.group(2) != null && !signature.group(3).isBlank())) {
                continue;
            }
            fragments.add(new Fragment(template, signature.group(1), openingHints(html, endOfTag(html, attribute.end()))));
        }
        return fragments;
    }

    /** The fragment expressions of the inclusion attributes of a template, in the order they appear. */
    static List<Call> calls(String template, String html) {
        List<Call> calls = new ArrayList<>();
        Matcher attribute = CALL_ATTRIBUTE.matcher(html);
        while (attribute.find()) {
            String value = value(attribute);
            int valueStart = attribute.start(attribute.group(1) != null ? 1 : 2);
            int from = 0;
            while (true) {
                int separator = separatorIndex(value, from);
                if (separator < 0) {
                    break;
                }
                from = separator + 2;
                int nameStart = skipWhitespace(value, from);
                int nameEnd = nameStart;
                while (nameEnd < value.length() && isNameChar(value.charAt(nameEnd))) {
                    nameEnd++;
                }
                if (nameEnd == nameStart) {
                    continue;
                }
                List<String> arguments = List.of();
                int open = skipWhitespace(value, nameEnd);
                if (open < value.length() && value.charAt(open) == '(') {
                    int close = matchingParenthesis(value, open);
                    arguments = splitArguments(value.substring(open + 1, close));
                    from = close + 1;
                } else {
                    from = nameEnd;
                }
                String target = templateBefore(value, separator);
                int line = lineOf(html, valueStart + separator);
                calls.add(new Call(template, line, target.isEmpty() || "this".equals(target) ? template : target,
                        value.substring(nameStart, nameEnd), arguments));
            }
        }
        return calls;
    }

    /** What is wrong with one call, or an empty text: positional arguments, declared names left out, names not declared. */
    static String problem(Call call, Fragment fragment) {
        List<String> positional = new ArrayList<>();
        Set<String> passed = new LinkedHashSet<>();
        List<String> repeated = new ArrayList<>();
        for (String argument : call.arguments()) {
            Matcher named = NAMED_ARGUMENT.matcher(argument);
            if (!named.matches()) {
                positional.add(argument);
            } else if (!passed.add(named.group(1))) {
                repeated.add(named.group(1));
            }
        }
        Set<String> missing = new LinkedHashSet<>(fragment.declared());
        missing.removeAll(passed);
        Set<String> undeclared = new LinkedHashSet<>(passed);
        fragment.declared().forEach(undeclared::remove);
        List<String> problems = new ArrayList<>();
        if (!positional.isEmpty()) {
            problems.add("positional arguments " + positional);
        }
        if (!missing.isEmpty()) {
            problems.add("missing " + missing);
        }
        if (!undeclared.isEmpty()) {
            problems.add("not declared by the fragment " + undeclared);
        }
        if (!repeated.isEmpty()) {
            problems.add("passed twice " + repeated);
        }
        return String.join("; ", problems);
    }

    /** The top-level arguments of a parameter list: commas inside parentheses, braces, brackets or quotes do not split. */
    static List<String> splitArguments(String text) {
        List<String> arguments = new ArrayList<>();
        if (text.isBlank()) {
            return arguments;
        }
        int depth = 0;
        char quote = 0;
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '(' || c == '{' || c == '[') {
                depth++;
            } else if (c == ')' || c == '}' || c == ']') {
                depth--;
            } else if (c == ',' && depth == 0) {
                arguments.add(text.substring(start, i).trim());
                start = i + 1;
            }
        }
        arguments.add(text.substring(start).trim());
        return arguments;
    }

    private static List<String> openingHints(String html, int from) {
        List<String> declared = new ArrayList<>();
        int i = from;
        while (true) {
            i = skipWhitespace(html, i);
            if (!html.startsWith("<!--", i)) {
                return declared;
            }
            int end = html.indexOf("-->", i + 4);
            if (end < 0) {
                return declared;
            }
            String text = html.substring(i + 4, end).trim();
            if (text.startsWith("/*") && text.endsWith("*/")) {
                text = text.substring(2, text.length() - 2).trim();
            }
            Matcher hint = HINT.matcher(text);
            // an ordinary comment between the hints explains one of them, it does not end them
            if (hint.matches()) {
                declared.add(hint.group(1));
            }
            i = end + 3;
        }
    }

    private static Pattern openingTag(String name) {
        return Pattern.compile("<" + Pattern.quote(name) + "(?=[\\s/>])", Pattern.CASE_INSENSITIVE);
    }

    /** The index after the closing tag of the element that starts at {@code start}. */
    private static int endOfElement(String html, int start) {
        int nameEnd = start + 1;
        while (isNameChar(html.charAt(nameEnd)) || html.charAt(nameEnd) == ':') {
            nameEnd++;
        }
        String name = html.substring(start + 1, nameEnd);
        Matcher tag = Pattern.compile("<(/?)" + Pattern.quote(name) + "(?=[\\s/>])", Pattern.CASE_INSENSITIVE).matcher(html);
        int depth = 0;
        int from = start;
        while (tag.find(from)) {
            from = endOfTag(html, tag.end());
            if (tag.group(1).isEmpty()) {
                depth += html.charAt(from - 2) == '/' ? 0 : 1;
            } else {
                depth--;
            }
            if (depth == 0) {
                return from;
            }
        }
        throw new IllegalArgumentException("the element <" + name + "> of line " + lineOf(html, start) + " is not closed");
    }

    /** The index after the {@code >} that closes the opening tag; a {@code >} inside a quoted attribute value does not close it. */
    private static int endOfTag(String html, int from) {
        char quote = 0;
        for (int i = from; i < html.length(); i++) {
            char c = html.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '>') {
                return i + 1;
            }
        }
        return html.length();
    }

    private static int matchingParenthesis(String text, int open) {
        int depth = 0;
        char quote = 0;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '(' || c == '{' || c == '[') {
                depth++;
            } else if (c == ')' || c == '}' || c == ']') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        throw new IllegalArgumentException("unbalanced parameter list: " + text.substring(open));
    }

    /** The index of the next {@code ::} at or after {@code from} that is not inside a quoted literal, or -1. */
    private static int separatorIndex(String text, int from) {
        char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else if (c == '\'') {
                quote = c;
            } else if (i >= from && text.startsWith("::", i)) {
                return i;
            }
        }
        return -1;
    }

    /** The template name written before {@code ::}, back to the opening {@code ~{} or a space; empty for {@code ~{::name}}. */
    private static String templateBefore(String value, int separator) {
        int end = separator;
        while (end > 0 && Character.isWhitespace(value.charAt(end - 1))) {
            end--;
        }
        int start = end;
        while (start > 0 && (isNameChar(value.charAt(start - 1)) || value.charAt(start - 1) == '/'
                || value.charAt(start - 1) == '.')) {
            start--;
        }
        return value.substring(start, end);
    }

    private static boolean isNameChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '-';
    }

    private static int skipWhitespace(String text, int from) {
        int i = from;
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int lineOf(String text, int offset) {
        int line = 1;
        for (int i = 0; i < offset; i++) {
            if (text.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    private static String value(Matcher attribute) {
        return attribute.group(1) != null ? attribute.group(1) : attribute.group(2);
    }

    private static String key(String template, String fragment) {
        return template + " :: " + fragment;
    }
}
