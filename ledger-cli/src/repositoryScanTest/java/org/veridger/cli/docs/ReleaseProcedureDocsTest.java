// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The release procedure of the contributor rules and the development guide checks milestone readiness before publishing, so
 * that rejected work is settled before the release. It ends with the record of the published release in the ledger of the
 * project, so that a milestone whose release is public does not keep reading as planned.
 */
@VeridgerKind("UNIT")
class ReleaseProcedureDocsTest {

    private static final Pattern LAST_STEP = Pattern.compile("(?ms)^6\\. (.*?)(?=^\\S|\\z)");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6193")
    @Test
    @DisplayName("AGENTS.md release rules require independent pre-release verification (VERIFIED/MET, never author-only RESOLVED), zero open blockers across release lines, release note hygiene review, and post-publish read-back")
    void contributorReleaseRulesRequireSettlingReturnedWorkAndCheckingReadiness() {
        String rules = Repository.read("AGENTS.md");
        int release = rules.indexOf("## 릴리스");
        assertThat(release).as("the release section of AGENTS.md").isNotNegative();
        String section = rules.substring(release).replaceAll("\\s+", " ");
        assertThat(section).contains("사전 독립 검수 게이트", "반려된 작업이나 명세", "반려 근거 이슈를 대상 마일스톤에 연결",
                "수정 산출물과 함께 해결", "완료 재보고", "독립 검수 승인(`VERIFIED`/`MET`)", "자체 보고 상태(`RESOLVED`/`COMPLETED`)만으로는",
                "직전 릴리스 라인에서 이월된 잔여 차단 이슈", "마일스톤 준비도", "열린 차단 이슈가 0건",
                "공개 보안 위생", "사실 정합성", "publishedAt", "본문 재조회")
                .doesNotContain("해결(`RESOLVED`/`VERIFIED`)");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6194")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("REL-16: both development guides enforce the pre-release independent verification gate before tagging/publishing, release note hygiene/accuracy review, and post-publish body read-back verification")
    void preReleaseIndependentVerificationGateIsRequiredInBothGuides(Language language) {
        String guide = Repository.read(language == Language.KO ? "docs/development.ko.md" : "docs/development.md");
        int publishing = guide.indexOf(language == Language.KO ? "## 릴리스 발행" : "## Publishing a release");
        assertThat(publishing).as("the release section").isNotNegative();
        String section = guide.substring(publishing).replaceAll("\\s+", " ");

        if (language == Language.KO) {
            assertThat(section).contains("사전 독립 검수 게이트", "이전 릴리스 라인에서 이월된 차단 이슈",
                    "작성자 자체 보고(`RESOLVED`·`COMPLETED`)만이 아니라 독립 검수 승인(`VERIFIED` 또는 `MET`)",
                    "열린 차단 이슈와 미검수 반려 항목이 모두 0건", "공개 보안 위생과 사실 정합성",
                    "본문을 재조회", "인코딩·절단 손상");
        } else {
            assertThat(section).contains("pre-release independent verification gate",
                    "carried-over blocking issues from earlier release lines",
                    "independent verification (`VERIFIED` or `MET`, never author self-reported `RESOLVED` or `COMPLETED` alone)",
                    "zero open blocking issues and zero unverified returned items",
                    "public security hygiene and factual accuracy",
                    "Read back the published body", "encoding or truncation damage");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6195")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("the last step of the release procedure updates the milestone of the release in the ledger with the publication record, in both languages")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6196")
    @Test
    @DisplayName("AGENTS.md operational deployment gate requires independent approval, zero open blockers, and chronological pre-start ledger task registration")
    void contributorRulesEnforceOperationalDeploymentAndChronologicalLedgerGates() {
        String rules = Repository.read("AGENTS.md").replaceAll("\\s+", " ");
        assertThat(rules).contains("## 운영 배포 게이트", "사전 독립 감사 승인(`VERIFIED`/`MET`)", "이월 차단 결함이 0건",
                "작성자 자체 보고 상태(`RESOLVED`/`COMPLETED`)만으로는 운영 배포를 실행할 수 없다",
                "착수하기 전에 장부 작업을 먼저 생성·연결하고 `ACTIVE`로 전환", "사후에 장부 작업을 소급 등록하지 않는다");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6197")
    @ParameterizedTest
    @EnumSource(Language.class)
    @DisplayName("Both operations guides enforce independent pre-deployment verification and chronological ledger registration")
    void operationsGuidesEnforcePreDeploymentAndChronologicalLedgerGates(Language language) {
        String text = Repository.read(language == Language.KO ? "docs/operations.ko.md" : "docs/operations.md")
                .replaceAll("\\s+", " ");
        if (language == Language.KO) {
            assertThat(text).contains("사전 독립 감사 승인", "독립 검수 승인(`VERIFIED` 또는 `MET`)", "이월 차단 결함이 0건",
                    "시계열 장부 작업 등록", "`ACTIVE` 상태로 전환", "사후 소급 기록 대신");
        } else {
            assertThat(text).contains("Independent pre-deployment approval",
                    "independent verification (`VERIFIED` or `MET`, never author self-reported `RESOLVED` or `COMPLETED` alone)",
                    "zero open blocking defects", "Chronological ledger registration",
                    "transition it to `ACTIVE` before modifying the host", "rather than backfilling records");
        }
    }
}
