// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.veridger.admin.support.HeadlessBrowser;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Browser-engine regression tests for {@code /updates}: verifies that {@code #modal-apply-update} unlocks cleanly when
 * an SPA fetch fails, and that live status polling surfaces restart feedback on 5xx responses and triggers a page
 * reload once the host updater leaves {@code STAGING}/{@code PENDING}.
 */
class UpdatePageScriptTest {

    private static final List<String> SCRIPTS = List.of("admin-shell.js", "admin-ui.js", "admin-navigation.js");
    private static final Pattern RESULTS = Pattern.compile("<pre id=\"upd-results\">(\\{.*?\\})</pre>", Pattern.DOTALL);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    @DisplayName("#modal-apply-update unlocks submit and close controls when the SPA POST fetch fails")
    void applyModalUnlocksAfterSpaFetchFailure(@TempDir Path dir) throws Exception {
        String html = """
                <!DOCTYPE html>
                <html lang="en">
                <head><meta charset="UTF-8"><title>Updates</title></head>
                <body>
                <aside id="sidebar">
                  <a class="brand-link" href="updates.html">Veridger</a>
                  <nav class="sidebar-nav"><a href="updates.html" aria-current="page">Updates</a></nav>
                </aside>
                <div id="navigation-status" data-loading="Loading..." data-write-failed="Request failed. Please retry." hidden></div>
                <main id="main">
                  <button type="button" id="open-update" data-modal-open="modal-apply-update">Update now</button>
                  <dialog id="modal-apply-update">
                    <button type="button" id="close-x" data-modal-close>X</button>
                    <p class="alert alert-info" data-update-modal-status role="status" hidden></p>
                    <form id="apply-update-form" method="post" action="updates/apply"
                          data-submitting-status="Starting update...">
                      <button type="button" id="close-cancel" data-modal-close>Cancel</button>
                      <button type="submit" id="submit-update" data-busy-text="Starting...">Verify &amp; update</button>
                    </form>
                  </dialog>
                </main>
                <pre id="upd-results"></pre>
                <script src="js/before.js"></script>
                <script src="js/admin-shell.js" defer></script>
                <script src="js/admin-ui.js" defer></script>
                <script src="js/admin-navigation.js" defer></script>
                <script src="js/scenario.js" defer></script>
                </body>
                </html>
                """;
        String before = """
                "use strict";
                window.upd = { errors: [] };
                window.addEventListener("error", (e) => window.upd.errors.push(String(e.message)));
                window.addEventListener("unhandledrejection", (e) => window.upd.errors.push(String(e.reason)));
                window.addEventListener("submit", (e) => {
                  if (!e.defaultPrevented) {
                    e.preventDefault();
                    window.upd.errors.push("unintercepted native submit");
                  }
                });
                window.fetch = () => Promise.reject(new TypeError("offline"));
                """;
        String scenario = """
                "use strict";
                (async () => {
                  const openBtn = document.getElementById("open-update");
                  const dialog = document.getElementById("modal-apply-update");
                  const form = document.getElementById("apply-update-form");
                  const submitBtn = document.getElementById("submit-update");
                  const cancelBtn = document.getElementById("close-cancel");
                  const closeX = document.getElementById("close-x");
                  const statusEl = dialog.querySelector("[data-update-modal-status]");
                  openBtn.click();
                  form.requestSubmit(submitBtn);
                  const duringSubmitDisabled = submitBtn.disabled;
                  const duringCancelDisabled = cancelBtn.disabled;
                  for (let tries = 0; tries < 50 && !form.querySelector("[data-spa-write-error]"); tries++) {
                    await new Promise((r) => setTimeout(r, 10));
                  }
                  const afterError = {
                    errors: window.upd.errors,
                    duringSubmitDisabled,
                    duringCancelDisabled,
                    afterSubmitDisabled: submitBtn.disabled,
                    afterSubmitText: submitBtn.textContent.trim(),
                    afterCancelDisabled: cancelBtn.disabled,
                    afterCloseXDisabled: closeX.disabled,
                    afterStatusHidden: statusEl.hidden,
                    afterSubmittingFlag: form.dataset.submitting || "",
                    writeErrorVisible: Boolean(form.querySelector("[data-spa-write-error]"))
                  };
                  document.getElementById("upd-results").textContent = JSON.stringify(afterError);
                })().catch((failure) => {
                  document.getElementById("upd-results").textContent = JSON.stringify({
                    errors: window.upd.errors.concat([String((failure && failure.stack) || failure)])
                  });
                });
                """;

        JsonNode result = runBrowserScenario(dir, html, before, scenario);
        assertThat(result.get("errors").size()).as("%s", result.get("errors")).isZero();
        assertThat(result.get("duringSubmitDisabled").asBoolean()).isTrue();
        assertThat(result.get("duringCancelDisabled").asBoolean()).isTrue();
        assertThat(result.get("afterSubmitDisabled").asBoolean()).isFalse();
        assertThat(result.get("afterSubmitText").asString()).isEqualTo("Verify & update");
        assertThat(result.get("afterCancelDisabled").asBoolean()).isFalse();
        assertThat(result.get("afterCloseXDisabled").asBoolean()).isFalse();
        assertThat(result.get("afterStatusHidden").asBoolean()).isTrue();
        assertThat(result.get("afterSubmittingFlag").asString()).isEmpty();
        assertThat(result.get("writeErrorVisible").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("/updates live polling updates progress text on 5xx and reloads when staging state transitions")
    void livePollingShowsRestartFeedbackAndReloadsOnStateChange(@TempDir Path dir) throws Exception {
        String html = """
                <!DOCTYPE html>
                <html lang="en">
                <head><meta charset="UTF-8"><title>Updates</title></head>
                <body>
                <div id="navigation-status" hidden></div>
                <main id="main">
                  <section class="card"
                           data-update-status-url="updates/status"
                           data-update-state="STAGING"
                           data-update-version="15.0.2"
                           data-update-restarting="Server is restarting...">
                    <div class="alert alert-info" data-update-progress>
                      <p>Downloading and verifying...</p>
                    </div>
                  </section>
                </main>
                <pre id="upd-results"></pre>
                <script src="js/before.js"></script>
                <script src="js/admin-shell.js" defer></script>
                <script src="js/admin-ui.js" defer></script>
                <script src="js/scenario.js" defer></script>
                </body>
                </html>
                """;
        String before = """
                "use strict";
                window.upd = { errors: [], calls: 0, textAfter503: "", reloaded: false, nextState: "" };
                window.addEventListener("error", (e) => window.upd.errors.push(String(e.message)));
                window.addEventListener("unhandledrejection", (e) => window.upd.errors.push(String(e.reason)));
                const realSetTimeout = window.setTimeout.bind(window);
                window.setTimeout = (fn, delay, ...args) => realSetTimeout(fn, delay >= 1000 ? 30 : delay, ...args);
                document.addEventListener("veridger:update-reload", (e) => {
                  // Top-level location.reload() under --virtual-time-budget stalls headless Chromium's virtual-time
                  // budget tracker; cancel the actual navigation once the state-transition reload trigger fires.
                  e.preventDefault();
                  window.upd.reloaded = true;
                  window.upd.nextState = (e.detail && e.detail.state) || "";
                  document.getElementById("upd-results").textContent = JSON.stringify({
                    errors: window.upd.errors,
                    calls: window.upd.calls,
                    textAfter503: window.upd.textAfter503,
                    reloaded: window.upd.reloaded,
                    nextState: window.upd.nextState
                  });
                });
                window.fetch = async () => {
                  window.upd.calls += 1;
                  if (window.upd.calls === 1) {
                    return { ok: false, status: 503, json: async () => ({}) };
                  }
                  window.upd.textAfter503 = document.querySelector("[data-update-progress] p").textContent.trim();
                  return { ok: true, status: 200, json: async () => ({ state: "PENDING", currentVersion: "15.0.2" }) };
                };
                """;
        String scenario = """
                "use strict";
                (async () => {
                  for (let tries = 0; tries < 50 && !window.upd.reloaded; tries++) {
                    await new Promise((r) => setTimeout(r, 20));
                  }
                  if (!window.upd.reloaded) {
                    document.getElementById("upd-results").textContent = JSON.stringify({
                      errors: window.upd.errors,
                      calls: window.upd.calls,
                      textAfter503: window.upd.textAfter503,
                      reloaded: false,
                      nextState: window.upd.nextState
                    });
                  }
                })();
                """;

        JsonNode result = runBrowserScenario(dir, html, before, scenario);
        assertThat(result.get("errors").size()).as("%s", result.get("errors")).isZero();
        assertThat(result.get("calls").asInt()).isEqualTo(2);
        assertThat(result.get("textAfter503").asString()).isEqualTo("Server is restarting...");
        assertThat(result.get("reloaded").asBoolean()).isTrue();
        assertThat(result.get("nextState").asString()).isEqualTo("PENDING");
    }

    private static JsonNode runBrowserScenario(Path dir, String html, String beforeJs, String scenarioJs) throws Exception {
        Path jsDir = Files.createDirectories(dir.resolve("js"));
        for (String script : SCRIPTS) {
            try (InputStream in = new ClassPathResource("static/js/" + script).getInputStream()) {
                Files.write(jsDir.resolve(script), in.readAllBytes());
            }
        }
        Files.writeString(jsDir.resolve("before.js"), beforeJs, StandardCharsets.UTF_8);
        Files.writeString(jsDir.resolve("scenario.js"), scenarioJs, StandardCharsets.UTF_8);
        Path page = dir.resolve("updates.html");
        Files.writeString(page, html, StandardCharsets.UTF_8);

        String browser = HeadlessBrowser.executable();
        Path profile = dir.resolve("profile");
        Path out = dir.resolve("out.html");
        Path err = dir.resolve("err.txt");
        List<String> command = List.of(
                browser,
                "--headless=new",
                "--no-sandbox",
                "--disable-gpu",
                "--no-first-run",
                "--no-default-browser-check",
                "--disable-extensions",
                "--disable-background-networking",
                "--window-size=1280,800",
                "--user-data-dir=" + profile,
                "--virtual-time-budget=5000",
                "--dump-dom",
                page.toUri().toString());
        HeadlessBrowser.run(command, out, err, profile, Duration.ofSeconds(120));
        String dom = Files.readString(out, StandardCharsets.UTF_8);
        Matcher matcher = RESULTS.matcher(dom);
        assertThat(matcher.find()).as("scenario results in DOM (stderr=%s)", Files.readString(err, StandardCharsets.UTF_8))
                .isTrue();
        return JSON.readTree(matcher.group(1).replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                .replace("&amp;", "&"));
    }
}
