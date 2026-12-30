// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.admin.app.LedgerSourceProperties;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.FailureText;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.Page;

/**
 * the admin web offers the source code of the program (AGPL section 13): every page is told the address of
 * {@code ledger.source.url} (the public repository of the project by default) and the language of the request, from which
 * it draws the link; the setting accepts an http or https address and nothing else.
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class SourceLinkTest {

    private static final String DEFAULT_URL = "https://github.com/jaeseongs95/veridger";

    private final MockMvc mvc;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7881")
    @ParameterizedTest
    @ValueSource(strings = {"en", "ko"})
    @DisplayName("the login page and a page of the console are told the default address of the source code and the language of "
            + "the request")
    void thePagesAreToldTheSourceAddress(String language) throws Exception {
        Browser anonymous = new Browser(mvc);
        Browser owner = Browser.signedIn(mvc);
        Page login = Page.of(anonymous.perform(anonymous.get("/login").header(HttpHeaders.ACCEPT_LANGUAGE, language)));
        Page page = Page.of(owner.perform(owner.get("/projects").header(HttpHeaders.ACCEPT_LANGUAGE, language))
                .andExpect(status().isOk()));

        for (Page one : new Page[] {login, page}) {
            assertThat(one.text("/app/sourceUrl")).as(one.component()).isEqualTo(DEFAULT_URL);
            assertThat(one.text("/app/locale")).as(one.component()).isEqualTo(language);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0002")
    @Test
    @DisplayName("the default of the setting is the public repository of the project")
    void theDefaultIsTheRepository() {
        assertThat(LedgerSourceProperties.PUBLIC_REPOSITORY).isEqualTo(DEFAULT_URL);
    }

    @EnableConfigurationProperties(LedgerSourceProperties.class)
    static class PropertiesOnly {
    }

    private static ApplicationContextRunner runner() {
        return new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
                .withUserConfiguration(PropertiesOnly.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7882")
    @Test
    @DisplayName("another address of the setting is the address of the link; without a setting it is the default")
    void theSettingIsTheAddress() {
        runner().withPropertyValues("ledger.source.url=https://example.test/my-fork").run(context -> assertThat(context
                .getBean(LedgerSourceProperties.class).url()).isEqualTo("https://example.test/my-fork"));
        runner().run(context -> assertThat(context.getBean(LedgerSourceProperties.class).url()).isEqualTo(DEFAULT_URL));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7883")
    @ParameterizedTest
    @ValueSource(strings = {"javascript:alert(1)", "ftp://example.test/source", "example.test/source", "http:/source",
        "https://user:secret-pw-0123@example.test/source", " ", "https://[::1/secret-pw-0123",
        "https://example.test:port/secret-pw-0123"})
    @DisplayName("an address that is no http or https address with a host and no user part stops the start, names the setting and prints no value")
    void anUnusableAddressStopsTheStart(String address) {
        runner().withPropertyValues("ledger.source.url=" + address).run(context -> {
            assertThat(context).hasFailed();
            String shown = FailureText.of(context.getStartupFailure());
            assertThat(shown).contains("ledger.source.url").doesNotContain("secret-pw-0123").doesNotContain("Value: ");
        });
    }
}
