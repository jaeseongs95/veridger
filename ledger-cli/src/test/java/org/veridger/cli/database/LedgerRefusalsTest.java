// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.database.LedgerRefusals.Context;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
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

/**
 * CLI-PRN-07: the one translation of a refusal of the ledger into the refusal of the CLI, for every kind of
 * {@code LedgerException}.
 */
@VeridgerKind("UNIT")
class LedgerRefusalsTest {

    private static final LedgerRefusals REFUSALS = new LedgerRefusals();

    private static FailureException translate(LedgerException refused, Context context) {
        FailureException failure = REFUSALS.translate(refused, context);
        assertThat(failure.getCause()).as("the refusal of the ledger is the cause").isSameAs(refused);
        return failure;
    }

    private static void assertRefusedAs(LedgerException refused, Context context, ErrorCode code, String... arguments) {
        FailureException failure = translate(refused, context);

        assertThat(failure.code()).as("%s in %s", refused.code(), context).isEqualTo(code);
        assertThat(failure.arguments()).as("%s in %s", refused.code(), context).containsExactly(arguments);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6263")
    @Test
    @DisplayName("CLI-PRN-07 generic: every kind of refusal is LEDGER_REFUSED with its code; a validation failure adds the first path and reason and never a value")
    void generic() {
        assertRefusedAs(new ConflictException(ConflictCode.VERSION_CONFLICT, List.of("defect", "D-1", "1", "2")),
                Context.GENERIC, ErrorCode.LEDGER_REFUSED, "VERSION_CONFLICT");
        assertRefusedAs(new LookupException(LookupCode.NOT_FOUND, List.of("project", "x")), Context.GENERIC,
                ErrorCode.LEDGER_REFUSED, "NOT_FOUND");
        assertRefusedAs(new TrustException(TrustCode.SESSION_NOT_GRANTED, List.of()), Context.GENERIC,
                ErrorCode.LEDGER_REFUSED, "SESSION_NOT_GRANTED");
        assertRefusedAs(new TransitionException(TransitionCode.TRANSITION_INVALID, List.of()), Context.GENERIC,
                ErrorCode.LEDGER_REFUSED, "TRANSITION_INVALID");
        assertRefusedAs(new AdminException(AdminCode.UNAUTHORIZED, List.of()), Context.GENERIC, ErrorCode.LEDGER_REFUSED,
                "UNAUTHORIZED");
        assertRefusedAs(new InfrastructureException(InfrastructureCode.INTERNAL_ERROR, List.of()), Context.GENERIC,
                ErrorCode.LEDGER_REFUSED, "INTERNAL_ERROR");
        assertRefusedAs(ValidationException.invalid("title", ValidationReason.REQUIRED), Context.GENERIC,
                ErrorCode.LEDGER_REFUSED, "VALIDATION_FAILED: title REQUIRED");
        assertRefusedAs(new ValidationException(ValidationCode.CODE_REQUIRED, List.of(), List.of(), Map.of()),
                Context.GENERIC, ErrorCode.LEDGER_REFUSED, "CODE_REQUIRED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6264")
    @Test
    @DisplayName("CLI-PRN-07 an infrastructure failure (an integrity violation included) is LEDGER_REFUSED with its code in every context")
    void infrastructure() {
        for (Context context : Context.values()) {
            assertRefusedAs(new InfrastructureException(InfrastructureCode.INTEGRITY_VIOLATION, List.of("receipt")), context,
                    ErrorCode.LEDGER_REFUSED, "INTEGRITY_VIOLATION");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6265")
    @Test
    @DisplayName("VRF-051 & every conflict code is named by the translation; ID_COUNTER_CHANGED and CONCURRENT_MODIFICATION are LEDGER_REFUSED with their code")
    void everyConflictCodeIsTranslated() {
        for (Context context : Context.values()) {
            assertRefusedAs(new ConflictException(ConflictCode.ID_COUNTER_CHANGED, List.of("E2E")), context,
                    ErrorCode.LEDGER_REFUSED, "ID_COUNTER_CHANGED");
            assertRefusedAs(new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("spec", "SP-1")),
                    context, ErrorCode.LEDGER_REFUSED, "CONCURRENT_MODIFICATION");
            for (ConflictCode code : ConflictCode.values()) {
                if (context == Context.HOST_KEY_REGISTER && code == ConflictCode.DUPLICATE_KEY) {
                    continue;
                }
                assertRefusedAs(new ConflictException(code, List.of("a", "b", "c", "d")), context,
                        ErrorCode.LEDGER_REFUSED, code.token());
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6266")
    @Test
    @DisplayName("CLI-HK-13 host-key-register: DUPLICATE_KEY is HOST_KEY_IN_USE and a validation failure of the label is INVALID_HOST_LABEL, without an argument (no value the owner typed is echoed); every other refusal is LEDGER_REFUSED")
    void hostKeyRegister() {
        assertRefusedAs(new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("host key label work-pc")),
                Context.HOST_KEY_REGISTER, ErrorCode.HOST_KEY_IN_USE);
        assertRefusedAs(ValidationException.invalid("label", ValidationReason.MUST_MATCH, "[A-Z]"),
                Context.HOST_KEY_REGISTER, ErrorCode.INVALID_HOST_LABEL);
        assertRefusedAs(ValidationException.invalid("public_key", ValidationReason.REQUIRED),
                Context.HOST_KEY_REGISTER, ErrorCode.LEDGER_REFUSED, "VALIDATION_FAILED: public_key REQUIRED");
        assertRefusedAs(new LookupException(LookupCode.NOT_FOUND, List.of("host key", "x")), Context.HOST_KEY_REGISTER,
                ErrorCode.LEDGER_REFUSED, "NOT_FOUND");
        // the same refusals in the other contexts are not translated for the registration
        assertRefusedAs(new ConflictException(ConflictCode.DUPLICATE_KEY, List.of("x")), Context.GENERIC,
                ErrorCode.LEDGER_REFUSED, "DUPLICATE_KEY");
        assertRefusedAs(ValidationException.invalid("label", ValidationReason.MUST_MATCH, "[A-Z]"), Context.HOST_KEY_REVOKE,
                ErrorCode.LEDGER_REFUSED, "VALIDATION_FAILED: label MUST_MATCH");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6267")
    @Test
    @DisplayName("CLI-PSK-01 passkey-code: PASSKEY_ALREADY_REGISTERED is the CLI refusal of the same name, without an argument; every other refusal, and the same refusal in another context, is LEDGER_REFUSED")
    void passkeyCode() {
        assertRefusedAs(new AdminException(AdminCode.PASSKEY_ALREADY_REGISTERED, List.of()), Context.PASSKEY_CODE,
                ErrorCode.PASSKEY_ALREADY_REGISTERED);
        assertRefusedAs(new AdminException(AdminCode.PASSKEY_LAST_KEY, List.of()), Context.PASSKEY_CODE,
                ErrorCode.LEDGER_REFUSED, "PASSKEY_LAST_KEY");
        assertRefusedAs(new AdminException(AdminCode.PASSKEY_ALREADY_REGISTERED, List.of()), Context.GENERIC,
                ErrorCode.LEDGER_REFUSED, "PASSKEY_ALREADY_REGISTERED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6268")
    @Test
    @DisplayName("CLI-HK-13 host-key-revoke: NOT_FOUND is NO_LIVE_HOST_KEY without an argument; every other refusal is LEDGER_REFUSED")
    void hostKeyRevoke() {
        assertRefusedAs(new LookupException(LookupCode.NOT_FOUND, List.of("host key", "x")), Context.HOST_KEY_REVOKE,
                ErrorCode.NO_LIVE_HOST_KEY);
        assertRefusedAs(new LookupException(LookupCode.ARTIFACT_NOT_FOUND, List.of("x")), Context.HOST_KEY_REVOKE,
                ErrorCode.LEDGER_REFUSED, "ARTIFACT_NOT_FOUND");
        assertRefusedAs(new LookupException(LookupCode.NOT_FOUND, List.of("project", "x")), Context.GENERIC,
                ErrorCode.LEDGER_REFUSED, "NOT_FOUND");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6269")
    @Test
    @DisplayName("OAW-17 oauth-client-revoke and oauth-grant-revoke: NOT_FOUND is NO_LIVE_OAUTH_CLIENT and NO_LIVE_OAUTH_GRANT "
            + "without an argument; every other refusal is LEDGER_REFUSED")
    void oauthRevoke() {
        assertRefusedAs(new LookupException(LookupCode.NOT_FOUND, List.of("oauth_client", "x")), Context.OAUTH_CLIENT_REVOKE,
                ErrorCode.NO_LIVE_OAUTH_CLIENT);
        assertRefusedAs(new LookupException(LookupCode.NOT_FOUND, List.of("oauth_token_family", "x")),
                Context.OAUTH_GRANT_REVOKE, ErrorCode.NO_LIVE_OAUTH_GRANT);
        assertRefusedAs(new LookupException(LookupCode.ARTIFACT_NOT_FOUND, List.of("x")), Context.OAUTH_GRANT_REVOKE,
                ErrorCode.LEDGER_REFUSED, "ARTIFACT_NOT_FOUND");
        assertRefusedAs(new LookupException(LookupCode.NOT_FOUND, List.of("x")), Context.HOST_KEY_REGISTER,
                ErrorCode.LEDGER_REFUSED, "NOT_FOUND");
        assertRefusedAs(new LookupException(LookupCode.NOT_FOUND, List.of("x")), Context.PASSKEY_CODE,
                ErrorCode.LEDGER_REFUSED, "NOT_FOUND");
        assertRefusedAs(ValidationException.invalid("client_id", ValidationReason.REQUIRED), Context.OAUTH_CLIENT_REVOKE,
                ErrorCode.LEDGER_REFUSED, "VALIDATION_FAILED: client_id REQUIRED");
    }
}
