// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.ResourceBundle;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.rule.ToolContract;

/** DOM-027, VRF-008: the message bundles of the error codes and the validation reasons. */
class MessagesTest {

    static List<ErrorCode> allCodes() {
        List<ErrorCode> all = new ArrayList<>();
        for (Class<? extends ErrorCode> type : List.of(TrustCode.class, ValidationCode.class, TransitionCode.class,
                ConflictCode.class, LookupCode.class, AdminCode.class, InfrastructureCode.class)) {
            all.addAll(List.of(type.getEnumConstants()));
        }
        return all;
    }

    private static final Pattern TOOL = Pattern.compile("\\b(?:ledger|artifact)_[a-z][a-z0-9_]*");

    private static ResourceBundle errors(Locale locale) {
        return ResourceBundle.getBundle("messages/ledger-errors", locale);
    }

    private static ResourceBundle reasons(Locale locale) {
        return ResourceBundle.getBundle("messages/ledger-reasons", locale);
    }

    private static Properties bundle(String resource) throws IOException {
        Properties properties = new Properties();
        try (InputStream in = AdminCode.class.getResourceAsStream(resource)) {
            assertThat(in).as(resource).isNotNull();
            properties.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        return properties;
    }

    @DisplayName("DOM-027: bundles have the same keys and cover every code")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.BatchAndErrorsTest.dom027_bundlesHaveTheSameKeysAndCoverEveryCode()")
    void dom027_bundlesHaveTheSameKeysAndCoverEveryCode() {
        ResourceBundle en = ResourceBundle.getBundle("messages/ledger-errors", Locale.ROOT);
        ResourceBundle ko = ResourceBundle.getBundle("messages/ledger-errors", Locale.of("ko"));
        assertThat(Set.copyOf(en.keySet())).isEqualTo(Set.copyOf(ko.keySet()));
        Set<String> expected = new HashSet<>();
        for (ErrorCode code : allCodes()) {
            expected.add(code.messageKey());
            assertThat(en.getString(code.messageKey())).as(code.messageKey()).isNotBlank();
            assertThat(ko.getString(code.messageKey())).as(code.messageKey()).isNotBlank();
            // the patterns must be valid MessageFormat patterns
            new MessageFormat(en.getString(code.messageKey())).format(new Object[] {"a", "b", "c", "d"});
            new MessageFormat(ko.getString(code.messageKey())).format(new Object[] {"a", "b", "c", "d"});
        }
        assertThat(Set.copyOf(en.keySet())).as("no unused key").isEqualTo(expected);
        assertThat(ko.getString("error.SESSION_NOT_GRANTED")).contains("부여");
    }

    @DisplayName("VRF-008: the messages of the verification rules and the ids say what to do")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.BatchAndErrorsTest.vrf008_theMessagesOfTheVerificationRulesAndTheIdsSayWhatToDo()")
    void vrf008_theMessagesOfTheVerificationRulesAndTheIdsSayWhatToDo() {
        ResourceBundle en = ResourceBundle.getBundle("messages/ledger-errors", Locale.ROOT);
        ResourceBundle ko = ResourceBundle.getBundle("messages/ledger-errors", Locale.of("ko"));
        assertThat(new MessageFormat(en.getString("error.VERIFIED_ENTITY")).format(new Object[] {"X-I-0001"}))
                .contains("X-I-0001", "reviewer", "ledger_review", "reopen");
        assertThat(new MessageFormat(ko.getString("error.VERIFIED_ENTITY")).format(new Object[] {"X-I-0001"}))
                .contains("X-I-0001", "검토자", "ledger_review", "다시 열");
        for (ResourceBundle bundle : List.of(en, ko)) {
            assertThat(new MessageFormat(bundle.getString("error.ID_NUMBER_AHEAD"))
                    .format(new Object[] {"X-I-0100", "X-I-0004"})).contains("X-I-0100", "X-I-0004");
        }
        assertThat(new MessageFormat(en.getString("error.ID_COUNTER_CHANGED")).format(new Object[] {"E2E"}))
                .contains("E2E", "again");
        assertThat(new MessageFormat(ko.getString("error.ID_COUNTER_CHANGED")).format(new Object[] {"E2E"}))
                .contains("E2E", "다시 보내");
        assertThat(en.getString("error.SAME_SESSION")).contains("independent", "deliverables", "reports", "Registering an issue");
        assertThat(ko.getString("error.SAME_SESSION")).contains("등록", "산출물", "사례", "완료 보고");
        ResourceBundle enReasons = ResourceBundle.getBundle("messages/ledger-reasons", Locale.ROOT);
        ResourceBundle koReasons = ResourceBundle.getBundle("messages/ledger-reasons", Locale.of("ko"));
        assertThat(new MessageFormat(enReasons.getString("reason.NUMBER_ABOVE_NEXT")).format(new Object[] {"X-I-0004"}))
                .contains("X-I-0004");
        assertThat(new MessageFormat(koReasons.getString("reason.NUMBER_ABOVE_NEXT")).format(new Object[] {"X-I-0004"}))
                .contains("X-I-0004");
        for (ResourceBundle reasons : List.of(enReasons, koReasons)) {
            assertThat(new MessageFormat(reasons.getString("reason.ID_NOT_CANONICAL")).format(new Object[] {"X-I-0004"}))
                    .contains("X-I-0004");
        }
    }

    @DisplayName("DOM-027: reason bundles have a pattern for every validation reason")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.BatchAndErrorsTest.dom027_reasonBundlesHaveAPatternForEveryValidationReason()")
    void dom027_reasonBundlesHaveAPatternForEveryValidationReason() {
        ResourceBundle en = ResourceBundle.getBundle("messages/ledger-reasons", Locale.ROOT);
        ResourceBundle ko = ResourceBundle.getBundle("messages/ledger-reasons", Locale.of("ko"));
        assertThat(Set.copyOf(en.keySet())).isEqualTo(Set.copyOf(ko.keySet()));
        Set<String> expected = new HashSet<>();
        for (ValidationReason reason : ValidationReason.values()) {
            assertThat(reason.messageKey()).isEqualTo("reason." + reason.name());
            expected.add(reason.messageKey());
            assertThat(en.getString(reason.messageKey())).as(reason.messageKey()).isNotBlank();
            assertThat(ko.getString(reason.messageKey())).as(reason.messageKey()).isNotBlank();
            // the patterns parse, and both languages use the same number of arguments
            MessageFormat english = new MessageFormat(en.getString(reason.messageKey()));
            MessageFormat korean = new MessageFormat(ko.getString(reason.messageKey()));
            assertThat(korean.getFormatsByArgumentIndex()).as(reason.messageKey()).hasSameSizeAs(
                    english.getFormatsByArgumentIndex());
            assertThat(english.format(new Object[] {"a", "b", "c", "d"})).as(reason.messageKey()).doesNotContain("{");
        }
        assertThat(Set.copyOf(en.keySet())).as("no unused key").isEqualTo(expected);
        assertThat(new MessageFormat(en.getString("reason.MUST_BE_AT_MOST_CHARS")).format(new Object[] {"200"}))
                .isEqualTo("must be at most 200 characters");
        assertThat(new MessageFormat(ko.getString("reason.REQUIRED")).format(new Object[0])).contains("필수");
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.BatchAndErrorsTest.dom027_aJakartaTemplateNamesOneReason()")
    void dom027_aJakartaTemplateNamesOneReason() {
        for (ValidationReason reason : ValidationReason.values()) {
            assertThat(ValidationReason.ofTemplate("{" + reason.messageKey() + "}")).isSameAs(reason);
        }
        assertThatThrownBy(() -> ValidationReason.ofTemplate("{jakarta.validation.constraints.NotNull.message}"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ValidationReason.ofTemplate("is required"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.BatchAndErrorsTest.dom027_aValidationFailureCarriesThePathAndTheReasonSeparately()")
    void dom027_aValidationFailureCarriesThePathAndTheReasonSeparately() {
        ValidationException e = ValidationException.invalid("ops", ValidationReason.MUST_HOLD_ITEMS, "1", "100");
        assertThat(e.code()).isEqualTo(ValidationCode.VALIDATION_FAILED);
        assertThat(e.args()).containsExactly("ops");
        assertThat(e.issues()).hasSize(1);
        assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_HOLD_ITEMS);
        assertThat(e.issues().getFirst().reasonArgs()).containsExactly("1", "100");
        assertThat(e.issues().getFirst().allowed()).isEmpty();
        ValidationException closed = ValidationException.invalid("kind", ValidationReason.UNKNOWN_VALUE,
                List.of("a", "b"), "x");
        assertThat(closed.issues().getFirst().allowed()).containsExactly("a", "b");
        assertThat(closed.issues().getFirst().reasonArgs()).containsExactly("x");
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.ErrorTextsTest.projectMoveForbiddenSaysWhichRecordsCannotMove()")
    @DisplayName("DOM-051: PROJECT_MOVE_FORBIDDEN names the issue, the issued ids of a specification and a task, and the specification with children")
    void projectMoveForbiddenSaysWhichRecordsCannotMove() {
        String english = errors(Locale.ROOT).getString("error.PROJECT_MOVE_FORBIDDEN");
        String korean = errors(Locale.of("ko")).getString("error.PROJECT_MOVE_FORBIDDEN");

        assertThat(english).contains("an issue never moves", "<PROJECT_CODE>-S-NNNN", "<PROJECT_CODE>-T-NNNN",
                "specification or task", "child specifications");
        assertThat(korean).contains("이슈는 옮길 수 없고", "<PROJECT_CODE>-S-NNNN", "<PROJECT_CODE>-T-NNNN", "명세·작업",
                "자식 명세");
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.ErrorTextsTest.verificationTextsNameTheReviewTools()")
    @DisplayName("DOM-051: VERIFY_NEEDS_REVIEWER_LOGIN and the reason of a verification name ledger_review and ledger_review_correct, not a channel")
    void verificationTextsNameTheReviewTools() {
        for (Locale locale : List.of(Locale.ROOT, Locale.of("ko"))) {
            String error = errors(locale).getString("error.VERIFY_NEEDS_REVIEWER_LOGIN");
            String reason = reasons(locale).getString("reason.VERIFICATION_NEEDS_REVIEWER_CHANNEL");

            assertThat(error).as(locale.toString()).contains("ledger_review", "ledger_review_correct", "verify",
                    "ledger_transition", "ledger_correct", "ledger_batch");
            assertThat(reason).as(locale.toString()).contains("ledger_review", "ledger_review_correct");
            assertThat(error + reason).as(locale.toString()).doesNotContain("channel").doesNotContain("채널");
            assertThat(TOOL.matcher(error + " " + reason).results().map(MatchResult::group).distinct().toList())
                    .as(locale.toString()).isNotEmpty().contains("ledger_review", "ledger_review_correct")
                    .isSubsetOf(ToolContract.WRITE);
        }
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.PasskeyCodesTest.nineCodesWithTheirMessagesInBothLanguages()")
    @DisplayName("PSK-DOM-01: AdminCode has nine PASSKEY_ codes, PASSKEY_ALREADY_REGISTERED among them, and each has an English and a Korean message that differ")
    void nineCodesWithTheirMessagesInBothLanguages() throws IOException {
        List<AdminCode> passkeyCodes = Arrays.stream(AdminCode.values()).filter(code -> code.name().startsWith("PASSKEY_"))
                .toList();
        Properties english = bundle("/messages/ledger-errors.properties");
        Properties korean = bundle("/messages/ledger-errors_ko.properties");

        assertThat(passkeyCodes).extracting(AdminCode::name).containsExactlyInAnyOrder("PASSKEY_APPROVAL_REQUIRED",
                "PASSKEY_APPROVAL_INVALID", "PASSKEY_NONE_REGISTERED", "PASSKEY_CODE_INVALID", "PASSKEY_HOST_MISMATCH",
                "PASSKEY_HTTPS_REQUIRED", "PASSKEY_ASSERTION_INVALID", "PASSKEY_LAST_KEY", "PASSKEY_ALREADY_REGISTERED");
        for (AdminCode code : passkeyCodes) {
            String inEnglish = english.getProperty(code.messageKey());
            String inKorean = korean.getProperty(code.messageKey());
            assertThat(inEnglish).as("English message of %s", code).isNotBlank();
            assertThat(inKorean).as("Korean message of %s", code).isNotBlank().isNotEqualTo(inEnglish);
            assertThat(inKorean.chars().anyMatch(c -> c >= 0xAC00 && c <= 0xD7A3)).as("Korean letters in %s", code).isTrue();
        }
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.StorageUnsafeMessageTest.sfr005_messageNamesTheKindOfThePath()")
    @DisplayName("SFR-005: the English and the Korean message of ARTIFACT_STORAGE_UNSAFE name the kind of the path (a regular file or a folder) and the detail, and do not speak of safety")
    void sfr005_messageNamesTheKindOfThePath() {
        String en = MessageFormat.format(ResourceBundle.getBundle("messages/ledger-errors", Locale.ROOT)
                .getString("error.ARTIFACT_STORAGE_UNSAFE"), "a regular file is expected, not a directory");
        String ko = MessageFormat.format(ResourceBundle.getBundle("messages/ledger-errors", Locale.KOREAN)
                .getString("error.ARTIFACT_STORAGE_UNSAFE"), "a regular file is expected, not a directory");

        assertThat(en).contains("regular file", "folder", "owner-only", "a regular file is expected, not a directory").doesNotContain("safe");
        assertThat(ko).contains("일반 파일", "폴더", "소유자 전용", "a regular file is expected, not a directory").doesNotContain("안전");
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.StorageUnsafeMessageTest.sfr005_keyMissingMeansNoUsableKey()")
    @DisplayName("SFR-005 (design edition 11): the messages of ARTIFACT_KEY_MISSING name the key id and say that the key file is missing, empty or of the wrong length (256 bits) in English and Korean; ARTIFACT_STORAGE_IO_ERROR stays the disk failure")
    void sfr005_keyMissingMeansNoUsableKey() {
        String en = MessageFormat.format(ResourceBundle.getBundle("messages/ledger-errors", Locale.ROOT)
                .getString("error.ARTIFACT_KEY_MISSING"), "key-1");
        String ko = MessageFormat.format(ResourceBundle.getBundle("messages/ledger-errors", Locale.KOREAN)
                .getString("error.ARTIFACT_KEY_MISSING"), "key-1");

        assertThat(en).contains("key-1", "missing", "empty", "256 bits");
        assertThat(ko).contains("key-1", "없거나", "비었거나", "256비트");
        assertThat(ResourceBundle.getBundle("messages/ledger-errors", Locale.ROOT).getString("error.ARTIFACT_STORAGE_IO_ERROR"))
                .contains("read or written");
    }
}
