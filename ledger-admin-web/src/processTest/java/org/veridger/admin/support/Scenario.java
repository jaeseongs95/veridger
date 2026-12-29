// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Runs the scenario of a test in a page of its own; the page collects the errors of its scripts in {@code window.t.errors}. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class Scenario {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * Opens {@code address} in a browser that keeps the time of the clock and answers the object that {@code scenario}, the
     * body of an async function, returns. An error of the scripts fails the test.
     */
    public static JsonNode run(DevToolsBrowser browser, String address, String scenario) throws Exception {
        try (DevToolsBrowser page = browser.page(1280, 900)) {
            page.open(address);
            JsonNode result = JSON.readTree(page.evaluate("(async () => {" + scenario + "})().then((shown) => JSON.stringify("
                    + "Object.assign({ errors: window.t.errors }, shown)))").asString());
            assertThat(texts(result.get("errors"))).as("errors of the scripts").isEmpty();
            return result;
        }
    }

    /** The values of a JSON array as texts. */
    public static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asString()));
        return values;
    }
}
