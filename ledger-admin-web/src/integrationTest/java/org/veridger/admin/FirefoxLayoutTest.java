// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminServerTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.write.BatchOpInput;
import org.veridger.testing.TestOwners;
import org.veridger.testing.browser.FirefoxBrowser;

/**
 * The console in Firefox. The tests of the pages run in Chromium, so what Firefox draws by its own rules is looked at here: the
 * cell that the style alone adds to the rows of a list, and the fading end of a long text.
 */
@VeridgerKind("INT")
@AdminServerTest
@RequiredArgsConstructor
class FirefoxLayoutTest {

    private static final String DRAWN = "document.getElementById('app').childElementCount > 0 && document.querySelector('main')";

    private static final String NO_SIDEWAYS_SCROLL =
            "document.documentElement.scrollWidth <= document.documentElement.clientWidth";

    /** The cell of the style is a cell of its row: it adds no line to the row and moves no column. */
    private static final String TABLE_PROBLEMS = """
            (() => {
              const table = document.querySelector("main table");
              const heads = [...table.tHead.rows[0].cells];
              const problems = [];
              for (const row of table.tBodies[0].rows) {
                if (getComputedStyle(row, "::after").display !== "table-cell") problems.push("no cell of the style");
                const cells = [...row.cells].map((cell) => cell.getBoundingClientRect());
                const box = row.getBoundingClientRect();
                if (cells.some((cell) => Math.abs(cell.top - box.top) > 1 || Math.abs(cell.height - box.height) > 1))
                  problems.push("a cell does not fill the height of its row");
                if (cells.some((cell, i) => Math.abs(cell.left - heads[i].getBoundingClientRect().left) > 1))
                  problems.push("a column is not below its head");
                if (cells.at(-1).right >= box.right - 1) problems.push("no room is left of the columns");
              }
              return [...new Set(problems)].join("; ");
            })()""";

    private static final String LONG_TEXT = "document.querySelector('[role=dialog] button[aria-expanded]').previousElementSibling";

    @LocalServerPort
    private int port;

    private final Seeds seeds;

    private final GrantService grants;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10772")
    @Test
    @DisplayName("in Firefox a list with chosen column widths keeps its rows in one line each, a long text fades and opens, and "
            + "no screen scrolls sideways, on a desktop and on a phone")
    void theScreensHoldInFirefox(@TempDir Path work) throws Exception {
        Seeded project = seeds.project();
        for (int number = 1; number <= 3; number++) {
            seeds.issue(project, "Issue number " + number);
        }
        grants.grant(new GrantCommand(Seeds.AUTHOR, project.project(), List.of("test_sync", "test_scope"), null, null),
                TestOwners.OWNER);
        // a proposed purpose of many lines: its popup on the page of the purposes cuts it
        seeds.saveAll(List.of(new BatchOpInput.Purpose(project.project(), "propose", null, "A line of it.\n".repeat(60).strip(),
                null, "a seed of the test")));
        String purposes = "/purposes?project=" + project.project();
        String base = "http://127.0.0.1:" + port;

        try (FirefoxBrowser firefox = FirefoxBrowser.start(work)) {
            firefox.viewport(1440, 900);
            firefox.open(base + "/login");
            firefox.until("document.getElementById('token')");
            firefox.evaluate("""
                    (() => {
                      const field = document.getElementById("token");
                      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value").set.call(field, "%s");
                      field.dispatchEvent(new Event("input", { bubbles: true }));
                      field.form.requestSubmit();
                    })()""".formatted(AdminTestSettings.TOKEN));
            firefox.until("location.pathname !== '/login' && " + DRAWN);

            firefox.open(base + "/issues?project=" + project.project());
            firefox.until("document.querySelectorAll('main tbody tr').length === 3");
            // a key on the edge of a head gives every column a width of its own, and the room beside them to the cell of the style
            firefox.evaluate("document.querySelector('main thead input[type=range]').dispatchEvent("
                    + "new KeyboardEvent('keydown', { key: 'ArrowLeft', bubbles: true }))");
            firefox.until("getComputedStyle(document.querySelector('main tbody tr'), '::after').display === 'table-cell'");
            assertThat(firefox.evaluate(TABLE_PROBLEMS)).isEmpty();
            assertThat(firefox.evaluate(NO_SIDEWAYS_SCROLL)).isEqualTo("true");

            firefox.open(base + purposes);
            firefox.until("document.querySelector('main tbody button[aria-haspopup=dialog]')");
            firefox.evaluate("document.querySelector('main tbody button[aria-haspopup=dialog]').click()");
            firefox.until("document.querySelector('[role=dialog] button[aria-expanded=false]')");
            assertThat(firefox.evaluate("getComputedStyle(" + LONG_TEXT + ").maskImage")).startsWith("linear-gradient");
            int cut = Integer.parseInt(firefox.evaluate(LONG_TEXT + ".clientHeight"));
            assertThat(cut).isLessThan(Integer.parseInt(firefox.evaluate(LONG_TEXT + ".scrollHeight")));
            firefox.evaluate("document.querySelector('[role=dialog] button[aria-expanded]').click()");
            firefox.until("document.querySelector('[role=dialog] button[aria-expanded=true]')");
            assertThat(firefox.evaluate("getComputedStyle(" + LONG_TEXT + ").maskImage")).isEqualTo("none");
            assertThat(Integer.parseInt(firefox.evaluate(LONG_TEXT + ".clientHeight"))).isGreaterThan(cut);
            assertThat(firefox.evaluate(NO_SIDEWAYS_SCROLL)).isEqualTo("true");

            firefox.viewport(390, 844);
            for (String path : List.of("/", "/issues?project=" + project.project(), purposes)) {
                firefox.open(base + path);
                firefox.until(DRAWN);
                assertThat(firefox.evaluate(NO_SIDEWAYS_SCROLL)).as(path).isEqualTo("true");
            }
        }
    }
}
