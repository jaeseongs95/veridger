// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * What the templates tell about their controls, with the sentences of both message bundles: the accessible name of a control
 * holds the text it shows (someone who speaks to the browser says what is on the button), and a field with a least length
 * says that length before it is sent.
 */
@VeridgerKind("UNIT")
class ControlTextTest {

    private static final Path RESOURCES = Path.of("src", "main", "resources");
    private static final String ATTRIBUTES = "(?:[^>\"]|\"[^\"]*\")*";
    private static final Pattern CONTROL = Pattern.compile("<(button|a|summary)\\b(" + ATTRIBUTES + ")>(.*?)</\\1>",
            Pattern.DOTALL);
    private static final Pattern NAME = Pattern.compile("aria-label=(.+?)(?=,[\\w-]+=|\"|$)", Pattern.DOTALL);
    private static final Pattern HIDDEN_TEXT = Pattern.compile("<span\\b[^>]*class=\"[^\"]*\\bsr-only\\b" + ATTRIBUTES + ">");
    private static final Pattern TEXT = Pattern.compile("th:text=\"([^\"]*)\"");
    private static final Pattern MESSAGE = Pattern.compile("#\\{([\\w.]+)(?:\\((.*?)\\)})?");
    private static final Pattern LEAST_LENGTH = Pattern.compile("<(?:input|textarea)\\b(" + ATTRIBUTES
            + "\\bminlength=\"(\\d+)\"" + ATTRIBUTES + ")>");

    @ParameterizedTest
    @ValueSource(strings = {"admin.properties", "admin_ko.properties"})
    @DisplayName("the accessible name of every button, link and summary with a name of its own holds the text it shows")
    void theNameOfAControlHoldsItsText(String bundle) throws IOException {
        Properties messages = messages(bundle);
        List<String> mismatches = new ArrayList<>();
        int compared = 0;
        for (Path template : templates()) {
            Matcher control = CONTROL.matcher(Files.readString(template, StandardCharsets.UTF_8));
            while (control.find()) {
                Matcher name = NAME.matcher(control.group(2));
                if (!name.find() || !name.group(1).contains("#{")) {
                    continue;
                }
                String named = plain(sentences(name.group(1), messages));
                String shown = HIDDEN_TEXT.matcher(control.group(2) + control.group(3)).replaceAll("");
                for (String text : TEXT.matcher(shown).results().map(found -> found.group(1)).toList()) {
                    String visible = plain(sentences(text, messages));
                    if (visible.isEmpty()) {
                        continue;
                    }
                    compared++;
                    if (!named.contains(visible)) {
                        mismatches.add(template.getFileName() + ": \"" + visible + "\" is not in \"" + named + "\"");
                    }
                }
            }
        }
        assertThat(compared).as("controls with a text and a name").isGreaterThan(20);
        assertThat(mismatches).isEmpty();
    }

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
                String hint = attribute(field.group(1), "aria-describedby");
                String told = textOf(html, "<label\\b[^>]*\\bfor=\"" + Pattern.quote(id) + "\"", messages)
                        + (hint.isEmpty() ? "" : textOf(html, "<p\\b[^>]*\\bid=\"" + Pattern.quote(hint) + "\"", messages));
                if (!told.contains(field.group(2))) {
                    untold.add(template.getFileName() + "#" + id + ": " + told);
                }
            }
        }
        assertThat(fields).as("fields with a least length").isGreaterThanOrEqualTo(6);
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

    private static String attribute(String attributes, String name) {
        Matcher found = Pattern.compile("(?<![\\w:-])" + name + "=\"([^\"]*)\"").matcher(attributes);
        return found.find() ? found.group(1) : "";
    }

    /** The messages that {@code expression} names, with the arguments that are quoted in it. */
    private static String sentences(String expression, Properties messages) {
        return MESSAGE.matcher(expression).results().map(found -> {
            String sentence = messages.getProperty(found.group(1), "");
            if (found.group(2) != null) {
                String[] arguments = found.group(2).split(",");
                for (int i = 0; i < arguments.length; i++) {
                    sentence = sentence.replace("{" + i + "}", arguments[i].strip().replace("'", ""));
                }
            }
            return sentence;
        }).collect(Collectors.joining(" "));
    }

    /** {@code sentence} as it is compared: in lower case, without the dots that announce a dialog. */
    private static String plain(String sentence) {
        return sentence.replace("''", "'").replace("…", "").replaceAll("\\s+", " ").strip().toLowerCase(Locale.ROOT);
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
