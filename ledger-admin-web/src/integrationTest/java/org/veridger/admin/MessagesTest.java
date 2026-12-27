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
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
import org.veridger.admin.update.UpdateService;
import org.veridger.admin.web.ScriptSource;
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
import org.veridger.release.UpdateState;

/**
 * ADM-047: every sentence the owner sees comes from the message bundles, in Korean or English by the one locale resolver
 * of the application; a language that is not supported shows the English text.
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class MessagesTest {

    private static final Path TEMPLATES = Path.of("src", "main", "resources", "templates");
    private static final Pattern KEY = Pattern.compile("#\\{([A-Za-z][A-Za-z0-9.]*)[}(]");
    private static final Path MAIN = Path.of("src", "main");
    private static final Path VENDOR = MAIN.resolve(Path.of("resources", "static", "js", "vendor"));
    /** A dotted name in a source, as a whole key may be written there. */
    private static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_-]+)+");
    /** A quoted text that ends with a dot: the prefix a key is built from ({@code 'issue.status.' + status}). */
    private static final Pattern PREFIX = Pattern.compile("['\"]([A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)*\\.)['\"]");
    /** A string, character or text block of a Java source (group 1) or one of its comments. */
    private static final Pattern JAVA_TEXT_OR_COMMENT = Pattern.compile(
            "(\"\"\"[^\"\\\\]*+(?:(?:\\\\.|\"(?!\"\"))[^\"\\\\]*+)*+\"\"\""
                    + "|\"[^\"\\\\\\n]*+(?:\\\\.[^\"\\\\\\n]*+)*+\"|'[^'\\\\\\n]*+(?:\\\\.[^'\\\\\\n]*+)*+')"
                    + "|//[^\\n]*|/\\*(?s:.*?)\\*/");
    /** A comment of a template; a prototype-only block, whose opening ends in a slash, is markup that Thymeleaf renders. */
    private static final Pattern HTML_COMMENT = Pattern.compile("<!--(?!/\\*/).*?-->", Pattern.DOTALL);

    private final MockMvc mvc;

    private static Properties bundle(String name) throws IOException {
        Properties bundle = new Properties();
        bundle.load(Files.newBufferedReader(Path.of("src", "main", "resources", "messages", name), StandardCharsets.UTF_8));
        return bundle;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7745")
    @Test
    @DisplayName("ADM-047: the Korean and the English bundle have the same keys")
    void bundlesHaveTheSameKeys() throws IOException {
        Set<String> english = new TreeSet<>(bundle("admin.properties").stringPropertyNames());
        Set<String> korean = new TreeSet<>(bundle("admin_ko.properties").stringPropertyNames());

        assertThat(korean).isEqualTo(english);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7746")
    @Test
    @DisplayName("ADM-047: every message key a template names, also the ones made from an enum, is in both bundles; "
            + "no template has a sentence that is not a key")
    void everyKeyOfTheTemplatesExists() throws IOException {
        Set<String> names = new TreeSet<>();
        try (Stream<Path> files = Files.list(TEMPLATES)) {
            for (Path file : files.toList()) {
                Matcher matcher = KEY.matcher(Files.readString(file));
                while (matcher.find()) {
                    names.add(matcher.group(1));
                }
            }
        }
        for (McpStatus.State state : McpStatus.State.values()) {
            names.add("mcp.state." + state);
        }
        for (McpStatus.Reason reason : McpStatus.Reason.values()) {
            names.add("mcp.reason." + reason);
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
        names.add("verificationCard.status.PASSED");
        for (VerificationGap gap : VerificationGap.values()) {
            names.add("status.verification." + gap);
            names.add("verificationCard.status." + gap);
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
        List<String> missing = new ArrayList<>();
        for (String file : List.of("admin.properties", "admin_ko.properties")) {
            Properties bundle = bundle(file);
            names.stream().filter(key -> !bundle.containsKey(key) && !key.startsWith("error.") && !key.startsWith("$"))
                    .forEach(key -> missing.add(file + ": " + key));
        }
        assertThat(missing).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9756")
    @Test
    @DisplayName("ADM-047: every key of the bundles is used: a template, a script or a class of the console names it, or "
            + "names a prefix that it builds the key from")
    void noKeyOfTheBundlesIsAnOrphan() throws IOException {
        Set<String> named = new HashSet<>();
        Set<String> prefixes = new TreeSet<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(MessagesTest::isSource).toList()) {
                String source = code(file.getFileName().toString(), Files.readString(file, StandardCharsets.UTF_8));
                NAME.matcher(source).results().forEach(found -> named.add(found.group()));
                PREFIX.matcher(source).results().forEach(found -> prefixes.add(found.group(1)));
            }
        }
        assertThat(named).as("names read from the sources").isNotEmpty();

        List<String> orphans = new ArrayList<>();
        for (String file : List.of("admin.properties", "admin_ko.properties")) {
            for (String key : new TreeSet<>(bundle(file).stringPropertyNames())) {
                if (!named.contains(key) && prefixes.stream().noneMatch(key::startsWith)) {
                    orphans.add(file + ": " + key);
                }
            }
        }
        assertThat(orphans).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEW-d20-1")
    @Test
    @DisplayName("ADM-047: a key that only a comment of a template, a script or a class names is not used")
    void aKeyThatOnlyACommentNamesIsNotUsed() {
        assertThat(code("A.java", "// a.line\n/* a.block */ String s = \"http://a.text\"; /** a.doc */ char c = '\"';"))
                .contains("http://a.text").doesNotContain("a.line", "a.block", "a.doc");
        assertThat(code("a.js", "// a.line\nconst s = \"//a.text\"; /* a.block */ const r = /\"/g; // a.tail"))
                .contains("//a.text").doesNotContain("a.line", "a.block", "a.tail");
        assertThat(code("a.html", "<!-- a.plain --><!--/* a.parser */--><p th:text=\"#{a.text}\"></p><!--/*/ a.kept /*/-->"))
                .contains("a.text", "a.kept").doesNotContain("a.plain", "a.parser");
    }

    /** The source without its comments: a name in a comment builds no sentence. */
    private static String code(String file, String source) {
        if (file.endsWith(".js")) {
            return new ScriptSource(source).withoutComments();
        }
        if (file.endsWith(".html")) {
            return HTML_COMMENT.matcher(source).replaceAll(" ");
        }
        return JAVA_TEXT_OR_COMMENT.matcher(source)
                .replaceAll(found -> found.group(1) == null ? " " : Matcher.quoteReplacement(found.group(1)));
    }

    /** A template, a script of the console (not a vendored one) or a class of the main sources. */
    private static boolean isSource(Path file) {
        String name = file.getFileName().toString();
        return Files.isRegularFile(file) && !file.startsWith(VENDOR)
                && (name.endsWith(".java") || name.endsWith(".html") || name.endsWith(".js"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7747")
    @Test
    @DisplayName("No template combines th:replace with th:if or th:unless on the same element")
    void noTemplateCombinesThReplaceWithConditionalOnSameElement() throws IOException {
        Pattern tagPattern = Pattern.compile("<[^>]+>");
        Pattern hasReplace = Pattern.compile("\\bth:replace\\s*=");
        Pattern hasConditional = Pattern.compile("\\bth:(?:if|unless)\\s*=");
        List<String> violations = new ArrayList<>();
        try (Stream<Path> files = Files.list(TEMPLATES)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".html")).sorted().toList()) {
                Matcher tags = tagPattern.matcher(Files.readString(file, StandardCharsets.UTF_8));
                while (tags.find()) {
                    String tag = tags.group();
                    if (hasReplace.matcher(tag).find() && hasConditional.matcher(tag).find()) {
                        violations.add(file.getFileName() + ": " + tag.replaceAll("\\s+", " "));
                    }
                }
            }
        }
        assertThat(violations).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7748")
    @ParameterizedTest
    @ValueSource(strings = {"ko", "ko-KR,ko;q=0.9,en;q=0.5", "en-US,en;q=0.9", "fr-FR,fr;q=0.9", "de"})
    @DisplayName("ADM-047: the language of the page and of the problem follows Accept-Language; any other language is English")
    void theLanguageFollowsTheHeader(String acceptLanguage) throws Exception {
        boolean korean = acceptLanguage.startsWith("ko");
        Browser browser = new Browser(mvc);

        String page = browser.perform(browser.get("/login").header(HttpHeaders.ACCEPT_LANGUAGE, acceptLanguage))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        browser.perform(browser.get("/api/overview").accept(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.ACCEPT_LANGUAGE, acceptLanguage)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value(korean ? "인증이 필요합니다." : "Authentication is required."));

        // the login page no longer has a token form: it offers the passkey and the one-time code (the sign-in text per language)
        assertThat(page).contains(korean ? "패스키로 로그인" : "Sign in with a passkey")
                .contains(korean ? "<html lang=\"ko\">" : "<html lang=\"en\">");
        assertThat(page).doesNotContain(korean ? "Sign in with a passkey" : "패스키로 로그인");
    }
}
