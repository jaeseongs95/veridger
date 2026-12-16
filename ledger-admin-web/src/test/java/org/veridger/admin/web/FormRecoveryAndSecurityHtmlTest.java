// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.web.servlet.i18n.AcceptHeaderLocaleResolver;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.AuthorId;

class FormRecoveryAndSecurityHtmlTest {

    @Test
    @DisplayName("ProjectAttrDef validation reports exact wire paths name_ko, name_en, and default_val")
    void projectAttrDefReportsExactWirePaths() {
        assertThatThrownBy(() -> new ProjectAttrDef("custom_x", "   ", "Name", AttributeFormat.TEXT, null, 0,
                0, 0, 0, 1, null, null, 1, CodeState.ACTIVE, 0L, AuthorId.OWNER, Instant.EPOCH))
                .isInstanceOf(ValidationException.class)
                .satisfies(ex -> assertThat(((ValidationException) ex).issues().getFirst().path())
                        .isEqualTo("name_ko"));

        String tooLong = "a".repeat(201);
        assertThatThrownBy(() -> new ProjectAttrDef("custom_x", "이름", tooLong, AttributeFormat.TEXT, null, 0,
                0, 0, 0, 1, null, null, 1, CodeState.ACTIVE, 0L, AuthorId.OWNER, Instant.EPOCH))
                .isInstanceOf(ValidationException.class)
                .satisfies(ex -> assertThat(((ValidationException) ex).issues().getFirst().path())
                        .isEqualTo("name_en"));

        assertThatThrownBy(() -> new ProjectAttrDef("custom_x", "이름", "Name", AttributeFormat.TEXT, null, 0,
                0, 0, 0, 1, tooLong, null, 1, CodeState.ACTIVE, 0L, AuthorId.OWNER, Instant.EPOCH))
                .isInstanceOf(ValidationException.class)
                .satisfies(ex -> assertThat(((ValidationException) ex).issues().getFirst().path())
                        .isEqualTo("default_val"));
    }

    @Test
    @DisplayName("SecurityErrorPages renders 403 HTML without creating a session and distinguishes OIDC causes")
    void securityErrorPagesRenderSessionFreeHtml403() {
        SecurityErrorPages pages = createPages();

        MockHttpServletRequest csrfReq = new MockHttpServletRequest("POST", "/login");
        csrfReq.addPreferredLocale(Locale.KOREAN);
        ResponseEntity<Object> csrfResp = pages.csrfForbidden(csrfReq);
        assertThat(csrfResp.getStatusCode().value()).isEqualTo(403);
        assertThat(csrfResp.getHeaders().getContentType().toString()).startsWith("text/html");
        assertThat(csrfReq.getSession(false)).isNull();
        assertThat(csrfResp.getBody().toString()).contains("CSRF_REJECTED").contains("href=\"/login\"");

        MockHttpServletRequest cancelledReq = new MockHttpServletRequest("GET", "/login/oauth2/code/mock");
        cancelledReq.addPreferredLocale(Locale.ENGLISH);
        ResponseEntity<Object> cancelledResp = pages.oidcForbidden(cancelledReq,
                new OAuth2AuthenticationException(new OAuth2Error("access_denied", "user cancelled", null)));
        assertThat(cancelledResp.getStatusCode().value()).isEqualTo(403);
        assertThat(cancelledResp.getBody().toString()).contains("OIDC_CANCELLED").contains("cancelled");

        MockHttpServletRequest unverifiedReq = new MockHttpServletRequest("GET", "/login/oauth2/code/mock");
        unverifiedReq.addPreferredLocale(Locale.ENGLISH);
        ResponseEntity<Object> unverifiedResp = pages.oidcForbidden(unverifiedReq,
                new OAuth2AuthenticationException(new OAuth2Error("email_unverified", "unverified", null)));
        assertThat(unverifiedResp.getStatusCode().value()).isEqualTo(403);
        assertThat(unverifiedResp.getBody().toString()).contains("OIDC_EMAIL_UNVERIFIED").contains("verified email");
    }

    @Test
    @DisplayName("Admin JS scripts contain zero empty catch blocks and zero parameterless catch blocks")
    void adminScriptsContainNoEmptyOrParameterlessCatch() throws IOException {
        Path jsDir = Path.of("src/main/resources/static/js");
        Pattern emptyCatch = Pattern.compile("catch\\s*(?:\\([^)]*\\))?\\s*\\{\\s*(?:/\\*[^*]*\\*/\\s*)?\\}");
        Pattern bareCatch = Pattern.compile("\\bcatch\\s*\\{");
        for (String name : List.of("admin-ui.js", "admin-navigation.js", "admin-shell.js", "theme-init.js",
                "passkey.js")) {
            String src = Files.readString(jsDir.resolve(name), StandardCharsets.UTF_8);
            assertThat(emptyCatch.matcher(src).find()).as("empty catch in " + name).isFalse();
            assertThat(bareCatch.matcher(src).find()).as("parameterless catch in " + name).isFalse();
        }
    }

    @Test
    @DisplayName("Destructive revoke/retire/prune console forms carry confirmation dialog metadata")
    void destructiveFormsCarryConfirmationMetadata() throws IOException {
        Path tplDir = Path.of("src/main/resources/templates");
        for (String tpl : List.of("project-ci.html", "rule-sets.html", "passkeys.html", "sessions.html",
                "oauth.html")) {
            String html = Files.readString(tplDir.resolve(tpl), StandardCharsets.UTF_8);
            assertThat(html).as("data-confirm-title in " + tpl).contains("data-confirm-title=");
        }
    }

    private static SecurityErrorPages createPages() {
        ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setCharacterEncoding("UTF-8");
        SpringTemplateEngine engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        ResourceBundleMessageSource messages = new ResourceBundleMessageSource();
        messages.setBasename("messages/admin");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);
        return new SecurityErrorPages(engine, messages, new AcceptHeaderLocaleResolver());
    }
}
