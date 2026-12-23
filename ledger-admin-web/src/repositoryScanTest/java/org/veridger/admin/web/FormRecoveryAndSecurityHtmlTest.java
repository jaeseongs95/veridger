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
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.AuthorId;

@VeridgerKind("UNIT")
class FormRecoveryAndSecurityHtmlTest {

    /** The main action of the page of a refusal when it leads to the sign-in, and when it leads to the start page. */
    private static final String SIGN_IN_ACTION = "<a class=\"button\" href=\"/login\">";
    private static final String START_ACTION = "<a class=\"button\" href=\"/\">";
    private static final Pattern JS_COMMENT = Pattern.compile("/\\*(?s:.*?)\\*/|(?m)(?<![:\"'])//.*$");
    private static final Pattern CATCH = Pattern.compile("\\bcatch\\s*[({]");
    private static final Pattern CAUGHT_NAME = Pattern.compile("catch\\s*\\(+\\s*(\\w+)\\s*\\)");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5808")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5809")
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
    @DisplayName("every catch block of the admin scripts takes the failure and logs it or throws it on: none is swallowed")
    void adminScriptsSwallowNoFailure() throws IOException {
        Path jsDir = Path.of("src/main/resources/static/js");
        List<Path> scripts;
        try (Stream<Path> files = Files.walk(jsDir)) {
            scripts = files.filter(path -> path.toString().endsWith(".js") && !path.startsWith(jsDir.resolve("vendor")))
                    .sorted().toList();
        }
        assertThat(scripts).as("scripts of the application").isNotEmpty();
        List<String> swallowed = new ArrayList<>();
        int caught = 0;
        for (Path script : scripts) {
            String src = Files.readString(script, StandardCharsets.UTF_8);
            caught += (int) CATCH.matcher(src).results().count();
            silentCatches(src).forEach(body -> swallowed.add(jsDir.relativize(script) + ": " + body));
        }
        assertThat(caught).as("catch blocks found").isGreaterThan(10);
        assertThat(swallowed).isEmpty();
    }

    @Test
    @DisplayName("the check for swallowed failures finds an empty catch, one without the failure, one that only tells the "
            + "reader, and one whose log is a comment; it accepts a log and a throw")
    void theCatchCheckKnowsASwallowedFailure() {
        for (String handler : List.of("", "/* console.error(e) */", "\n  // throw e;\n  show();\n",
                " if (e.name === \"AbortError\") { return; } reportFailure(undefined); ")) {
            assertThat(silentCatches("try { a(); } catch (e) {" + handler + "}")).as(handler).hasSize(1);
        }
        for (String silent : List.of("try { a(); } catch { console.error(\"failed\"); }", "load().catch((e) => { show(e); });")) {
            assertThat(silentCatches(silent)).as(silent).hasSize(1);
        }
        assertThat(silentCatches("try { a(); } catch (e) { if (e.stale) { return; } console.error(\"failed\", e); }")).isEmpty();
        assertThat(silentCatches("try { a(); } catch (e) { if (e instanceof URIError) { return b; } throw e; }")).isEmpty();
    }

    @Test
    @DisplayName("every table of the pages is told by its name: its wrap is a region with a name that the keyboard can reach, "
            + "and the table has a caption")
    void everyTableIsANamedRegionWithACaption() throws IOException {
        Pattern table = Pattern.compile("(<div\\b(?:[^>\"]|\"[^\"]*\")*>)?\\s*<table\\b(?:[^>\"]|\"[^\"]*\")*>(.*?)</table>",
                Pattern.DOTALL);
        List<String> unnamed = new ArrayList<>();
        int tables = 0;
        try (Stream<Path> files = Files.list(Path.of("src/main/resources/templates"))) {
            for (Path tpl : files.filter(path -> path.toString().endsWith(".html")).sorted().toList()) {
                Matcher found = table.matcher(Files.readString(tpl, StandardCharsets.UTF_8));
                while (found.find()) {
                    tables++;
                    String wrap = found.group(1) == null ? "" : found.group(1);
                    boolean region = wrap.contains("role=\"region\"") && wrap.contains("tabindex=\"0\"")
                            && (wrap.contains("aria-label=#{") || wrap.contains("aria-labelledby="));
                    if (!region || !found.group(2).contains("<caption")) {
                        unnamed.add(tpl.getFileName() + ": " + (wrap.isEmpty() ? "no wrap" : wrap.replaceAll("\\s+", " ")));
                    }
                }
            }
        }
        assertThat(tables).as("tables found").isGreaterThan(30);
        assertThat(unnamed).isEmpty();
    }

    @Test
    @DisplayName("no admin script holds a version of the product: the pages give it, so a release changes it in one place")
    void adminScriptsHoldNoProductVersion() throws IOException {
        Pattern version = Pattern.compile("[\"'`]v?\\d+\\.\\d+\\.\\d+[\"'`]");
        List<String> held = new ArrayList<>();
        try (Stream<Path> files = Files.list(Path.of("src/main/resources/static/js/admin"))) {
            for (Path script : files.filter(path -> path.toString().endsWith(".js")).sorted().toList()) {
                String src = JS_COMMENT.matcher(Files.readString(script, StandardCharsets.UTF_8)).replaceAll("");
                version.matcher(src).results().forEach(found -> held.add(script.getFileName() + ": " + found.group()));
            }
        }
        assertThat(held).isEmpty();
    }

    /** The catch blocks of {@code script} (of a try, or of a promise) that neither log nor throw what they caught. */
    private static List<String> silentCatches(String script) {
        String src = JS_COMMENT.matcher(script).replaceAll("");
        List<String> silent = new ArrayList<>();
        Matcher found = CATCH.matcher(src);
        while (found.find()) {
            int open = src.indexOf('{', found.start());
            int end = open;
            int depth = 0;
            do {
                char c = src.charAt(end++);
                depth += c == '{' ? 1 : c == '}' ? -1 : 0;
            } while (depth > 0 && end < src.length());
            String head = src.substring(found.start(), open);
            String body = src.substring(open, end);
            Matcher named = CAUGHT_NAME.matcher(head);
            boolean told = named.find() && Pattern.compile("console\\.(?:error|warn)\\((?:\"[^\"]*\"|`[^`]*`|[^;\"`])*\\b"
                    + named.group(1) + "\\b|\\bthrow\\b").matcher(body).find();
            if (!told) {
                silent.add((head + body).replaceAll("\\s+", " "));
            }
        }
        return silent;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5811")
    @Test
    @DisplayName("every form that revokes, retires, prunes, clears, deletes or reverts something, or whose button is a danger "
            + "button, asks first: in the confirmation dialog, in a dialog of its own, or for a reason to be typed")
    void destructiveFormsCarryConfirmationMetadata() throws IOException {
        Path tplDir = Path.of("src/main/resources/templates");
        Pattern form = Pattern.compile("(<form\\b(?:[^>\"]|\"[^\"]*\")*>)(.*?)</form>", Pattern.DOTALL);
        Pattern destructiveAction = Pattern.compile(
                "th:action=\"[^\"]*(?:revoke|retire|prune|clear|delete|revert)", Pattern.CASE_INSENSITIVE);
        Pattern dangerButton = Pattern.compile("<button\\b(?:[^>\"]|\"[^\"]*\")*\\bclass=\"[^\"]*\\bdanger\\b");
        List<String> unasked = new ArrayList<>();
        int confirmed = 0;
        try (Stream<Path> files = Files.list(tplDir)) {
            for (Path tpl : files.filter(path -> path.toString().endsWith(".html")).sorted().toList()) {
                String html = Files.readString(tpl, StandardCharsets.UTF_8);
                Matcher found = form.matcher(html);
                while (found.find()) {
                    String tag = found.group(1);
                    String before = html.substring(0, found.start());
                    boolean inDialog = before.lastIndexOf("<dialog") > before.lastIndexOf("</dialog>");
                    boolean asks = tag.contains("data-confirm-title=") && tag.contains("data-confirm-body=")
                            && tag.contains("data-confirm-submit=");
                    boolean typed = found.group(2).contains("minlength=");
                    boolean destructive = destructiveAction.matcher(tag).find() || dangerButton.matcher(found.group(2)).find();
                    confirmed += asks ? 1 : 0;
                    if (destructive && !asks && !inDialog && !typed) {
                        unasked.add(tpl.getFileName() + ": " + tag.replaceAll("\\s+", " "));
                    }
                }
            }
        }
        assertThat(confirmed).as("forms with the confirmation dialog").isGreaterThanOrEqualTo(12);
        assertThat(unasked).isEmpty();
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
