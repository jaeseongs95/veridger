// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.ServerSocket;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.console.HttpClientConfiguration;
import org.veridger.admin.console.McpStatus;
import org.veridger.admin.console.http.McpHealthClient;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.FullAdminTest;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.StandInMcpServer;
import org.veridger.admin.support.StandInMcpServer.Mode;
import org.veridger.testing.TestHttp;

/**
 * ADM-045, ADM-046: the MCP status of the overview is one Spring RestClient GET of exactly the configured URL, with
 * time limits and nothing secret; whatever happens the page renders, and only a configured http(s) URL is ever asked.
 */
@VeridgerKind("INT")
@FullAdminTest
@RequiredArgsConstructor
class McpHealthTest {

    private final MockMvc mvc;

    private final StandInMcpServer mcp;

    /** The stand-in is a bean of the context, which the classes of this context share. */
    @AfterEach
    void answerAgain() {
        mcp.answer(Mode.UP);
    }

    private static LedgerAdminProperties properties(@Nullable String url, Duration timeout) {
        return new LedgerAdminProperties("a-token-of-sixteen-chars", "an-agent-token-of-sixteen", List.of("localhost"),
                org.springframework.util.unit.DataSize.ofKilobytes(64), Path.of("/unused"), Path.of("/unused-drivers"),
                new LedgerAdminProperties.Lockout(Duration.ofSeconds(60), 50, Duration.ofSeconds(1)),
                new LedgerAdminProperties.Oidc(null, null), new LedgerAdminProperties.Mcp(url, timeout), null,
                new LedgerAdminProperties.Passkey(null, List.of(), "Ledger admin"),
                        new LedgerAdminProperties.Update(true, "jaeseongs95/veridger", "https://api.github.com", List.of("github.com"),
                Path.of("update"), Duration.ofSeconds(10), "0.0.0", null));
    }

    private record Expected(Mode mode, McpStatus.State state, McpStatus.Reason reason) {

        @Override
        public String toString() {
            return mode.name();
        }
    }

    static List<Expected> answers() {
        return List.of(
                new Expected(Mode.UP, McpStatus.State.UP, McpStatus.Reason.NONE),
                new Expected(Mode.SERVICE_UNAVAILABLE, McpStatus.State.DOWN, McpStatus.Reason.HTTP_ERROR),
                new Expected(Mode.REPORTS_DOWN, McpStatus.State.DOWN, McpStatus.Reason.REPORTS_DOWN),
                new Expected(Mode.NOT_A_REPORT, McpStatus.State.DOWN, McpStatus.Reason.INVALID_ANSWER),
                new Expected(Mode.HANGS, McpStatus.State.DOWN, McpStatus.Reason.TIMEOUT));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1089")
    @ParameterizedTest
    @EnumSource(value = Mode.class)
    @DisplayName("ADM-045: the overview is told UP / DOWN with the reason for every answer of the MCP server; the page renders")
    void adm045_overviewIsToldTheStatus(Mode mode) throws Exception {
        Expected expected = answers().stream().filter(e -> e.mode() == mode).findFirst().orElseThrow();
        mcp.answer(mode);
        Browser owner = Browser.signedIn(mvc);

        Page page = owner.page("/");
        owner.perform(owner.get("/api/overview").accept(org.springframework.http.MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.mcp.state").value(expected.state().name()))
                .andExpect(jsonPath("$.mcp.reason").value(expected.reason().name()));

        assertThat(page.component()).isEqualTo("overview");
        assertThat(page.text("/overview/mcp/state")).isEqualTo(expected.state().name());
        assertThat(page.text("/overview/mcp/reason")).isEqualTo(expected.reason().name());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0018")
    @Test
    @DisplayName("ADM-045: the request is a GET of exactly the configured URL and carries no credential")
    void adm045_exactRequestWithoutSecrets() throws Exception {
        mcp.answer(Mode.UP);
        int before = mcp.seen().size();
        Browser owner = Browser.signedIn(mvc);

        owner.perform(owner.get("/"));

        StandInMcpServer.Seen request = mcp.seen().get(before);
        assertThat(request.target()).isEqualTo("/healthz?probe=1");
        assertThat(request.headerNames()).doesNotContain("authorization", "cookie", "x-api-key");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0016")
    @Test
    @DisplayName("ADM-045: a refused connection is DOWN (unreachable)")
    void adm045_refusedConnection() throws Exception {
        String closedPort;
        try (ServerSocket socket = new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            closedPort = Integer.toString(socket.getLocalPort());
        }
        LedgerAdminProperties props = properties("http://localhost:" + closedPort + "/healthz", Duration.ofSeconds(1));

        healthCheck(props).run(context -> assertThat(context.getBean(McpHealthClient.class).status())
                .isEqualTo(new McpStatus(McpStatus.State.DOWN, McpStatus.Reason.UNREACHABLE)));
    }

    /** The health check of a console with the settings; the container makes it and its HTTP clients, and ends them. */
    private static ApplicationContextRunner healthCheck(LedgerAdminProperties props) {
        return new ApplicationContextRunner().withUserConfiguration(HttpClientConfiguration.class)
                .withBean(RestClient.Builder.class, RestClient::builder)
                .withBean(LedgerAdminProperties.class, () -> props)
                .withBean(McpHealthClient.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10277")
    @Test
    @DisplayName("ADM-045: every HTTP client of the console, that of the health check and that of the updates, ends with the application")
    void theClientsEndWithTheApplication() throws InterruptedException {
        List<HttpClient> clients = new ArrayList<>();
        healthCheck(properties("http://127.0.0.1:1/healthz", Duration.ofSeconds(1)))
                .run(context -> clients.addAll(context.getBeansOfType(HttpClient.class).values()));

        assertThat(clients).hasSize(2);
        for (HttpClient client : clients) {
            // its thread ends on its own after the client was told to stop; the wait ends at once when it has
            assertThat(TestHttp.ended(client, Duration.ofSeconds(30))).isTrue();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10278")
    @Test
    @DisplayName("ADM-046: a client made for an address that no request can go to names the setting and prints no address")
    void anUnusableAddressIsNotPrinted() {
        LedgerAdminProperties props = properties("http://127.0.0.1:1/healthz?token=secret-pw-0123&bad=%ZZ", Duration.ofSeconds(1));

        healthCheck(props).run(context -> {
            assertThat(context).hasFailed();
            // the failure of the start wraps the refusal of the client: neither may print the address
            assertThat(context.getStartupFailure()).hasMessageNotContaining("secret-pw-0123")
                    .cause().hasMessageNotContaining("secret-pw-0123")
                    .cause().isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("ledger.admin.mcp.health-url").hasMessageNotContaining("secret-pw-0123").hasNoCause();
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0019")
    @Test
    @DisplayName("ADM-046: without a configured URL the indicator says not configured and no request is made")
    void adm046_notConfigured() {
        LedgerAdminProperties props = properties(null, Duration.ofSeconds(1));
        int before = mcp.seen().size();

        healthCheck(props).run(context -> assertThat(context.getBean(McpHealthClient.class).status())
                .isEqualTo(new McpStatus(McpStatus.State.NOT_CONFIGURED, McpStatus.Reason.NONE)));
        assertThat(mcp.seen()).hasSize(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0015")
    @Test
    @DisplayName("ADM-046: a URL that is not http or https stops the start; a request parameter never chooses the URL")
    void adm046_onlyHttpUrlsFromConfiguration() throws Exception {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
                .withUserConfiguration(PropertiesOnly.class)
                .withPropertyValues(AdminTestSettings.TOKEN_PROPERTY, AdminTestSettings.AGENT_TOKEN_PROPERTY);

        runner.withPropertyValues("ledger.admin.mcp.health-url=ftp://example.test/healthz")
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("ledger.admin.mcp.health-url=file:///etc/passwd")
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("ledger.admin.mcp.health-url=https://example.test/healthz")
                .run(context -> assertThat(context).hasNotFailed());

        int before = mcp.seen().size();
        Browser owner = Browser.signedIn(mvc);
        owner.perform(owner.get("/?health-url=http://localhost:1/other&url=http://localhost:1/other"))
                .andExpect(status().isOk());
        assertThat(mcp.seen().subList(before, mcp.seen().size())).allMatch(request -> "/healthz?probe=1"
                .equals(request.target()));
    }

    @EnableConfigurationProperties(LedgerAdminProperties.class)
    static class PropertiesOnly {
    }
}
