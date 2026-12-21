// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.i18n.AcceptHeaderLocaleResolver;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.AuthorId;

class FormRecoveryAndSecurityHtmlTest {

    /** The main action of the page of a refusal when it leads to the sign-in, and when it leads to the start page. */
    private static final String SIGN_IN_ACTION = "<a class=\"button\" href=\"/login\">";
    private static final String START_ACTION = "<a class=\"button\" href=\"/\">";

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
    @DisplayName("SecurityErrorPages renders a refusal as HTML with its status without creating a session: a missing "
            + "sign-in leads to the sign-in, and the back button goes back in the history")
    void securityErrorPagesRenderSessionFreeHtml403() {
        SecurityErrorPages pages = createPages();

        MockHttpServletRequest csrfReq = new MockHttpServletRequest("POST", "/login");
        csrfReq.addPreferredLocale(Locale.KOREAN);
        ResponseEntity<Object> csrfResp = pages.csrfForbidden(csrfReq);
        assertThat(csrfResp.getStatusCode().value()).isEqualTo(403);
        assertThat(csrfResp.getHeaders().getContentType()).asString().startsWith("text/html");
        assertThat(csrfReq.getSession(false)).isNull();
        assertThat(csrfResp.getBody()).asString().contains("CSRF_REJECTED").contains(SIGN_IN_ACTION);
        assertThat(csrfResp.getBody()).asString().contains("data-go-back").doesNotContain("class=\"button secondary\" href");

        MockHttpServletRequest unauthorized = new MockHttpServletRequest("GET", "/projects");
        unauthorized.addPreferredLocale(Locale.ENGLISH);
        ResponseEntity<Object> unauthorizedResp = pages.refused(unauthorized, 401, "UNAUTHORIZED", null);
        assertThat(unauthorizedResp.getStatusCode().value()).isEqualTo(401);
        assertThat(unauthorizedResp.getHeaders().getCacheControl()).contains("no-store");
        assertThat(unauthorizedResp.getBody()).asString().contains("UNAUTHORIZED").contains(SIGN_IN_ACTION);
        assertThat(unauthorized.getSession(false)).isNull();

        // the main action of a signed-in CSRF rejection on a page of the console is the start page; on /login/ott, and for
        // an anonymous request, it is the sign-in
        var prevAuth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        try {
            org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                    new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                            "owner", "n/a", List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_OWNER"))));
            MockHttpServletRequest appCsrf = new MockHttpServletRequest("POST", "/projects");
            appCsrf.addPreferredLocale(Locale.ENGLISH);
            assertThat(pages.csrfForbidden(appCsrf).getBody()).asString().contains(START_ACTION)
                    .doesNotContain(SIGN_IN_ACTION);
            // a missing sign-in leads to the sign-in even for a signed-in session
            assertThat(pages.refused(appCsrf, 401, "UNAUTHORIZED", null).getBody()).asString().contains(SIGN_IN_ACTION);
            // any other refusal of a signed-in session keeps its status, its code and its detail, and leads to the start
            ResponseEntity<Object> tooLarge = pages.refused(appCsrf, 413, "PAYLOAD_TOO_LARGE", "The request is too large.");
            assertThat(tooLarge.getStatusCode().value()).isEqualTo(413);
            assertThat(tooLarge.getBody()).asString().contains("PAYLOAD_TOO_LARGE", "The request is too large.",
                    START_ACTION);

            MockHttpServletRequest ottCsrf = new MockHttpServletRequest("POST", "/login/ott");
            ottCsrf.addPreferredLocale(Locale.ENGLISH);
            assertThat(pages.csrfForbidden(ottCsrf).getBody()).asString().contains(SIGN_IN_ACTION)
                    .doesNotContain(START_ACTION);

            org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                    new org.springframework.security.authentication.AnonymousAuthenticationToken(
                            "k", "anon", List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ANONYMOUS"))));
            assertThat(pages.csrfForbidden(appCsrf).getBody()).asString().contains(SIGN_IN_ACTION)
                    .doesNotContain(START_ACTION);
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(prevAuth);
        }
    }

    @Test
    @DisplayName("Admin JS scripts contain zero empty catch blocks and zero parameterless catch blocks")
    void adminScriptsContainNoEmptyOrParameterlessCatch() throws IOException {
        Path jsDir = Path.of("src/main/resources/static/js");
        List<Path> scripts;
        try (Stream<Path> files = Files.walk(jsDir)) {
            scripts = files.filter(path -> path.toString().endsWith(".js") && !path.startsWith(jsDir.resolve("vendor")))
                    .sorted().toList();
        }
        assertThat(scripts).as("scripts of the application").isNotEmpty();
        for (Path script : scripts) {
            String name = jsDir.relativize(script).toString();
            String src = Files.readString(script, StandardCharsets.UTF_8);
            assertThat(hasEmptyCatch(src)).as("empty catch in " + name).isFalse();
            assertThat(hasParameterlessCatch(src)).as("parameterless catch in " + name).isFalse();
        }
    }

    private static boolean hasParameterlessCatch(String src) {
        int idx = 0;
        while ((idx = src.indexOf("catch", idx)) >= 0) {
            boolean leftBoundary = idx == 0 || !Character.isJavaIdentifierPart(src.charAt(idx - 1));
            int after = idx + 5;
            boolean rightBoundary = after >= src.length() || !Character.isJavaIdentifierPart(src.charAt(after));
            if (leftBoundary && rightBoundary) {
                int p = skipWhitespace(src, after);
                if (p < src.length() && src.charAt(p) == '{') {
                    return true;
                }
            }
            idx = after;
        }
        return false;
    }

    private static boolean hasEmptyCatch(String src) {
        int idx = 0;
        while ((idx = src.indexOf("catch", idx)) >= 0) {
            boolean leftBoundary = idx == 0 || !Character.isJavaIdentifierPart(src.charAt(idx - 1));
            int after = idx + 5;
            boolean rightBoundary = after >= src.length() || !Character.isJavaIdentifierPart(src.charAt(after));
            if (leftBoundary && rightBoundary) {
                int p = skipWhitespace(src, after);
                if (p < src.length() && src.charAt(p) == '(') {
                    int close = src.indexOf(')', p + 1);
                    if (close < 0) {
                        return false;
                    }
                    p = skipWhitespace(src, close + 1);
                }
                if (p < src.length() && src.charAt(p) == '{') {
                    int body = skipWhitespaceAndComments(src, p + 1);
                    if (body < src.length() && src.charAt(body) == '}') {
                        return true;
                    }
                }
            }
            idx = after;
        }
        return false;
    }

    private static int skipWhitespace(String s, int pos) {
        int i = pos;
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int skipWhitespaceAndComments(String s, int pos) {
        int i = skipWhitespace(s, pos);
        while (i + 1 < s.length() && s.charAt(i) == '/' && s.charAt(i + 1) == '*') {
            int end = s.indexOf("*/", i + 2);
            if (end < 0) {
                return s.length();
            }
            i = skipWhitespace(s, end + 2);
        }
        return i;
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

    @Test
    @DisplayName("a dialog that would open with the focus on its submit (nothing to type into), or on a one-line input "
            + "that Enter submits while the submit is dangerous, opens on its cancel button: Enter pressed again never "
            + "sends it")
    void aDangerousDialogOpensOnItsCancelButton() throws IOException {
        Pattern dialog = Pattern.compile("<dialog\\b[^>]*>.*?</dialog>", Pattern.DOTALL);
        Pattern editable = Pattern.compile("<input\\b(?![^>]*type=\"(?:hidden|submit|button)\")[^>]*>|<textarea\\b|<select\\b");
        Pattern dangerousSubmit = Pattern.compile("<button\\b[^>]*type=\"submit\"[^>]*class=\"[^\"]*\\bdanger\\b"
                + "|<button\\b[^>]*class=\"[^\"]*\\bdanger\\b[^\"]*\"[^>]*type=\"submit\"");
        Pattern cancelFirst = Pattern.compile("<button\\b[^>]*data-modal-close[^>]*data-initial-focus"
                + "|<button\\b[^>]*data-initial-focus[^>]*data-modal-close");
        Path tplDir = Path.of("src/main/resources/templates");
        List<String> unguarded = new ArrayList<>();
        try (Stream<Path> files = Files.list(tplDir)) {
            for (Path tpl : files.filter(path -> path.toString().endsWith(".html")).sorted().toList()) {
                Matcher found = dialog.matcher(Files.readString(tpl, StandardCharsets.UTF_8));
                while (found.find()) {
                    String body = found.group();
                    boolean submits = body.contains("type=\"submit\"");
                    // the dialog opens on its first input (modal.js); Enter in a textarea or a select sends nothing
                    Matcher first = editable.matcher(body);
                    boolean hasInput = first.find();
                    boolean enterSubmits = hasInput && first.group().startsWith("<input");
                    boolean risky = !hasInput || (enterSubmits && dangerousSubmit.matcher(body).find());
                    if (submits && risky && !cancelFirst.matcher(body).find()) {
                        Matcher id = Pattern.compile("id=\"([^\"]+)\"").matcher(body);
                        unguarded.add(tpl.getFileName() + "#" + (id.find() ? id.group(1) : "?"));
                    }
                }
            }
        }
        assertThat(unguarded).as("dialogs that open with the focus on their submit").isEmpty();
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
