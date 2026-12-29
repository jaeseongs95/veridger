// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.util.unit.DataSize;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.SignInMethod;
import org.veridger.admin.passkey.PasskeyRelyingParty;
import org.veridger.admin.web.AdminProblems;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.read.CatalogService.CodeView;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeAttributeSlot;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.rule.ProvidedPreset;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.springframework.http.HttpStatus;
import org.springframework.util.SimpleIdGenerator;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.update.UpdateService;
import org.veridger.application.admin.SessionListSort;
import org.veridger.application.admin.SessionListStatus;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.domain.rule.CheckOutcome;
import org.veridger.domain.rule.MilestoneReadinessState;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthKeyState;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.rule.RelationEnd;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.rule.TestTagState;
import org.veridger.domain.rule.VerificationGap;
import org.veridger.domain.rule.VerificationTargetStatus;
import org.veridger.domain.rule.VerificationVerdict;
import org.veridger.domain.workrule.RulesEnforce;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRulePhase;
import org.veridger.domain.workrule.WorkRuleProposalState;
import org.veridger.domain.workrule.WorkRuleRole;
import org.veridger.domain.workrule.WorkRuleSetState;
import org.veridger.release.UpdateState;

/**
 * Exhaustive unit tests for {@link Labels} and {@link PasskeyRelyingParty} covering all enum/code localization branches,
 * request-scoped cache hits/misses, locale fallbacks, and WebAuthn relying-party / origin validation rules.
 */
@VeridgerKind("UNIT")
class LabelsAndPasskeyUnitTest {

    @AfterEach
    void cleanContext() {
        LocaleContextHolder.resetLocaleContext();
        RequestContextHolder.resetRequestAttributes();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7310")
    @ParameterizedTest
    @ValueSource(strings = {"en", "ko"})
    @DisplayName("every provided preset, every permission and every group of the permission table has a name of its own in both languages")
    void everyPermissionPresetAndGroupIsNamed(String language) {
        Labels labels = new Labels(adminMessages(), choicesOf(List.of()));
        LocaleContextHolder.setLocale(Locale.forLanguageTag(language));

        for (ProvidedPreset preset : ProvidedPreset.values()) {
            assertThat(labels.providedPreset(preset)).isNotBlank().isNotEqualTo(preset.token());
            assertThat(labels.providedPresetDesc(preset)).isNotBlank().isNotEqualTo(preset.token());
        }
        for (Scope scope : Scope.assignable()) {
            assertThat(labels.scope(scope.token())).isNotBlank().isNotEqualTo(scope.token());
            assertThat(labels.scopeDesc(scope.token())).isNotBlank().isNotEqualTo(scope.token());
            assertThat(labels.scopeHelp(scope.token())).isNotBlank().isNotEqualTo(scope.token());
        }
        for (String group : SessionAccessView.GROUPS) {
            assertThat(labels.grantGroup(group)).isNotBlank().isNotEqualTo(group);
            assertThat(labels.grantMatrixCol(group)).isNotBlank().isNotEqualTo(group);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7965")
    @Test
    @DisplayName("every constant of the states, kinds and results that a page shows has a Korean name of its own, among them the "
            + "states of an update that needs recovery or cannot be read")
    void everyConstantThatAPageShowsIsNamed() {
        Labels labels = new Labels(adminMessages(), choicesOf(List.of()));
        LocaleContextHolder.setLocale(Locale.KOREAN);

        assertNamed(AdrStatus.values(), Enum::name, labels::adrStatus);
        assertNamed(AttentionKind.values(), Enum::name, labels::attention);
        assertNamed(TestCaseState.values(), Enum::name, labels::testCaseState);
        assertNamed(TestTagState.values(), Enum::name, labels::testTagState);
        assertNamed(OAuthClientAuthMethod.values(), OAuthClientAuthMethod::wireValue, labels::oauthAuthMethod);
        assertNamed(OAuthClientAuthMethod.values(), OAuthClientAuthMethod::wireValue, labels::oauthAuthMethodHelp);
        assertNamed(OAuthRegistrationKind.values(), Enum::name, labels::oauthRegKind);
        assertNamed(OAuthRevocationReason.values(), Enum::name, labels::oauthReason);
        assertNamed(OAuthKeyState.values(), Enum::name, labels::oauthKeyState);
        assertNamed(OidcTrustState.values(), Enum::name, labels::ciOidcState);
        assertNamed(CodeDirection.values(), Enum::name, labels::codeDirection);
        assertNamed(RelationEnd.values(), RelationEnd::token, labels::issueRelationEnd);
        assertNamed(SessionListStatus.values(), Enum::name, labels::grantStatus);
        assertNamed(SessionListSort.values(), Enum::name, labels::grantSort);
        assertNamed(McpStatus.State.values(), Enum::name, labels::mcpState);
        assertNamed(MilestoneStatus.values(), Enum::name, labels::milestoneStatus);
        assertNamed(MilestoneReadinessState.values(), Enum::name, labels::milestoneReadiness);
        assertNamed(WorkRuleDraftAction.values(), Enum::name, labels::ruleAction);
        assertNamed(RulesEnforce.values(), Enum::name, labels::ruleEnforce);
        assertNamed(WorkRulePhase.values(), Enum::name, labels::rulePhase);
        assertNamed(WorkRuleProposalState.values(), Enum::name, labels::ruleProposalState);
        assertNamed(WorkRuleRole.values(), Enum::name, labels::ruleRole);
        assertNamed(WorkRuleSetState.values(), Enum::name, labels::ruleSetState);
        assertNamed(VerificationGap.values(), Enum::name, labels::statusVerification);
        assertNamed(TestPatternKind.values(), Enum::name, labels::testSelectorKind);
        assertNamed(TestSelectorMode.values(), Enum::name, labels::testSelectorMode);
        assertNamed(UpdateService.Availability.values(), Enum::name, labels::updateAvailability);
        assertNamed(UpdateState.values(), Enum::name, labels::updateQueue);
        assertNamed(VerificationTargetStatus.values(), Enum::name, labels::verificationCardStatus);
        assertNamed(CheckOutcome.values(), Enum::name, labels::verificationOutcome);
        assertNamed(VerificationVerdict.values(), Enum::name, labels::verificationResult);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8387")
    @ParameterizedTest
    @ValueSource(strings = {"en", "ko"})
    @DisplayName("every page that shows where it is in the top bar has a name of its own there, in both languages")
    void everyPageHasANameInTheTopBar(String language) throws IOException {
        Labels labels = new Labels(adminMessages(), choicesOf(List.of()));
        LocaleContextHolder.setLocale(Locale.forLanguageTag(language));
        // the top bar shows no location on these pages (fragments.html, header)
        Set<String> withoutLocation = Set.of("login", "oauth-entry", "oauth-flow", "public");
        Pattern header = Pattern.compile("fragments :: header\\('([^']+)'\\)");
        Set<String> pages = new TreeSet<>();
        for (Resource template : new PathMatchingResourcePatternResolver().getResources("classpath:templates/*.html")) {
            Matcher m = header.matcher(template.getContentAsString(StandardCharsets.UTF_8));
            while (m.find()) {
                pages.add(m.group(1));
            }
        }
        pages.removeAll(withoutLocation);

        assertThat(pages).contains("coverage", "purposes", "tests");
        for (String page : pages) {
            assertThat(labels.nav(page)).as(page).isNotBlank().isNotEqualTo(page);
        }
    }

    private static <E extends Enum<E>> void assertNamed(E[] constants, Function<E, String> value, UnaryOperator<String> label) {
        for (E constant : constants) {
            assertThat(label.apply(value.apply(constant))).as("%s.%s", constant.getDeclaringClass().getSimpleName(), constant.name())
                    .isNotBlank().isNotEqualTo(value.apply(constant));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0299")
    @Test
    @DisplayName("ADM-LBL-01 Labels resolves every enum, history entity/state, locale fallback, and request code cache")
    void labelsCoversAllEnumAndCodeBranches() {
        StaticMessageSource messages = englishMessages();

        List<CodeView> sampleCodes = List.of(
                new CodeView("PRIORITY", "P1", "긴급", "Urgent", null, null, 1, CodeState.ACTIVE, CodeDirection.CANONICAL),
                new CodeView("PRIORITY", "P2", "높음", "", null, null, 2, CodeState.ACTIVE, CodeDirection.CANONICAL),
                new CodeView("PRIORITY", "P3", "", "Low", null, null, 3, CodeState.ACTIVE, CodeDirection.CANONICAL),
                new CodeView("PRIORITY", "P4", "", "", null, null, 4, CodeState.ACTIVE, CodeDirection.CANONICAL));
        ChoiceLists choices = choicesOf(sampleCodes);
        Labels labels = new Labels(messages, choices);

        LocaleContextHolder.setLocale(Locale.ENGLISH);
        assertThat(labels.issueStatus(null)).isEmpty();
        assertThat(labels.issueStatus("OPEN")).isEqualTo("Open");
        assertThat(labels.issueStatus("UNKNOWN")).isEqualTo("UNKNOWN");

        assertThat(labels.specStatus("")).isEmpty();
        assertThat(labels.specStatus("DRAFT")).isEqualTo("Draft");
        assertThat(labels.specStatus("UNKNOWN")).isEqualTo("UNKNOWN");

        assertThat(labels.taskState(" ")).isEmpty();
        assertThat(labels.taskState("PLANNED")).isEqualTo("Planned");
        assertThat(labels.taskState("UNKNOWN")).isEqualTo("UNKNOWN");

        assertThat(labels.entity(null)).isEmpty();
        assertThat(labels.entity("issue")).isEqualTo("Issue");
        assertThat(labels.entity("unknown")).isEqualTo("unknown");

        assertThat(labels.historyOp(null)).isEmpty();
        assertThat(labels.historyOp("CREATE")).isEqualTo("Created");
        assertThat(labels.historyOp("UNKNOWN")).isEqualTo("UNKNOWN");

        assertThat(labels.historyState("issue", "")).isEmpty();
        assertThat(labels.historyState("unknown", "OPEN")).isEqualTo("OPEN");
        assertThat(labels.historyState("issue", "OPEN")).isEqualTo("Open");
        assertThat(labels.historyState("spec", "DRAFT")).isEqualTo("Draft");
        assertThat(labels.historyState("task", "PLANNED")).isEqualTo("Planned");
        assertThat(labels.historyState("criterion", "NOT_MET")).isEqualTo("Not Met");
        assertThat(labels.historyState("deliverable", "ANY")).isEqualTo("ANY");
        assertThat(labels.historyState("adr", "ACCEPTED")).isEqualTo("Accepted");
        assertThat(labels.historyState("test_plan", "ACTIVE")).isEqualTo("Active Plan");
        assertThat(labels.historyState("test_run", "PUBLISHED")).isEqualTo("Published Run");
        assertThat(labels.historyState("test_case", "ACTIVE")).isEqualTo("Active Case");

        assertThat(labels.codeGroup(null)).isEmpty();
        assertThat(labels.codeGroup("ISSUE_SEVERITY")).isEqualTo("Severity");
        assertThat(labels.codeGroup("UNKNOWN")).isEqualTo("UNKNOWN");

        assertThat(labels.codeState(null)).isEmpty();
        assertThat(labels.codeState("ACTIVE")).isEqualTo("Active");
        assertThat(labels.codeState("UNKNOWN")).isEqualTo("UNKNOWN");

        assertThat(labels.checkResult(null)).isEmpty();
        assertThat(labels.checkResult("passed")).isEqualTo("Passed");
        assertThat(labels.checkResult("unknown")).isEqualTo("unknown");

        assertThat(labels.scope(null)).isEmpty();
        assertThat(labels.scope("issue")).isEqualTo("Issue Scope");
        assertThat(labels.scope("unknown")).isEqualTo("unknown");

        // CodeView localization in English (en -> ko -> raw) and Korean (ko -> en -> raw)
        assertThat(labels.code(null)).isEmpty();
        assertThat(labels.code(sampleCodes.get(0))).isEqualTo("Urgent");
        assertThat(labels.code(sampleCodes.get(1))).isEqualTo("높음");
        assertThat(labels.code(sampleCodes.get(2))).isEqualTo("Low");
        assertThat(labels.code(sampleCodes.get(3))).isEqualTo("P4");

        // codeName without RequestAttributes, blank code, blank group
        assertThat(labels.codeName("PRIORITY", "")).isEmpty();
        assertThat(labels.codeName("", "P1")).isEqualTo("P1");
        assertThat(labels.codeName("PRIORITY", "P1")).isEqualTo("Urgent");
        assertThat(labels.codeName("PRIORITY", "MISSING")).isEqualTo("MISSING");

        // With RequestAttributes (cache miss then cache hit) in Korean locale
        LocaleContextHolder.setLocale(Locale.KOREAN);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        assertThat(labels.code(sampleCodes.get(0))).isEqualTo("긴급");
        assertThat(labels.code(sampleCodes.get(2))).isEqualTo("Low");
        assertThat(labels.code(sampleCodes.get(3))).isEqualTo("P4");
        assertThat(labels.codeName("PRIORITY", "P1")).isEqualTo("긴급");
        assertThat(labels.codeName("PRIORITY", "P2")).isEqualTo("높음");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0300")
    @Test
    @DisplayName("ADM-PK-01 PasskeyRelyingParty derives and validates rpId, port, HTTPS, and subdomain origins")
    void passkeyRelyingPartyValidationBranches() {
        ServerProperties defaultServer = new ServerProperties();
        PasskeyRelyingParty loopback = new PasskeyRelyingParty(
                adminProps(List.of("127.0.0.1", "localhost", "::1"), null, List.of()), defaultServer);
        assertThat(loopback.rpId()).isEqualTo("localhost");
        assertThat(loopback.rpName()).isEqualTo("Ledger admin");
        assertThat(loopback.origins()).containsExactly("http://localhost:8865");

        ServerProperties customPort = new ServerProperties();
        customPort.setPort(9443);
        PasskeyRelyingParty singlePublic = new PasskeyRelyingParty(
                adminProps(List.of("127.0.0.1", "ADMIN.EXAMPLE.COM"), null, List.of()), customPort);
        assertThat(singlePublic.rpId()).isEqualTo("admin.example.com");
        assertThat(singlePublic.origins()).containsExactly("https://admin.example.com");

        PasskeyRelyingParty subdomainOrigin = new PasskeyRelyingParty(
                adminProps(List.of("a.example.com", "b.example.com"), "EXAMPLE.COM",
                        List.of("https://a.example.com", "https://example.com")),
                customPort);
        assertThat(subdomainOrigin.rpId()).isEqualTo("example.com");
        assertThat(subdomainOrigin.origins()).containsExactlyInAnyOrder("https://a.example.com", "https://example.com");

        // Multiple public hosts without explicit rp-id
        assertThatThrownBy(() -> new PasskeyRelyingParty(
                adminProps(List.of("a.example.com", "b.example.com"), null, List.of()), defaultServer))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("rp-id must be set");

        // IPv4 and IPv6/colon rp-id rejected
        assertThatThrownBy(() -> new PasskeyRelyingParty(
                adminProps(List.of("127.0.0.1"), "127.0.0.1", List.of()), defaultServer))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("never an address");
        assertThatThrownBy(() -> new PasskeyRelyingParty(
                adminProps(List.of("127.0.0.1"), "example.com:443", List.of()), defaultServer))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("never an address");

        // Invalid origin URI syntax, non-HTTPS public origin, path/query/userinfo, mismatched host
        assertThatThrownBy(() -> new PasskeyRelyingParty(
                adminProps(List.of("example.com"), "example.com", List.of("https://bad host")), defaultServer))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("is not an origin");
        assertThatThrownBy(() -> new PasskeyRelyingParty(
                adminProps(List.of("example.test"), "example.test", List.of("http://example.test")), defaultServer))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must use https");
        assertThatThrownBy(() -> new PasskeyRelyingParty(
                adminProps(List.of("example.com"), "example.com", List.of("https://example.com/path")), defaultServer))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("scheme, host and port only");
        assertThatThrownBy(() -> new PasskeyRelyingParty(
                adminProps(List.of("example.com"), "example.com", List.of("https://example.com?q=1")), defaultServer))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("scheme, host and port only");
        assertThatThrownBy(() -> new PasskeyRelyingParty(
                adminProps(List.of("example.com"), "example.com", List.of("https://user@example.com")), defaultServer))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("scheme, host and port only");
        assertThatThrownBy(() -> new PasskeyRelyingParty(
                adminProps(List.of("example.com"), "example.com", List.of("https://example.com#frag")), defaultServer))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("scheme, host and port only");
        assertThatThrownBy(() -> new PasskeyRelyingParty(
                adminProps(List.of("example.com"), "example.com", List.of("https://example.com#")), defaultServer))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("scheme, host and port only");
        assertThatThrownBy(() -> new PasskeyRelyingParty(
                adminProps(List.of("example.com"), "example.com", List.of("https://evil.org")), defaultServer))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not ledger.admin.passkey.rp-id");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0301")
    @Test
    @DisplayName("ADM-GRT-01 GrantsController AuthorGrantForm split/resolve cover all host/session/author branches")
    void grantsFormSplitAndResolveBranches() {
        List<String> knownHosts = List.of("codex", "claude", "gemini");

        GrantsController.AuthorGrantForm withHostAndSession = new GrantsController.AuthorGrantForm(
                null, "codex", null, "s1", "p1", List.of("issue"), null, null, null, null, null);
        assertThat(withHostAndSession.split(knownHosts).hostSelect()).isEqualTo("codex");
        assertThat(withHostAndSession.resolvedAuthor()).isEqualTo("codex:s1");

        GrantsController.AuthorGrantForm withCustomAndAuthor = new GrantsController.AuthorGrantForm(
                "claude:s2", null, "custom", null, "p1", List.of("issue"), null, null, null, null, null);
        assertThat(withCustomAndAuthor.split(knownHosts).hostSelect()).isEqualTo("claude");

        GrantsController.AuthorGrantForm sessionOnly = new GrantsController.AuthorGrantForm(
                null, "", "myhost", "s3", "p1", List.of("issue"), null, null, null, null, null);
        assertThat(sessionOnly.split(knownHosts).sessionId()).isEqualTo("s3");

        GrantsController.AuthorGrantForm emptyGrant = new GrantsController.AuthorGrantForm(
                null, null, null, null, "p1", List.of(), null, null, null, null, null);
        assertThat(emptyGrant.split(knownHosts).sessionId()).isEmpty();

    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2856")
    @Test
    @DisplayName("Labels localizes attribute formats, Y/N flags, code attributes, hosts, test frameworks, OAuth scopes, CI permissions, and audit operations in English and Korean")
    void labelsCoversCodeNamesHostsFrameworksOAuthCiAndAudit() {
        ResourceBundleMessageSource bundle = adminMessages();

        List<CodeView> sampleCodes = List.of(
                new CodeView("PROJECT_KIND", "SOFTWARE", "소프트웨어", "Software", null, null, 1, CodeState.ACTIVE,
                        CodeDirection.CANONICAL),
                new CodeView("PROJECT_KIND", "TRANSLATION", "번역", "Translation", null, null, 2, CodeState.ACTIVE,
                        CodeDirection.CANONICAL));
        ChoiceLists choices = choicesOf(sampleCodes);
        Labels labels = new Labels(bundle, choices);

        ProjectAttrDef kindDef = new ProjectAttrDef("kind", "구분", "Kind", AttributeFormat.CODE,
                CodeGroup.PROJECT_KIND, 1, 1, 0, 1, 5, null, null, 1, CodeState.ACTIVE, 1L, AuthorId.OWNER,
                Instant.parse("2026-12-01T00:00:00Z"));
        ProjectAttrDef flagDef = new ProjectAttrDef("test_cases", "테스트 케이스", "Test cases", AttributeFormat.FLAG,
                null, 0, 0, 0, 1, 1, "N", null, 2, CodeState.ACTIVE, 1L, AuthorId.OWNER,
                Instant.parse("2026-12-01T00:00:00Z"));
        ProjectAttrDef textDef = new ProjectAttrDef("notes", "메모", "Notes", AttributeFormat.TEXT,
                null, 0, 0, 0, 0, 1, null, "test_cases", 3, CodeState.ACTIVE, 1L, AuthorId.OWNER,
                Instant.parse("2026-12-01T00:00:00Z"));
        List<ProjectAttrDef> defs = List.of(kindDef, flagDef, textDef);

        LocaleContextHolder.setLocale(Locale.KOREAN);
        try {
        assertThat(labels.attrFormat(null)).isEmpty();
        assertThat(labels.attrFormat(AttributeFormat.CODE)).isEqualTo("공통코드");
        assertThat(labels.flag(null)).isEmpty();
        assertThat(labels.flag("Y")).isEqualTo("예");
        assertThat(labels.flag("N")).isEqualTo("아니오");
        assertThat(labels.flag("OTHER")).isEqualTo("OTHER");

        assertThat(labels.attrValues(kindDef, List.of())).isEmpty();
        assertThat(labels.attrValues(null, List.of("a", "b"))).isEqualTo("a, b");
        assertThat(labels.attrValues(kindDef, List.of("SOFTWARE", "TRANSLATION"))).isEqualTo("소프트웨어, 번역");
        assertThat(labels.attrValues(flagDef, List.of("Y"))).isEqualTo("예");
        assertThat(labels.attrValues(textDef, List.of("plain"))).isEqualTo("plain");

        assertThat(labels.attrDefLabel(defs, "")).isEmpty();
        assertThat(labels.attrDefLabel(defs, "test_cases")).isEqualTo("테스트 케이스");
        assertThat(labels.attrDefLabel(defs, "unknown_attr")).isEqualTo("unknown_attr");
        assertThat(labels.attrDefLabel(null, "test_cases")).isEqualTo("test_cases");

        CodeAttributeSlot flagSlot = new CodeAttributeSlot(1, "테스트 제안", "Suggest tests", AttributeFormat.FLAG, false);
        CodeAttributeSlot textSlot = new CodeAttributeSlot(2, "메모", "Memo", AttributeFormat.TEXT, false);
        assertThat(labels.codeAttrValue(flagSlot, "Y")).isEqualTo("예");
        assertThat(labels.codeAttrValue(textSlot, "hello")).isEqualTo("hello");
        assertThat(labels.codeAttrValue(null, null)).isEmpty();

        assertThat(labels.sessionHost("")).isEmpty();
        assertThat(labels.sessionHost("codex")).isEqualTo("Codex");
        assertThat(labels.sessionHost(" Claude ")).isEqualTo("Claude Code");
        assertThat(labels.sessionHost("gemini")).isEqualTo("Gemini");
        assertThat(labels.sessionHost("antigravity")).isEqualTo("Antigravity");
        assertThat(labels.sessionHost("oauth")).isEqualTo("OAuth");
        assertThat(labels.sessionHost("Custom-Host")).as("an unknown host is shown as it is written").isEqualTo("Custom-Host");

        assertThat(labels.oauthScope("")).isEmpty();
        assertThat(labels.oauthScope("mcp:tools")).isEqualTo("MCP 도구 접근");
        assertThat(labels.oauthScope("offline_access")).isEqualTo("오프라인 갱신");
        assertThat(labels.oauthScope("custom:scope")).isEqualTo("custom:scope");

        assertThat(labels.ciPermission("")).isEmpty();
        assertThat(labels.ciPermission("test_upload")).isEqualTo("테스트 결과 업로드");
        assertThat(labels.ciPermission("test_sync")).isEqualTo("테스트 카탈로그 동기화");

        assertThat(labels.signInMethod("")).isEmpty();
        assertThat(labels.signInMethod("TOKEN")).isEqualTo("소유자 토큰");
        assertThat(labels.signInMethod("PASSKEY")).isEqualTo("패스키");
        assertThat(labels.signInMethod("CLI")).isEqualTo("CLI");

        assertThat(labels.ownerAction(null)).isEmpty();
        for (OwnerAction action : OwnerAction.values()) {
            assertThat(labels.ownerAction(action)).as("KO label for " + action).isNotBlank().isNotEqualTo(action.name());
        }

        Map<String, String> projectNames = Map.of("p1", "베리저 프로젝트");
        assertThat(labels.auditSubject("", projectNames)).isEmpty();
        assertThat(labels.auditSubject("oauth-setting", projectNames)).isEqualTo("OAuth 런타임 설정");
        assertThat(labels.auditSubject("oauth-token-policy", projectNames)).isEqualTo("OAuth 토큰 수명 정책");
        assertThat(labels.auditSubject("oauth-signing-key", projectNames)).isEqualTo("OAuth 서명 키");
        assertThat(labels.auditSubject("oauth-pending-consent", projectNames)).isEqualTo("대기 중인 OAuth 동의");
        assertThat(labels.auditSubject("all-oauth-grants", projectNames)).isEqualTo("전체 OAuth 연결");
        assertThat(labels.auditSubject("unused-dcr-clients", projectNames)).isEqualTo("미사용 DCR 클라이언트");
        assertThat(labels.auditSubject("oauth_key", projectNames)).isEqualTo("oauth_key");
        assertThat(labels.auditSubject("p1", projectNames)).isEqualTo("베리저 프로젝트");
        assertThat(labels.auditSubject("raw-id", projectNames)).isEqualTo("raw-id");

        LocaleContextHolder.setLocale(Locale.ENGLISH);
        assertThat(labels.attrDefLabel(defs, "test_cases")).isEqualTo("Test cases");
        assertThat(labels.oauthScope("mcp:tools")).isEqualTo("MCP tools access");
        assertThat(labels.ciPermission("test_upload")).isEqualTo("Test result upload");
        assertThat(labels.auditSubject("oauth-setting", projectNames)).isEqualTo("OAuth runtime settings");
        assertThat(labels.auditSubject("oauth-token-policy", projectNames)).isEqualTo("OAuth token lifetime policy");
        assertThat(labels.auditSubject("oauth-signing-key", projectNames)).isEqualTo("OAuth signing key");
        assertThat(labels.auditSubject("oauth-pending-consent", projectNames)).isEqualTo("Pending OAuth consents");
        assertThat(labels.auditSubject("all-oauth-grants", projectNames)).isEqualTo("All OAuth connections");
        assertThat(labels.auditSubject("unused-dcr-clients", projectNames)).isEqualTo("Unused DCR clients");
        assertThat(labels.auditSubject("oauth_key", projectNames)).isEqualTo("oauth_key");
        for (OwnerAction action : OwnerAction.values()) {
            assertThat(labels.ownerAction(action)).as("EN label for " + action).isNotBlank().isNotEqualTo(action.name());
        }
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0298")
    @Test
    @DisplayName("ADM-PRB-01 AdminProblems maps every LedgerException subtype, AdminCode, and InfrastructureCode to RFC 9457 status")
    void adminProblemsMapsAllExceptionTypesAndCodes() {
        AdminProblems problems = new AdminProblems(new StaticMessageSource(), new SimpleIdGenerator());
        assertThat(problems.problem(HttpStatus.FORBIDDEN, AdminProblems.FORBIDDEN, Locale.ENGLISH).getStatus())
                .isEqualTo(403);

        assertThat(problems.problem(ValidationException.invalid("field", ValidationReason.REQUIRED), Locale.ENGLISH)
                .getStatus()).isEqualTo(400);
        assertThat(problems.problem(new ValidationException(ValidationCode.REASON_INVALID, List.of(), List.of(),
                java.util.Map.of("k", List.of("v")), null), Locale.ENGLISH).getProperties()).containsKey("details");
        assertThat(problems.problem(new TrustException(TrustCode.SESSION_NOT_GRANTED, List.of()), Locale.ENGLISH)
                .getStatus()).isEqualTo(403);
        assertThat(problems.problem(new TransitionException(TransitionCode.TRANSITION_INVALID, List.of()), Locale.ENGLISH)
                .getStatus()).isEqualTo(409);
        assertThat(problems.problem(new ConflictException(ConflictCode.VERSION_CONFLICT, List.of()), Locale.ENGLISH)
                .getStatus()).isEqualTo(409);
        assertThat(problems.problem(new LookupException(LookupCode.NOT_FOUND, List.of()), Locale.ENGLISH)
                .getStatus()).isEqualTo(404);

        for (AdminCode code : AdminCode.values()) {
            assertThat(problems.problem(new AdminException(code, List.of()), Locale.ENGLISH).getStatus())
                    .isBetween(400, 499);
        }
        for (InfrastructureCode code : InfrastructureCode.values()) {
            assertThat(problems.problem(new InfrastructureException(code, List.of()), Locale.ENGLISH).getStatus())
                    .isBetween(400, 599);
        }
    }

    private static LedgerAdminProperties adminProps(List<String> allowedHosts, @Nullable String rpId, List<String> origins) {
        return new LedgerAdminProperties(
                "admin-token-0123456789",
                "agent-token-0123456789",
                allowedHosts,
                DataSize.ofKilobytes(64),
                Path.of("/tmp/driver.yaml"),
                Path.of("/tmp/drivers"),
                new LedgerAdminProperties.Lockout(Duration.ofSeconds(60), 50, Duration.ofSeconds(1)),
                new LedgerAdminProperties.Oidc(null, null),
                new LedgerAdminProperties.Mcp(null, Duration.ofSeconds(2)),
                SignInMethod.PASSKEY,
                new LedgerAdminProperties.Passkey(rpId, origins, "Ledger admin"),
                new LedgerAdminProperties.Update(true, "jaeseongs95/veridger", "https://api.github.com",
                        List.of("github.com"), Path.of("/tmp/update"), Duration.ofSeconds(10), "4.3.1", null));
    }

    /** English messages for one value of each kind of label. */
    private static StaticMessageSource englishMessages() {
        StaticMessageSource messages = new StaticMessageSource();
        messages.addMessage("issue.status.OPEN", Locale.ENGLISH, "Open");
        messages.addMessage("spec.status.DRAFT", Locale.ENGLISH, "Draft");
        messages.addMessage("task.state.PLANNED", Locale.ENGLISH, "Planned");
        messages.addMessage("criterion.state.NOT_MET", Locale.ENGLISH, "Not Met");
        messages.addMessage("adr.status.ACCEPTED", Locale.ENGLISH, "Accepted");
        messages.addMessage("tests.planState.ACTIVE", Locale.ENGLISH, "Active Plan");
        messages.addMessage("tests.runState.PUBLISHED", Locale.ENGLISH, "Published Run");
        messages.addMessage("tests.caseState.ACTIVE", Locale.ENGLISH, "Active Case");
        messages.addMessage("entity.issue", Locale.ENGLISH, "Issue");
        messages.addMessage("history.op.CREATE", Locale.ENGLISH, "Created");
        messages.addMessage("codes.group.ISSUE_SEVERITY", Locale.ENGLISH, "Severity");
        messages.addMessage("codes.state.ACTIVE", Locale.ENGLISH, "Active");
        messages.addMessage("deliverable.checkResult.passed", Locale.ENGLISH, "Passed");
        messages.addMessage("grants.scope.issue", Locale.ENGLISH, "Issue Scope");
        return messages;
    }

    /** Choice lists whose codes are {@code codes}. */
    private static ChoiceLists choicesOf(List<CodeView> codes) {
        ChoiceLists choices = mock(ChoiceLists.class);
        when(choices.allCodes()).thenReturn(codes);
        return choices;
    }

    /** The messages of the admin web, without the locale of the system as a fallback. */
    private static ResourceBundleMessageSource adminMessages() {
        ResourceBundleMessageSource bundle = new ResourceBundleMessageSource();
        bundle.setBasename("messages/admin");
        bundle.setDefaultEncoding("UTF-8");
        bundle.setFallbackToSystemLocale(false);
        return bundle;
    }
}
