// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.page;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.info.BuildProperties;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.context.MessageSource;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.FlashMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.AdminTestBeans;
import org.veridger.admin.app.AdminMode;
import org.veridger.admin.app.LedgerSourceProperties;
import org.veridger.admin.console.OAuthUiProperties;
import org.veridger.admin.passkey.OwnerAccounts;
import org.veridger.admin.security.AdminTokenProvider;
import org.veridger.application.admin.ChoiceLists;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** What a browser is told beside a page: the scripts to fetch at once, and what it may keep of the page. */
@VeridgerKind("UNIT")
class PageFirstVisitTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @AutoClose
    private final AdminTestBeans beans = new AdminTestBeans();

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    private PageRenderer renderer(AdminMode mode) {
        return beans.open(givens -> {
            givens.registerBean(AdminMode.class, () -> mode);
            givens.registerBean(LedgerSourceProperties.class,
                    () -> new LedgerSourceProperties(LedgerSourceProperties.PUBLIC_REPOSITORY));
            givens.registerBean(OAuthUiProperties.class, () -> new OAuthUiProperties(false, "http://127.0.0.1:8765/mcp"));
            givens.registerBean(ServerProperties.class, ServerProperties::new);
            givens.registerBean("messageSource", MessageSource.class, () -> {
                StaticMessageSource messages = new StaticMessageSource();
                messages.addMessage("app.name", Locale.KOREAN, "Veridger");
                messages.addMessage("app.name", Locale.ENGLISH, "Veridger");
                return messages;
            });
            givens.registerBean(BuildProperties.class, () -> new BuildProperties(new Properties()));
            givens.registerBean(ChoiceLists.class, () -> mock(ChoiceLists.class));
        }, AdminTestBeans.Rendering.class).getBean(PageRenderer.class);
    }

    private static void signIn() {
        signIn(AdminTokenProvider.OWNER_AUTHORITY);
    }

    private static void signIn(String authority) {
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated("someone", null,
                List.of(new SimpleGrantedAuthority(authority))));
    }

    /** A request of a browser at an address that it trusts. */
    private static MockHttpServletRequest trusted() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/");
        request.addHeader("Sec-Fetch-Mode", "navigate");
        return request;
    }

    private static JsonNode page(PageRenderer renderer, String component, MockHttpServletRequest request) {
        request.addHeader("X-Inertia", "true");
        return JSON.readTree(renderer.render(component, Map.of(), request, Locale.KOREAN).body());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8930")
    @Test
    @DisplayName("the document of a first visit preloads the chunks of the page, its kit and its texts, each once and not the "
            + "entry script")
    void theDocumentPreloadsItsChunks() throws IOException {
        JsonNode manifest;
        try (InputStream in = new ClassPathResource("static/app/manifest.json").getInputStream()) {
            manifest = JSON.readTree(in.readAllBytes());
        }

        String document = renderer(AdminMode.CONSOLE)
                .render("login", Map.of(), new MockHttpServletRequest("GET", "/login"), Locale.KOREAN).body();

        List<String> preloaded = Pattern.compile("<link rel=\"modulepreload\" href=\"([^\"]+)\">").matcher(document)
                .results().map(found -> found.group(1)).toList();
        assertThat(preloaded).doesNotHaveDuplicates()
                .contains(file(manifest, "src/pages/shared/login.tsx"), file(manifest, "src/devices/desktop/kit.tsx"),
                        file(manifest, "virtual:messages/ko"))
                .doesNotContain(file(manifest, "src/main.tsx"), file(manifest, "virtual:messages/en"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8939")
    @Test
    @DisplayName("the document of a first visit preloads the parts of the font that its language needs, as a cross-origin font")
    void theDocumentPreloadsItsFonts() {
        PageRenderer renderer = renderer(AdminMode.CONSOLE);

        List<String> korean = fonts(renderer, Locale.KOREAN);

        assertThat(korean).hasSize(4).doesNotHaveDuplicates()
                .allSatisfy(font -> assertThat(new ClassPathResource("static" + font).exists()).as(font).isTrue());
        assertThat(fonts(renderer, Locale.ENGLISH)).containsExactly(korean.getFirst());
    }

    private static List<String> fonts(PageRenderer renderer, Locale language) {
        String document = renderer.render("login", Map.of(), new MockHttpServletRequest("GET", "/login"), language).body();
        return Pattern.compile("<link rel=\"preload\" href=\"([^\"]+)\" as=\"font\" type=\"font/woff2\" crossorigin>")
                .matcher(document).results().map(found -> found.group(1)).toList();
    }

    private static String file(JsonNode manifest, String key) {
        assertThat(manifest.path(key).path("file").isString()).as(key).isTrue();
        return "/app/" + manifest.path(key).path("file").asString();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8931")
    @Test
    @DisplayName("a page may be kept, except one that a redirect brought values to, an error page, one without a sign-in and "
            + "one of the setup")
    void whatMayBeKept() {
        PageRenderer console = renderer(AdminMode.CONSOLE);
        assertThat(page(console, "tasks", trusted()).at("/props/app/keep").asBoolean(true)).isFalse();

        signIn();

        assertThat(page(console, "tasks", trusted()).at("/props/app/keep").asBoolean(false)).isTrue();
        MockHttpServletRequest redirected = trusted();
        FlashMap flash = new FlashMap();
        flash.put("createdCiToken", "shown once");
        redirected.setAttribute(DispatcherServlet.INPUT_FLASH_MAP_ATTRIBUTE, flash);
        assertThat(page(console, "tasks", redirected).at("/props/app/keep").asBoolean(true)).isFalse();
        assertThat(page(console, PageShell.ERROR_PAGE, trusted()).at("/props/app/keep").asBoolean(true)).isFalse();
        assertThat(page(renderer(AdminMode.SETUP), "driver", trusted()).at("/props/app/keep").asBoolean(true)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8967")
    @Test
    @DisplayName("only the owner is told to keep a page; a session that may only register a passkey is signed in and told not to")
    void onlyTheOwnerKeepsPages() {
        PageRenderer console = renderer(AdminMode.CONSOLE);
        signIn(OwnerAccounts.ENROLL_AUTHORITY);

        JsonNode enrolling = page(console, "passkeys", trusted()).at("/props/app");
        assertThat(enrolling.path("signedIn").asBoolean(false)).isTrue();
        assertThat(enrolling.path("owner").asBoolean(true)).isFalse();
        assertThat(enrolling.path("keep").asBoolean(true)).isFalse();

        signIn();

        JsonNode owner = page(console, "passkeys", trusted()).at("/props/app");
        assertThat(owner.path("owner").asBoolean(false)).isTrue();
        assertThat(owner.path("keep").asBoolean(false)).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8968")
    @ParameterizedTest
    @ValueSource(strings = {"flashKey", "flashWarningKey"})
    @DisplayName("a page that holds a message of its own is not kept")
    void aPageWithAMessageIsNotKept(String property) {
        PageRenderer console = renderer(AdminMode.CONSOLE);
        signIn();
        MockHttpServletRequest request = trusted();
        request.addHeader("X-Inertia", "true");

        String body = console.render("tasks", Map.of(property, "flash.presetCreated"), request, Locale.KOREAN).body();

        assertThat(JSON.readTree(body).at("/props/app/keep").asBoolean(true)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWC10")
    @ParameterizedTest
    @ValueSource(strings = {"oauth-consent", "oauth-ready"})
    @DisplayName("a page that carries a value that works once is not kept, also for the owner")
    void aPageWithASingleUseValueIsNotKept(String component) {
        PageRenderer console = renderer(AdminMode.CONSOLE);
        signIn();

        JsonNode app = page(console, component, trusted()).at("/props/app");

        assertThat(app.path("owner").asBoolean(false)).isTrue();
        assertThat(app.path("keep").asBoolean(true)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8932")
    @Test
    @DisplayName("the history is encrypted for a signed-in console at a trusted address and cleared by the sign-in page")
    void theHistoryOfThePages() {
        PageRenderer console = renderer(AdminMode.CONSOLE);
        JsonNode signIn = page(console, "login", trusted());
        assertThat(signIn.path("clearHistory").asBoolean(false)).isTrue();
        assertThat(signIn.has("encryptHistory")).isFalse();
        JsonNode anonymous = page(console, "tasks", trusted());
        assertThat(anonymous.has("encryptHistory")).isFalse();
        assertThat(anonymous.has("clearHistory")).isFalse();

        signIn();

        JsonNode signedIn = page(console, "tasks", trusted());
        assertThat(signedIn.path("encryptHistory").asBoolean(false)).isTrue();
        assertThat(signedIn.has("clearHistory")).isFalse();
        // plain HTTP from another machine, where the browser cannot encrypt
        assertThat(page(console, "tasks", new MockHttpServletRequest("GET", "/")).has("encryptHistory")).isFalse();
        assertThat(page(renderer(AdminMode.SETUP), "driver", trusted()).has("encryptHistory")).isFalse();
    }
}
