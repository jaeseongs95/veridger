// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Objects;
import java.util.function.LongSupplier;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.security.AdminTokenProvider;
import org.veridger.admin.security.LoginAttempts;
import org.veridger.admin.security.LoginDelay;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.FailureText;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * ADM-037 and the admin side of MCC-027: the tokens never appear in a page, a header, an error or a log, and a token that
 * is missing, blank or too short stops the start with a text that names the key and never the value.
 */
@VeridgerKind("INT")
@AdminTest
@ExtendWith(OutputCaptureExtension.class)
@RequiredArgsConstructor
class SecretsTest {

    private final MockMvc mvc;
    private final LedgerAdminProperties properties;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7865")
    @Test
    @DisplayName("ADM-037: neither token appears in any page, header, error body or log line of a session that signs in, "
            + "fails to sign in and meets errors")
    void adm037_tokensNeverAppear(CapturedOutput output) throws Exception {
        List<MvcResult> results = new ArrayList<>();
        Browser owner = Browser.signedIn(mvc);
        results.add(owner.perform(owner.get("/login")).andReturn());
        for (String page : List.of("/", "/projects", "/issues", "/specs", "/tasks", "/criteria", "/history", "/grants",
                "/codes", "/driver", "/issues/NOP-I-0001")) {
            results.add(owner.perform(owner.get(page)).andReturn());
        }
        Browser attacker = new Browser(mvc);
        results.add(attacker.perform(attacker.get("/api/session").accept(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + AdminTestSettings.AGENT_TOKEN)).andReturn());
        results.add(attacker.perform(attacker.get("/api/session").accept(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + AdminTestSettings.TOKEN.substring(1))).andReturn());
        results.add(attacker.signInWithCode(AdminTestSettings.AGENT_TOKEN).andReturn());
        results.add(attacker.signInWithCode(AdminTestSettings.TOKEN).andReturn());
        results.add(owner.perform(owner.get("/probe/fail").accept(MediaType.APPLICATION_JSON)).andExpect(status()
                .isInternalServerError()).andReturn());

        for (MvcResult result : results) {
            String shown = result.getResponse().getContentAsString() + result.getResponse().getHeaderNames().stream()
                    .map(name -> name + ": " + result.getResponse().getHeaders(name)).toList();
            assertThat(shown).doesNotContain(AdminTestSettings.TOKEN).doesNotContain(AdminTestSettings.AGENT_TOKEN);
        }
        assertThat(output.getAll()).doesNotContain(AdminTestSettings.TOKEN).doesNotContain(AdminTestSettings.AGENT_TOKEN)
                .doesNotContain("generated security password");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7866")
    @Test
    @DisplayName("ADM-037: the settings print without the tokens")
    void adm037_propertiesDoNotPrintTheTokens() {
        assertThat(properties.toString()).doesNotContain(AdminTestSettings.TOKEN).doesNotContain(AdminTestSettings.AGENT_TOKEN)
                .contains("token=<hidden>");
    }

    /** The settings of the admin bound from the properties, and the provider that is made from them. */
    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(LedgerAdminProperties.class)
    static class TokenConfiguration {

        @Bean
        LongSupplier ticker() {
            return System::nanoTime;
        }

        @Bean
        LoginAttempts loginAttempts(LedgerAdminProperties properties, LongSupplier ticker) {
            return new LoginAttempts(properties, ticker);
        }

        @Bean
        AdminTokenProvider adminTokenProvider(LedgerAdminProperties properties, LoginAttempts attempts) {
            return new AdminTokenProvider(properties, attempts, new LoginDelay());
        }
    }

    static Stream<String> unusableTokens() {
        return Stream.of(AdminTestSettings.TOKEN.substring(0, 15), "abc123xyz", " ".repeat(20));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7867")
    @ParameterizedTest(name = "{0}")
    @MethodSource("unusableTokens")
    @DisplayName("MCC-027 (admin): a token that is too short or blank stops the start, names the key and prints no token")
    void anUnusableTokenStopsTheStartWithoutPrintingIt(String token, CapturedOutput output) {
        new ApplicationContextRunner().withUserConfiguration(TokenConfiguration.class)
                .withPropertyValues("ledger.admin.token=" + token, AdminTestSettings.AGENT_TOKEN_PROPERTY).run(context -> {
                    assertThat(context).hasFailed();
                    String shown = FailureText.of(context.getStartupFailure());
                    assertThat(shown).contains("ledger.admin.token").doesNotContain("Value: ");
                    if (!token.isBlank()) {
                        assertThat(shown).doesNotContain(token);
                        assertThat(output.getAll()).doesNotContain(token);
                    }
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7868")
    @Test
    @DisplayName("MCC-027 (admin): a missing token stops the start naming the key; a token equal to the agent token too")
    void missingOrSharedTokenStopsTheStart() {
        new ApplicationContextRunner().withUserConfiguration(TokenConfiguration.class)
                .withPropertyValues(AdminTestSettings.AGENT_TOKEN_PROPERTY).run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(String.valueOf(NestedExceptionUtils.getMostSpecificCause(Objects.requireNonNull(context.getStartupFailure()))
                            .getMessage())).contains("ledger.admin.token");
                });
        new ApplicationContextRunner().withUserConfiguration(TokenConfiguration.class)
                .withPropertyValues("ledger.admin.token=" + AdminTestSettings.TOKEN,
                        "ledger.admin.agent-token=" + AdminTestSettings.TOKEN)
                .run(context -> {
                    assertThat(context).hasFailed();
                    String shown = FailureText.of(context.getStartupFailure());
                    assertThat(shown).contains("ledger.admin.agent-token").doesNotContain(AdminTestSettings.TOKEN);
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7869")
    @Test
    @DisplayName("MCC-027 (admin): a token of 16 characters starts")
    void aTokenOfTheLeastLengthStarts() {
        new ApplicationContextRunner().withUserConfiguration(TokenConfiguration.class)
                .withPropertyValues("ledger.admin.token=" + AdminTestSettings.TOKEN.substring(0, 16),
                        AdminTestSettings.AGENT_TOKEN_PROPERTY)
                .run(context -> assertThat(context).hasNotFailed());
    }
}
