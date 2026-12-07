// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The quality criteria of the repository are written in three places: the contributor rules (AGENTS.md, for the development and
 * the release analysis), the development guide in both languages, and the check that judges an analysis. All of them state the
 * same figures as requirements, so a contributor who reads only one of them cannot take a lower coverage, a missing duplication
 * limit or a goal of no issues for the criteria.
 */
class QualityCriteriaDocsTest {

    private static final String SCRIPT = ".github/scripts/sonar_quality_criteria.py";

    private static String constant(String name) {
        Matcher matcher = Pattern.compile("(?m)^" + name + " = Decimal\\(\"([0-9.]+)\"\\)$").matcher(Repository.read(SCRIPT));
        assertThat(matcher.find()).as("%s declares %s", SCRIPT, name).isTrue();
        return matcher.group(1);
    }

    @Test
    @DisplayName("I0206-01: the check judges coverage from 95.0% and duplication below 1.0%, and the development guide states the same figures in both languages")
    void theGuideStatesTheFiguresOfTheCheck() {
        assertThat(constant("MINIMUM_COVERAGE")).isEqualTo("95.0");
        assertThat(constant("DUPLICATION_LIMIT")).isEqualTo("1.0");
        assertThat(Repository.read("docs/development.md").replaceAll("\\s+", " "))
                .contains("overall and new code coverage of at least 95.0%, overall and new duplicated lines below 1.0%",
                        "no security hotspot left to review");
        assertThat(Repository.read("docs/development.ko.md").replaceAll("\\s+", " "))
                .contains("전체·신규 코드 커버리지 각 95.0% 이상", "전체·신규 중복 줄 각 1.0% 미만", "보안 핫스팟 0건");
    }

    @Test
    @DisplayName("I0206-02: AGENTS.md states the same criteria as requirements for the development and the release analysis, with no lower coverage and no goal")
    void theContributorRulesStateTheSameRequirements() {
        String rules = Repository.read("AGENTS.md");
        String development = line(rules, "개발 SonarQube 분석은");
        String release = line(rules, "릴리스 분석은 `veridger-release`");

        assertThat(development).contains("품질 기준은 필수 요건이다", "커버리지는 각각 95% 이상", "중복 줄은 각각 1% 미만",
                "검토 대기 보안 핫스팟은 각각 0건이어야 한다", "sonar_quality_criteria.py");
        assertThat(release).contains("같은 품질 기준", "커버리지 각 95% 이상", "중복 줄 각 1% 미만", "핫스팟 각 0건",
                "필수로 적용");
        assertThat(rules).doesNotContain("90% 이상").doesNotContain("목표로 한다");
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
