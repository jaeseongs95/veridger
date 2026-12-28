// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.DefaultMessageSourceResolvable;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.AttestationClaims;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.ErrorPhrase;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationReason;

@VeridgerKind("UNIT")
class ErrorSubjectsTest {

    private static ResourceBundleMessageSource bundles(String... basenames) {
        ResourceBundleMessageSource bundles = new ResourceBundleMessageSource();
        bundles.setBasenames(basenames);
        bundles.setDefaultEncoding("UTF-8");
        bundles.setFallbackToSystemLocale(false);
        return bundles;
    }

    private static String text(Locale locale, ErrorCode code, String... args) {
        ResourceBundleMessageSource bundles = bundles("messages/ledger-errors", "messages/ledger-subjects");
        return bundles.getMessage(new DefaultMessageSourceResolvable(new String[] {code.messageKey()},
                ErrorSubjects.arguments(code, List.of(args))), locale);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8155")
    @Test
    @DisplayName("the text of a refusal names what it is about in the language of the reader, however the server writes the name; a name without a text, and an argument that is no such name, stay as they are")
    void aTextNamesItsSubjectInTheLanguageOfTheReader() {
        assertThat(text(Locale.KOREAN, LookupCode.NOT_FOUND, "work_rule_set", "DEMO"))
                .isEqualTo("규칙 세트 DEMO을(를) 찾을 수 없습니다.");
        assertThat(text(Locale.KOREAN, LookupCode.NOT_FOUND, "host key", "work-pc")).startsWith("호스트 키 work-pc");
        assertThat(text(Locale.KOREAN, LookupCode.NOT_FOUND, "history", "42")).startsWith("이력 항목 42");
        assertThat(text(Locale.ENGLISH, LookupCode.NOT_FOUND, "history", "42")).startsWith("history entry 42");
        assertThat(text(Locale.KOREAN, ConflictCode.CHANGED_SINCE_READ, "oauth-setting", "1")).contains("OAuth 설정 1의");
        assertThat(text(Locale.KOREAN, TransitionCode.TESTS_INCOMPLETE, "task", "T-1", "unmet=1", "1.0")).startsWith("작업 T-1");
        assertThat(text(Locale.KOREAN, TransitionCode.COVERAGE_INCOMPLETE, "issue", "I-1", "1.0", "NO_CASE", "1", "0"))
                .startsWith("이슈 I-1");
        assertThat(text(Locale.KOREAN, TransitionCode.ITEMS_NOT_RETURNED, "task", "T-1", "item")).startsWith("작업 T-1");
        assertThat(text(Locale.KOREAN, TrustCode.ATTESTATION_BINDING_MISMATCH, "session")).endsWith("다른 부분: 세션.");
        for (AttestationClaims.Field field : AttestationClaims.Field.values()) {
            assertThat(text(Locale.KOREAN, TrustCode.ATTESTATION_BINDING_MISMATCH, field.token())).containsPattern(
                    "다른 부분: (도구|operationKey|호출 인자)\\.$");
        }
        assertThat(text(Locale.ENGLISH, ConflictCode.DUPLICATE_KEY, "common_code", "ISSUE_CATEGORY/SEC"))
                .isEqualTo("common code ISSUE_CATEGORY/SEC already exists.");

        assertThat(text(Locale.KOREAN, LookupCode.NOT_FOUND, "something new", "1")).startsWith("something new 1");
        assertThat(text(Locale.KOREAN, TransitionCode.MILESTONE_NOT_ACTIVE, "task", "CLOSED")).contains("마일스톤 task은(는)");
    }

    private static String reason(Locale locale, ValidationReason reason, String... args) {
        ResourceBundleMessageSource bundles = bundles("messages/ledger-reasons", "messages/ledger-subjects");
        return bundles.getMessage(new DefaultMessageSourceResolvable(new String[] {reason.messageKey()},
                ErrorSubjects.reasonArguments(reason, List.of(args))), locale);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8372")
    @Test
    @DisplayName("every word that the product puts into an argument is read back as that word in English and has a Korean text of "
            + "its own, with the values that stand in it")
    void everyPhraseHasATextInBothLanguages() {
        ResourceBundleMessageSource bundles = bundles("messages/ledger-subjects");
        for (ErrorPhrase phrase : ErrorPhrase.values()) {
            String argument = phrase.text("V0", "V1", "V2");
            for (String scope : phrase.scopes()) {
                ErrorPhrase.Match match = ErrorPhrase.match(scope, argument).orElseThrow();
                assertThat(match.messageKey()).isEqualTo(phrase.messageKey());
                Object[] values = match.arguments().toArray();
                assertThat(bundles.getMessage(match.messageKey(), values, Locale.ENGLISH)).isEqualTo(argument);
                String korean = bundles.getMessage(match.messageKey(), values, Locale.KOREAN);
                assertThat(korean).containsPattern("[가-힣]");
                match.arguments().forEach(value -> assertThat(korean).contains(value));
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8373")
    @Test
    @DisplayName("a Korean refusal shows the words of the product in Korean, and keeps identifiers and the values of a user as "
            + "they are")
    void theWordsOfAnArgumentAreInTheLanguageOfTheReader() {
        assertThat(text(Locale.KOREAN, ConflictCode.ARTIFACT_HASH_MISMATCH, "size")).contains("(크기)");
        assertThat(text(Locale.KOREAN, ConflictCode.ARTIFACT_HASH_MISMATCH, "SHA-256")).contains("(SHA-256)");
        assertThat(text(Locale.KOREAN, ConflictCode.ARTIFACT_INCOMPLETE, "received 3 of 8 bytes"))
                .contains("(8바이트 중 3바이트 받음)");
        assertThat(text(Locale.KOREAN, AdminCode.PASSKEY_ASSERTION_INVALID, "signature")).contains("(서명)");
        assertThat(text(Locale.KOREAN, InfrastructureCode.DRIVER_INVALID, "the jar does not exist: /opt/pg.jar"))
                .contains("jar가 없음: /opt/pg.jar");
        assertThat(text(Locale.KOREAN, TrustCode.SESSION_NOT_GRANTED, "client:1", "write", "any"))
                .contains("write", "(어느 것이든)").doesNotContain("any");
        assertThat(text(Locale.KOREAN, LookupCode.NOT_FOUND, "project", "disabled")).startsWith("프로젝트 disabled");
        assertThat(text(Locale.KOREAN, LookupCode.NOT_FOUND, "oauth", "disabled")).contains("(사용 안 함)");

        assertThat(reason(Locale.KOREAN, ValidationReason.WRONG_TYPE, "String")).isEqualTo("문자열 형식이어야 합니다");
        assertThat(reason(Locale.KOREAN, ValidationReason.EXISTS_ONLY_FOR, "create")).isEqualTo("생성에만 있습니다");
        assertThat(reason(Locale.KOREAN, ValidationReason.NOT_AN_EDITABLE_FIELD_OF, "test_case"))
                .startsWith("테스트 케이스의");
        assertThat(reason(Locale.KOREAN, ValidationReason.MUST_MATCH, "create")).isEqualTo("create 형식이어야 합니다");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8388")
    @Test
    @DisplayName("the files of both languages hold a text for every phrase and subject that the code names, and no other")
    void theFilesHoldTheKeysThatTheCodeNames() throws IOException {
        Set<String> named = new HashSet<>();
        for (ErrorSubjects.Subject subject : ErrorSubjects.Subject.values()) {
            named.add(subject.key());
        }
        for (ErrorPhrase phrase : ErrorPhrase.values()) {
            named.add(phrase.messageKey());
        }
        for (String file : List.of("messages/ledger-subjects.properties", "messages/ledger-subjects_ko.properties")) {
            Properties texts = new Properties();
            try (InputStream in = Objects.requireNonNull(getClass().getClassLoader().getResourceAsStream(file), file);
                    Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                texts.load(reader);
            }
            assertThat(texts.stringPropertyNames()).as(file).containsExactlyInAnyOrderElementsOf(named);
        }
    }
}
