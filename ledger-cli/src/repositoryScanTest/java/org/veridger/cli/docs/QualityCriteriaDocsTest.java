// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The quality criteria of the repository are written in three places: the contributor rules (AGENTS.md, for the development and
 * the release analysis), the development guide in both languages, and the check that judges an analysis. All of them state the
 * same figures as requirements, so a contributor who reads only one of them cannot take a missing duplication limit or a goal of
 * no issues for the criteria. All of them hold a release to the tests of the purposes. The covered lines have only a floor, which
 * the Quality Gate of the server holds: the rules and the guide name the same figure, and the check only shows the measure.
 */
@VeridgerKind("UNIT")
class QualityCriteriaDocsTest {

    private static final String SCRIPT = ".github/scripts/sonar_quality_criteria.py";

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6175")
    @Test
    @DisplayName("the check judges duplication below 1.0% and only shows the coverage, and the development guide states the same and the floor of the server in both languages")
    void theGuideStatesTheFiguresOfTheCheck() {
        assertThat(Repository.read(SCRIPT)).contains("DUPLICATION_LIMIT = Decimal(\"1.0\")", "(not judged)")
                .doesNotContain("MINIMUM_COVERAGE");
        assertThat(Repository.read("docs/development.md").replaceAll("\\s+", " "))
                .contains("overall and new duplicated lines below 1.0%", "no security hotspot left to review",
                        "The coverage of all and of new code is printed and not judged here: its floor of 80% is a condition of the Quality Gate",
                        "A purpose without a test fails the build. A release is held to these tests",
                        "to be above it is no reason to release")
                .doesNotContain("coverage of at least");
        assertThat(Repository.read("docs/development.ko.md").replaceAll("\\s+", " "))
                .contains("전체·신규 중복 줄 각 1.0% 미만", "보안 핫스팟 0건",
                        "전체·신규 코드 커버리지는 여기서 출력만 하고 판정하지 않습니다. 최저선 80%는 분석이 기다리는 서버 Quality Gate의 조건입니다",
                        "시험이 없는 목적이 있으면 빌드가 실패합니다. 릴리스해도 되는지는 이 시험으로 판단합니다",
                        "이 값을 넘긴 것은 릴리스해도 된다는 근거가 아닙니다")
                .doesNotContain("커버리지 각 9");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6176")
    @Test
    @DisplayName("AGENTS.md states the same criteria as requirements for the development and the release analysis, holds a release to the tests of the purposes and names the coverage as a floor only")
    void theContributorRulesStateTheSameRequirements() {
        String rules = Repository.read("AGENTS.md");
        String development = line(rules, "개발 SonarQube 분석은");
        String release = line(rules, "릴리스 분석은 `veridger-release`");

        assertThat(development).contains("품질 기준은 필수 요건이다", "중복 줄은 각각 1% 미만",
                "검토 대기 보안 핫스팟은 각각 0건이어야 한다", "sonar_quality_criteria.py");
        assertThat(release).contains("같은 품질 기준", "중복 줄 각 1% 미만", "핫스팟 각 0건",
                "필수로 적용");
        assertThat(line(rules, "릴리스를 막는 시험 조건은")).contains("목적 시험이다", "시험이 없는 목적이 있으면 실패한다",
                "Quality Gate가 정한 80%를 최저선으로 두며, 이 값을 넘긴 것을 릴리스해도 된다는 근거로 삼지 않는다");
        assertThat(rules).doesNotContain("% 이상").doesNotContain("fail-under").doesNotContain("목표로 한다");
    }

    /** The line of the text that contains the marker; a missing line fails with the marker. */
    private static String line(String text, String marker) {
        for (String line : text.split("\\R")) {
            if (line.contains(marker)) {
                return line;
            }
        }
        throw new AssertionError("AGENTS.md has no line with " + marker);
    }
}
