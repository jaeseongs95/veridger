// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import javax.sql.DataSource;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.testing.TestOwners;
import org.veridger.testing.database.RecordingDataSource;

/** The statements that a screen of the console sends to the database: those of the frame of the page and of the screen. */
@VeridgerKind("INT")
@AdminTest
@Import(RecordingDataSource.Installer.class)
@RequiredArgsConstructor
class PageQueryCountTest {

    private final MockMvc mvc;

    private final Seeds seeds;

    private final CommonCodeService codes;

    private final DataSource dataSource;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10766")
    @Test
    @DisplayName("five screens send as many statements as before when there are more projects and codes")
    void statementsOfScreens() throws Exception {
        Seeded project = seeds.project();
        String issue = seeds.issue(project, "an issue of a counted screen");
        Map<String, String> screens = new LinkedHashMap<>();
        screens.put("issues", "/issues?project=" + project.project());
        screens.put("issue", "/issues/" + issue);
        screens.put("deliverables", "/deliverables?project=" + project.project());
        screens.put("milestones", "/milestones?project=" + project.project());
        screens.put("projects", "/projects");
        Browser browser = Browser.signedIn(mvc);

        Map<String, Integer> before = statementsOf(browser, screens);
        for (int number = 1; number <= 3; number++) {
            Seeded added = seeds.project();
            codes.set(CodeCommand.of("ISSUE_CATEGORY", "COUNTED_" + added.code(), "센 것", "Counted", null, null, 90 + number,
                    "ACTIVE"), TestOwners.OWNER);
        }
        Map<String, Integer> after = statementsOf(browser, screens);

        assertThat(after).isEqualTo(before);
    }

    private Map<String, Integer> statementsOf(Browser browser, Map<String, String> screens) throws Exception {
        RecordingDataSource recording = (RecordingDataSource) dataSource;
        Map<String, Integer> counted = new LinkedHashMap<>();
        for (Map.Entry<String, String> screen : screens.entrySet()) {
            // once before counting: the first request after a change of the codes reads them into the memory of the server
            browser.page(screen.getValue());
            recording.clear();
            browser.page(screen.getValue());
            counted.put(screen.getKey(), recording.statements().size());
        }
        return counted;
    }
}
