// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The release procedure of the contributor rules and the development guide checks milestone readiness before publishing and ends
 * with the record of the published release in the ledger of the project, so that rejected work is settled before release and a
 * milestone whose release is public does not keep reading as planned.
 */
class ReleaseProcedureDocsTest {

    private static final Pattern LAST_STEP = Pattern.compile("(?ms)^6\\. (.*?)(?=^\\S|\\z)");

    @Test
    @DisplayName("I0189-01: AGENTS.md release rules require settling returned-work cause issues on the milestone and checking zero open blockers before publishing")
    void contributorReleaseRulesRequireSettlingReturnedWorkAndCheckingReadiness() {
        String rules = Repository.read("AGENTS.md");
        int release = rules.indexOf("## 릴리스");
        assertThat(release).as("the release section of AGENTS.md").isNotNegative();
        String section = rules.substring(release).replaceAll("\\s+", " ");
        assertThat(section).contains("반려된 작업이나 명세", "반려 근거 이슈를 대상 마일스톤에 연결", "수정 산출물과 함께 해결",
                "RESOLVED", "VERIFIED", "완료 재보고", "마일스톤 준비도", "열린 차단 이슈가 0건");
    }

    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("I0243-01: the last step of the release procedure updates the milestone of the release in the ledger with the publication record, in both languages")
    void theLastStepRecordsThePublicationInTheMilestone(Language language) {
        String guide = Repository.read(language == Language.KO ? "docs/development.ko.md" : "docs/development.md");
        int publishing = guide.indexOf(language == Language.KO ? "## 릴리스 발행" : "## Publishing a release");
        assertThat(publishing).as("the release section").isNotNegative();
        Matcher step = LAST_STEP.matcher(guide.substring(publishing));
        assertThat(step.find()).as("step 6 of the release procedure").isTrue();
        String text = step.group(1).replaceAll("\\s+", " ");

        if (language == Language.KO) {
            assertThat(text).contains("공개한 뒤", "장부", "마일스톤의 설명을 갱신", "예정 상태가 아니라", "공개 시각", "태그와 그 태그가 가리키는 커밋",
                    "`main`을 `develop`에 다시 합친 커밋", "데이터베이스 스키마", "릴리스 후보 검증", "`release-publish.yml`",
                    "품질 수치", "커버리지와 중복 줄", "다시 조회");
        } else {
            assertThat(text).contains("After publishing", "ledger", "update the description of the milestone",
                    "no longer reads as planned", "the time of publication", "the tag and the commit it points to",
                    "brings `main` back into `develop`", "database schema", "release candidate verification",
                    "`release-publish.yml`", "quality figures", "coverage and duplicated lines", "Read the milestone again");
        }
    }
}
