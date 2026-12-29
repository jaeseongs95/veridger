// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.util.unit.DataSize;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.SignInMethod;
import org.veridger.admin.passkey.PasskeyRelyingParty;
import org.veridger.admin.web.AdminProblems;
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
import org.springframework.http.HttpStatus;
import org.springframework.util.SimpleIdGenerator;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * Unit tests for {@link Labels}, {@link PasskeyRelyingParty} (the WebAuthn relying-party and origin rules), the grant forms
 * and {@link AdminProblems}.
 */
@VeridgerKind("UNIT")
class LabelsAndPasskeyUnitTest {

    @AfterEach
    void cleanContext() {
        LocaleContextHolder.resetLocaleContext();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0299")
    @Test
    @DisplayName("ADM-LBL-01 Labels names the kinds of the attention list, the kinds of records and their states, and shows a "
            + "value without a name as it is")
    void labelsNamesKindsAndStates() {
        Labels labels = new Labels(englishMessages());
        LocaleContextHolder.setLocale(Locale.ENGLISH);

        assertThat(labels.attention("OPEN_NO_OWNER")).isEqualTo("No Owner");
        assertThat(labels.attention("UNKNOWN")).isEqualTo("UNKNOWN");

        assertThat(labels.entity(null)).isEmpty();
        assertThat(labels.entity("issue")).isEqualTo("Issue");
        assertThat(labels.entity("unknown")).isEqualTo("unknown");

        assertThat(labels.historyState("issue", "")).isEmpty();
        assertThat(labels.historyState("unknown", "OPEN")).isEqualTo("OPEN");
        assertThat(labels.historyState("issue", "OPEN")).isEqualTo("Open");
        assertThat(labels.historyState("issue", "UNKNOWN")).isEqualTo("UNKNOWN");
        assertThat(labels.historyState("spec", "DRAFT")).isEqualTo("Draft");
        assertThat(labels.historyState("task", "PLANNED")).isEqualTo("Planned");
        assertThat(labels.historyState("criterion", "NOT_MET")).isEqualTo("Not Met");
        assertThat(labels.historyState("deliverable", "ANY")).isEqualTo("ANY");
        assertThat(labels.historyState("adr", "ACCEPTED")).isEqualTo("Accepted");
        assertThat(labels.historyState("test_plan", "ACTIVE")).isEqualTo("Active Plan");
        assertThat(labels.historyState("test_run", "PUBLISHED")).isEqualTo("Published Run");
        assertThat(labels.historyState("test_case", "ACTIVE")).isEqualTo("Active Case");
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
        messages.addMessage("attention.OPEN_NO_OWNER", Locale.ENGLISH, "No Owner");
        messages.addMessage("issue.status.OPEN", Locale.ENGLISH, "Open");
        messages.addMessage("spec.status.DRAFT", Locale.ENGLISH, "Draft");
        messages.addMessage("task.state.PLANNED", Locale.ENGLISH, "Planned");
        messages.addMessage("criterion.state.NOT_MET", Locale.ENGLISH, "Not Met");
        messages.addMessage("adr.status.ACCEPTED", Locale.ENGLISH, "Accepted");
        messages.addMessage("tests.planState.ACTIVE", Locale.ENGLISH, "Active Plan");
        messages.addMessage("tests.runState.PUBLISHED", Locale.ENGLISH, "Published Run");
        messages.addMessage("tests.caseState.ACTIVE", Locale.ENGLISH, "Active Case");
        messages.addMessage("entity.issue", Locale.ENGLISH, "Issue");
        return messages;
    }
}
