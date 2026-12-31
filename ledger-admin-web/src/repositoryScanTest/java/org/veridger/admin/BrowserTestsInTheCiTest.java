// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.browser.DevToolsBrowser;

/** How the checks of the CI run the tests in the browser. */
@VeridgerKind("UNIT")
class BrowserTestsInTheCiTest {

    private static final Path WORKFLOW = Path.of("../.github/workflows/repository-checks.yml");
    private static final Path PAGES_TEST = Path.of("src/integrationTest/java/org/veridger/admin/PagesInTheBrowserTest.java");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8703")
    @Test
    @DisplayName("on both systems the tests that open every part of every page run in a job of their own for each device, and "
            + "the job of the admin web leaves them out")
    void everyDeviceHasAJobOfItsOwnOnBothSystems() throws IOException {
        List<String> devices = Arrays.stream(DevToolsBrowser.Device.values())
                .map(device -> device.name().toLowerCase(Locale.ROOT)).toList();
        // a device may have several tests, which all run in its job; a device without one and a tag of no device are failures
        assertThat(found("@Tag\\(\"opened-parts-(\\w+)\"\\)", Files.readString(PAGES_TEST)))
                .containsOnly(devices.toArray(String[]::new));

        // the walk that the build script names is a test of the class
        List<String> walks = found("\\$pagesTest\\.(\\w+)\"", Files.readString(Path.of("build.gradle.kts")));
        assertThat(walks).hasSize(1);
        assertThat(Files.readString(PAGES_TEST)).contains("void " + walks.getFirst() + "(");

        String workflow = Files.readString(WORKFLOW);
        int ubuntu = workflow.indexOf("\n  ubuntu-group:");
        int windows = workflow.indexOf("\n  windows-group:");
        int after = workflow.indexOf("\n  licenses:");
        assertThat(List.of(ubuntu, windows, after)).isSorted().doesNotContain(-1);
        for (String jobs : List.of(workflow.substring(ubuntu, windows), workflow.substring(windows, after))) {
            assertThat(found("(?m)^ +opened: (\\w+)\\r?$", jobs)).containsOnly("none", "phone", "tablet", "desktop");
            // a device that is walked in shards has a job for each of them, and another one a single job
            for (String device : devices) {
                List<String> shards = found("(?m)^ +opened: " + device + "\\r?\\n(?: +shard: \"([^\"]+)\")?", jobs);
                int count = shards.size();
                assertThat(shards).as(device).containsExactlyInAnyOrderElementsOf(count == 1 ? Arrays.asList((String) null)
                        : IntStream.rangeClosed(1, count).mapToObj(part -> part + "/" + count).toList());
            }
            assertThat(jobs).contains("OPENED_PARTS: ${{ matrix.opened }}", "-Pledger.test.openedParts=",
                    "OPENED_PARTS_SHARD: ${{ matrix.shard }}", "-Pledger.test.openedPartsShard=");
        }
        // on Ubuntu the other tests of the class are shared between two jobs, and a third one runs the rest of the suite
        String onUbuntu = workflow.substring(ubuntu, windows);
        assertThat(found("(?m)^ +browser-pages: (\\w+)\\r?$", onUbuntu)).containsExactlyInAnyOrder("none", "rest", "korean");
        assertThat(onUbuntu).contains("BROWSER_PAGES: ${{ matrix.browser-pages }}", "-Pledger.test.browserPages=");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8704")
    @Test
    @DisplayName("the browser of a test class may run longer than any job of the CI, so that it does not end while the tests of "
            + "the class still use it")
    void theBrowserOutlivesEveryJob() throws IOException {
        List<String> limits = found("timeout-minutes: (\\d+)", Files.readString(WORKFLOW));
        assertThat(limits).isNotEmpty();
        assertThat(DevToolsBrowser.LIFETIME.toMinutes())
                .isGreaterThan(limits.stream().mapToLong(Long::parseLong).max().orElseThrow());
    }

    private static List<String> found(String pattern, String text) {
        return Pattern.compile(pattern).matcher(text).results().map(match -> match.group(1)).toList();
    }
}
