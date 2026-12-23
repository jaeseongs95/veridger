// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;

/**
 * CVL-31: the criterion page of the admin web shows the archived 12.x links of the criterion to other versions in a card of
 * their own, read-only, in English and in Korean: the milestone each version became, the version name when it differs, where
 * the link was restored from and when. A criterion without such links has no such card.
 */
@VeridgerKind("INT")
@AdminTest
class CriterionArchivedLinksPageTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private Seeds seeds;

    @Autowired
    private JdbcClient jdbc;

    private void archive(Seeded project, String criterion, String name, String milestoneId, String source,
            @Nullable Long history) {
        jdbc.sql("INSERT INTO criterion_version_link (project_id, criterion_id, version_name, version_id, milestone_id, "
                + "source_kind, history_id, restored_at, restored_by) VALUES (:p, :c, :n, NULL, :m, :s, :h, :at, "
                + "'cli:alice')")
                .param("p", project.project()).param("c", criterion).param("n", name).param("m", milestoneId)
                .param("s", source).param("h", history).param("at", Timestamp.from(Instant.parse("2026-12-07T10:00:00Z")))
                .update();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7612")
    @Test
    @DisplayName("CVL-31: the archived links are listed on the criterion page with their milestone, the version name when it differs and the source, in English and Korean; a criterion without archived links shows no such card")
    void theCriterionPageListsTheArchivedLinks() throws Exception {
        Seeded project = seeds.project();
        String criterion = seeds.criterion(project, "ARC1", "1.0", "GATE-1");
        String plain = seeds.criterion(project, "ARC2", "1.0", "GATE-2");
        seeds.milestone(project, "2.0.0");
        String target = seeds.milestoneId(project, "2.0.0");
        archive(project, criterion, "2.0", target, "BACKUP", null);
        archive(project, criterion, "2.0.0", target, "HISTORY", 12L);
        Browser browser = Browser.signedIn(mvc);

        String english = browser.perform(browser.get("/criteria/detail").param("id", criterion))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(english).contains("Archived links to other versions",
                "kept from 12.x for reference only. The criterion does not count toward these milestones.",
                "(version 2.0)", "from the pre-upgrade backup", "from the history, which may be incomplete",
                "datetime=\"2026-12-07T10:00:00Z\"");
        assertThat(english).doesNotContain("(version 2.0.0)");

        String korean = browser.perform(browser.get("/criteria/detail").param("id", criterion)
                .header(HttpHeaders.ACCEPT_LANGUAGE, "ko")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        assertThat(korean).contains("다른 버전 연결 보관 기록", "(버전 2.0)", "업그레이드 전 백업에서 복원",
                "이력에서 복원(불완전할 수 있음)");

        String none = browser.perform(browser.get("/criteria/detail").param("id", plain))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(none).doesNotContain("Archived links to other versions", "archived-version-links");
    }
}
