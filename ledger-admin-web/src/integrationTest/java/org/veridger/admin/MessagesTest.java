// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.admin.app.SignInMethod;
import org.veridger.admin.console.McpStatus;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Page;
import org.veridger.admin.update.UpdateService;
import org.veridger.application.admin.SessionListSort;
import org.veridger.application.admin.SessionListStatus;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.CheckOutcome;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.MilestoneReadinessState;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.domain.rule.RelationEnd;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestTagState;
import org.veridger.domain.rule.VerificationGap;
import org.veridger.domain.rule.VerificationShow;
import org.veridger.domain.rule.VerificationVerdict;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.rule.ProvidedPreset;
import org.veridger.domain.workrule.RulesEnforce;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRulePhase;
import org.veridger.domain.workrule.WorkRuleProposalState;
import org.veridger.domain.workrule.WorkRuleRole;
import org.veridger.domain.workrule.WorkRuleSetState;
import org.veridger.domain.workrule.WorkRuleLevel;
import org.veridger.release.UpdateState;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * ADM-047: every sentence the owner sees comes from the message bundles of the server or from the texts of the screens, in
 * Korean or English by the one locale resolver of the application; a language that is not supported shows the English text.
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class MessagesTest {

    private static final Path SCREENS = Path.of("frontend", "src");
    /** A key that a screen names as a whole: the first argument of {@code t}. */
    private static final Pattern KEY = Pattern.compile("\\bt\\(\\s*\"([A-Za-z][A-Za-z0-9_.-]*[A-Za-z0-9_-])\"");
    private static final Path MAIN = Path.of("src", "main");
    /** A line of the table of the screens that says where the texts of a closed set stand. */
    private static final Pattern LABEL_TABLE = Pattern.compile("(?m)^ {2}[A-Za-z]+: \"([A-Za-z][A-Za-z0-9_.]*)\",\\r?$");
    /** A dotted name in a source, as a whole key may be written there. */
    private static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_-]+)+");
    /** A text that ends with a dot or with a placeholder after a dot: the prefix a key is built from. */
    private static final Pattern PREFIX =
            Pattern.compile("['\"`]([A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)*\\.)(?:['\"]|\\$\\{)");
    /** A string, character or text block of a Java source (group 1) or one of its comments. */
    private static final Pattern JAVA_TEXT_OR_COMMENT = Pattern.compile(
            "(\"\"\"[^\"\\\\]*+(?:(?:\\\\.|\"(?!\"\"))[^\"\\\\]*+)*+\"\"\""
                    + "|\"[^\"\\\\\\n]*+(?:\\\\.[^\"\\\\\\n]*+)*+\"|'[^'\\\\\\n]*+(?:\\\\.[^'\\\\\\n]*+)*+')"
                    + "|//[^\\n]*|/\\*(?s:.*?)\\*/");
    /** A string or template text of a TypeScript source (group 1) or one of its comments. */
    private static final Pattern SCRIPT_TEXT_OR_COMMENT = Pattern.compile(
            "(\"[^\"\\\\\\n]*+(?:\\\\.[^\"\\\\\\n]*+)*+\"|'[^'\\\\\\n]*+(?:\\\\.[^'\\\\\\n]*+)*+'"
                    + "|`[^`\\\\]*+(?:\\\\.[^`\\\\]*+)*+`)|//[^\\n]*|/\\*(?s:.*?)\\*/");

    private final MockMvc mvc;

    private static Properties bundle(String name) throws IOException {
        Properties bundle = new Properties();
        bundle.load(Files.newBufferedReader(Path.of("src", "main", "resources", "messages", name), StandardCharsets.UTF_8));
        return bundle;
    }

    /** The texts that only the screens use, of one language: a flat object of sentences. */
    private static Map<String, String> screenTexts(String language) throws IOException {
        return JsonMapper.shared().readValue(
                Files.readString(SCREENS.resolve(Path.of("messages", language + ".json")), StandardCharsets.UTF_8),
                new TypeReference<>() {
                });
    }

    /** Every text of the admin web in one language: the bundle of the server and the texts of the screens. */
    private static Properties texts(String language) throws IOException {
        Properties texts = bundle("en".equals(language) ? "admin.properties" : "admin_ko.properties");
        texts.putAll(screenTexts(language));
        return texts;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7745")
    @Test
    @DisplayName("ADM-047: the Korean and the English texts have the same keys, and a key has one place")
    void bundlesHaveTheSameKeys() throws IOException {
        Set<String> english = new TreeSet<>(bundle("admin.properties").stringPropertyNames());
        Set<String> korean = new TreeSet<>(bundle("admin_ko.properties").stringPropertyNames());

        assertThat(korean).isEqualTo(english);
        assertThat(screenTexts("ko").keySet()).isNotEmpty().containsExactlyInAnyOrderElementsOf(screenTexts("en").keySet());
        assertThat(screenTexts("en").keySet()).doesNotContainAnyElementsOf(english);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7746")
    @Test
    @DisplayName("ADM-047: every message key a screen names, also the ones made from an enum, is in both bundles")
    void everyKeyOfTheScreensExists() throws IOException {
        Set<String> names = new TreeSet<>();
        try (Stream<Path> files = Files.walk(SCREENS)) {
            for (Path file : files.filter(MessagesTest::isScript).toList()) {
                KEY.matcher(code(file.getFileName().toString(), Files.readString(file, StandardCharsets.UTF_8))).results()
                        .forEach(found -> names.add(found.group(1)));
            }
        }
        assertThat(names).as("keys read from the screens").isNotEmpty();
        for (McpStatus.State state : McpStatus.State.values()) {
            names.add("mcp.state." + state);
        }
        for (McpStatus.Reason reason : McpStatus.Reason.values()) {
            if (reason != McpStatus.Reason.NONE) {
                names.add("mcp.reason." + reason);
            }
        }
        for (AttentionKind kind : AttentionKind.values()) {
            names.add("attention." + kind);
        }
        // the end of a relation (issue page) and the direction of a relation kind (code page)
        for (RelationEnd end : RelationEnd.values()) {
            names.add("issue.relationEnd." + end.token());
        }
        for (CodeDirection direction : CodeDirection.values()) {
            names.add("codes.direction." + direction.token());
        }
        for (UpdateService.Availability availability : UpdateService.Availability.values()) {
            names.add("updates.availability." + availability);
        }
        for (UpdateState state : UpdateState.values()) {
            names.add("updates.queue." + state);
        }
        for (IssueStatus status : IssueStatus.values()) {
            names.add("issue.status." + status);
        }
        for (SpecStatus status : SpecStatus.values()) {
            names.add("spec.status." + status);
        }
        for (TaskState state : TaskState.values()) {
            names.add("task.state." + state);
        }
        for (WorkRuleLevel level : WorkRuleLevel.values()) {
            names.add("rules.level." + level);
        }
        // the states that the history of a release criterion of an earlier release names
        for (String state : List.of("UNKNOWN", "PLANNED", "ACTIVE", "COMPLETED", "MET", "NOT_MET")) {
            names.add("criterion.state." + state);
        }
        for (HistoryEntity entity : HistoryEntity.values()) {
            names.add("entity." + entity.token());
        }
        for (HistoryOp op : HistoryOp.values()) {
            names.add("history.op." + op);
        }
        for (CodeGroup group : CodeGroup.values()) {
            names.add("codes.group." + group);
        }
        for (CodeState state : CodeState.values()) {
            names.add("codes.state." + state);
        }
        for (CheckResult result : CheckResult.values()) {
            names.add("deliverable.checkResult." + result.token());
        }
        for (Scope scope : Scope.values()) {
            names.add("grants.scope." + scope.token());
        }
        for (AdrStatus status : AdrStatus.values()) {
            names.add("adr.status." + status);
        }
        for (VerificationVerdict verdict : VerificationVerdict.values()) {
            names.add("verification.result." + verdict);
        }
        for (VerificationShow show : VerificationShow.values()) {
            names.add("verifications.show." + show);
        }
        for (CheckOutcome outcome : CheckOutcome.values()) {
            names.add("verification.outcome." + outcome);
        }
        for (VerificationGap gap : VerificationGap.values()) {
            names.add("status.verification." + gap);
        }
        for (MilestoneStatus status : MilestoneStatus.values()) {
            names.add("milestones.status." + status);
        }
        for (MilestoneReadinessState readiness : MilestoneReadinessState.values()) {
            names.add("milestones.readiness." + readiness);
        }
        for (OAuthClientAuthMethod method : OAuthClientAuthMethod.values()) {
            names.add("oauth.authMethod." + method.wireValue());
            names.add("oauth.authMethod.help." + method.wireValue());
        }
        for (OAuthRegistrationKind kind : OAuthRegistrationKind.values()) {
            names.add("oauth.regKind." + kind);
        }
        for (OAuthRevocationReason reason : OAuthRevocationReason.values()) {
            names.add("oauth.reason." + reason);
        }
        for (SessionListStatus status : SessionListStatus.values()) {
            names.add("grants.status." + status);
        }
        for (SessionListSort sort : SessionListSort.values()) {
            names.add("grants.sort." + sort);
        }
        for (SignInMethod method : SignInMethod.values()) {
            names.add("sessions.method." + method);
        }
        names.add("tests.caseState.ACTIVE");
        names.add("tests.caseState.RETIRED");
        for (TestTagState state : TestTagState.values()) {
            names.add("tests.tagState." + state);
        }
        for (String legacyPlanState : List.of("STAGING", "PUBLISHED", "HELD", "ABANDONED")) {
            names.add("tests.planState." + legacyPlanState);
        }
        for (TestCasePriority priority : TestCasePriority.values()) {
            names.add("tests.priority." + priority);
        }
        for (TestRunState state : TestRunState.values()) {
            names.add("tests.runState." + state);
        }
        for (TestRunSource source : TestRunSource.values()) {
            names.add("tests.runSource." + source);
        }
        for (TestOutcome outcome : TestOutcome.values()) {
            names.add("tests.outcome." + outcome);
        }
        for (TestStanding standing : TestStanding.values()) {
            names.add("tests.standing." + standing);
        }
        // the selectors of a test scope on the tests card of a record
        for (TestSelectorMode mode : TestSelectorMode.values()) {
            names.add("testsCard.selector.mode." + mode);
        }
        for (TestPatternKind kind : TestPatternKind.values()) {
            names.add("testsCard.selector.kind." + kind);
        }
        for (ProvidedPreset preset : ProvidedPreset.values()) {
            names.add("grants.preset." + preset.token());
            names.add("grants.preset.desc." + preset.token());
        }
        for (Scope scope : Scope.assignable()) {
            String token = scope.token();
            names.add("grants.scope.desc." + token);
            names.add("grants.scope.help." + token);
            // the groups of the permission table: what a token starts with
            if (token.contains("_")) {
                String group = token.substring(0, token.indexOf('_'));
                names.add("grants.group." + group);
                names.add("grants.matrix.col." + group);
            }
        }
        for (OwnerAction action : OwnerAction.values()) {
            names.add("owner.action." + action);
        }
        for (OidcTrustState state : OidcTrustState.values()) {
            names.add("ci.oidc.state." + state);
        }
        for (WorkRuleDraftAction action : WorkRuleDraftAction.values()) {
            names.add("rules.action." + action);
        }
        for (RulesEnforce enforce : RulesEnforce.values()) {
            names.add("rules.enforce." + enforce);
        }
        for (WorkRulePhase phase : WorkRulePhase.values()) {
            names.add("rules.phase." + phase);
        }
        for (WorkRuleProposalState state : WorkRuleProposalState.values()) {
            names.add("rules.proposal.state." + state);
        }
        for (WorkRuleRole role : WorkRuleRole.values()) {
            names.add("rules.role." + role);
        }
        for (WorkRuleSetState state : WorkRuleSetState.values()) {
            names.add("rules.setState." + state);
        }
        List<String> missing = new ArrayList<>();
        for (String language : List.of("en", "ko")) {
            Properties texts = texts(language);
            names.stream().filter(key -> texts.getProperty(key, "").isBlank() && !key.startsWith("error.") && !key.startsWith("$"))
                    .forEach(key -> missing.add(language + ": " + key));
        }
        assertThat(missing).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9756")
    @Test
    @DisplayName("ADM-047: every key of the bundles is used: a screen or a class of the console names it, or names a prefix "
            + "that it builds the key from")
    void noKeyOfTheBundlesIsAnOrphan() throws IOException {
        Set<String> named = new HashSet<>();
        Set<String> prefixes = new TreeSet<>();
        try (Stream<Path> java = Files.walk(MAIN); Stream<Path> screens = Files.walk(SCREENS)) {
            for (Path file : Stream.concat(java.filter(MessagesTest::isClass), screens.filter(MessagesTest::isScript))
                    .toList()) {
                String source = code(file.getFileName().toString(), Files.readString(file, StandardCharsets.UTF_8));
                NAME.matcher(source).results().forEach(found -> named.add(found.group()));
                PREFIX.matcher(source).results().forEach(found -> prefixes.add(found.group(1)));
            }
        }
        assertThat(named).as("names read from the sources").isNotEmpty();
        // the screens name a value of a closed set as the prefix of its table and the value
        Set<String> tables = LABEL_TABLE.matcher(Files.readString(SCREENS.resolve("lib/labels.ts"), StandardCharsets.UTF_8))
                .results().map(found -> found.group(1)).collect(Collectors.toSet());
        assertThat(tables).as("the table of the screens").isNotEmpty();

        List<String> orphans = new ArrayList<>();
        for (String language : List.of("en", "ko")) {
            for (String key : new TreeSet<>(texts(language).stringPropertyNames())) {
                if (!named.contains(key) && prefixes.stream().noneMatch(key::startsWith)
                        && !tables.contains(key.substring(0, Math.max(0, key.lastIndexOf('.'))))) {
                    orphans.add(language + ": " + key);
                }
            }
        }
        assertThat(orphans).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10420")
    @Test
    @DisplayName("ADM-047: a key that only a comment of a screen or a class names is not used")
    void aKeyThatOnlyACommentNamesIsNotUsed() {
        assertThat(code("A.java", "// a.line\n/* a.block */ String s = \"http://a.text\"; /** a.doc */ char c = '\"';"))
                .contains("http://a.text").doesNotContain("a.line", "a.block", "a.doc");
        assertThat(code("a.ts", "// a.line\nconst s = \"//a.text\"; /* a.block */ const r = /\"/g; // a.tail"))
                .contains("//a.text").doesNotContain("a.line", "a.block", "a.tail");
        assertThat(code("a.tsx", "<p>{/* a.plain */}{t(`a.text.${unit}`)}</p> // a.tail"))
                .contains("a.text").doesNotContain("a.plain", "a.tail");
    }

    /** The source without its comments: a name in a comment builds no sentence. */
    private static String code(String file, String source) {
        Pattern textOrComment = file.endsWith(".java") ? JAVA_TEXT_OR_COMMENT : SCRIPT_TEXT_OR_COMMENT;
        return textOrComment.matcher(source)
                .replaceAll(found -> found.group(1) == null ? " " : Matcher.quoteReplacement(found.group(1)));
    }

    /** A class of the main sources. */
    private static boolean isClass(Path file) {
        return Files.isRegularFile(file) && file.getFileName().toString().endsWith(".java");
    }

    /** A source of the screens. */
    private static boolean isScript(Path file) {
        String name = file.getFileName().toString();
        return Files.isRegularFile(file) && (name.endsWith(".ts") || name.endsWith(".tsx"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7748")
    @ParameterizedTest
    @ValueSource(strings = {"ko", "ko-KR,ko;q=0.9,en;q=0.5", "en-US,en;q=0.9", "fr-FR,fr;q=0.9", "de"})
    @DisplayName("ADM-047: the language of the page and of the problem follows Accept-Language; any other language is English")
    void theLanguageFollowsTheHeader(String acceptLanguage) throws Exception {
        boolean korean = acceptLanguage.startsWith("ko");
        Browser browser = new Browser(mvc);

        String document = browser.perform(browser.get("/login").header(HttpHeaders.ACCEPT_LANGUAGE, acceptLanguage))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        browser.perform(browser.get("/api/overview").accept(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.ACCEPT_LANGUAGE, acceptLanguage)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value(korean ? "인증이 필요합니다." : "Authentication is required."));

        assertThat(document).contains(korean ? "<html lang=\"ko\">" : "<html lang=\"en\">");
        // the screen takes its texts from the bundle of this language
        assertThat(Page.ofDocument(document).text("/app/locale")).isEqualTo(korean ? "ko" : "en");
    }
}
