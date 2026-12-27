// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.attoparser.ParseException;
import org.attoparser.config.ParseConfiguration;
import org.attoparser.dom.DOMMarkupParser;
import org.attoparser.dom.Element;
import org.attoparser.dom.INestableNode;
import org.attoparser.dom.INode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
    private static final Pattern DESTRUCTIVE = Pattern.compile("revoke|retire|prune|clear|delete|revert|remove|destroy",
            Pattern.CASE_INSENSITIVE);
    /** A number of characters that takes more than a stray key: ten or more. */
    private static final Pattern LONG_ENOUGH = Pattern.compile("[1-9]\\d+");
    /** A call of a fragment: group 1 is its template, group 2 its name. */
    private static final Pattern INCLUDED = Pattern.compile("~\\{\\s*([\\w-]+)\\s*::\\s*(\\w+)");
    private static final List<String> CONFIRMATION = List.of("data-confirm-title", "data-confirm-body", "data-confirm-submit");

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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7075")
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
            ScriptSource src = new ScriptSource(Files.readString(script, StandardCharsets.UTF_8));
            caught += src.catches();
            src.silentCatches().forEach(body -> swallowed.add(jsDir.relativize(script) + ": " + body));
        }
        assertThat(caught).as("catch blocks found").isGreaterThan(10);
        assertThat(swallowed).isEmpty();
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
    @DisplayName("every table of the pages is told by its name: its wrap is a region with a name that the keyboard can reach, "
            + "and the table has a caption")
    void everyTableIsANamedRegionWithACaption() throws IOException {
        Pattern table = Pattern.compile("(<div\\b(?:[^>\"]|\"[^\"]*\")*>)?\\s*(?:<!--/\\*@thymesVar[^>]*>[^>]*\\*/-->\\s*)?<table\\b(?:[^>\"]|\"[^\"]*\")*>(.*?)</table>",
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7079")
    @Test
    @DisplayName("no admin script holds a version of the product: the pages give it, so a release changes it in one place")
    void adminScriptsHoldNoProductVersion() throws IOException {
        Pattern version = Pattern.compile("[\"'`]v?\\d+\\.\\d+\\.\\d+[\"'`]");
        List<String> held = new ArrayList<>();
        try (Stream<Path> files = Files.list(Path.of("src/main/resources/static/js/admin"))) {
            for (Path script : files.filter(path -> path.toString().endsWith(".js")).sorted().toList()) {
                String src = new ScriptSource(Files.readString(script, StandardCharsets.UTF_8)).withoutComments();
                version.matcher(src).results().forEach(found -> held.add(script.getFileName() + ": " + found.group()));
            }
        }
        assertThat(held).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5811")
    @Test
    @DisplayName("every form that revokes, retires, prunes, clears, deletes, reverts, removes or destroys something, or "
            + "whose button is a danger button, asks first: in the confirmation dialog, in a dialog of its own, or for a reason to "
            + "be typed")
    void destructiveFormsCarryConfirmationMetadata() throws Exception {
        List<String> unasked = new ArrayList<>();
        int destructive = 0;
        try (Stream<Path> files = Files.list(Path.of("src/main/resources/templates"))) {
            for (Path tpl : files.filter(path -> path.toString().endsWith(".html")).sorted().toList()) {
                String html = Files.readString(tpl, StandardCharsets.UTF_8);
                destructive += destructiveForms(elements(html)).size();
                unasked(html).forEach(form -> unasked.add(tpl.getFileName() + ": " + form));
            }
        }
        assertThat(destructive).as("forms that destroy something").isGreaterThanOrEqualTo(20);
        assertThat(unasked).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7080")
    @ParameterizedTest
    @ValueSource(strings = {
            "<form action='/keys/retire'><button>Go</button></form>",
            "<form th:action='@{/keys/retire}'><button>Go</button></form>",
            "<form action='/keys/remove'><button>Go</button></form>",
            "<form action='/keys'><button th:formaction='@{/keys/destroy}'>Go</button></form>",
            "<form action='/keys'><button formaction='/keys/delete'>Go</button></form>",
            "<form action='/keys'><button th:formaction='@{/keys/delete}'>Go</button></form>",
            "<form action='/keys'><button class='secondary danger-outline'>Go</button></form>",
            "<form id='f' action='/keys'></form><button form='f' class='danger'>Go</button>",
            "<form action='/keys/retire'><input name='reason' required minlength='1'><button>Go</button></form>",
            "<form action='/keys/retire'><input name='label' required minlength='10'><button>Go</button></form>",
            "<form action='/keys/retire'><input name='reason' minlength='10'><button>Go</button></form>",
            "<form action='/keys/retire' data-confirm-title='Sure?'><button>Go</button></form>",
            "<form action='/keys/retire' data-confirm-title='' data-confirm-body='b' data-confirm-submit='c'><button>Go</button></form>",
            "<form action='/keys/retire' data-confirm-title='a' data-confirm-body='b' data-confirm-submit=' '><button>Go</button></form>",
            "<form action='/keys/retire' th:attr='data-confirm-title=,data-confirm-body=#{b},data-confirm-submit=#{c}'></form>",
            "<form action='/keys/retire' th:attr=\"data-confirm-title='',data-confirm-body=#{b},data-confirm-submit=#{c}\"></form>",
            "<form action='/keys/retire'><!-- data-confirm-title= data-confirm-body= data-confirm-submit= --><button>Go</button></form>",
            "<dialog><form action='/keys/retire'><button type='button' data-modal-close>No</button><button>Go</button></form></dialog>",
            "<form action='/keys'><input type='submit' formaction='/keys/delete'></form>",
            "<form action='/keys'><input type='image' class='danger'></form>",
            "<form action='/keys/retire'><input type='hidden' name='reason' required minlength='10'><button>Go</button></form>",
            "<form action='/keys/retire'><input name='reason' required minlength='ten'><button>Go</button></form>",
            "<dialog><button data-modal-close data-initial-focus hidden>No</button><form action='/keys/retire'></form></dialog>",
            "<dialog><form action='/keys/retire'></form><form><button data-modal-close data-initial-focus>No</button></form></dialog>"})
    @DisplayName("a form that destroys something without asking is found, wherever its address and its button stand")
    void theConfirmationCheckFindsAFormThatDoesNotAsk(String html) throws Exception {
        assertThat(unasked(html)).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7081")
    @ParameterizedTest
    @ValueSource(strings = {
            "<form action='/keys'><button>Save</button></form>",
            "<form action='/keys/retire' data-confirm-title='a' data-confirm-body='b' data-confirm-submit='c'><button>Go</button></form>",
            "<form action='/keys/retire' th:attr='data-confirm-title=#{a},data-confirm-body=#{b},data-confirm-submit=#{c}'></form>",
            "<form action='/keys/retire'><input name='reason' required minlength='10'><button>Go</button></form>",
            "<dialog><form action='/keys/retire' data-confirm-form><button>Go</button></form></dialog>",
            "<dialog><button data-modal-close data-initial-focus>No</button><form action='/keys/retire'></form></dialog>"})
    @DisplayName("a form asks first with the confirmation dialog, with a dialog that opens on its cancel button or wants a name "
            + "typed, or with a reason of some length")
    void theConfirmationCheckAcceptsAFormThatAsks(String html) throws Exception {
        assertThat(unasked(html)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7082")
    @Test
    @DisplayName("one error is one alert: the sentence next to an input is described by the input and is no alert "
            + "beside the alert of the form")
    void aFieldErrorIsNoAlertOfItsOwn() throws Exception {
        List<String> twice = new ArrayList<>();
        int sentences = 0;
        try (Stream<Path> files = Files.list(Path.of("src/main/resources/templates"))) {
            for (Path tpl : files.filter(path -> path.toString().endsWith(".html")).sorted().toList()) {
                List<Element> all = elements(Files.readString(tpl, StandardCharsets.UTF_8));
                sentences += fieldErrors(all).size();
                alerting(all).forEach(element -> twice.add(tpl.getFileName() + ": " + element.getAttributeMap()));
            }
        }
        assertThat(sentences).as("sentences next to an input").isGreaterThan(30);
        assertThat(twice).isEmpty();

        for (String alert : List.of("<p class='field-error' role='alert'>x</p>",
                "<p class='field-error other' role='alert'>x</p>", "<p class='other\n field-error' aria-live='assertive'>x</p>")) {
            assertThat(alerting(elements(alert))).as(alert).hasSize(1);
        }
        assertThat(alerting(elements("<p class='field-error other'>x</p><p class='field-errors' role='alert'>x</p>"))).isEmpty();
    }

    /** The sentences next to an input: the elements that have the class {@code field-error}, alone or with other classes. */
    private static List<Element> fieldErrors(List<Element> all) {
        return all.stream().filter(element -> classes(element).anyMatch("field-error"::equals)).toList();
    }

    /** The sentences next to an input that are read out on their own, beside the alert of the form. */
    private static List<Element> alerting(List<Element> all) {
        return fieldErrors(all).stream().filter(element -> "alert".equals(element.getAttributeValue("role"))
                || "assertive".equals(element.getAttributeValue("aria-live"))).toList();
    }

    private static Stream<String> classes(Element element) {
        return Arrays.stream(Objects.requireNonNullElse(element.getAttributeValue("class"), "").split("\\s+"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7966")
    @Test
    @DisplayName("every dialog that a refusal opens again tells it with the one alert that all pages share, which offers the latest "
            + "content after a change of somebody else and makes the dialog ask before it is closed; no dialog has an alert of its own")
    void everyDialogTellsItsRefusalWithTheSharedAlert() throws Exception {
        List<String> ownWay = new ArrayList<>();
        int dialogs = 0;
        try (Stream<Path> files = Files.list(Path.of("src/main/resources/templates"))) {
            for (Path tpl : files.filter(path -> path.toString().endsWith(".html")).sorted().toList()) {
                List<Element> all = elements(Files.readString(tpl, StandardCharsets.UTF_8));
                dialogs += Math.toIntExact(all.stream().filter(FormRecoveryAndSecurityHtmlTest::opensOnLoad).count());
                dialogsWithAnAlertOfTheirOwn(all).forEach(id -> ownWay.add(tpl.getFileName() + "#" + id));
            }
        }
        assertThat(dialogs).as("dialogs that open with the page").isGreaterThanOrEqualTo(25);
        assertThat(ownWay).isEmpty();

        String shared = "<div th:replace='~{fragments :: refusal(${latestHref})}'></div>";
        String own = "<p class='alert alert-danger' role='alert' th:text='${formErrorDetail}'></p>";
        String status = "<p class='alert alert-danger' role='alert' data-modal-status hidden></p>";
        String dialog = "<dialog id='d' th:attr='data-open-on-load=${form != null}'>%s</dialog>";
        for (String body : List.of(own, shared + own, status, "<p>x</p>")) {
            assertThat(dialogsWithAnAlertOfTheirOwn(elements(dialog.formatted(body)))).as(body).containsExactly("d");
        }
        assertThat(dialogsWithAnAlertOfTheirOwn(elements(dialog.formatted(shared + status)))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8021")
    @Test
    @DisplayName("the alert of a refusal leads back to the tab, the filters and the place of the list that its form came from, on every "
            + "page whose forms send them")
    void theAlertLeadsBackToWhereTheFormCameFrom() throws Exception {
        Pattern fixedPlace = Pattern.compile("fragments :: refusal\\((@\\{/[^)]*)\\)");
        List<String> lost = new ArrayList<>();
        try (Stream<Path> files = Files.list(Path.of("src/main/resources/templates"))) {
            for (Path tpl : files.filter(path -> path.toString().endsWith(".html")).sorted().toList()) {
                String html = Files.readString(tpl, StandardCharsets.UTF_8);
                if (html.contains("name=\"returnTo\"")) {
                    fixedPlace.matcher(html).results().forEach(found -> lost.add(tpl.getFileName() + ": " + found.group(1)));
                }
            }
        }
        assertThat(lost).isEmpty();
        assertThat("~{fragments :: refusal(@{/oauth})}").containsPattern(fixedPlace);
        assertThat("~{fragments :: refusal(@{${returnTo}})}").doesNotContainPattern(fixedPlace);
    }

    private static boolean opensOnLoad(Element element) {
        return named(element, "dialog") && (element.hasAttribute("data-open-on-load")
                || Objects.requireNonNullElse(element.getAttributeValue("th:attr"), "").contains("data-open-on-load="));
    }

    /** The dialogs that open with the page and do not tell a refusal with the shared alert, or not only with it. */
    private static List<String> dialogsWithAnAlertOfTheirOwn(List<Element> all) {
        return all.stream().filter(FormRecoveryAndSecurityHtmlTest::opensOnLoad).filter(dialog -> {
            List<Element> parts = withIncluded(all.stream().filter(element -> inside(element, dialog)).toList());
            boolean shared = parts.stream().anyMatch(part -> Objects.requireNonNullElse(part.getAttributeValue("th:replace"), "")
                    .contains("fragments :: refusal("));
            boolean own = parts.stream().anyMatch(part -> Objects.requireNonNullElse(part.getAttributeValue("class"), "")
                    .contains("alert-danger") && !part.hasAttribute("data-modal-status"));
            return !shared || own;
        }).map(dialog -> dialog.getAttributeValue("id")).toList();
    }

    /**
     * The elements of a dialog with those of the fragments it includes (a card of a record stands in its dialog that way); the
     * shared alert itself is not followed, so that it counts as the call of it.
     */
    private static List<Element> withIncluded(List<Element> parts) {
        List<Element> all = new ArrayList<>(parts);
        for (Element part : parts) {
            Matcher call = INCLUDED.matcher(Objects.requireNonNullElse(part.getAttributeValue("th:replace"), ""));
            if (call.find() && !"refusal".equals(call.group(2))) {
                all.addAll(withIncluded(fragment(call.group(1), call.group(2))));
            }
        }
        return all;
    }

    private static List<Element> fragment(String template, String name) {
        try {
            List<Element> all = elements(Files.readString(Path.of("src/main/resources/templates", template + ".html"),
                    StandardCharsets.UTF_8));
            return all.stream().filter(element -> {
                String declared = Objects.requireNonNullElse(element.getAttributeValue("th:fragment"), "");
                return declared.equals(name) || declared.startsWith(name + "(");
            }).findFirst().map(root -> all.stream().filter(element -> element == root || inside(element, root)).toList())
                    .orElseThrow(() -> new IllegalStateException("no fragment " + name + " in " + template));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (ParseException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<Element> destructiveForms(List<Element> all) {
        return all.stream().filter(element -> named(element, "form")).filter(form -> {
            List<Element> submits = all.stream().filter(element -> submits(element)
                    && (inside(element, form) || element.hasAttribute("form")
                    && Objects.equals(element.getAttributeValue("form"), form.getAttributeValue("id")))).toList();
            return destroys(form, "action") || submits.stream().anyMatch(button -> destroys(button, "formaction")
                    || classes(button).anyMatch(name -> name.startsWith("danger")));
        }).toList();
    }

    /** The forms of a page that destroy something and send it without a question. */
    private static List<String> unasked(String html) throws ParseException {
        List<Element> all = elements(html);
        List<String> unasked = new ArrayList<>();
        for (Element form : destructiveForms(all)) {
            boolean confirmed = CONFIRMATION.stream().allMatch(name -> says(form, name));
            boolean typed = all.stream().anyMatch(field -> inside(field, form)
                    && "reason".equals(field.getAttributeValue("name")) && field.hasAttribute("required") && shown(field)
                    && LONG_ENOUGH.matcher(Objects.requireNonNullElse(field.getAttributeValue("minlength"), "")).matches());
            boolean dialog = all.stream().anyMatch(element -> named(element, "dialog") && inside(form, element)
                    && (form.hasAttribute("data-confirm-form") || all.stream().anyMatch(button -> inside(button, element)
                    && shown(button) && !inAnotherForm(button, form, all)
                    && button.hasAttribute("data-modal-close") && button.hasAttribute("data-initial-focus"))));
            if (!confirmed && !typed && !dialog) {
                unasked.add("form " + form.getAttributeMap());
            }
        }
        return unasked;
    }

    /** Whether {@code form} gives a text to {@code name}: the browser asks under a general title when the text is blank. */
    private static boolean says(Element form, String name) {
        String fixed = Objects.requireNonNullElse(form.getAttributeValue(name), "");
        String computed = Objects.requireNonNullElse(form.getAttributeValue("th:attr"), "");
        return !fixed.isBlank() || Pattern.compile("(?:^|,)\\s*" + name + "=\\s*(?!''\\s*(?:,|$))[^\\s,]").matcher(computed).find();
    }

    /** Whether the element sends its form: a button that is not said to be a plain one, or an input of such a type. */
    private static boolean submits(Element element) {
        String type = Objects.requireNonNullElse(element.getAttributeValue("type"), "").toLowerCase(Locale.ROOT);
        return named(element, "button") && !Set.of("button", "reset").contains(type)
                || named(element, "input") && Set.of("submit", "image").contains(type);
    }

    /** Whether the reader gets to see the element: neither it nor what it stands in is hidden. */
    private static boolean shown(Element element) {
        for (INode at = element; at != null; at = at.getParent()) {
            if (at instanceof Element part && (part.hasAttribute("hidden")
                    || named(part, "input") && "hidden".equalsIgnoreCase(part.getAttributeValue("type")))) {
                return false;
            }
        }
        return true;
    }

    /** Whether the button belongs to another form of the same dialog: it says nothing about {@code form}. */
    private static boolean inAnotherForm(Element button, Element form, List<Element> all) {
        return all.stream().anyMatch(other -> other != form && named(other, "form") && inside(button, other));
    }

    private static boolean destroys(Element element, String attribute) {
        return Stream.of(attribute, "th:" + attribute).map(element::getAttributeValue)
                .anyMatch(address -> address != null && DESTRUCTIVE.matcher(address).find());
    }

    private static boolean named(Element element, String name) {
        return name.equalsIgnoreCase(element.getElementName());
    }

    private static boolean inside(INode node, Element ancestor) {
        for (INode at = node.getParent(); at != null; at = at.getParent()) {
            if (at == ancestor) {
                return true;
            }
        }
        return false;
    }

    private static List<Element> elements(String html) throws ParseException {
        List<Element> found = new ArrayList<>();
        collect(new DOMMarkupParser(ParseConfiguration.htmlConfiguration()).parse(html), found);
        return found;
    }

    private static void collect(INestableNode parent, List<Element> found) {
        for (Element child : parent.getChildrenOfType(Element.class)) {
            found.add(child);
            collect(child, found);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7083")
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
