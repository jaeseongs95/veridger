// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.DefaultMessageSourceResolvable;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.AttestationClaims;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TrustCode;

@VeridgerKind("UNIT")
class ErrorSubjectsTest {

    private static String text(Locale locale, ErrorCode code, String... args) {
        ResourceBundleMessageSource bundles = new ResourceBundleMessageSource();
        bundles.setBasenames("messages/ledger-errors", "messages/ledger-subjects");
        bundles.setDefaultEncoding("UTF-8");
        bundles.setFallbackToSystemLocale(false);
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
}
