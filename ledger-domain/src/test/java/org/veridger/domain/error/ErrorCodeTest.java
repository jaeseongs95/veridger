// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.ResourceBundle;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;

/** DOM-026, SQB-001: every error code, its exception type and its details. */
class ErrorCodeTest {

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
            case TrustException _ -> ErrorCategory.TRUST;
            case ValidationException _ -> ErrorCategory.VALIDATION;
            case TransitionException _ -> ErrorCategory.TRANSITION;
            case ConflictException _ -> ErrorCategory.CONFLICT;
            case LookupException _ -> ErrorCategory.LOOKUP;
            case AdminException _ -> ErrorCategory.ADMIN;
            case InfrastructureException _ -> ErrorCategory.INFRASTRUCTURE;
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
    @VeridgerCase(testRef = "org.veridger.domain.BatchAndErrorsTest.dom026_everyCodeMapsToOneExceptionSubtypeOfItsCategory()")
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
        // 16.1.0: GRANT_PRESET_LIMIT is one more: 120; DATABASE_COLLATION_INSENSITIVE is one more: 121
        // 18.0.0: REAUTH_INVALID is gone (a refused re-authentication answers UNAUTHORIZED, a missing one REAUTH_REQUIRED): 120
        // 18.0.0: SCHEMA_DATABASE_NOT_OWNED (migrate cannot make the schema of the ledger the default of a database it does not own): 121
        // 18.0.0: SCHEMA_UPGRADE_UNFINISHED (the migrate of the last release of the previous major stopped part way): 122
        // 18.0.0: DATABASE_VERSION_TOO_OLD (the PostgreSQL server is older than the ledger supports) is one more: 123
        assertThat(codes).hasSize(123);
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

    @ParameterizedTest
    @VeridgerCase(testRef = "org.veridger.domain.BatchAndErrorsTest.dom026_withDetailsKeepsTypeCodeAndArguments(ErrorCode)")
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
    @VeridgerCase(testRef = "org.veridger.domain.BatchAndErrorsTest.dom026_withDetailsKeepsTheCauseOfEverySubtype()")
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

    @DisplayName("DOM-049: the 23 schema codes are infrastructure codes with an English and a Korean message that take the arguments in the same positions")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.BatchAndErrorsTest.dom026_theSchemaFailuresAreInfrastructureCodesWithAMessageEach()")
    void dom026_theSchemaFailuresAreInfrastructureCodesWithAMessageEach() {
        List<String> schema = List.of("SCHEMA_FILE_NAME_INVALID", "SCHEMA_VERSION_DUPLICATE", "SCHEMA_VERSION_GAP",
                "SCHEMA_FILES_UNREADABLE", "SCHEMA_DATABASE_UNREACHABLE", "SCHEMA_HISTORY_MISSING",
                "SCHEMA_HISTORY_NOT_CREATED", "SCHEMA_APPLIED_FILE_MISSING", "SCHEMA_DIGEST_MISMATCH",
                "SCHEMA_RECORDED_FAILED", "SCHEMA_OUT_OF_ORDER", "SCHEMA_PENDING", "SCHEMA_MIGRATION_FAILED",
                "SCHEMA_ENCODING_NOT_UTF8", "SCHEMA_GRANT_FAILED", "SCHEMA_TABLE_NOT_GRANTED", "SCHEMA_NOT_USABLE",
                "SCHEMA_DATABASE_NOT_OWNED", "SCHEMA_UPGRADE_PATH", "SCHEMA_UPGRADE_UNFINISHED", "JVM_ZONE_NOT_UTC",
                "SESSION_ZONE_NOT_UTC", "SESSION_CLOCK_UNREADABLE");
        ResourceBundle en = ResourceBundle.getBundle("messages/ledger-errors", Locale.ROOT);
        ResourceBundle ko = ResourceBundle.getBundle("messages/ledger-errors", Locale.of("ko"));
        assertThat(schema).hasSize(23);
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

    /** SQB-001: the failures about the database product and its version are INFRASTRUCTURE codes with a message in both bundles. */
    @DisplayName("SQB-001: the database product failures are infrastructure codes with a message each")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.BatchAndErrorsTest.sqb001_theDatabaseProductFailuresAreInfrastructureCodesWithAMessageEach()")
    void sqb001_theDatabaseProductFailuresAreInfrastructureCodesWithAMessageEach() {
        ResourceBundle en = ResourceBundle.getBundle("messages/ledger-errors", Locale.ROOT);
        ResourceBundle ko = ResourceBundle.getBundle("messages/ledger-errors", Locale.KOREAN);
        for (String token : List.of("DATABASE_PRODUCT_UNREADABLE", "DATABASE_PRODUCT_UNSUPPORTED",
                "DATABASE_PRODUCT_MISMATCH", "DATABASE_VERSION_TOO_OLD")) {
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
        for (ResourceBundle bundle : List.of(en, ko)) {
            assertThat(new MessageFormat(bundle.getString("error.DATABASE_VERSION_TOO_OLD")).format(new Object[] {"17.9", "18"}))
                    .contains("17.9", "PostgreSQL 18", "pg_upgrade");
        }
    }
}
