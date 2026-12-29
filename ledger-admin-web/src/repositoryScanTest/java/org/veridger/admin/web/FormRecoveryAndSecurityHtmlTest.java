// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.i18n.AcceptHeaderLocaleResolver;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.page.PageRenderer;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.rule.AttributeFormat;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.AuthorId;

@VeridgerKind("UNIT")
class FormRecoveryAndSecurityHtmlTest {

    private static final Path SCREENS = Path.of("frontend", "src");
    /** A block or line comment of a TypeScript source; a "//" after a colon is that of an address. */
    private static final Pattern COMMENT = Pattern.compile("/\\*(?s:.*?)\\*/|(?<![:\\\\])//[^\\n]*");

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
    @DisplayName("a refusal before the dispatcher is answered with the error page: its status, code and detail in the language "
            + "of the request, not stored, and without creating a session")
    void securityErrorPagesRenderSessionFreeHtml403() {
        ResourceBundleMessageSource messages = new ResourceBundleMessageSource();
        messages.setBasenames("messages/ledger-errors", "messages/admin");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);
        AcceptHeaderLocaleResolver locales = new AcceptHeaderLocaleResolver();
        locales.setSupportedLocales(List.of(Locale.ENGLISH, Locale.KOREAN));
        locales.setDefaultLocale(Locale.ENGLISH);
        List<Map<String, Object>> told = new ArrayList<>();
        PageRenderer renderer = mock(PageRenderer.class);
        when(renderer.render(eq("error"), anyMap(), any(), any())).thenAnswer(call -> {
            Map<String, Object> model = new LinkedHashMap<>(call.getArgument(1));
            told.add(model);
            return new PageRenderer.Rendered(MediaType.TEXT_HTML, new HttpHeaders(), "<!DOCTYPE html>");
        });
        SecurityErrorPages pages = new SecurityErrorPages(renderer, messages, locales);

        MockHttpServletRequest csrfReq = new MockHttpServletRequest("POST", "/login");
        csrfReq.addPreferredLocale(Locale.KOREAN);
        ResponseEntity<Object> csrfResp = pages.csrfForbidden(csrfReq);
        assertThat(csrfResp.getStatusCode().value()).isEqualTo(403);
        assertThat(csrfResp.getHeaders().getContentType()).asString().startsWith("text/html");
        assertThat(csrfReq.getSession(false)).isNull();
        assertThat(told.getLast()).containsEntry("status", 403).containsEntry("code", "CSRF_REJECTED")
                .containsEntry("detail", messages.getMessage(AdminCode.CSRF_REJECTED.messageKey(), null, Locale.KOREAN));

        MockHttpServletRequest unauthorized = new MockHttpServletRequest("GET", "/projects");
        unauthorized.addPreferredLocale(Locale.ENGLISH);
        ResponseEntity<Object> unauthorizedResp = pages.refused(unauthorized, 401, "UNAUTHORIZED", null);
        assertThat(unauthorizedResp.getStatusCode().value()).isEqualTo(401);
        assertThat(unauthorizedResp.getHeaders().getCacheControl()).contains("no-store");
        assertThat(told.getLast()).containsEntry("status", 401).containsEntry("code", "UNAUTHORIZED")
                .containsEntry("detail", messages.getMessage("error.page.title", null, Locale.ENGLISH));
        assertThat(unauthorized.getSession(false)).isNull();

        ResponseEntity<Object> tooLarge = pages.refused(unauthorized, 413, "PAYLOAD_TOO_LARGE", "The request is too large.");
        assertThat(tooLarge.getStatusCode().value()).isEqualTo(413);
        assertThat(told.getLast()).containsEntry("code", "PAYLOAD_TOO_LARGE")
                .containsEntry("detail", "The request is too large.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7075")
    @Test
    @DisplayName("every catch block of the screens takes the failure and logs it or throws it on: none is swallowed")
    void screensSwallowNoFailure() throws IOException {
        Pattern handler = Pattern.compile("(?<![\\w$])catch\\s*+(?:\\([^)]*+\\)\\s*+)?+\\{|\\.catch\\(");
        List<String> swallowed = new ArrayList<>();
        int caught = 0;
        for (Map.Entry<Path, String> screen : screens().entrySet()) {
            String source = screen.getValue();
            Matcher found = handler.matcher(source);
            while (found.find()) {
                caught++;
                // the check reads JavaScript, not JSX, so it gets the handler alone
                String alone = "load()" + (found.group().startsWith(".") ? "" : "; try { a(); } ")
                        + source.substring(found.start(), closing(source, found.end() - 1) + 1)
                        + (found.group().startsWith(".") ? ";" : "");
                new ScriptSource(alone).silentCatches().forEach(body -> swallowed.add(screen.getKey() + ": " + body));
            }
        }
        assertThat(caught).as("catch blocks found").isGreaterThan(5);
        assertThat(swallowed).isEmpty();
    }

    /** The place of the bracket that closes the one at {@code open}. */
    private static int closing(String source, int open) {
        int depth = 0;
        for (int at = open; at < source.length(); at++) {
            depth += switch (source.charAt(at)) {
                case '(', '{' -> 1;
                case ')', '}' -> -1;
                default -> 0;
            };
            if (depth == 0) {
                return at;
            }
        }
        throw new IllegalStateException("a handler is never closed: " + source.substring(open));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7076")
    @ParameterizedTest
    @ValueSource(strings = {
            "try { a(); } catch (e) {" + "}",
            "try { a(); } catch (e) { /* console.error(e) */ }",
            "try { a(); } catch (e) {\n  // throw e;\n  show();\n}",
            "try { a(); } catch { console.error('failed'); }",
            "try { a(); } catch (e) { if (e) { return; } console.error('failed', e); }",
            "try { a(); } catch (e) { if (e.stale) { return; } console.error('failed', e); }",
            "try { a(); } catch (e) { if (e instanceof Error) { return; } console.error('failed', e); }",
            "try { a(); } catch (e) { if (e.name === 'AbortError') { return; } console.error('failed', e); }",
            "try { a(); } catch (e) { if (busy) { console.error('failed', e); } }",
            "try { a(); } catch (e) { show('throw away'); }",
            "try { a(); } catch (e) { return; console.error('failed', e); }",
            "try { a(); } catch (e) { console.error('failed e'); }",
            "try { a(); } catch (e) { console.error(`failed e`); }",
            "try { a(); } catch (e) { console.error('failed', o.e); }",
            "try { a(); } catch ({ message }) { console.error('failed', message); }",
            "const r = /a\\/\\/b/; try { a(); } catch (e) {" + "}",
            "const open = '/*'; try { a(); } catch (e) {" + "} const close = '*/';",
            "const text = `${b(`}`)}`; try { a(); } catch (e) { show(e); }",
            "load().catch(() => null);",
            "load().catch(e => null);",
            "load().catch((e) => { show(e); });",
            "try { a(); } catch (e) { if (e.aborted) { return; } console.error('failed', e); }",
            "try { a(); } catch (e) { if (window.aborted) { return; } console.error('failed', e); }",
            "try { a(); } catch (e) { if (x.aborted && y) { return; } console.error('failed', e); }",
            "try { a(); } catch (e) { if (e instanceof Object) { return; } console.error('failed', e); }",
            "try { a(); } catch (e) { if (e instanceof DOMException) { return; } console.error('failed', e); }",
            "try { a(); } catch (e) { if (alwaysRefused(e)) { return; } console.error('failed', e); }",
            "try { a(); } catch (e) { if (stale()) { return; } console.error('failed', e); }",
            "const stale = () => true; try { a(); } catch (e) { if (stale()) { return; } console.error('failed', e); }",
            "try { a(); } catch (e) { if (x !== request) { return; } console.error('failed', e); }",
            "try { a(); } catch (e) { do { return; } while (0); console.error('failed', e); }",
            "if (a) /\"/.test(b); try { c(); } catch (e) {" + "}"})
    @DisplayName("a failure is swallowed when a way through its handler neither logs the failure itself nor throws, whatever the "
            + "texts and comments around it look like")
    void theCatchCheckFindsASwallowedFailure(String script) {
        assertThat(new ScriptSource(script).silentCatches()).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7077")
    @ParameterizedTest
    @ValueSource(strings = {
            "try { a(); } catch (e) { console.error('failed', e); }",
            "try { a(); } catch (e) { const brace = '}'; console.error('failed', e); }",
            "try { a(); } catch (e) { console.warn(`failed ${b}`, e); show(); }",
            "try { a(); } catch (e) { if (b) { console.error('one', e); } else { throw e; } }",
            "try { a(); } catch (e) { if (e instanceof URIError) { return b; } throw e; }",
            "try { a(); } catch (e) { if (!(e instanceof SyntaxError)) { throw e; } console.error('failed', e); }",
            "try { a(); } catch (e) { if (call.signal.aborted && e?.name === 'AbortError') { return; } console.error('failed', e); }",
            "load().catch((e) => console.error('failed', e));",
            "load().catch(e => { throw e; });",
            "const word = 'catch (e) {" + "}';",
            "function refused(x) { return x instanceof DOMException && (x.name === 'SecurityError' || x.name === 'DataError'); } "
                    + "try { a(); } catch (e) { if (!refused(e)) { console.error('failed', e); } }",
            "const stale = () => signal.aborted || pendingTrigger !== trigger || (details && !dialog.open); "
                    + "try { a(); } catch (e) { if (stale()) { return; } console.error('failed', e); }",
            "try { a(); } catch (e) { if (e instanceof DOMException && e.name === 'SecurityError') { return; } throw e; }",
            "try { a(); } catch (e) { if (pending !== request || request.controller.signal.aborted) { return; } throw e; }",
            "if (a) /\"/.test(b); try { c(); } catch (e) { console.error('failed', e); }"})
    @DisplayName("a failure is told when every way through its handler logs it or throws, or names the one failure it expects")
    void theCatchCheckAcceptsAToldFailure(String script) {
        assertThat(new ScriptSource(script).silentCatches()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7078")
    @Test
    @DisplayName("every table of the screens is told by its name: it has a caption")
    void everyTableHasACaption() throws IOException {
        Pattern table = Pattern.compile("<table\\b.*?</table>", Pattern.DOTALL);
        List<String> unnamed = new ArrayList<>();
        int tables = 0;
        for (Map.Entry<Path, String> screen : screens().entrySet()) {
            Matcher found = table.matcher(screen.getValue());
            while (found.find()) {
                tables++;
                if (!found.group().contains("<caption")) {
                    unnamed.add(screen.getKey().toString());
                }
            }
        }
        assertThat(tables).as("tables found").isPositive();
        assertThat(unnamed).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7079")
    @Test
    @DisplayName("no screen holds a version of the product: the server gives it, so a release changes it in one place")
    void screensHoldNoProductVersion() throws IOException {
        Pattern version = Pattern.compile("[\"'`]v?\\d+\\.\\d+\\.\\d+[\"'`]");
        List<String> held = new ArrayList<>();
        screens().forEach((file, source) -> version.matcher(source).results()
                .forEach(found -> held.add(file + ": " + found.group())));
        assertThat(held).isEmpty();
    }

    /** An address whose request destroys something, as a literal of a source. */
    private static final Pattern DESTRUCTIVE = Pattern.compile(
            "[\"'`]/[^\"'`\\s]*(?:revoke|retire|prune|clear|delete|revert|remove|destroy)[^\"'`\\s]*[\"'`]");
    /** What stands before the address of a form that asks first: a question, or the dialog that wants a name typed. */
    private static final Pattern ASKING = Pattern.compile(
            "(?:(?<![\\w$])action:|(?<![\\w$])ask\\(\\s*\"\\w+\",|<TypedConfirm\\s+action=)\\s*$");
    /** The form of a page; it asks first when its source puts it into a dialog. */
    private static final Pattern PAGE_FORM = Pattern.compile("(?<![\\w$])usePageForm\\(\\s*$");

    /** The destructive requests of a source that are sent without a question. */
    private static List<String> unasked(String source) {
        return DESTRUCTIVE.matcher(source).results().filter(address -> {
            String before = source.substring(0, address.start());
            return !ASKING.matcher(before).find()
                    && !(PAGE_FORM.matcher(before).find() && source.contains("<Dialog"));
        }).map(MatchResult::group).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5811")
    @Test
    @DisplayName("every request of the screens that revokes, retires, prunes, clears, deletes, reverts, removes or destroys "
            + "something asks first: in a question, in a dialog of its own, or for a name to be typed")
    void destructiveRequestsAskFirst() throws IOException {
        List<String> unasked = new ArrayList<>();
        int destructive = 0;
        for (Map.Entry<Path, String> screen : screens().entrySet()) {
            destructive += (int) DESTRUCTIVE.matcher(screen.getValue()).results().count();
            unasked(screen.getValue()).forEach(address -> unasked.add(screen.getKey() + ": " + address));
        }
        assertThat(destructive).as("requests that destroy something").isGreaterThanOrEqualTo(14);
        assertThat(unasked).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7080")
    @ParameterizedTest
    @ValueSource(strings = {
            "router.post(\"/keys/retire\")",
            "form.post('/keys/delete')",
            "router.delete(`/keys/${id}/remove`)",
            "<form action=\"/keys/destroy\">",
            "const form = usePageForm(\"/keys/revoke\", {});",
            "fetch(\"/keys/prune\", { method: \"POST\" })"})
    @DisplayName("a request that destroys something without asking is found")
    void theConfirmationCheckFindsARequestThatDoesNotAsk(String source) {
        assertThat(unasked(source)).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7081")
    @ParameterizedTest
    @ValueSource(strings = {
            "usePageForm(\"/keys\", {})",
            "confirm.ask({ action: \"/keys/retire\" })",
            "ask(\"clear\", \"/keys/clear\")",
            "<TypedConfirm action=\"/keys/revoke\" />",
            "const form = usePageForm(\"/keys/delete\", {}); return <Dialog open />;"})
    @DisplayName("a request asks first with a question, with the dialog that wants a name typed, or from a form in a dialog")
    void theConfirmationCheckAcceptsARequestThatAsks(String source) {
        assertThat(unasked(source)).isEmpty();
    }

    /** The sources of the screens without their comments. */
    private static Map<Path, String> screens() throws IOException {
        Map<Path, String> sources = new LinkedHashMap<>();
        try (Stream<Path> files = Files.walk(SCREENS)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".ts") || path.toString().endsWith(".tsx"))
                    .sorted().toList()) {
                sources.put(file, COMMENT.matcher(Files.readString(file, StandardCharsets.UTF_8)).replaceAll(" "));
            }
        }
        assertThat(sources).as("sources of the screens").isNotEmpty();
        return sources;
    }
}
