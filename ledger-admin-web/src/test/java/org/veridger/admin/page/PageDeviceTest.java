// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.page;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.info.BuildProperties;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.app.AdminMode;
import org.veridger.admin.app.LedgerSourceProperties;
import org.veridger.admin.console.OAuthUiProperties;
import org.veridger.admin.web.ViewModeService;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.admin.SessionAliasService;
import org.veridger.application.attachment.AttachmentPanels;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@VeridgerKind("UNIT")
class PageDeviceTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static PageRenderer renderer() {
        StaticListableBeanFactory none = new StaticListableBeanFactory();
        PageShell shell = new PageShell(AdminMode.CONSOLE,
                new LedgerSourceProperties(LedgerSourceProperties.PUBLIC_REPOSITORY),
                new OAuthUiProperties(false, "http://127.0.0.1:8765/mcp"), new ViewModeService(new ServerProperties()),
                none.getBeanProvider(ChoiceLists.class), none.getBeanProvider(SessionAliasService.class),
                none.getBeanProvider(AttachmentPanels.class), new BuildProperties(new Properties()));
        return new PageRenderer(new PageAssets(JSON), shell, JSON, new StaticMessageSource());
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
}
