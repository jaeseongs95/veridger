// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AttachmentFolders;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.DevToolsBrowser;
import org.veridger.admin.support.FullAdminTest;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.StaticAssets;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.attachment.AttachmentStore;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a form of the console comes back with is where the person can see it and act on it, measured in a real browser engine at
 * the size of a desktop and of a phone screen. The page before the form is sent and the page the application answers are
 * rendered by the application (MockMvc, an owner session); a headless Chrome or Edge opens the first from the disk with the
 * scripts and styles of the application, the person scrolls to a form and sends it, and the in-page navigation gets the
 * rendered answer from a recorded {@code fetch} (nothing is sent) and puts it in place. The scenario then reads where the
 * window is scrolled, which element has the focus and where the result and the input are on the screen.
 *
 * <p>The page loaded without the scripts of the application stands for a browser that runs none: the server sends a saved
 * form back to its result, and a refused one to the page whose wrong input takes the focus.
 */
@VeridgerKind("INT")
@FullAdminTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FormResultFocusScriptTest extends AttachmentFolders {

    private static final List<String> SCRIPTS = List.of(StaticAssets.THEME, StaticAssets.MODULES);
    private static final Pattern RESULTS = Pattern.compile("<pre id=\"afr-results\">(.*?)</pre>", Pattern.DOTALL);
    private static final Pattern APP_SCRIPT = Pattern.compile(
            "<script(?: type=\"module\")? src=\"js/[^\"]+\"(?: defer)?></script>");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** The sizes of the screen the results are measured at. */
    @RequiredArgsConstructor
    enum Screen {
        DESKTOP(1280, 800), PHONE(390, 844);

        final int width;
        final int height;
    }

    /**
     * Runs before every script of the page: {@code fetch} answers the pages of the test in turn (as the redirect or the page the
     * server answered) and records what was sent; the scenario gets its helpers.
     */
    private static final String BEFORE = """
            "use strict";
            window.afr = { sent: [], errors: [] };
            window.addEventListener("error", (event) => { window.afr.errors.push(String(event.message)); });
            window.fetch = (url, options) => {
              const answer = window.afr.answers.shift();
              window.afr.sent.push({ method: (options && options.method) || "GET",
                path: new URL(String(url), window.location.href).pathname });
              return Promise.resolve({ url: window.location.href.split("#")[0], redirected: answer.redirected,
                text: () => Promise.resolve(answer.html) });
            };
            window.afr.q = (selector) => document.querySelector(selector);
            window.afr.pause = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
            window.afr.settled = async () => {
              for (let i = 0; i < 100; i++) {
                await window.afr.pause(20);
                if (document.getElementById("main").getAttribute("aria-busy") === "false") { return; }
              }
              throw new Error("the page was not replaced");
            };
            window.afr.box = (element) => {
              if (!element) { return null; }
              const r = element.getBoundingClientRect();
              return { top: r.top, bottom: r.bottom };
            };
            window.afr.measure = (resultId, fieldId) => {
              const result = document.getElementById(resultId);
              const field = document.getElementById(fieldId);
              return { width: window.innerWidth, height: window.innerHeight, scrollY: window.scrollY,
                bar: document.querySelector(".topbar").getBoundingClientRect().bottom,
                active: document.activeElement ? (document.activeElement.id || document.activeElement.tagName) : null,
                result: window.afr.box(result), role: result ? result.getAttribute("role") : null,
                field: window.afr.box(field), invalid: field ? field.getAttribute("aria-invalid") : null };
            };
            window.afr.send = async (formSelector, fill) => {
              const form = window.afr.q(formSelector);
              fill(form);
              // the server refuses what the checks of the browser let through as well; the test sends it past them
              form.noValidate = true;
              form.scrollIntoView({ block: "center" });
              form.requestSubmit(form.querySelector("button[type='submit']"));
              await window.afr.settled();
            };
            window.afr.done = (results) => {
              window.parent.postMessage(JSON.stringify(Object.assign({ pageErrors: window.afr.errors, sent: window.afr.sent },
                results)), "*");
            };
            """;

    @Autowired
    private MockMvc mvc;
    @Autowired
    private Seeds seeds;
    @Autowired
    private AttachmentStore store;
    @Autowired
    private MilestoneService milestones;

    /** The scripts and styles of the console and the page of the test that runs, which each test writes anew. */
    private final Path work;
    /** The one browser of the tests; each page has cookies, storage and a cache of its own in it. */
    @AutoClose
    private final DevToolsBrowser browser;

    FormResultFocusScriptTest(@TempDir Path work) throws Exception {
        this.work = work;
        StaticAssets.copy(work, SCRIPTS, StaticAssets.STYLES);
        browser = DevToolsBrowser.startForFiles(work.resolve("browser"), 1280, 800);
    }

    @BeforeEach
    void folders() throws IOException {
        store.prepare();
        Files.createDirectories(ALTERNATE);
    }

    /** The answer of the server to a submitted form: the page, and whether it came through a redirect. */
    private record Answer(String html, boolean redirected) {
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7650")
    @ParameterizedTest
    @EnumSource(Screen.class)
    @DisplayName("AFR-01: in the browser, a refused upload limit puts the focus on its input, marked invalid, with the alert of "
            + "its card and the input on the screen below the top bar; the saved limit that follows puts the focus on the "
            + "status of the card, on the screen")
    void afr01_uploadLimit(Screen screen) throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/attachments");
        String start = page(owner, "/attachments");
        String limit = Integer.toString(currentLimit(start));
        owner.perform(owner.form("/attachments/upload-limit", Form.of("manifestLimit", "10241",
                    "shown", owner.shown("/attachments", "/attachments/upload-limit")), csrf))
                .andExpect(redirectedUrl("/attachments#attachment-manifest-limit"));
        Answer refused = new Answer(page(owner, "/attachments"), true);
        owner.perform(owner.form("/attachments/upload-limit", Form.of("manifestLimit", limit,
                    "shown", owner.shown("/attachments", "/attachments/upload-limit")), csrf))
                .andExpect(redirectedUrl("/attachments#attachment-limit-message"));
        Answer saved = new Answer(page(owner, "/attachments"), true);

        JsonNode result = run(screen, start, List.of(refused, saved), """
                const afr = window.afr;
                const r = {};
                await afr.send("form.attachment-limit-form", (form) => { form.manifestLimit.value = "10241"; });
                r.refused = afr.measure("attachment-limit-message", "attachment-manifest-limit");
                await afr.send("form.attachment-limit-form", (form) => { form.manifestLimit.value = "%s"; });
                r.saved = afr.measure("attachment-limit-message", "attachment-manifest-limit");
                afr.done(r);
                """.formatted(limit));

        assertSent(result, "/attachments/upload-limit", 2);
        assertRefused(screen, result.get("refused"), "attachment-manifest-limit");
        assertSaved(screen, result.get("saved"), "attachment-limit-message");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7651")
    @ParameterizedTest
    @EnumSource(Screen.class)
    @DisplayName("AFR-02: in the browser, a refused name of a new location puts the focus on the name, marked invalid, with "
            + "the alert of its block and the input on the screen below the top bar; the created location that follows puts "
            + "the focus on the status of the block, on the screen")
    void afr02_newLocation(Screen screen) throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/attachments");
        String start = page(owner, "/attachments");
        String name = "afr-" + screen.name().toLowerCase(Locale.ROOT) + "-" + System.nanoTime();
        try {
            owner.perform(owner.form("/attachments/storage/new", Form.of("name", "Bad Name",
                    "shown", owner.shown("/attachments", "/attachments/storage/new")), csrf))
                    .andExpect(redirectedUrl("/attachments#attachment-storage-name"));
            Answer refused = new Answer(page(owner, "/attachments"), true);
            owner.perform(owner.form("/attachments/storage/new", Form.of("name", name,
                    "shown", owner.shown("/attachments", "/attachments/storage/new")), csrf))
                    .andExpect(redirectedUrl("/attachments#attachment-storage-new-message"));
            Answer saved = new Answer(page(owner, "/attachments"), true);

            JsonNode result = run(screen, start, List.of(refused, saved), """
                    const afr = window.afr;
                    const r = {};
                    await afr.send("form.attachment-storage-new-form", (form) => { form.name.value = "Bad Name"; });
                    r.refused = afr.measure("attachment-storage-new-message", "attachment-storage-name");
                    await afr.send("form.attachment-storage-new-form", (form) => { form.name.value = "%s"; });
                    r.saved = afr.measure("attachment-storage-new-message", "attachment-storage-name");
                    afr.done(r);
                    """.formatted(name));

            assertSent(result, "/attachments/storage/new", 2);
            assertRefused(screen, result.get("refused"), "attachment-storage-name");
            assertSaved(screen, result.get("saved"), "attachment-storage-new-message");
        } finally {
            owner.perform(owner.form("/attachments/storage", Form.of("directory", DIRECTORY.toString(),
                    "shown", owner.shown("/attachments", "/attachments/storage/new")), csrf))
                    .andExpect(status().is3xxRedirection());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7652")
    @ParameterizedTest
    @EnumSource(Screen.class)
    @DisplayName("AFR-03: in the browser, a refused choice of a prepared location puts the focus on the choice, marked "
            + "invalid, with the alert of its block and the choice on the screen below the top bar; choosing the location in "
            + "use that follows puts the focus on the status of the block, on the screen")
    void afr03_preparedLocation(Screen screen) throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/attachments");
        String start = page(owner, "/attachments");
        String missing = BASE.resolve("not-prepared").toString();
        owner.perform(owner.form("/attachments/storage", Form.of("directory", missing,
                    "shown", owner.shown("/attachments", "/attachments/storage/new")), csrf))
                .andExpect(redirectedUrl("/attachments#attachment-storage-path"));
        Answer refused = new Answer(page(owner, "/attachments"), true);
        owner.perform(owner.form("/attachments/storage", Form.of("directory", DIRECTORY.toString(),
                    "shown", owner.shown("/attachments", "/attachments/storage/new")), csrf))
                .andExpect(redirectedUrl("/attachments#attachment-storage-select-message"));
        Answer saved = new Answer(page(owner, "/attachments"), true);

        JsonNode result = run(screen, start, List.of(refused, saved), """
                const afr = window.afr;
                const r = {};
                await afr.send("form:has(#attachment-storage-path)", () => {});
                r.refused = afr.measure("attachment-storage-select-message", "attachment-storage-path");
                await afr.send("form:has(#attachment-storage-path)", () => {});
                r.saved = afr.measure("attachment-storage-select-message", "attachment-storage-path");
                afr.done(r);
                """);

        assertSent(result, "/attachments/storage", 2);
        assertRefused(screen, result.get("refused"), "attachment-storage-path");
        assertSaved(screen, result.get("saved"), "attachment-storage-select-message");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7653")
    @ParameterizedTest
    @EnumSource(Screen.class)
    @DisplayName("AFR-04: without the scripts of the application, the page each refused form of /attachments redirects to "
            + "(the fragment of its input) gives the input, marked invalid, the focus with the alert of its form and the input "
            + "on the screen below the top bar; the page each saved form redirects to (the fragment of its result) gives the "
            + "status of its form the focus, on the screen")
    void afr04_withoutScripts(Screen screen) throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/attachments");
        String limit = Integer.toString(currentLimit(page(owner, "/attachments")));
        String name = "afr-plain-" + screen.name().toLowerCase(Locale.ROOT) + "-" + System.nanoTime();
        try {
            withoutScripts(screen, owner.form("/attachments/upload-limit", Form.of("manifestLimit", "10241",
                    "shown", owner.shown("/attachments", "/attachments/upload-limit")), csrf),
                    owner.form("/attachments/upload-limit", Form.of("manifestLimit", limit,
                    "shown", owner.shown("/attachments", "/attachments/upload-limit")), csrf), owner,
                    "attachment-limit-message", "attachment-manifest-limit");
            withoutScripts(screen, owner.form("/attachments/storage/new", Form.of("name", "Bad Name",
                    "shown", owner.shown("/attachments", "/attachments/storage/new")), csrf),
                    owner.form("/attachments/storage/new", Form.of("name", name,
                    "shown", owner.shown("/attachments", "/attachments/storage/new")), csrf), owner,
                    "attachment-storage-new-message", "attachment-storage-name");
            withoutScripts(screen, owner.form("/attachments/storage", Form.of("directory",
                    BASE.resolve("not-prepared").toString(),
                    "shown", owner.shown("/attachments", "/attachments/storage/new")), csrf),
                    owner.form("/attachments/storage", Form.of("directory", DIRECTORY.toString(),
                    "shown", owner.shown("/attachments", "/attachments/storage/new")), csrf), owner,
                    "attachment-storage-select-message", "attachment-storage-path");
        } finally {
            owner.perform(owner.form("/attachments/storage", Form.of("directory", DIRECTORY.toString(),
                    "shown", owner.shown("/attachments", "/attachments/storage/new")), csrf))
                    .andExpect(status().is3xxRedirection());
        }
    }

    /** Sends the refused form, then the saved one, and measures each page they redirect to without the scripts. */
    private void withoutScripts(Screen screen, MockHttpServletRequestBuilder refuse, MockHttpServletRequestBuilder save,
            Browser owner, String result, String field) throws Exception {
        owner.perform(refuse).andExpect(redirectedUrl("/attachments#" + field));
        String refused = page(owner, "/attachments");
        owner.perform(save).andExpect(redirectedUrl("/attachments#" + result));
        String saved = page(owner, "/attachments");
        String measure = """
                const afr = window.afr;
                for (let i = 0; i < 25 && document.activeElement === document.body; i++) { await afr.pause(20); }
                await afr.pause(100);
                afr.done({ page: afr.measure("%s", "%s") });
                """.formatted(result, field);

        JsonNode refusedResult = runWithoutScripts(screen, refused, "#" + field, measure);
        assertRefused(screen, refusedResult.get("page"), field);
        JsonNode savedResult = runWithoutScripts(screen, saved, "#" + result, measure);
        assertSaved(screen, savedResult.get("page"), result);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7654")
    @Test
    @DisplayName("AFR-05: in the browser, a refused session lifetime (answered with the page, no redirect) puts the focus on "
            + "its input, marked invalid, on the screen of a phone below the top bar, with its error under it")
    void afr05_fieldOfAnotherPage() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/sessions");
        String start = page(owner, "/sessions");
        String refused = owner.perform(owner.form("/sessions/policy", Form.of("ttlValue", "0", "ttlUnit", "days",
                        "shown", owner.shown("/sessions", "/sessions/policy")), csrf))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertThat(refused).contains("aria-invalid=\"true\"", "id=\"session-ttl-error\"");

        JsonNode result = run(Screen.PHONE, start, List.of(new Answer(refused, false)), """
                const afr = window.afr;
                window.scrollTo(0, document.documentElement.scrollHeight);
                await afr.send("#session-policy-form", (form) => { form.ttlValue.value = "0"; });
                afr.done({ refused: afr.measure("session-ttl-error", "session-ttl-value") });
                """);

        assertSent(result, "/sessions/policy", 1);
        JsonNode refusedPage = result.get("refused");
        assertThat(refusedPage.get("active").asString()).isEqualTo("session-ttl-value");
        assertThat(refusedPage.get("invalid").asString()).isEqualTo("true");
        assertOnScreen(Screen.PHONE, refusedPage, "field");
        assertOnScreen(Screen.PHONE, refusedPage, "result");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7655")
    @Test
    @DisplayName("AFR-06: in the browser, a form whose result is the notice at the top of the page (a milestone added, the "
            + "milestone page answered) still puts the focus on the heading of the page and the window at its top")
    void afr06_resultAtTheTopStaysThere() throws Exception {
        var project = seeds.project();
        for (int i = 0; i < 30; i++) {
            milestones.add(project.project(), "afr-" + i, null);
        }
        Browser owner = Browser.signedIn(mvc);
        String path = "/milestones?project=" + project.project();
        String csrf = owner.csrfOf(path);
        String start = page(owner, path);
        String back = owner.perform(owner.form("/milestones", Form.of("project", project.project(), "name", "afr-added"),
                csrf)).andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl();
        String saved = page(owner, Objects.requireNonNull(back));
        assertThat(saved).contains("class=\"alert alert-success\" role=\"status\"").doesNotContain("data-form-result",
                "aria-invalid=\"true\"");

        JsonNode result = run(Screen.DESKTOP, start, List.of(new Answer(saved, true)), """
                const afr = window.afr;
                // the body outlives the change of the page, so the window stays where it is unless the script moves it
                document.body.style.minHeight = "300vh";
                window.scrollTo(0, document.documentElement.scrollHeight);
                afr.q("[data-modal-open='modal-milestone-add']").click();
                const scrolled = window.scrollY;
                await afr.send("#modal-milestone-add form", (form) => { form.name.value = "afr-added"; });
                const r = afr.measure("none", "none");
                r.heading = document.activeElement === afr.q("#main h1");
                afr.done({ scrolled, saved: r });
                """);

        assertSent(result, "/milestones", 1);
        assertThat(result.get("scrolled").asDouble()).as("the window was scrolled down when the form was sent").isPositive();
        assertThat(result.get("saved").get("heading").asBoolean()).isTrue();
        assertThat(result.get("saved").get("scrollY").asDouble()).isZero();
    }

    private static void assertSent(JsonNode result, String path, int count) {
        assertThat(result.get("sent").size()).isEqualTo(count);
        result.get("sent").forEach(sent -> {
            assertThat(sent.get("method").asString()).isEqualTo("POST");
            // the page is opened from the disk, so the path of the form is below the root of its drive on Windows
            assertThat(sent.get("path").asString()).endsWith(path);
        });
    }

    private static void assertRefused(Screen screen, JsonNode page, String field) {
        assertThat(page.get("active").asString()).as("the focus").isEqualTo(field);
        assertThat(page.get("invalid").asString()).isEqualTo("true");
        assertThat(page.get("role").asString()).isEqualTo("alert");
        assertOnScreen(screen, page, "result");
        assertOnScreen(screen, page, "field");
    }

    private static void assertSaved(Screen screen, JsonNode page, String result) {
        assertThat(page.get("active").asString()).as("the focus").isEqualTo(result);
        assertThat(page.get("role").asString()).isEqualTo("status");
        assertThat(page.get("invalid").isNull()).isTrue();
        assertOnScreen(screen, page, "result");
    }

    /** The element is wholly on the screen: below the sticky top bar and above the bottom of the window. */
    private static void assertOnScreen(Screen screen, JsonNode page, String element) {
        assertThat(page.get("width").asInt()).as("the width of the window").isEqualTo(screen.width);
        assertThat(page.get("height").asInt()).as("the height of the window").isEqualTo(screen.height);
        JsonNode box = page.get(element);
        assertThat(box.isNull()).as("the %s is on the page", element).isFalse();
        assertThat(box.get("top").asDouble()).as("the top of the %s (%s), below the top bar", element, page)
                .isGreaterThanOrEqualTo(page.get("bar").asDouble());
        assertThat(box.get("bottom").asDouble()).as("the bottom of the %s (%s), in the window", element, page)
                .isLessThanOrEqualTo(page.get("height").asDouble());
    }

    private static int currentLimit(String page) {
        Matcher matcher = Pattern.compile("id=\"attachment-current-limit\">(\\d+) KiB<").matcher(page);
        assertThat(matcher.find()).isTrue();
        return Integer.parseInt(matcher.group(1));
    }

    private String page(Browser owner, String path) throws Exception {
        return owner.perform(owner.get(path)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    /** Opens the page with the scripts of the application, runs the scenario and answers its results. */
    private JsonNode run(Screen screen, String start, List<Answer> answers, String scenario) throws Exception {
        List<Object> pages = new ArrayList<>();
        for (Answer answer : answers) {
            pages.add(Map.of("html", answer.html(), "redirected", answer.redirected()));
        }
        prepare(BEFORE + "window.afr.answers = " + JSON.writeValueAsString(pages) + ";\n", scenario);
        String page = withResources(start).replaceFirst("<head>", "<head><script src=\"before.js\"></script>")
                .replace("</body>", "<script src=\"scenario.js\" defer></script></body>");
        assertThat(page).contains("type=\"module\" src=\"js/admin/main.js\"", "src=\"before.js\"", "src=\"scenario.js\"");
        return open(screen, page, "");
    }

    /** Opens the page with none of the scripts of the application, only the measuring scenario. */
    private JsonNode runWithoutScripts(Screen screen, String html, String fragment, String scenario) throws Exception {
        prepare(BEFORE + "window.afr.answers = [];\n", scenario);
        String page = APP_SCRIPT.matcher(withResources(html)).replaceAll("")
                .replaceFirst("<head>", "<head><script src=\"before.js\"></script>")
                .replace("</body>", "<script src=\"scenario.js\" defer></script></body>");
        assertThat(page).doesNotContain("src=\"js/").contains("src=\"before.js\"", "src=\"scenario.js\"");
        return open(screen, page, fragment);
    }

    private void prepare(String before, String scenario) throws IOException {
        Files.writeString(work.resolve("before.js"), before);
        Files.writeString(work.resolve("scenario.js"), "\"use strict\";\n(async () => {\ntry {\n" + scenario + """
                } catch (failure) {
                  window.afr.done({ scenarioError: String((failure && failure.stack) || failure) });
                }
                })();
                """);
    }

    private static String withResources(String html) {
        return StaticAssets.relative(html);
    }

    /**
     * The page is shown in a frame of exactly the size of the screen (a window of a headless browser has a minimum width,
     * wider than a phone, and a frame of its own around the page); the frame is the window of the page, so the page lays out,
     * scrolls and measures at that size. The scenario hands its results to the window around the frame, which writes them.
     */
    private JsonNode open(Screen screen, String page, String fragment) throws Exception {
        Files.writeString(work.resolve("page.html"), page);
        Path host = work.resolve("host.html");
        Files.writeString(host, """
                <!DOCTYPE html>
                <html><head><meta charset="utf-8"><script src="host.js"></script></head><body style="margin:0">
                <iframe src="page.html%s" style="display:block;border:0;width:%dpx;height:%dpx"></iframe>
                </body></html>
                """.formatted(fragment, screen.width, screen.height));
        Files.writeString(work.resolve("host.js"), """
                "use strict";
                window.addEventListener("message", (event) => {
                  const out = document.createElement("pre");
                  out.id = "afr-results";
                  out.textContent = String(event.data);
                  document.body.appendChild(out);
                });
                """);
        JsonNode results = JSON.readTree(results(host.toUri().toString()));
        assertThat(results.path("scenarioError").isMissingNode()).as("the scenario ran to its end: %s",
                results.path("scenarioError")).isTrue();
        assertThat(results.get("pageErrors").isEmpty()).as("errors of the scripts of the page: %s",
                results.get("pageErrors")).isTrue();
        return results;
    }

    /**
     * Opens the page in the headless browser (no extension, no network resource: every file is on the disk) and answers the results the scenario handed to the window around its frame.
     */
    private String results(String uri) throws Exception {
        return browser.dumpDom(uri, 1400, 1000, 10000).results(RESULTS, "the scenario");
    }
}
