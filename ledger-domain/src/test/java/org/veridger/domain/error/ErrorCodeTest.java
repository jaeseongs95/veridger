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
import org.veridger.adapter.junit5.VeridgerKind;

/** DOM-026, SQB-001: every error code, its exception type and its details. */
@VeridgerKind("UNIT")
class ErrorCodeTest {

    private static final List<Class<? extends ErrorCode>> CODE_TYPES = List.of(TrustCode.class, ValidationCode.class,
            TransitionCode.class, ConflictCode.class, LookupCode.class, AdminCode.class, InfrastructureCode.class);

    static List<ErrorCode> allCodes() {
        List<ErrorCode> all = new ArrayList<>();
        for (Class<? extends ErrorCode> type : CODE_TYPES) {
            all.addAll(List.of(type.getEnumConstants()));
        }
        return all;
    }

    /** One code of each type: what an exception does with its details depends on its type, not on the code. */
    static List<ErrorCode> oneCodeOfEachType() {
        return CODE_TYPES.stream().<ErrorCode>map(type -> type.getEnumConstants()[0]).toList();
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
            case ValidationCode c -> new ValidationException(c, List.of(), List.of(), java.util.Map.of(), null);
            case TransitionCode c -> new TransitionException(c, List.of());
            case ConflictCode c -> new ConflictException(c, List.of());
            case LookupCode c -> new LookupException(c, List.of());
            case AdminCode c -> new AdminException(c, List.of());
            case InfrastructureCode c -> new InfrastructureException(c, List.of());
        };
    }

    @DisplayName("DOM-026: every code maps to one exception subtype of its category")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2093")
    void dom026_everyCodeMapsToOneExceptionSubtypeOfItsCategory() {
        List<ErrorCode> codes = allCodes();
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
        assertThat(InfrastructureCode.values()).extracting(InfrastructureCode::token).contains(
                "SCHEMA_FILE_NAME_INVALID", "SCHEMA_VERSION_DUPLICATE", "SCHEMA_VERSION_GAP",
                "SCHEMA_FILES_UNREADABLE", "SCHEMA_DATABASE_UNREACHABLE", "SCHEMA_HISTORY_MISSING",
                "SCHEMA_HISTORY_NOT_CREATED", "SCHEMA_APPLIED_FILE_MISSING", "SCHEMA_DIGEST_MISMATCH",
                "SCHEMA_RECORDED_FAILED", "SCHEMA_OUT_OF_ORDER", "SCHEMA_PENDING", "SCHEMA_MIGRATION_FAILED",
                "SCHEMA_ENCODING_NOT_UTF8", "SCHEMA_GRANT_FAILED", "SCHEMA_TABLE_NOT_GRANTED", "SCHEMA_NOT_USABLE",
                "SCHEMA_DATABASE_NOT_OWNED", "SCHEMA_UPGRADE_PATH", "SCHEMA_UPGRADE_UNFINISHED", "SCHEMA_ATTRIBUTE_NAME_TAKEN",
                "JVM_ZONE_NOT_UTC",
                "SESSION_ZONE_NOT_UTC", "SESSION_CLOCK_UNREADABLE", "DATABASE_PRODUCT_UNREADABLE",
                "DATABASE_PRODUCT_UNSUPPORTED", "DATABASE_PRODUCT_MISMATCH", "DATABASE_VERSION_TOO_OLD");
        assertThat(AdminCode.values()).extracting(AdminCode::token).contains("PASSKEY_APPROVAL_REQUIRED",
                "PASSKEY_APPROVAL_INVALID", "PASSKEY_NONE_REGISTERED", "PASSKEY_CODE_INVALID", "PASSKEY_HOST_MISMATCH",
                "PASSKEY_HTTPS_REQUIRED", "PASSKEY_ASSERTION_INVALID", "PASSKEY_LAST_KEY", "PASSKEY_ALREADY_REGISTERED");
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
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2097")
    @MethodSource("oneCodeOfEachType")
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
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2100")
    void dom026_withDetailsKeepsTheCauseOfEverySubtype() {
        Throwable cause = new IllegalStateException("the failure behind");
        java.util.Map<String, List<String>> extra = java.util.Map.of("op_index", List.of("1"));
        List<LedgerException> withCause = List.of(
                new TrustException(TrustCode.ATTESTATION_MALFORMED, List.of(), java.util.Map.of(), cause),
                new ValidationException(ValidationCode.VALIDATION_FAILED, List.of("p"), List.of(),
                        java.util.Map.of(), cause),
                new TransitionException(TransitionCode.TRANSITION_INVALID, List.of("a", "b"), cause),
                new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("x"), cause),
                new AdminException(AdminCode.UNAUTHORIZED, List.of(), cause),
                new InfrastructureException(InfrastructureCode.INTERNAL_ERROR, List.of(), cause));
        for (LedgerException original : withCause) {
            assertThat(original.getCause()).as(original.getClass().getSimpleName()).isSameAs(cause);
            LedgerException wrapped = original.withDetails(extra);
            assertThat(wrapped.getCause()).as(original.getClass().getSimpleName()).isSameAs(cause);
            assertThat(wrapped.withDetails(java.util.Map.of("op", List.of("save"))).getCause()).isSameAs(cause);
        }
        // a lookup failure never has a cause, and an admin failure need not have one: they stay without one
        for (LedgerException original : List.of(new AdminException(AdminCode.UNAUTHORIZED, List.of()),
                new LookupException(LookupCode.NOT_FOUND, List.of("a", "b")))) {
            assertThat(original.withDetails(extra).getCause()).isNull();
        }
    }

    @DisplayName("DOM-049 / SQB-001: the messages of the schema and of the database product show the arguments that the throwing code gives")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2096")
    void dom026_theSchemaAndProductMessagesShowTheirArguments() {
        ResourceBundle en = ResourceBundle.getBundle("messages/ledger-errors", Locale.ROOT);
        ResourceBundle ko = ResourceBundle.getBundle("messages/ledger-errors", Locale.of("ko"));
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
        // the arguments are filled in the order the throwing code gives them: configured product, then connected product
        assertThat(new MessageFormat(en.getString("error.DATABASE_PRODUCT_MISMATCH"))
                .format(new Object[] {"MYSQL", "POSTGRESQL"})).contains("MYSQL", "POSTGRESQL");
        assertThat(new MessageFormat(en.getString("error.DATABASE_PRODUCT_UNSUPPORTED"))
                .format(new Object[] {"Derby"})).contains("Derby");
        // no database was chosen for good: the refusal says what runs so far, not that only one product is supported
        assertThat(en.getString("error.DATABASE_PRODUCT_UNSUPPORTED")).contains("so far")
                .doesNotContain("supports only PostgreSQL");
        assertThat(ko.getString("error.DATABASE_PRODUCT_UNSUPPORTED")).contains("아직").doesNotContain("PostgreSQL만 지원");
        for (ResourceBundle bundle : List.of(en, ko)) {
            assertThat(new MessageFormat(bundle.getString("error.DATABASE_VERSION_TOO_OLD")).format(new Object[] {"17.9", "18"}))
                    .contains("17.9", "PostgreSQL 18", "pg_upgrade");
        }
    }
}
