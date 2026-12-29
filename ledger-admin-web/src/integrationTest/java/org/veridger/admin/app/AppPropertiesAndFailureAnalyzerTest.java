// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.util.unit.DataSize;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.FailureText;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.release.ReleaseOptionVectors;

/**
 * Verifies {@link ManagementPortFailureAnalyzer} failure diagnostics and {@link LedgerAdminProperties} validation
 * boundaries, secret redaction, and Spring Boot property binding.
 */
@VeridgerKind("INT")
class AppPropertiesAndFailureAnalyzerTest {

    @EnableConfigurationProperties(LedgerAdminProperties.class)
    static class PropertiesOnly {
    }

    private static ApplicationContextRunner runner() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
                .withUserConfiguration(PropertiesOnly.class)
                .withPropertyValues(AdminTestSettings.TOKEN_PROPERTY, AdminTestSettings.AGENT_TOKEN_PROPERTY);
    }

    private static LedgerAdminProperties properties(DataSize maxRequestSize,
            @Nullable SignInMethod signIn, LedgerAdminProperties.Oidc oidc, LedgerAdminProperties.Lockout lockout,
            LedgerAdminProperties.Mcp mcp, LedgerAdminProperties.Update update) {
        return new LedgerAdminProperties("admin-secret-value-01", "agent-secret-value-02", List.of("127.0.0.1", "localhost"), maxRequestSize,
                Path.of("/etc/veridger/driver-state/jdbc-driver.yaml"), Path.of("/etc/veridger/drivers"),
                lockout, oidc, mcp, signIn, new LedgerAdminProperties.Passkey(null, List.of(), "Ledger admin"), update);
    }

    private static LedgerAdminProperties.Update validUpdate() {
        return updateFrom("jaeseongs95/veridger");
    }

    private static LedgerAdminProperties.Update updateFrom(String repository) {
        return new LedgerAdminProperties.Update(true, repository, "https://api.github.com",
                List.of("GitHub.COM", "objects.githubusercontent.com"), Path.of("/etc/veridger/update"),
                Duration.ofSeconds(10), "4.3.0", null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7942")
    @Test
    @DisplayName("Management port failure analyzer explains separate management port failures and ignores other causes")
    void managementPortFailureAnalyzerExplainsSeparatePortAndIgnoresOtherCauses() {
        ManagementPortFailureAnalyzer analyzer = new ManagementPortFailureAnalyzer();

        InfrastructureException separatePort = new InfrastructureException(InfrastructureCode.MANAGEMENT_PORT_SEPARATE,
                List.of("8866"));
        FailureAnalysis analysis = analyzer.analyze(new IllegalStateException("startup stopped", separatePort));

        assertThat(analysis).isNotNull();
        assertThat(analysis.getDescription()).startsWith("MANAGEMENT_PORT_SEPARATE: ");
        assertThat(analysis.getAction()).isEqualTo("Remove management.server.port and start the admin web again.");
        assertThat(analysis.getCause()).isSameAs(separatePort);

        InfrastructureException otherInfrastructure = new InfrastructureException(InfrastructureCode.INTERNAL_ERROR,
                List.of());
        assertThat(analyzer.analyze(otherInfrastructure)).isNull();
        assertThat(analyzer.analyze(new IllegalStateException("unrelated startup failure"))).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7943")
    @Test
    @DisplayName("Admin properties redact secrets in string representation and enforce request size boundaries")
    void adminPropertiesRedactSecretsAndCheckRequestSizeBoundaries() {
        LedgerAdminProperties.Lockout lockout = new LedgerAdminProperties.Lockout(Duration.ofSeconds(60), 50,
                Duration.ZERO);
        LedgerAdminProperties.Oidc emptyOidc = new LedgerAdminProperties.Oidc(null, null);
        LedgerAdminProperties.Mcp emptyMcp = new LedgerAdminProperties.Mcp(null, Duration.ofSeconds(2));
        LedgerAdminProperties.Update update = validUpdate();

        LedgerAdminProperties lowerBound = properties(DataSize.ofBytes(1), null, emptyOidc, lockout, emptyMcp, update);
        assertThat(lowerBound.toString()).contains("token=<hidden>", "agentToken=<hidden>")
                .doesNotContain("admin-secret-value-01", "agent-secret-value-02");
        assertThat(lowerBound.isMaxRequestSizeUsable()).isTrue();
        assertThat(lowerBound.effectiveSignIn()).isEqualTo(SignInMethod.PASSKEY);
        assertThat(lowerBound.isAgentTokenUsable()).isTrue();
        assertThat(lockout.isGlobalDelayUsable()).isTrue();
        assertThat(update.allowedDownloadHosts()).containsExactly("github.com", "objects.githubusercontent.com");
        assertThat(update.schemaMigrationMarker()).isNull();

        LedgerAdminProperties upperBound = properties(DataSize.ofBytes(Integer.MAX_VALUE - 1L), SignInMethod.TOKEN, emptyOidc, lockout, emptyMcp, update);
        assertThat(upperBound.isMaxRequestSizeUsable()).isTrue();
        assertThat(upperBound.effectiveSignIn()).isEqualTo(SignInMethod.TOKEN);

        LedgerAdminProperties zeroSize = properties(DataSize.ofBytes(0), SignInMethod.TOKEN, emptyOidc, lockout, emptyMcp, update);
        LedgerAdminProperties negativeSize = properties(DataSize.ofBytes(-1), SignInMethod.TOKEN, emptyOidc, lockout, emptyMcp, update);
        LedgerAdminProperties tooLargeSize = properties(DataSize.ofBytes(Integer.MAX_VALUE), SignInMethod.TOKEN, emptyOidc, lockout, emptyMcp, update);

        assertThat(zeroSize.isMaxRequestSizeUsable()).isFalse();
        assertThat(negativeSize.isMaxRequestSizeUsable()).isFalse();
        assertThat(tooLargeSize.isMaxRequestSizeUsable()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7944")
    @Test
    @DisplayName("Admin properties validate OIDC sign-in combinations when either issuer or owner email is missing")
    void adminPropertiesValidatePartialOidcSettings() {
        LedgerAdminProperties.Lockout lockout = new LedgerAdminProperties.Lockout(Duration.ofSeconds(60), 50,
                Duration.ofSeconds(1));
        LedgerAdminProperties.Mcp mcp = new LedgerAdminProperties.Mcp("https://mcp.example/healthz", Duration.ofSeconds(2));
        LedgerAdminProperties.Update update = validUpdate();

        LedgerAdminProperties onlyOwnerEmailWithoutSignIn = properties(DataSize.ofKilobytes(64), null, new LedgerAdminProperties.Oidc(null, "owner@example.test"),
                lockout, mcp, update);
        assertThat(onlyOwnerEmailWithoutSignIn.isSignInChosenWhenOidcIsSet()).isFalse();
        assertThat(onlyOwnerEmailWithoutSignIn.isOidcComplete()).isTrue();

        LedgerAdminProperties onlyIssuerWithoutSignIn = properties(DataSize.ofKilobytes(64), null, new LedgerAdminProperties.Oidc("https://issuer.example", null),
                lockout, mcp, update);
        assertThat(onlyIssuerWithoutSignIn.isSignInChosenWhenOidcIsSet()).isFalse();

        LedgerAdminProperties oidcMissingOwnerEmail = properties(DataSize.ofKilobytes(64), SignInMethod.OIDC,
                new LedgerAdminProperties.Oidc("https://issuer.example", "  "), lockout, mcp, update);
        assertThat(oidcMissingOwnerEmail.isSignInChosenWhenOidcIsSet()).isTrue();
        assertThat(oidcMissingOwnerEmail.isOidcComplete()).isFalse();

        LedgerAdminProperties oidcMissingIssuer = properties(DataSize.ofKilobytes(64), SignInMethod.OIDC,
                new LedgerAdminProperties.Oidc("", "owner@example.test"), lockout, mcp, update);
        assertThat(oidcMissingIssuer.isOidcComplete()).isFalse();

        LedgerAdminProperties oidcComplete = properties(DataSize.ofKilobytes(64), SignInMethod.OIDC,
                new LedgerAdminProperties.Oidc("https://issuer.example", "owner@example.test"), lockout, mcp, update);
        assertThat(oidcComplete.isOidcComplete()).isTrue();
        assertThat(mcp.isHealthUrlUsable()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0001")
    @Test
    @DisplayName("Update settings validate repository format, API base URL syntax and scheme, and positive timeout")
    void updateSettingsValidateRepositoryApiBaseUrlAndTimeout() {
        Path dir = Path.of("/etc/veridger/update");
        Path marker = dir.resolve(".schema-updates");
        List<String> hosts = List.of("github.com");

        LedgerAdminProperties.Update validHttp = new LedgerAdminProperties.Update(true, "org.one/veridger_2-app",
                "http://127.0.0.1:8080", hosts, dir, Duration.ofMillis(1), "4.3.0", marker);
        assertThat(validHttp.isRepositoryUsable()).isTrue();
        assertThat(validHttp.isApiBaseUrlUsable()).isTrue();
        assertThat(validHttp.isTimeoutUsable()).isTrue();
        assertThat(validHttp.schemaMigrationMarker()).isEqualTo(marker);

        LedgerAdminProperties.Update blankRepo = new LedgerAdminProperties.Update(true, "   ",
                "https://api.github.com", hosts, dir, Duration.ofSeconds(5), "4.3.0", null);
        LedgerAdminProperties.Update invalidRepo = new LedgerAdminProperties.Update(true, "owner/repo/extra",
                "https://api.github.com", hosts, dir, Duration.ofSeconds(5), "4.3.0", null);
        assertThat(blankRepo.isRepositoryUsable()).isFalse();
        assertThat(invalidRepo.isRepositoryUsable()).isFalse();
        for (String repository : ReleaseOptionVectors.VALID_REPOSITORIES) {
            assertThat(updateFrom(repository).isRepositoryUsable()).as(repository).isTrue();
        }
        for (String repository : ReleaseOptionVectors.INVALID_REPOSITORIES) {
            assertThat(updateFrom(repository).isRepositoryUsable()).as(repository).isFalse();
        }

        LedgerAdminProperties.Update blankApiUrl = new LedgerAdminProperties.Update(true, "o/r",
                "  ", hosts, dir, Duration.ofSeconds(5), "4.3.0", null);
        LedgerAdminProperties.Update ftpApiUrl = new LedgerAdminProperties.Update(true, "o/r",
                "ftp://api.github.com", hosts, dir, Duration.ofSeconds(5), "4.3.0", null);
        LedgerAdminProperties.Update noHostApiUrl = new LedgerAdminProperties.Update(true, "o/r",
                "https:///repos", hosts, dir, Duration.ofSeconds(5), "4.3.0", null);
        LedgerAdminProperties.Update userInfoApiUrl = new LedgerAdminProperties.Update(true, "o/r",
                "https://user:secret@api.github.com", hosts, dir, Duration.ofSeconds(5), "4.3.0", null);
        LedgerAdminProperties.Update malformedApiUrl = new LedgerAdminProperties.Update(true, "o/r",
                "https://[::1", hosts, dir, Duration.ofSeconds(5), "4.3.0", null);
        assertThat(blankApiUrl.isApiBaseUrlUsable()).isFalse();
        assertThat(ftpApiUrl.isApiBaseUrlUsable()).isFalse();
        assertThat(noHostApiUrl.isApiBaseUrlUsable()).isFalse();
        assertThat(userInfoApiUrl.isApiBaseUrlUsable()).isFalse();
        assertThat(malformedApiUrl.isApiBaseUrlUsable()).isFalse();

        LedgerAdminProperties.Update zeroTimeout = new LedgerAdminProperties.Update(true, "o/r",
                "https://api.github.com", hosts, dir, Duration.ZERO, "4.3.0", null);
        LedgerAdminProperties.Update negativeTimeout = new LedgerAdminProperties.Update(true, "o/r",
                "https://api.github.com", hosts, dir, Duration.ofSeconds(-2), "4.3.0", null);
        assertThat(zeroTimeout.isTimeoutUsable()).isFalse();
        assertThat(negativeTimeout.isTimeoutUsable()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9788")
    @Test
    @DisplayName("an empty max request size and update timeout bind to their defaults, and an empty update repository and API URL refuse the start")
    void emptyValuesBindToTheDefaultsOrRefuseTheStart() {
        runner().withPropertyValues("ledger.admin.max-request-size=", "ledger.admin.update.timeout=",
                "ledger.admin.update.repository=", "ledger.admin.update.api-base-url=").run(context -> {
            assertThat(context).hasFailed();
            String failure = FailureText.of(context.getStartupFailure());
            // the empty strings stay strings (refused by their own checks); the empty size and timeout become the defaults
            assertThat(failure).contains("ledger.admin.update.repository", "ledger.admin.update.api-base-url")
                    .doesNotContain("ledger.admin.max-request-size", "ledger.admin.update.timeout");
        });
        runner().withPropertyValues("ledger.admin.max-request-size=", "ledger.admin.update.timeout=").run(context -> {
            assertThat(context).hasNotFailed();
            LedgerAdminProperties bound = context.getBean(LedgerAdminProperties.class);
            assertThat(bound.maxRequestSize()).isEqualTo(DataSize.ofKilobytes(64));
            assertThat(bound.update().timeout()).isEqualTo(Duration.ofSeconds(10));
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7945")
    @Test
    @DisplayName("Spring property binding rejects zero max request size, zero update timeout, and malformed update API URL")
    void springPropertyBindingRejectsInvalidSizeTimeoutAndApiUrl() {
        runner().withPropertyValues("ledger.admin.max-request-size=0B").run(context -> {
            assertThat(context).hasFailed();
            assertThat(FailureText.of(context.getStartupFailure())).contains("ledger.admin.max-request-size");
        });
        runner().withPropertyValues("ledger.admin.update.timeout=0s").run(context -> {
            assertThat(context).hasFailed();
            assertThat(FailureText.of(context.getStartupFailure())).contains("ledger.admin.update.timeout");
        });
        for (String malformed : List.of("https://[::1", "https://api.example.test/%ZZ")) {
            runner().withPropertyValues("ledger.admin.update.api-base-url=" + malformed).run(context -> {
                assertThat(context).as(malformed).hasFailed();
                assertThat(FailureText.of(context.getStartupFailure())).contains("ledger.admin.update.api-base-url");
            });
        }
    }
}
