// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.workrule;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.Tokens;
import org.veridger.domain.workrule.WorkRuleMarkdown.RuleRow;
import org.veridger.domain.workrule.WorkRuleMarkdown.Words;

/**
 * Reads the document that {@link WorkRuleMarkdown#render} writes, line by line in the order it writes them. Every line has to be
 * the one that an export has there: a document that was changed into another form is refused with the number of the line, so
 * that no rule is read from a line that only looks like one.
 */
final class WorkRuleMarkdownReader {

    private static final String SET = "## ";
    /**
     * The heading of a rule. A line of the document ends at LF alone, so the title may hold what other line breaks a title of an
     * older version was stored with (U+0085, U+2028, U+2029).
     */
    private static final Pattern RULE = Pattern.compile("### (\\S+) \\(v(\\d{1,18})\\): (.+)", Pattern.DOTALL);

    private final String[] lines;
    private final int end;
    private final Words words;
    private int next;

    WorkRuleMarkdownReader(String text) {
        this.lines = text.split("\n", -1);
        this.end = lines[lines.length - 1].isEmpty() ? lines.length - 1 : lines.length;
        this.words = Words.of(WorkRuleMarkdown.langOf(lines[0]).orElseThrow(this::damaged));
        this.next = 1;
    }

    List<RuleRow> rules() {
        blank();
        between("# " + words.document() + ": ", "");
        blank();
        field(words.revision());
        field(words.digest());
        blank();
        List<RuleRow> rules = new ArrayList<>();
        if (nextIs(words.noRules())) {
            next++;
            if (next < end) {
                throw damaged();
            }
            return rules;
        }
        String set = set();
        while (true) {
            rules.add(rule(set, rules.size() + 1));
            if (next >= end) {
                return rules;
            }
            blank();
            if (line().startsWith(SET)) {
                set = set();
            }
        }
    }

    private String set() {
        String set = between(SET, "");
        blank();
        return set;
    }

    private RuleRow rule(String set, int position) {
        Matcher heading = RULE.matcher(line());
        if (!heading.matches()) {
            throw damaged();
        }
        next++;
        blank();
        WorkRuleLevel level = Tokens.parse("level", field(words.level()), WorkRuleLevel.values());
        List<WorkRulePhase> phases = WorkRulePhase.decode(field(words.phases()));
        WorkRuleRole role = Tokens.parse("role", field(words.role()), WorkRuleRole.values());
        String kind = field(words.kind());
        String adr = optionalField(WorkRuleMarkdown.ADR);
        String overrides = optionalField(words.overrides());
        blank();
        String body = quoted();
        String sourceQuote = null;
        if (next + 1 < end && lines[next].isEmpty() && Objects.equals("#### " + words.sourceQuote(), lines[next + 1])) {
            next += 2;
            blank();
            sourceQuote = quoted();
        }
        return new RuleRow(heading.group(1), set, Long.parseLong(heading.group(2)), level, phases, role, kind, position,
                heading.group(3), body, adr, sourceQuote, overrides);
    }

    /** The text of a block quote, which has one line at least. */
    private String quoted() {
        List<String> text = new ArrayList<>();
        do {
            text.add(between(WorkRuleMarkdown.QUOTE, ""));
        } while (next < end && lines[next].startsWith(WorkRuleMarkdown.QUOTE));
        return String.join("\n", text);
    }

    private String field(String name) {
        return between(fieldStart(name), "`");
    }

    private @Nullable String optionalField(String name) {
        return line().startsWith(fieldStart(name)) ? field(name) : null;
    }

    private static String fieldStart(String name) {
        return "- " + name + ": `";
    }

    private void blank() {
        if (!nextIs("")) {
            throw damaged();
        }
        next++;
    }

    /** What the next line holds between {@code start} and {@code close}, which are how an export begins and ends it. */
    private String between(String start, String close) {
        String line = line();
        if (line.length() < start.length() + close.length() || !line.startsWith(start) || !line.endsWith(close)) {
            throw damaged();
        }
        next++;
        return line.substring(start.length(), line.length() - close.length());
    }

    private boolean nextIs(String expected) {
        return Objects.equals(expected, line());
    }

    private String line() {
        if (next >= end) {
            throw damaged();
        }
        return lines[next];
    }

    private ValidationException damaged() {
        return ValidationException.invalid("content", ValidationReason.WORK_RULES_EXPORT_DAMAGED, Integer.toString(next + 1));
    }
}
