// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the scenario of a script test hands over: a JSON object in an element {@code <pre>} that it adds to the page, with the
 * errors of the scripts of the page in {@code pageErrors}, or with {@code scenarioError} when the scenario itself broke off.
 *
 * <p>A scenario runs in virtual time ({@link #of}), which passes without the browser drawing frames: one that waits for what the
 * page does in a frame (a resize observer, {@code requestAnimationFrame}) runs in real time ({@link #inRealTime}).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ScenarioResults {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int VIRTUAL_MILLIS = 5000;
    private static final int REAL_MILLIS = 30_000;

    /**
     * Opens {@code page} in a page of its own of {@code browser} ({@link DevToolsBrowser#dumpDom}) and answers the results in
     * the element {@code id}; fails, naming {@code what}, when the scenario or a script of the page failed.
     */
    public static JsonNode of(DevToolsBrowser browser, Path page, String id, String what, int width, int height)
            throws Exception {
        Pattern written = Pattern.compile("<pre id=\"" + id + "\">(.*?)</pre>", Pattern.DOTALL);
        return checked(browser.dumpDom(page.toUri().toString(), width, height, VIRTUAL_MILLIS).results(written, what), what);
    }

    /**
     * As {@link #of}, in the first page of {@code browser} and in real time: waits until the scenario has added the element
     * {@code id}; fails when it does not within half a minute.
     */
    public static JsonNode inRealTime(DevToolsBrowser browser, Path page, String id, String what, int width, int height) {
        browser.open(page.toUri().toString(), width, height, false);
        return checked(browser.evaluate("""
                new Promise((resolve, reject) => {
                  const end = Date.now() + %d;
                  const look = () => {
                    const results = document.getElementById("%s");
                    if (results) { resolve(results.textContent); }
                    else if (Date.now() > end) { reject(new Error("no results in the page")); }
                    else { setTimeout(look, 20); }
                  };
                  look();
                })""".formatted(REAL_MILLIS, id)).asString(), what);
    }

    private static JsonNode checked(String written, String what) {
        JsonNode results = JSON.readTree(written);
        assertThat(results.path("scenarioError").isMissingNode()).as("%s ran to its end: %s", what,
                results.path("scenarioError")).isTrue();
        assertThat(results.path("pageErrors").isArray()).as("%s tells the errors of the scripts", what).isTrue();
        assertThat(results.get("pageErrors")).as("errors of the scripts of the page (%s)", what).isEmpty();
        return results;
    }
}
