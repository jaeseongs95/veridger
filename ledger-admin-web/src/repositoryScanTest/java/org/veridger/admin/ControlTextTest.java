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
import java.util.Map;
import java.util.Properties;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The sentences of both languages, those of the server's message bundles and those of the screens: how a state is named in
 * them and how a quote is written.
 */
@VeridgerKind("UNIT")
class ControlTextTest {

    private static final Path RESOURCES = Path.of("src", "main", "resources");
    private static final Pattern ARGUMENT = Pattern.compile("\\{\\d");
    private static final Pattern QUOTES = Pattern.compile("'+");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7967")
    @ParameterizedTest
    @ValueSource(strings = {"admin.properties", "admin_ko.properties"})
    @DisplayName("no sentence of a bundle names a state by the word it is stored as: the reader sees the state by the name "
            + "that the page gives it everywhere else")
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
        assertThat(held).isEmpty();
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

    private static Properties messages(String bundle) throws IOException {
        Properties messages = new Properties();
        try (BufferedReader reader = Files.newBufferedReader(RESOURCES.resolve(Path.of("messages", bundle)),
                StandardCharsets.UTF_8)) {
            messages.load(reader);
        }
        // the texts that only the screens use, in the same language
        String screenTexts = bundle.endsWith("_ko.properties") ? "ko.json" : "en.json";
        Map<String, String> ofScreens = JsonMapper.shared().readValue(
                Files.readString(Path.of("frontend", "src", "messages", screenTexts), StandardCharsets.UTF_8),
                new TypeReference<>() {
                });
        assertThat(ofScreens).isNotEmpty();
        messages.putAll(ofScreens);
        return messages;
    }
}
