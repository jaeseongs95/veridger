// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.page;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.boot.info.BuildProperties;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.context.MessageSource;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.AdminTestBeans;
import org.veridger.admin.app.AdminMode;
import org.veridger.admin.app.LedgerSourceProperties;
import org.veridger.admin.console.OAuthUiProperties;
import org.veridger.admin.web.ViewModeService;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@VeridgerKind("UNIT")
class PageDeviceTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @AutoClose
    private final AdminTestBeans beans = new AdminTestBeans();

    private BeanFactory pages() {
        return beans.open(givens -> {
            givens.registerBean(AdminMode.class, () -> AdminMode.CONSOLE);
            givens.registerBean(LedgerSourceProperties.class,
                    () -> new LedgerSourceProperties(LedgerSourceProperties.PUBLIC_REPOSITORY));
            givens.registerBean(OAuthUiProperties.class, () -> new OAuthUiProperties(false, "http://127.0.0.1:8765/mcp"));
            givens.registerBean(ServerProperties.class, ServerProperties::new);
            givens.registerBean("messageSource", MessageSource.class, StaticMessageSource::new);
            givens.registerBean(BuildProperties.class, () -> new BuildProperties(new Properties()));
        }, AdminTestBeans.Rendering.class, PageViewResolver.class);
    }

    private PageRenderer renderer() {
        return pages().getBean(PageRenderer.class);
    }

    /** A request that a page sends by itself, so it is answered with the JSON of the page. */
    private static MockHttpServletRequest pageRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/verifications");
        request.setQueryString("project=P1&show=PASS");
        request.addHeader("X-Inertia", "true");
        request.addHeader("Sec-CH-UA-Mobile", "?1");
        return request;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5821")
    @Test
    @DisplayName("a page is told the device that the request names or that the owner chose and the address it was asked at, "
            + "and its answer varies by the headers that name the device")
    void aPageIsToldItsDeviceAndAddress() {
        PageRenderer renderer = renderer();

        PageRenderer.Rendered named = renderer.render("verifications", Map.of(), pageRequest(), Locale.ENGLISH);

        assertThat(named.headers().getFirst(HttpHeaders.VARY)).contains("User-Agent").contains("Sec-CH-UA-Mobile");
        JsonNode page = JSON.readTree(named.body());
        assertThat(page.at("/props/app/device").asString()).isEqualTo("phone");
        assertThat(page.at("/props/app/deviceChosen").asBoolean(true)).isFalse();
        assertThat(page.at("/url").asString()).isEqualTo("/verifications?project=P1&show=PASS");

        MockHttpServletRequest chosen = pageRequest();
        chosen.setCookies(new Cookie(ViewModeService.COOKIE_NAME, "desktop"));
        JsonNode overridden = JSON.readTree(renderer.render("verifications", Map.of(), chosen, Locale.ENGLISH).body());
        assertThat(overridden.at("/props/app/device").asString()).isEqualTo("desktop");
        assertThat(overridden.at("/props/app/deviceChosen").asBoolean(false)).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8660")
    @Test
    @DisplayName("a refused form is shown under the address its page sent only when that address is a plain path of this "
            + "server, else under its own")
    void aRefusedFormKeepsOnlyAPlainAddressOfThisServer() {
        PageRenderer renderer = renderer();

        for (String sent : new String[] {"/\\evil.example/x", "/reviews\\..", "/reviews\u0001", "/reviews\r\nX: 1",
                "/reviews#part", "//evil.example", "https://evil.example", "/" + "a".repeat(2048)}) {
            assertThat(shownFor(renderer, sent)).as(sent).isEqualTo("/reviews/guidelines");
        }
        assertThat(shownFor(renderer, "/reviews?project=P1")).isEqualTo("/reviews?project=P1");
    }

    private static String shownFor(PageRenderer renderer, String sent) {
        MockHttpServletRequest form = new MockHttpServletRequest("POST", "/reviews/guidelines");
        form.addHeader("X-Inertia", "true");
        form.addHeader("X-Veridger-Page", sent);
        return JSON.readTree(renderer.render("reviews", Map.of(), form, Locale.ENGLISH).body()).at("/url").asString();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8661")
    @Test
    @DisplayName("the answer that makes an outdated page load anew varies by the same headers as the page itself")
    void theAnswerToAnOutdatedPageVaries() throws Exception {
        MockHttpServletRequest request = pageRequest();
        request.addHeader("X-Inertia-Version", "another build");
        MockHttpServletResponse response = new MockHttpServletResponse();

        Objects.requireNonNull(pages().getBean(PageViewResolver.class).resolveViewName("verifications", Locale.ENGLISH))
                .render(Map.of(), request, response);

        assertThat(response.getStatus()).isEqualTo(409);
        assertThat(response.getHeader(HttpHeaders.VARY)).contains("X-Inertia-Version").contains("User-Agent")
                .contains("Sec-CH-UA-Mobile");
    }
}
