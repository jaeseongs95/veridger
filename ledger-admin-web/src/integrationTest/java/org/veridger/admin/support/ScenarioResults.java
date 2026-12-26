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
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ScenarioResults {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int VIRTUAL_MILLIS = 5000;

    /**
     * Opens {@code page} in a page of its own of {@code browser} ({@link DevToolsBrowser#dumpDom}) and answers the results in
     * the element {@code id}; fails, naming {@code what}, when the scenario or a script of the page failed.
     */
    public static JsonNode of(DevToolsBrowser browser, Path page, String id, String what, int width, int height)
            throws Exception {
        Pattern written = Pattern.compile("<pre id=\"" + id + "\">(.*?)</pre>", Pattern.DOTALL);
        JsonNode results = JSON.readTree(browser.dumpDom(page.toUri().toString(), width, height, VIRTUAL_MILLIS)
                .results(written, what));
        assertThat(results.path("scenarioError").isMissingNode()).as("%s ran to its end: %s", what,
                results.path("scenarioError")).isTrue();
        assertThat(results.path("pageErrors").isArray()).as("%s tells the errors of the scripts", what).isTrue();
        assertThat(results.get("pageErrors")).as("errors of the scripts of the page (%s)", what).isEmpty();
        return results;
    }
}
