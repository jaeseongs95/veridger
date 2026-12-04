// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * I-0186: since the milestones replaced the versions of a project, the READMEs and the documents describe the work and the
 * release readiness of a project per milestone. A sentence that still says "for each version" or "버전별" sends a reader to a
 * screen and a field that no longer exist. The release notes, which tell the history, and the test case catalogue are not read.
 */
class MilestoneTermsDocsTest {

    /** Phrases of the project versions that the milestones replaced, compared in lower case. */
    private static final List<String> RETIRED = List.of("for each version", "version progress", "project version",
            "versions of the project", "버전별", "프로젝트 버전");

    private static List<String> documents() {
        List<String> documents = new ArrayList<>(List.of("README.md", "README.ko.md"));
        for (String name : Repository.filesDirectlyIn("docs")) {
            if (name.endsWith(".md")) {
                documents.add("docs/" + name);
            }
        }
        return documents;
    }

    @Test
    @DisplayName("I0186-01: no README and no document of docs/ describes the work of a project per version (the milestones replaced the versions)")
    void noDocumentKeepsTheProjectVersions() {
        List<String> documents = documents();

        assertThat(documents).contains("docs/administration.md", "docs/administration.ko.md");
        for (String document : documents) {
            String text = Repository.read(document).toLowerCase(Locale.ROOT);
            for (String phrase : RETIRED) {
                assertThat(text).as("%s says '%s'", document, phrase).doesNotContain(phrase);
            }
        }
    }

    @Test
    @DisplayName("I0186-02: the READMEs and the administration guide describe the overview per milestone in both languages")
    void theOverviewIsDescribedPerMilestone() {
        assertThat(Repository.read("README.md")).contains("release readiness for each milestone",
                "Project overview with milestone progress");
        assertThat(Repository.read("README.ko.md")).contains("마일스톤별 이슈·명세·작업과 출시 준비 현황", "마일스톤별 진행률");
        assertThat(Repository.read("docs/administration.md"))
                .contains("release-criterion progress for each milestone of the selected project");
        assertThat(Repository.read("docs/administration.ko.md")).contains("선택한 프로젝트의 마일스톤별 출시 기준 진행률");
    }
}
