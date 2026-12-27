// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.StringTemplateResolver;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.OAuthKeyState;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestTagState;
import org.veridger.domain.rule.VerificationVerdict;
import org.veridger.domain.workrule.RulesEnforce;
import org.veridger.domain.workrule.WorkRuleProposalState;
import org.veridger.domain.workrule.WorkRuleSetState;
import org.veridger.release.UpdateState;

/**
 * What the templates tell about their controls, with the sentences of both message bundles: the accessible name of a control
 * holds the text it shows (someone who speaks to the browser says what is on the button), a toggle and a step of the setup
 * tell their state, and a field with a least length says that length before it is sent.
 */
@VeridgerKind("UNIT")
class ControlTextTest {

    private static final Path RESOURCES = Path.of("src", "main", "resources");
    private static final String ATTRIBUTES = "(?:[^>\"]|\"[^\"]*\")*";
    private static final Pattern CONTROL = Pattern.compile("<(button|a|summary)\\b(" + ATTRIBUTES + ")>(.*?)</\\1>",
            Pattern.DOTALL);
    private static final Pattern TAG = Pattern.compile("<[a-z]+\\b(" + ATTRIBUTES + ")>");
    private static final Pattern FIXED_NAME = Pattern.compile("(?<![\\w:-])aria-label=\"([^\"]*)\"");
    private static final Pattern NAME = Pattern.compile("aria-label=\"?(.+?)(?=,[\\w-]+=|\"|$)", Pattern.DOTALL);
    private static final Pattern HIDDEN_TEXT = Pattern.compile("<span\\b[^>]*class=\"[^\"]*\\bsr-only\\b[^\"]*\""
            + ATTRIBUTES + ">.*?</span>", Pattern.DOTALL);
    private static final Pattern TEXT = Pattern.compile("th:text=\"([^\"]*)\"");
    private static final Pattern COMMENT = Pattern.compile("<!--.*?-->", Pattern.DOTALL);
    /** A text of a template that is shown when it is opened as a file, with more than one word. */
    private static final Pattern SAMPLE = Pattern.compile("\"\\s*>([^<>]*\\S\\s+\\S[^<>]*)<");
    private static final Pattern ARGUMENT = Pattern.compile("\\{\\d");
    private static final Pattern QUOTES = Pattern.compile("'+");
    private static final Pattern MESSAGE = Pattern.compile("#\\{([\\w.]+)");
    /** A message that takes the stored word of a state as its argument. */
    private static final Pattern STATE_IN_A_SENTENCE =
            Pattern.compile("#\\{[\\w.]+\\(\\$\\{[^{}]*(?:[sS]tate|[eE]nforce)\\(\\)\\.name\\(\\)}");
    private static final Pattern LEAST_LENGTH = Pattern.compile("<(?:input|textarea)\\b(" + ATTRIBUTES
            + "\\bminlength=\"(\\d+)\"" + ATTRIBUTES + ")>");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7043")
    @ParameterizedTest
    @ValueSource(strings = {"admin.properties", "admin_ko.properties"})
    @DisplayName("the accessible name of every button, link and summary with a name of its own holds the text it shows, and no control "
            + "hides a sentence that it shows from a screen reader")
    void theNameOfAControlHoldsItsText(String bundle) throws IOException {
        Properties messages = messages(bundle);
        List<String> mismatches = new ArrayList<>();
        int compared = 0;
        for (Path template : templates()) {
            compared += compareNames(template.getFileName().toString(), Files.readString(template, StandardCharsets.UTF_8),
                    messages, mismatches);
        }
        assertThat(compared).as("controls with a text and a name").isGreaterThan(20);
        assertThat(mismatches).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7044")
    @Test
    @DisplayName("the check of names finds a name that is not translated, a value that is shown but not named and a sentence that is "
            + "shown but hidden from a screen reader, and leaves out a text that only a screen reader gets")
    void theNameCheckFindsEveryKindOfMismatch() {
        Properties messages = new Properties();
        messages.setProperty("open", "Open {0}");
        messages.setProperty("close", "Close");
        List<String> found = new ArrayList<>();
        compareNames("bad", """
                <input type="checkbox" aria-label="Select this row">
                <button aria-label="Fixed" th:attr="aria-label=#{open(${a.id()})}"><span th:text="${b.id()}">B</span></button>
                <a th:aria-label="#{open(${a.id()})}" th:text="#{close}">Close</a>
                <button><span class="sr-only" th:text="${a.id()}">A</span><b aria-hidden="true" th:text="#{close}">Close</b></button>
                """, messages, found);
        assertThat(found).containsExactly("bad: \"Select this row\" is the same in every language",
                "bad: \"${b.id()}\" is not in \"open ${a.id()}\"", "bad: \"close\" is not in \"open ${a.id()}\"",
                "bad: #{close} is shown and hidden from a screen reader");

        List<String> none = new ArrayList<>();
        assertThat(compareNames("good", """
                <button aria-label="Fixed" th:attr="aria-label=#{open(${a.id()})},title=#{close}"><span th:text="${a.id()}">A</span>
                <span class="sr-only"><span th:text="#{close}">Close</span></span>
                <b aria-hidden="true" th:text="${sort.arrow()}">↑</b></button>
                """, messages, none)).isEqualTo(1);
        assertThat(none).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEW-d1-1")
    @Test
    @DisplayName("no element of a template writes an ARIA name or description as a fixed value beside the one that Thymeleaf puts in "
            + "its place")
    void noAriaAttributeIsWrittenTwice() throws IOException {
        List<String> twice = new ArrayList<>();
        for (Path template : templates()) {
            TAG.matcher(Files.readString(template, StandardCharsets.UTF_8)).results().map(tag -> tag.group(1))
                    .filter(ControlTextTest::writtenTwice)
                    .forEach(attributes -> twice.add(template.getFileName() + ": " + attributes.strip()));
        }
        assertThat(twice).isEmpty();
        assertThat(writtenTwice(" aria-label=\"Show\" th:aria-label=\"#{show}\"")).isTrue();
        assertThat(writtenTwice(" aria-describedby=\"a\" th:attr=\"title=#{t},aria-describedby=${b}\"")).isTrue();
        assertThat(writtenTwice(" aria-label=\"Show\" th:aria-describedby=\"${b}\"")).isFalse();
        assertThat(writtenTwice(" th:aria-label=\"#{show}\"")).isFalse();
    }

    private static boolean writtenTwice(String attributes) {
        return Stream.of("aria-label", "aria-describedby").anyMatch(name ->
                Pattern.compile("(?<![\\w:-])" + name + "=\"").matcher(attributes).find()
                        && Pattern.compile("th:" + name + "=|th:attr=\"(?:[^\"]*[,\\s])?" + name + "=").matcher(attributes).find());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7045")
    @Test
    @DisplayName("a button that is pressed or not shows one text for both states and hides none of it from a screen reader: only "
            + "aria-pressed tells which state it is")
    void aPressedButtonKeepsItsName() throws IOException {
        List<String> wrong = new ArrayList<>();
        int toggles = 0;
        for (Path template : templates()) {
            toggles += checkToggles(template.getFileName().toString(), Files.readString(template, StandardCharsets.UTF_8), wrong);
        }
        assertThat(toggles).as("buttons with aria-pressed").isGreaterThanOrEqualTo(7);
        assertThat(wrong).isEmpty();

        String toggle = """
                <button th:attr="aria-pressed=${p.on()},title=${p.on()} ? #{turn.off} : #{turn.on}"><i aria-hidden="true"></i>
                <b%s th:text="%s">On</b></button>
                """;
        String hidden = " aria-hidden=\"true\"";
        String state = "${p.on()} ? #{on} : #{off}";
        assertThat(wrongToggles(toggle.formatted("", state))).as("the text changes with the state").containsExactly("bad: " + state);
        assertThat(wrongToggles(toggle.formatted(hidden, state))).as("hiding it does not help").containsExactly("bad: " + state);
        assertThat(wrongToggles(toggle.formatted(hidden, "#{on}"))).as("a text that is only seen").containsExactly("bad: #{on}");
        assertThat(wrongToggles(toggle.formatted("", "#{on}"))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7967")
    @ParameterizedTest
    @ValueSource(strings = {"admin.properties", "admin_ko.properties"})
    @DisplayName("no sentence of the pages, in a bundle or as the sample text of a template, names a state by the word it is stored as, "
            + "and no page puts such a word into a sentence: "
            + "the reader sees the state by the name that the page gives it everywhere else")
    void noSentenceHoldsAStoredState(String bundle) throws IOException {
        String states = Stream.of(AdrStatus.values(), CodeState.values(), IssueStatus.values(),
                MilestoneStatus.values(), OAuthKeyState.values(), OAuthOperationalState.values(), OidcTrustState.values(),
                RulesEnforce.values(), SpecStatus.values(), TaskState.values(), TestCaseState.values(), TestRunState.values(),
                TestTagState.values(), UpdateState.values(), VerificationVerdict.values(), WorkRuleProposalState.values(),
                WorkRuleSetState.values())
                .flatMap(Arrays::stream).map(Enum::name).distinct().collect(Collectors.joining("|", "(", ")"));
        Pattern stored = Pattern.compile("(?<![A-Za-z_])" + states + "(?![A-Za-z_])");
        List<String> held = new ArrayList<>();
        messages(bundle).forEach((key, sentence) -> {
            if (stored.matcher((String) sentence).find()) {
                held.add(key + "=" + sentence);
            }
        });
        for (Path template : templates()) {
            String html = Files.readString(template, StandardCharsets.UTF_8);
            STATE_IN_A_SENTENCE.matcher(html).results()
                    .forEach(found -> held.add(template.getFileName() + ": " + found.group()));
            SAMPLE.matcher(COMMENT.matcher(html).replaceAll("")).results().map(found -> found.group(1).strip())
                    .filter(sample -> stored.matcher(sample).find())
                    .forEach(sample -> held.add(template.getFileName() + ": " + sample));
        }
        assertThat(held).isEmpty();
        assertThat("#{key.on(${setting.opState().name()})}").containsPattern(STATE_IN_A_SENTENCE);
        assertThat("#{key.on(${milestone.name()})}").doesNotContainPattern(STATE_IN_A_SENTENCE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8020")
    @ParameterizedTest
    @ValueSource(strings = {"admin.properties", "admin_ko.properties"})
    @DisplayName("a sentence without an argument is shown as it is written, so it holds no doubled quote; one with an argument is a "
            + "pattern, so every quote in it is doubled")
    void aQuoteIsWrittenAsItsSentenceIsRead(String bundle) throws IOException {
        List<String> wrong = new ArrayList<>();
        messages(bundle).forEach((key, sentence) -> {
            boolean pattern = ARGUMENT.matcher((String) sentence).find();
            if (QUOTES.matcher((String) sentence).results().anyMatch(quotes -> quotes.group().length() % 2 == (pattern ? 1 : 0))) {
                wrong.add(key + "=" + sentence);
            }
        });
        assertThat(wrong).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7046")
    @ParameterizedTest
    @CsvSource({"en, Done", "ko, 완료"})
    @DisplayName("the steps of the passkey setup tell the present step to a screen reader and say which steps are done")
    void theStepsOfTheSetupTellTheirState(String language, String done) throws IOException {
        String page = Files.readString(RESOURCES.resolve(Path.of("templates", "passkeys.html")), StandardCharsets.UTF_8);
        String steps = page.substring(page.indexOf("<ol "), page.indexOf("</ol>") + "</ol>".length());
        ResourceBundleMessageSource messages = new ResourceBundleMessageSource();
        messages.setBasename("messages/admin");
        messages.setDefaultEncoding(StandardCharsets.UTF_8.name());
        messages.setFallbackToSystemLocale(false);
        SpringTemplateEngine engine = new SpringTemplateEngine();
        engine.setTemplateResolver(new StringTemplateResolver());
        engine.setTemplateEngineMessageSource(messages);

        for (boolean registered : List.of(false, true)) {
            String html = engine.process(steps, new Context(Locale.forLanguageTag(language),
                    Map.of("enrolling", true, "registered", registered)));
            List<String> states = Pattern.compile("<li\\b.*?</li>", Pattern.DOTALL).matcher(html).results().map(step -> {
                boolean said = step.group().contains("<span class=\"sr-only\">" + done + "</span>");
                return (step.group().contains("aria-current=\"step\"") ? "present" : "") + (said ? "done" : "");
            }).toList();
            assertThat(states).as("registered: %s", registered)
                    .isEqualTo(registered ? List.of("done", "done", "present") : List.of("done", "present", ""));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7047")
    @ParameterizedTest
    @ValueSource(strings = {"admin.properties", "admin_ko.properties"})
    @DisplayName("every field with a least length says it in its label or in the hint that describes it")
    void aLeastLengthIsToldBeforeTheFormIsSent(String bundle) throws IOException {
        Properties messages = messages(bundle);
        List<String> untold = new ArrayList<>();
        int fields = 0;
        for (Path template : templates()) {
            String html = Files.readString(template, StandardCharsets.UTF_8);
            Matcher field = LEAST_LENGTH.matcher(html);
            while (field.find()) {
                fields++;
                String id = attribute(field.group(1), "id");
                String told = textOf(html, "<label\\b[^>]*\\bfor=\"" + Pattern.quote(id) + "\"", messages)
                        + textOf(html, "<p\\b[^>]*\\bid=\"" + Pattern.quote(hint(field.group(1))) + "\"", messages);
                if (!told.contains(field.group(2))) {
                    untold.add(template.getFileName() + "#" + id + ": " + told);
                }
            }
        }
        assertThat(fields).as("fields with a least length").isGreaterThanOrEqualTo(5);
        assertThat(untold).isEmpty();
    }

    /** The sentences of the element that starts with {@code start}. */
    private static String textOf(String html, String start, Properties messages) {
        Matcher element = Pattern.compile(start + ATTRIBUTES + ">").matcher(html);
        if (!element.find()) {
            return "";
        }
        Matcher text = TEXT.matcher(element.group());
        return text.find() ? sentences(text.group(1), messages) : "";
    }

    /** The id of the hint that describes a field: the one that is named also while the field has no error. */
    private static String hint(String attributes) {
        Matcher computed = Pattern.compile("th:aria-describedby=\"[^\"]*'([\\w-]+)'\"").matcher(attributes);
        return computed.find() ? computed.group(1) : attribute(attributes, "aria-describedby");
    }

    private static String attribute(String attributes, String name) {
        Matcher found = Pattern.compile("(?<![\\w:-])" + name + "=\"([^\"]*)\"").matcher(attributes);
        return found.find() ? found.group(1) : "";
    }

    /**
     * Adds what is wrong with the names of the controls of {@code html}: a name that no message gives, a shown sentence that is
     * kept from a screen reader, and a shown text that is not in the name of its control. Returns the number of texts compared.
     */
    private static int compareNames(String file, String html, Properties messages, List<String> mismatches) {
        TAG.matcher(html).results().map(found -> found.group(1)).forEach(attributes -> {
            Matcher fixed = FIXED_NAME.matcher(attributes);
            if (fixed.find() && !NAME.matcher(FIXED_NAME.matcher(attributes).replaceAll("")).find()) {
                mismatches.add(file + ": \"" + fixed.group(1) + "\" is the same in every language");
            }
        });
        int compared = 0;
        Matcher control = CONTROL.matcher(html);
        while (control.find()) {
            TAG.matcher(control.group(3)).results().map(found -> found.group(1))
                    .filter(attributes -> attributes.contains("aria-hidden=\"true\""))
                    .flatMap(attributes -> TEXT.matcher(attributes).results())
                    .map(found -> found.group(1)).filter(text -> MESSAGE.matcher(text).find())
                    .forEach(text -> mismatches.add(file + ": " + text + " is shown and hidden from a screen reader"));
            Matcher name = NAME.matcher(FIXED_NAME.matcher(control.group(2)).replaceAll(""));
            if (!name.find()) {
                continue;
            }
            String named = plain(sentences(name.group(1), messages));
            // a sign that is hidden from a screen reader (the arrow of a sort) is no text of the name; a hidden sentence is reported above
            String shown = TAG.matcher(HIDDEN_TEXT.matcher(control.group(2) + control.group(3)).replaceAll(""))
                    .replaceAll(tag -> tag.group(1).contains("aria-hidden=\"true\"") ? "" : Matcher.quoteReplacement(tag.group()));
            for (String text : TEXT.matcher(shown).results().map(found -> found.group(1)).toList()) {
                String visible = plain(sentences(text, messages));
                if (visible.isEmpty()) {
                    continue;
                }
                compared++;
                if (!named.contains(visible)) {
                    mismatches.add(file + ": \"" + visible + "\" is not in \"" + named + "\"");
                }
            }
        }
        return compared;
    }

    private static List<String> wrongToggles(String html) {
        List<String> found = new ArrayList<>();
        checkToggles("bad", html, found);
        return found;
    }

    /**
     * Adds the texts of the toggle buttons of {@code html} that change with the state or that a screen reader does not get;
     * returns the number of buttons.
     */
    private static int checkToggles(String file, String html, List<String> wrong) {
        int toggles = 0;
        Matcher control = CONTROL.matcher(html);
        while (control.find()) {
            if (!control.group(2).contains("aria-pressed=")) {
                continue;
            }
            toggles++;
            for (String attributes : TAG.matcher(control.group()).results().map(found -> found.group(1)).toList()) {
                Matcher text = TEXT.matcher(attributes);
                if (text.find() && (text.group(1).contains(" ? ") || attributes.contains("aria-hidden=\"true\""))) {
                    wrong.add(file + ": " + text.group(1));
                }
            }
        }
        return toggles;
    }

    /**
     * What {@code expression} says: its messages with their arguments and its quoted texts. A value of the page stands as it is
     * written ({@code ${...}}), and one that only decides between two texts is left out.
     */
    private static String sentences(String expression, Properties messages) {
        List<String> said = new ArrayList<>();
        int at = 0;
        while (at < expression.length()) {
            char c = expression.charAt(at);
            int end = at + 1;
            if (c == '\'') {
                end = expression.indexOf('\'', at + 1) + 1;
                said.add(expression.substring(at + 1, end - 1));
            } else if ((c == '#' || c == '$') && expression.startsWith("{", at + 1)) {
                end = endOfBraces(expression, at + 1);
                String inner = expression.substring(at + 2, end - 1);
                if (c == '#') {
                    said.add(message(inner, messages));
                } else if (!expression.substring(end).stripLeading().startsWith("?")) {
                    said.add(expression.substring(at, end));
                }
            }
            at = end;
        }
        return String.join(" ", said);
    }

    /** The message {@code key} or {@code key(argument,argument)}. */
    private static String message(String call, Properties messages) {
        int open = call.indexOf('(');
        String sentence = messages.getProperty(open < 0 ? call : call.substring(0, open), "");
        if (open >= 0) {
            String[] arguments = call.substring(open + 1, call.length() - 1).split(",(?![^(]*\\))");
            sentence = sentence.replace("''", "'");
            for (int i = 0; i < arguments.length; i++) {
                sentence = sentence.replace("{" + i + "}", sentences(arguments[i], messages));
            }
        }
        return sentence;
    }

    /** The index after the brace that closes the one at {@code open}. */
    private static int endOfBraces(String expression, int open) {
        int depth = 0;
        for (int i = open; i < expression.length(); i++) {
            if (expression.charAt(i) == '{') {
                depth++;
            } else if (expression.charAt(i) == '}' && --depth == 0) {
                return i + 1;
            }
        }
        throw new IllegalArgumentException("no closing brace: " + expression);
    }

    /** {@code sentence} as it is compared: in lower case, without the dots that announce a dialog. */
    private static String plain(String sentence) {
        return sentence.replace("…", "").replaceAll("\\s+", " ").strip().toLowerCase(Locale.ROOT);
    }

    private static Properties messages(String bundle) throws IOException {
        Properties messages = new Properties();
        try (BufferedReader reader = Files.newBufferedReader(RESOURCES.resolve(Path.of("messages", bundle)),
                StandardCharsets.UTF_8)) {
            messages.load(reader);
        }
        return messages;
    }

    private static List<Path> templates() throws IOException {
        try (Stream<Path> files = Files.list(RESOURCES.resolve("templates"))) {
            return files.filter(path -> path.toString().endsWith(".html")).sorted().toList();
        }
    }
}
