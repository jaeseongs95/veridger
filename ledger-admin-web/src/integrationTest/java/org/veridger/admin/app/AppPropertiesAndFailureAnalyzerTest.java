// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.util.unit.DataSize;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.FailureText;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/**
 * Verifies {@link ManagementPortFailureAnalyzer} failure diagnostics and {@link LedgerAdminProperties} validation
 * boundaries, secret redaction, and Spring Boot property binding.
 */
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

    private static LedgerAdminProperties properties(String token, String agentToken, DataSize maxRequestSize,
            SignInMethod signIn, LedgerAdminProperties.Oidc oidc, LedgerAdminProperties.Lockout lockout,
            LedgerAdminProperties.Mcp mcp, LedgerAdminProperties.Update update) {
        return new LedgerAdminProperties(token, agentToken, List.of("127.0.0.1", "localhost"), maxRequestSize,
                Path.of("/etc/veridger/driver-state/jdbc-driver.yaml"), Path.of("/etc/veridger/drivers"),
                lockout, oidc, mcp, signIn, new LedgerAdminProperties.Passkey(null, List.of(), "Ledger admin"), update);
    }

    private static LedgerAdminProperties.Update validUpdate() {
        return new LedgerAdminProperties.Update(true, "jaeseongs95/veridger", "https://api.github.com",
                List.of("GitHub.COM", "objects.githubusercontent.com"), Path.of("/etc/veridger/update"),
                Duration.ofSeconds(10), "4.3.0");
    }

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

    @Test
    @DisplayName("Admin properties redact secrets in string representation and enforce request size boundaries")
    void adminPropertiesRedactSecretsAndCheckRequestSizeBoundaries() {
        LedgerAdminProperties.Lockout lockout = new LedgerAdminProperties.Lockout(Duration.ofSeconds(60), 50,
                Duration.ZERO);
        LedgerAdminProperties.Oidc emptyOidc = new LedgerAdminProperties.Oidc(null, null);
        LedgerAdminProperties.Mcp emptyMcp = new LedgerAdminProperties.Mcp(null, Duration.ofSeconds(2));
        LedgerAdminProperties.Update update = validUpdate();

        LedgerAdminProperties lowerBound = properties("admin-secret-value-01", "agent-secret-value-02",
                DataSize.ofBytes(1), null, emptyOidc, lockout, emptyMcp, update);
        assertThat(lowerBound.toString()).contains("token=<hidden>", "agentToken=<hidden>")
                .doesNotContain("admin-secret-value-01", "agent-secret-value-02");
        assertThat(lowerBound.isMaxRequestSizeUsable()).isTrue();
        assertThat(lowerBound.effectiveSignIn()).isEqualTo(SignInMethod.PASSKEY);
        assertThat(lowerBound.isAgentTokenUsable()).isTrue();
        assertThat(lockout.isGlobalDelayUsable()).isTrue();
        assertThat(update.allowedDownloadHosts()).containsExactly("github.com", "objects.githubusercontent.com");
        assertThat(update.schemaMigrationMarker()).isNull();

        LedgerAdminProperties upperBound = properties("admin-secret-value-01", "agent-secret-value-02",
                DataSize.ofBytes(Integer.MAX_VALUE - 1L), SignInMethod.TOKEN, emptyOidc, lockout, emptyMcp, update);
        assertThat(upperBound.isMaxRequestSizeUsable()).isTrue();
        assertThat(upperBound.effectiveSignIn()).isEqualTo(SignInMethod.TOKEN);

        LedgerAdminProperties nullSize = properties("admin-secret-value-01", "agent-secret-value-02",
                null, SignInMethod.TOKEN, emptyOidc, lockout, emptyMcp, update);
        LedgerAdminProperties zeroSize = properties("admin-secret-value-01", "agent-secret-value-02",
                DataSize.ofBytes(0), SignInMethod.TOKEN, emptyOidc, lockout, emptyMcp, update);
        LedgerAdminProperties negativeSize = properties("admin-secret-value-01", "agent-secret-value-02",
                DataSize.ofBytes(-1), SignInMethod.TOKEN, emptyOidc, lockout, emptyMcp, update);
        LedgerAdminProperties tooLargeSize = properties("admin-secret-value-01", "agent-secret-value-02",
                DataSize.ofBytes(Integer.MAX_VALUE), SignInMethod.TOKEN, emptyOidc, lockout, emptyMcp, update);

        assertThat(nullSize.isMaxRequestSizeUsable()).isFalse();
        assertThat(zeroSize.isMaxRequestSizeUsable()).isFalse();
        assertThat(negativeSize.isMaxRequestSizeUsable()).isFalse();
        assertThat(tooLargeSize.isMaxRequestSizeUsable()).isFalse();
    }

    @Test
    @DisplayName("Admin properties validate OIDC sign-in combinations when either issuer or owner email is missing")
    void adminPropertiesValidatePartialOidcSettings() {
        LedgerAdminProperties.Lockout lockout = new LedgerAdminProperties.Lockout(Duration.ofSeconds(60), 50,
                Duration.ofSeconds(1));
        LedgerAdminProperties.Mcp mcp = new LedgerAdminProperties.Mcp("https://mcp.example/healthz", Duration.ofSeconds(2));
        LedgerAdminProperties.Update update = validUpdate();

        LedgerAdminProperties onlyOwnerEmailWithoutSignIn = properties("admin-secret-value-01", "agent-secret-value-02",
                DataSize.ofKilobytes(64), null, new LedgerAdminProperties.Oidc(null, "owner@example.test"),
                lockout, mcp, update);
        assertThat(onlyOwnerEmailWithoutSignIn.isSignInChosenWhenOidcIsSet()).isFalse();
        assertThat(onlyOwnerEmailWithoutSignIn.isOidcComplete()).isTrue();

        LedgerAdminProperties onlyIssuerWithoutSignIn = properties("admin-secret-value-01", "agent-secret-value-02",
                DataSize.ofKilobytes(64), null, new LedgerAdminProperties.Oidc("https://issuer.example", null),
                lockout, mcp, update);
        assertThat(onlyIssuerWithoutSignIn.isSignInChosenWhenOidcIsSet()).isFalse();

        LedgerAdminProperties oidcMissingOwnerEmail = properties("admin-secret-value-01", "agent-secret-value-02",
                DataSize.ofKilobytes(64), SignInMethod.OIDC,
                new LedgerAdminProperties.Oidc("https://issuer.example", "  "), lockout, mcp, update);
        assertThat(oidcMissingOwnerEmail.isSignInChosenWhenOidcIsSet()).isTrue();
        assertThat(oidcMissingOwnerEmail.isOidcComplete()).isFalse();

        LedgerAdminProperties oidcMissingIssuer = properties("admin-secret-value-01", "agent-secret-value-02",
                DataSize.ofKilobytes(64), SignInMethod.OIDC,
                new LedgerAdminProperties.Oidc("", "owner@example.test"), lockout, mcp, update);
        assertThat(oidcMissingIssuer.isOidcComplete()).isFalse();

        LedgerAdminProperties oidcComplete = properties("admin-secret-value-01", "agent-secret-value-02",
                DataSize.ofKilobytes(64), SignInMethod.OIDC,
                new LedgerAdminProperties.Oidc("https://issuer.example", "owner@example.test"), lockout, mcp, update);
        assertThat(oidcComplete.isOidcComplete()).isTrue();
        assertThat(mcp.isHealthUrlUsable()).isTrue();
    }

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

        LedgerAdminProperties.Update nullRepo = new LedgerAdminProperties.Update(true, null,
                "https://api.github.com", hosts, dir, Duration.ofSeconds(5), "4.3.0");
        LedgerAdminProperties.Update blankRepo = new LedgerAdminProperties.Update(true, "   ",
                "https://api.github.com", hosts, dir, Duration.ofSeconds(5), "4.3.0");
        LedgerAdminProperties.Update invalidRepo = new LedgerAdminProperties.Update(true, "owner/repo/extra",
                "https://api.github.com", hosts, dir, Duration.ofSeconds(5), "4.3.0");
        assertThat(nullRepo.isRepositoryUsable()).isFalse();
        assertThat(blankRepo.isRepositoryUsable()).isFalse();
        assertThat(invalidRepo.isRepositoryUsable()).isFalse();

        LedgerAdminProperties.Update nullApiUrl = new LedgerAdminProperties.Update(true, "o/r",
                null, hosts, dir, Duration.ofSeconds(5), "4.3.0");
        LedgerAdminProperties.Update blankApiUrl = new LedgerAdminProperties.Update(true, "o/r",
                "  ", hosts, dir, Duration.ofSeconds(5), "4.3.0");
        LedgerAdminProperties.Update ftpApiUrl = new LedgerAdminProperties.Update(true, "o/r",
                "ftp://api.github.com", hosts, dir, Duration.ofSeconds(5), "4.3.0");
        LedgerAdminProperties.Update noHostApiUrl = new LedgerAdminProperties.Update(true, "o/r",
                "https:///repos", hosts, dir, Duration.ofSeconds(5), "4.3.0");
        LedgerAdminProperties.Update userInfoApiUrl = new LedgerAdminProperties.Update(true, "o/r",
                "https://user:secret@api.github.com", hosts, dir, Duration.ofSeconds(5), "4.3.0");
        LedgerAdminProperties.Update malformedApiUrl = new LedgerAdminProperties.Update(true, "o/r",
                "http://[::1", hosts, dir, Duration.ofSeconds(5), "4.3.0");
        assertThat(nullApiUrl.isApiBaseUrlUsable()).isFalse();
        assertThat(blankApiUrl.isApiBaseUrlUsable()).isFalse();
        assertThat(ftpApiUrl.isApiBaseUrlUsable()).isFalse();
        assertThat(noHostApiUrl.isApiBaseUrlUsable()).isFalse();
        assertThat(userInfoApiUrl.isApiBaseUrlUsable()).isFalse();
        assertThat(malformedApiUrl.isApiBaseUrlUsable()).isFalse();

        LedgerAdminProperties.Update nullTimeout = new LedgerAdminProperties.Update(true, "o/r",
                "https://api.github.com", hosts, dir, null, "4.3.0");
        LedgerAdminProperties.Update zeroTimeout = new LedgerAdminProperties.Update(true, "o/r",
                "https://api.github.com", hosts, dir, Duration.ZERO, "4.3.0");
        LedgerAdminProperties.Update negativeTimeout = new LedgerAdminProperties.Update(true, "o/r",
                "https://api.github.com", hosts, dir, Duration.ofSeconds(-2), "4.3.0");
        assertThat(nullTimeout.isTimeoutUsable()).isFalse();
        assertThat(zeroTimeout.isTimeoutUsable()).isFalse();
        assertThat(negativeTimeout.isTimeoutUsable()).isFalse();
    }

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
        runner().withPropertyValues("ledger.admin.update.api-base-url=http://[::1").run(context -> {
            assertThat(context).hasFailed();
            assertThat(FailureText.of(context.getStartupFailure())).contains("ledger.admin.update.api-base-url");
        });
    }
}
