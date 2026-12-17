// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.ErrorCategory;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.BatchOpKind;
import org.veridger.domain.value.Tokens;

/** DOM-025 .. DOM-027: batch operations, the exception hierarchy and the message bundles. */
class BatchAndErrorsTest {

    @DisplayName("DOM-025: batch operation kinds carry the old key sets")
    @Test
    void dom025_batchOperationKindsCarryTheOldKeySets() {
        assertThat(Tokens.allowed(BatchOpKind.values())).containsExactly("save", "transition", "record_deliverable",
                "record_case", "link", "correct", "milestone", "record_verification", "test_scope", "test_waiver",
                "test_case_save");
        assertThat(BatchOpKind.TEST_CASE_SAVE.requiredKeys()).containsExactlyInAnyOrder("project_id", "reason");
        assertThat(BatchOpKind.TEST_CASE_SAVE.allowedKeys()).contains("id", "expected_version", "kind", "title",
                "purpose", "preconditions", "steps", "expected_result", "priority", "test_ref", "framework",
                "source_path", "tags", "state", "milestone_ids", "milestones", "op");
        // The verification record op of a batch takes the arguments of ledger_record_verification, and both completion
        // operations take the waiver reason of a completion without a passing record
        assertThat(BatchOpKind.RECORD_VERIFICATION.requiredKeys()).containsExactlyInAnyOrder("project_id", "targets",
                "method_summary", "items", "result", "reason");
        assertThat(BatchOpKind.RECORD_VERIFICATION.allowedKeys()).containsExactlyInAnyOrder("project_id", "targets",
                "method_summary", "items", "result", "reason", "performed_at", "environment", "attachment_ids", "op");
        assertThat(List.of(BatchOpKind.TRANSITION, BatchOpKind.RECORD_DELIVERABLE)).allSatisfy(kind -> {
            assertThat(kind.allowedKeys()).contains("verification_waived_reason");
            assertThat(kind.requiredKeys()).doesNotContain("verification_waived_reason");
        });
        assertThat(BatchOpKind.SAVE.requiredKeys()).containsExactlyInAnyOrder("entity", "fields", "reason");
        assertThat(BatchOpKind.SAVE.allowedKeys()).containsExactlyInAnyOrder("entity", "fields", "reason", "id",
                "expected_version", "milestone", "milestone_id", "op");
        // a milestone operation names its milestone by milestone_id or by name, so neither is required; it moves one with
        // exactly one of the move keys
        assertThat(BatchOpKind.MILESTONE.requiredKeys()).containsExactlyInAnyOrder("project_id", "reason");
        assertThat(BatchOpKind.MILESTONE.allowedKeys()).contains("name", "milestone_id", "move_before_id",
                "move_after_id", "move_to").doesNotContain("original_name");
        // OPK-005: an operation of a batch carries no key of its own; its key is derived from the batch key
        for (BatchOpKind kind : BatchOpKind.values()) {
            assertThat(kind.allowedKeys()).doesNotContain("request_id", "operationKey", "operation_key");
        }
        assertThat(BatchOpKind.TRANSITION.requiredKeys()).containsExactlyInAnyOrder("entity", "id",
                "expected_version", "to", "reason");
        assertThat(BatchOpKind.RECORD_DELIVERABLE.allowedKeys()).contains("location", "check_ref", "check_result",
                "checked_at", "mark_done");
        assertThat(BatchOpKind.RECORD_CASE.requiredKeys()).containsExactlyInAnyOrder("issue_id", "observation",
                "reason");
        assertThat(BatchOpKind.LINK.allowedKeys()).contains("remove");
        assertThat(BatchOpKind.CORRECT.allowedKeys()).containsExactlyInAnyOrder("history_id", "reason", "op",
                "attachment_id");
        // ATA-012: the four operations that write a history row of their own entity take an optional attachment_id
        assertThat(List.of(BatchOpKind.TRANSITION, BatchOpKind.RECORD_DELIVERABLE, BatchOpKind.RECORD_CASE,
                BatchOpKind.CORRECT)).allSatisfy(kind -> {
                    assertThat(kind.allowedKeys()).contains("attachment_id");
                    assertThat(kind.requiredKeys()).doesNotContain("attachment_id");
                });
        assertThat(BatchOpKind.SAVE.allowedKeys()).doesNotContain("attachment_id");
        assertThat(BatchOpKind.LINK.allowedKeys()).doesNotContain("attachment_id");
        // review is not a batch operation; nothing and null are not either
        Expect.invalid(() -> Tokens.parse("op", "review", BatchOpKind.values()));
        Expect.invalid(() -> Tokens.parse("op", null, BatchOpKind.values()));
    }

    @DisplayName("DOM-025: a batch holds at most two hundred operations")
    @Test
    void dom025_aBatchHoldsAtMostTwoHundredOperations() {
        assertThat(BatchOpKind.MAX_OPS_PER_BATCH).isEqualTo(200);
    }

    static List<ErrorCode> allCodes() {
        List<ErrorCode> all = new ArrayList<>();
        for (Class<? extends ErrorCode> type : List.of(TrustCode.class, ValidationCode.class, TransitionCode.class,
                ConflictCode.class, LookupCode.class, AdminCode.class, InfrastructureCode.class)) {
            all.addAll(List.of(type.getEnumConstants()));
        }
        return all;
    }

    /** Compile-time exhaustive: adding a subtype of LedgerException without a case here does not compile. */
    private static ErrorCategory categoryOf(LedgerException e) {
        return switch (e) {
            case TrustException t -> ErrorCategory.TRUST;
            case ValidationException v -> ErrorCategory.VALIDATION;
            case TransitionException t -> ErrorCategory.TRANSITION;
            case ConflictException c -> ErrorCategory.CONFLICT;
            case LookupException l -> ErrorCategory.LOOKUP;
            case AdminException a -> ErrorCategory.ADMIN;
            case InfrastructureException i -> ErrorCategory.INFRASTRUCTURE;
        };
    }

    private static LedgerException exceptionFor(ErrorCode code) {
        return switch (code) {
            case TrustCode c -> new TrustException(c, List.of());
            case ValidationCode c -> new ValidationException(c, List.of(), List.of(), java.util.Map.of());
            case TransitionCode c -> new TransitionException(c, List.of());
            case ConflictCode c -> new ConflictException(c, List.of());
            case LookupCode c -> new LookupException(c, List.of());
            case AdminCode c -> new AdminException(c, List.of());
            case InfrastructureCode c -> new InfrastructureException(c, List.of());
        };
    }

    @DisplayName("DOM-026: every code maps to one exception subtype of its category")
    @Test
    void dom026_everyCodeMapsToOneExceptionSubtypeOfItsCategory() {
        List<ErrorCode> codes = allCodes();
        // 62, the 8 passkey codes (PSK-DOM-01) and the 15 codes of the attachments (ATA-001 ..; common table 3.2):
        // ARTIFACT_UNSUPPORTED_PURPOSE (validation), ARTIFACT_NOT_FOUND (lookup), nine conflicts (with ARTIFACT_STORAGE_FULL),
        // four infrastructure codes and the code of the encoding of the database (RUN-017), and no code for the long text type
        // of the schema files (the dialect of SqlBuilder decides, RUN-003 retired) and none for an interrupted wait for another
        // runner (the database waits, RUN-012), and the three codes of the unit verifyrules (VERIFIED_DEFECT, ID_NUMBER_AHEAD, ID_COUNTER_CHANGED)
        // PCS-041: ATTESTATION_VERSION_UNSUPPORTED is gone (no release had the version 1 token), so 87
        // PCS-014: MANAGEMENT_PORT_SEPARATE (the start is refused with a port of the actuator of its own) is one more: 88
        // CONCURRENT_MODIFICATION (concurrent entity move/pin contention): 89
        // PASSKEY_ALREADY_REGISTERED (one live passkey at most): 90
        // ARTIFACT_MCP_CHUNK_DISABLED (artifact_chunk is off unless the owner allows it): 91
        // 13.0.0: MILESTONE_NOT_ACTIVE (closed/archived milestone rejects new/linked items) is one more: 92
        // 13.1.0: MILESTONE_NOT_READY (unforced close/archive of empty or blocked milestones) is one more: 93
        // SCHEMA_DATA_CONFLICT (a schema file whose data checks find rows it would drop or orphan is not applied) is one more: 94
        // the OAuth signing keys have their own three codes (no usable key, an unusable key directory, a disk failure): 97
        // the start check names a table that an upgrade made again and the account cannot read (SCHEMA_TABLE_NOT_GRANTED): 98
        // 15.0.0: ADR_DECIDED (the text of a decided decision record never changes) and ADR_NOT_ACCEPTED (only an accepted
        // record supersedes or is superseded) are two more: 100
        // VERIFICATION_REQUIRED (a completion without a passing verification record): 101
        // 15.0.0: SCHEMA_NOT_USABLE (the start check finds the configured schema refused to the account) is one more: 102
        // 15.0.0: CLIENT_VERSION_UNSUPPORTED (a client hook of another major version than the server) is one more: 103
        // 15.0.0: SCHEMA_UPGRADE_PATH (migrate refuses a database below the last release of the previous major) is one more: 104
        // 15.1.0: CI credentials (CI_CREDENTIAL_INVALID, CI_SCOPE_FORBIDDEN, CI_OIDC_REJECTED, CI_OIDC_RATE_LIMITED) and
        // OAuth admin hardening (OAUTH_CONSENT_CHANGED, OAUTH_KEY_ROTATE_LIMIT) are six more: 112
        // 15.4.0: RULES_NOT_ACKNOWLEDGED, RULES_UNCHECKED, NO_CHANGE, RULES_REV_MISMATCH, RULES_LIMIT, REAUTH_REQUIRED, REAUTH_INVALID are seven more: 119
        // 16.1.0: GRANT_PRESET_LIMIT is one more: 120
        assertThat(codes).hasSize(120);
        assertThat(codes.stream().map(ErrorCode::token)).doesNotHaveDuplicates();
        assertThat(codes.stream().map(ErrorCode::token)).contains("AUTHOR_ID_FORMAT", "SESSION_NOT_GRANTED",
                "HOST_ATTESTATION_REQUIRED", "VERSION_CONFLICT", "SAME_SESSION", "MERGED_ISSUE", "VERIFIED_ENTITY",
                "ID_NUMBER_AHEAD", "CODE_REQUIRED",
                "CODE_INVALID", "ATTESTATION_UNSIGNED", "CLIENT_VERSION_UNSUPPORTED", "ATTESTATION_MALFORMED",
                "ATTESTATION_SIGNATURE_INVALID", "ATTESTATION_BINDING_MISMATCH",
                "ATTESTATION_TIME_WINDOW", "KEY_REPLACEMENT_NOT_CONFIRMED", "SESSION_KEY_REQUIRED", "ARTIFACT_UNSUPPORTED_PURPOSE", "ARTIFACT_CHUNK_CONFLICT",
                "ARTIFACT_BUSY", "ARTIFACT_INCOMPLETE", "ARTIFACT_OPERATION_CONFLICT", "ARTIFACT_LIMIT",
                "ARTIFACT_HASH_MISMATCH", "CHUNK_HASH_MISMATCH", "ARTIFACT_EXPIRED", "ARTIFACT_STORAGE_FULL", "ARTIFACT_NOT_FOUND",
                "ARTIFACT_CORRUPTED", "ARTIFACT_STORAGE_UNSAFE", "ARTIFACT_KEY_MISSING", "ARTIFACT_STORAGE_IO_ERROR",
                "ARTIFACT_MCP_CHUNK_DISABLED", "OAUTH_SIGNING_KEY_UNUSABLE", "OAUTH_KEY_STORAGE_UNSAFE",
                "OAUTH_KEY_STORAGE_IO_ERROR");
        for (ErrorCode code : codes) {
            LedgerException e = exceptionFor(code);
            assertThat(e.code()).isEqualTo(code);
            assertThat(categoryOf(e)).as(code.token()).isEqualTo(code.category());
            assertThat(e.category()).isEqualTo(code.category());
        }
        assertThat(ErrorCode.class.getPermittedSubclasses()).hasSize(7);
        assertThat(LedgerException.class.getPermittedSubclasses()).hasSize(7);
    }

    @DisplayName("DOM-027: bundles have the same keys and cover every code")
    @Test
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
            assertThat(english.format(new Object[] {"a", "b", "c"})).as(reason.messageKey()).doesNotContain("{");
        }
        assertThat(Set.copyOf(en.keySet())).as("no unused key").isEqualTo(expected);
        assertThat(new MessageFormat(en.getString("reason.MUST_BE_AT_MOST_CHARS")).format(new Object[] {"200"}))
                .isEqualTo("must be at most 200 characters");
        assertThat(new MessageFormat(ko.getString("reason.REQUIRED")).format(new Object[0])).contains("필수");
    }

    @Test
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
    void dom027_aValidationFailureCarriesThePathAndTheReasonSeparately() {
        ValidationException e = ValidationException.invalid("ops", ValidationReason.MUST_HOLD_ITEMS, "1", "100");
        assertThat(e.code()).isEqualTo(ValidationCode.VALIDATION_FAILED);
        assertThat(e.args()).containsExactly("ops");
        assertThat(e.issues()).hasSize(1);
        assertThat(e.issues().get(0).reason()).isEqualTo(ValidationReason.MUST_HOLD_ITEMS);
        assertThat(e.issues().get(0).reasonArgs()).containsExactly("1", "100");
        assertThat(e.issues().get(0).allowed()).isEmpty();
        ValidationException closed = ValidationException.invalid("kind", ValidationReason.UNKNOWN_VALUE,
                List.of("a", "b"), "x");
        assertThat(closed.issues().get(0).allowed()).containsExactly("a", "b");
        assertThat(closed.issues().get(0).reasonArgs()).containsExactly("x");
    }

    @ParameterizedTest
    @MethodSource("allCodes")
    void dom026_withDetailsKeepsTypeCodeAndArguments(ErrorCode code) {
        LedgerException original = exceptionFor(code);
        LedgerException wrapped = original.withDetails(java.util.Map.of("op_index", List.of("2")));
        assertThat(wrapped).isNotSameAs(original).hasSameClassAs(original);
        assertThat(wrapped.code()).isEqualTo(code);
        assertThat(wrapped.args()).isEqualTo(original.args());
        assertThat(wrapped.details()).containsEntry("op_index", List.of("2"));
        assertThat(original.details()).doesNotContainKey("op_index");
    }

    @DisplayName("DOM-048: with details keeps the cause of every subtype")
    @Test
    void dom026_withDetailsKeepsTheCauseOfEverySubtype() {
        Throwable cause = new IllegalStateException("the failure behind");
        java.util.Map<String, List<String>> extra = java.util.Map.of("op_index", List.of("1"));
        List<LedgerException> withCause = List.of(
                new TrustException(TrustCode.ATTESTATION_MALFORMED, List.of(), java.util.Map.of(), cause),
                new ValidationException(ValidationCode.VALIDATION_FAILED, List.of("p"), List.of(),
                        java.util.Map.of(), cause),
                new TransitionException(TransitionCode.TRANSITION_INVALID, List.of("a", "b"), cause),
                new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("x"), cause),
                new InfrastructureException(InfrastructureCode.INTERNAL_ERROR, List.of(), cause));
        for (LedgerException original : withCause) {
            assertThat(original.getCause()).as(original.getClass().getSimpleName()).isSameAs(cause);
            LedgerException wrapped = original.withDetails(extra);
            assertThat(wrapped.getCause()).as(original.getClass().getSimpleName()).isSameAs(cause);
            assertThat(wrapped.withDetails(java.util.Map.of("op", List.of("save"))).getCause()).isSameAs(cause);
        }
        // the admin and lookup failures are made without a cause, and stay without one
        for (LedgerException original : List.of(new AdminException(AdminCode.UNAUTHORIZED, List.of()),
                new LookupException(LookupCode.NOT_FOUND, List.of("a", "b")))) {
            assertThat(original.withDetails(extra).getCause()).isNull();
        }
    }

    @DisplayName("DOM-049: the 21 schema codes are infrastructure codes with an English and a Korean message that take the arguments in the same positions")
    @Test
    void dom026_theSchemaFailuresAreInfrastructureCodesWithAMessageEach() {
        List<String> schema = List.of("SCHEMA_FILE_NAME_INVALID", "SCHEMA_VERSION_DUPLICATE", "SCHEMA_VERSION_GAP",
                "SCHEMA_FILES_UNREADABLE", "SCHEMA_DATABASE_UNREACHABLE", "SCHEMA_HISTORY_MISSING",
                "SCHEMA_HISTORY_NOT_CREATED", "SCHEMA_APPLIED_FILE_MISSING", "SCHEMA_DIGEST_MISMATCH",
                "SCHEMA_RECORDED_FAILED", "SCHEMA_OUT_OF_ORDER", "SCHEMA_PENDING", "SCHEMA_MIGRATION_FAILED",
                "SCHEMA_ENCODING_NOT_UTF8", "SCHEMA_GRANT_FAILED", "SCHEMA_TABLE_NOT_GRANTED", "SCHEMA_NOT_USABLE",
                "SCHEMA_UPGRADE_PATH", "JVM_ZONE_NOT_UTC",
                "SESSION_ZONE_NOT_UTC", "SESSION_CLOCK_UNREADABLE");
        ResourceBundle en = ResourceBundle.getBundle("messages/ledger-errors", Locale.ROOT);
        ResourceBundle ko = ResourceBundle.getBundle("messages/ledger-errors", Locale.of("ko"));
        assertThat(schema).hasSize(21);
        Object[] marked = {"<0>", "<1>", "<2>", "<3>"};
        for (String token : schema) {
            InfrastructureCode code = InfrastructureCode.valueOf(token);
            assertThat(code.category()).isEqualTo(ErrorCategory.INFRASTRUCTURE);
            assertThat(code.token()).isEqualTo(token);
            assertThat(en.getString(code.messageKey())).as(token).isNotBlank();
            assertThat(ko.getString(code.messageKey())).as(token + " in Korean").isNotBlank().containsPattern("[가-힣]");
            // the same arguments stand in the English and in the Korean message: each argument keeps its meaning
            String english = new MessageFormat(en.getString(code.messageKey())).format(marked);
            String korean = new MessageFormat(ko.getString(code.messageKey())).format(marked);
            for (String argument : List.of("<0>", "<1>", "<2>", "<3>")) {
                assertThat(korean.contains(argument)).as("%s uses %s in Korean as in English", token, argument)
                        .isEqualTo(english.contains(argument));
            }
        }
        assertThat(new MessageFormat(ko.getString("error.SCHEMA_DIGEST_MISMATCH"))
                .format(new Object[] {"3", "V3__x.sql", "aaa", "bbb"})).contains("V3", "V3__x.sql", "aaa", "bbb");
        assertThat(new MessageFormat(ko.getString("error.SCHEMA_VERSION_GAP")).format(new Object[] {"2", "4"}))
                .contains("2", "V4");
        // the arguments of the patterns are filled in the order the throwing code gives them
        assertThat(new MessageFormat(en.getString("error.SCHEMA_DIGEST_MISMATCH"))
                .format(new Object[] {"3", "V3__x.sql", "aaa", "bbb"}))
                .contains("V3", "V3__x.sql", "aaa", "bbb");
        assertThat(new MessageFormat(en.getString("error.SCHEMA_VERSION_GAP")).format(new Object[] {"2", "4"}))
                .contains("2", "V4");
    }

    /** SQB-001: the three failures about the database product are INFRASTRUCTURE codes with a message in both bundles. */
    @DisplayName("SQB-001: the database product failures are infrastructure codes with a message each")
    @Test
    void sqb001_theDatabaseProductFailuresAreInfrastructureCodesWithAMessageEach() {
        ResourceBundle en = ResourceBundle.getBundle("messages/ledger-errors", Locale.ROOT);
        ResourceBundle ko = ResourceBundle.getBundle("messages/ledger-errors", Locale.KOREAN);
        for (String token : List.of("DATABASE_PRODUCT_UNREADABLE", "DATABASE_PRODUCT_UNSUPPORTED",
                "DATABASE_PRODUCT_MISMATCH")) {
            InfrastructureCode code = InfrastructureCode.valueOf(token);
            assertThat(code.category()).isEqualTo(ErrorCategory.INFRASTRUCTURE);
            assertThat(code.token()).isEqualTo(token);
            assertThat(en.getString(code.messageKey())).as(token).isNotBlank();
            assertThat(ko.getString(code.messageKey())).as(token).isNotBlank();
        }
        // the arguments are filled in the order the throwing code gives them: configured product, then connected product
        assertThat(new MessageFormat(en.getString("error.DATABASE_PRODUCT_MISMATCH"))
                .format(new Object[] {"MYSQL", "POSTGRESQL"})).contains("MYSQL", "POSTGRESQL");
        assertThat(new MessageFormat(en.getString("error.DATABASE_PRODUCT_UNSUPPORTED"))
                .format(new Object[] {"Derby"})).contains("Derby");
    }
}
