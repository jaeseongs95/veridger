// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.filter.annotation.TypeExcludeFilters;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTestInfrastructure;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.DevToolsBrowser;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.write.AdrSaveCommand;
import org.veridger.application.write.AdrService;
import org.veridger.application.write.FieldsInput;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.application.write.RecordVerificationCommand.ItemInput;
import org.veridger.application.write.RecordVerificationCommand.TargetInput;
import org.veridger.application.write.RecordVerificationService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.domain.value.Patch;
import org.veridger.testing.TestOwners;
import org.veridger.testing.database.TestDatabaseScanFilter;
import org.veridger.testing.database.TestDriverRegistration;
import org.veridger.testplatform.database.ClonedDatabaseInitializer;
import tools.jackson.databind.JsonNode;

/**
 * Real-browser empirical audit of the desktop and mobile layouts chosen by user agent, the manual mode toggle and the topbar
 * project quick-nav. It covers the Tabulator Flexbox auto-height and outer padding, the verification multi-target summary
 * modal, and the compact row height and expandable preview of the history. It also covers the top-layer Quick links modal of
 * /projects, the hidden button of /project-attributes, and Korean ranges with a single tilde in Markdown. Optionally writes
 * full-page Korean screenshots when
 * {@code -Dveridger.visual.audit.dir=<dir>} is set.
 */
@VeridgerKind("INT")
@ContextConfiguration(initializers = {ClonedDatabaseInitializer.class, TestDriverRegistration.class})
@SpringBootTest(classes = LedgerAdminApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {AdminTestSettings.TOKEN_PROPERTY, AdminTestSettings.AGENT_TOKEN_PROPERTY,
            AdminTestSettings.INSECURE_COOKIE, AdminTestSettings.NO_GLOBAL_CAP, AdminTestSettings.QUIET_BANNER,
            AdminTestSettings.QUIET_LOG, AdminTestSettings.NO_JMX, "ledger.admin.sign-in=token",
            "ledger.admin.oauth.enabled=true", "ledger.admin.update.enabled=false"})
@TypeExcludeFilters(TestDatabaseScanFilter.class)
@Import({AdminTestInfrastructure.class, Seeds.class})
class AdminUiDesktopMobileAndFixesScriptTest {

    @LocalServerPort
    private int port;

    @Autowired
    private Seeds seeds;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private RecordVerificationService verifications;

    @Autowired
    private RecordDeliverableService deliverables;

    @Autowired
    private AdrService adrs;

    @Autowired
    private GrantService grants;

    @Autowired
    private SaveService saves;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7377")
    @Test
    @DisplayName("Desktop/mobile UA shell split, topbar quick-nav, grid heights/padding, target & quick-links modals, and Korean Markdown hold in real Chromium")
    void desktopMobileSplitAndAllUiFixesHold(@TempDir Path work) throws Exception {
        Seeded project = seeds.project();
        Seeded second = seeds.project();
        grants.grant(new GrantCommand(Seeds.AUTHOR, project.project(),
                List.of("issue_update", "verification_record", "adr_create", "adr_update", "deliverable_create"),
                null, null), TestOwners.OWNER);
        seeds.milestone(project, "16.1.0");
        String longIssue = seeds.issue(project,
                "UPGRADE_PATH_REFUSED 안내 문구가 \"릴리스 표지가 없다\"고 설명하지만 현재 경로는 릴리스 표지를 요구하지 않음");
        List<String> targetIssues = new ArrayList<>();
        targetIssues.add(longIssue);
        for (int i = 0; i < 6; i++) {
            targetIssues.add(seeds.issue(project, "검증 대상 회귀 이슈 항목 " + (i + 1)));
        }
        String specId = seeds.spec(project, "프로젝트 종속 테스트케이스 및 관리자 화면 명세");
        String taskId = seeds.task(project, "관리자 데스크톱/모바일 셸 분리 및 UI 실측 정비");
        seeds.criterion(project, "01", "16.1.0", "UI-01");
        adrs.save(Seeds.AUTHOR, new AdrSaveCommand(UUID.randomUUID().toString(), null, null, project.project(),
                "데스크톱·모바일 셸 UA 분리 결정", "컨텍스트 설명",
                "결정 본문 WS-1~WS-6 범위와 ITEM13~15 유지, ~~구식~~ 제거",
                "대안 설명", "결과 요약", Seeds.AUTHOR, null, "ACCEPTED", null, null, null, Seeds.REASON));
        deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(
                UUID.randomUUID().toString(), "task", taskId, "code_change", "a".repeat(40), Seeds.REASON,
                "https://example.org/commits/1", "관리자 UI/UX 정비 산출물", "https://example.org/ci/1",
                "passed", null, false, seeds.archivedAttachment()));

        // Seed a realistic Korean milestone description with multiple single-tilde ranges (must NOT strike through)
        jdbc.sql("UPDATE milestone SET description = :desc WHERE project_id = :pid")
                .param("desc", "v16.1.0 정식 릴리스 발행 완료. WS-1~WS-6 범위 작업 및 잔여 8건(ITEM13~15)과 ~~취소선~~ 확인.")
                .param("pid", project.project())
                .update();

        // Seed a multi-target verification (8 targets) + a single-target verification
        List<TargetInput> eightTargets = new ArrayList<>();
        for (String id : targetIssues) {
            eightTargets.add(new TargetInput("issue", id));
        }
        eightTargets.add(new TargetInput("task", taskId));
        verifications.recordVerification(Seeds.AUTHOR, new RecordVerificationCommand(
                UUID.randomUUID().toString(), project.project(), eightTargets, "다중 대상 통합 검증 수행",
                List.of(new ItemInput("렌더링", "실측 확인", "정상", "정상", "PASS")),
                "PASS", Seeds.REASON, null, "Chrome 131 / PG 18", null));
        verifications.recordVerification(Seeds.AUTHOR, new RecordVerificationCommand(
                UUID.randomUUID().toString(), project.project(), List.of(new TargetInput("spec", specId)),
                "단일 대상 검증 수행", List.of(new ItemInput("명세", "검토", "정상", "정상", "PASS")),
                "PASS", Seeds.REASON, null, "Chrome 131 / PG 18", null));

        // Seed a huge JSON diff payload + long reason in history via real SaveService update
        String hugeRootCause = "대용량변경페이로드 상세 분석 내용: ".repeat(110);
        String longReason = "Wave 11C 완료: Tabulator ARIA 테이블 구조, 면제 결정 모달, 규칙 되돌리기 확인 모달, /grants 상시 가시 열, 모달·포커스·409 복구, OAuth·Passkey UI 정비 전체 검증 완료";
        saves.save(Seeds.AUTHOR, new SaveCommand(UUID.randomUUID().toString(), "issue", longIssue, 1L,
                new FieldsInput(null, null, null, null, null,
                        Patch.set("실제 운영 환경에서 다수 행의 대용량 JSON 변경 내용이 렌더링될 때 행 높이가 비정상적으로 커지던 현상 재현"),
                        Patch.set(hugeRootCause),
                        null, null, null, null, null, null, null, null, null, null, null, null),
                longReason));

        String captureDirProp = System.getenv("VERIDGER_VISUAL_AUDIT_DIR");
        if (captureDirProp == null || captureDirProp.isBlank()) {
            captureDirProp = System.getProperty("veridger.visual.audit.dir");
        }
        Path captureDir = (captureDirProp != null && !captureDirProp.isBlank()) ? Path.of(captureDirProp) : null;
        if (captureDir != null) {
            Files.createDirectories(captureDir);
        }

        String base = "http://127.0.0.1:" + port;
        try (DevToolsBrowser browser = DevToolsBrowser.start(work, 1920, 1080)) {
            browser.setLanguage("ko-KR", "ko-KR,ko;q=0.9,en;q=0.5");
            browser.setViewport(1920, 1080, false);
            browser.open(base + "/login");
            browser.submit("""
                    document.getElementById("token").value = %s;
                    document.querySelector("form").submit();
                    """.formatted(quotedToken()));

            // 1. Desktop 1920x1080 FHD fixed-viewport sweep & empirical measurements
            Map<String, String> desktopScreens = desktopScreens(project.project(), longIssue);
            for (var entry : desktopScreens.entrySet()) {
                browser.open(base + entry.getValue());
                JsonNode audit = browser.evaluate("""
                        (() => {
                          const mode = document.documentElement.getAttribute("data-view-mode");
                          const headerCount = document.querySelectorAll("header.topbar").length;
                          const quickNavCount = document.querySelectorAll(".vg-quick-actions, .topbar-quick-nav").length;
                          const overflow = document.documentElement.scrollWidth - window.innerWidth;
                          const bottomNav = document.getElementById("bottom-nav");
                          const bottomNavVisible = Boolean(bottomNav && getComputedStyle(bottomNav).display !== "none");
                          const cells = [...document.querySelectorAll(".veridger-grid .tabulator-cell")];
                          const staleHeightCells = cells.filter((c) => Boolean(c.style.height)).length;
                          const firstCell = document.querySelector(".veridger-grid .tabulator-cell:first-child");
                          const firstCol = document.querySelector(".veridger-grid .tabulator-col:first-child");
                          const firstCellPadL = firstCell ? Math.round(parseFloat(getComputedStyle(firstCell).paddingLeft)) : -1;
                          const firstColPadL = firstCol ? Math.round(parseFloat(getComputedStyle(firstCol).paddingLeft)) : -1;
                          const maxRowHeight = Math.max(0, ...[...document.querySelectorAll(".veridger-grid .tabulator-row")]
                              .map((r) => Math.round(r.getBoundingClientRect().height)));
                          const clippedCells = [];
                          for (const row of document.querySelectorAll(".veridger-grid .tabulator-row")) {
                            const rr = row.getBoundingClientRect();
                            if (rr.height <= 0) { continue; }
                            for (const cell of row.querySelectorAll(":scope > .tabulator-cell")) {
                              const cr = cell.getBoundingClientRect();
                              if (cr.top < rr.top - 2 || cr.bottom > rr.bottom + 2) {
                                clippedCells.push(cell.textContent.trim().slice(0, 40));
                              }
                            }
                          }
                          return {
                            mode, headerCount, quickNavCount, overflow, bottomNavVisible, staleHeightCells,
                            firstCellPadL, firstColPadL, maxRowHeight, clippedCells
                          };
                        })()""");
                assertThat(audit.get("mode").asString()).as(entry.getKey() + " desktop mode").isEqualTo("desktop");
                assertThat(audit.get("headerCount").asInt()).as(entry.getKey() + " exactly one topbar").isEqualTo(1);
                assertThat(audit.get("quickNavCount").asInt()).as(entry.getKey() + " no redundant quick-nav bar").isZero();
                assertThat(audit.get("overflow").asInt()).as(entry.getKey() + " horizontal overflow").isLessThanOrEqualTo(0);
                assertThat(audit.get("bottomNavVisible").asBoolean()).as(entry.getKey() + " bottom nav hidden on desktop").isFalse();
                assertThat(audit.get("staleHeightCells").asInt()).as(entry.getKey() + " zero stale inline heights").isZero();
                assertThat(audit.get("clippedCells").size()).as(entry.getKey() + " zero clipped/overlapping cells").isZero();
                if (audit.get("firstCellPadL").asInt() >= 0) {
                    assertThat(audit.get("firstCellPadL").asInt()).as(entry.getKey() + " first cell left padding").isGreaterThanOrEqualTo(15);
                    assertThat(audit.get("firstColPadL").asInt()).as(entry.getKey() + " first col left padding").isGreaterThanOrEqualTo(15);
                }
                if (captureDir != null) {
                    browser.captureViewport(captureDir.resolve("desktop-1920x1080-" + entry.getKey() + ".png"));
                }
            }

            // 2. Verify /issues at 1280x800 has clean single topbar and zero redundant quick-nav bar
            browser.setViewport(1280, 800, false);
            browser.open(base + "/issues?project=" + project.project());
            JsonNode navCheck = browser.evaluate("""
                    (() => ({
                      headerCount: document.querySelectorAll("header.topbar").length,
                      quickNavCount: document.querySelectorAll(".vg-quick-actions, .topbar-quick-nav").length,
                      overflow: document.documentElement.scrollWidth - window.innerWidth
                    }))()""");
            assertThat(navCheck.get("headerCount").asInt()).isEqualTo(1);
            assertThat(navCheck.get("quickNavCount").asInt()).isZero();
            assertThat(navCheck.get("overflow").asInt()).isLessThanOrEqualTo(0);
            if (captureDir != null) {
                browser.captureViewport(captureDir.resolve("desktop-1280x800-issues.png"));
            }

            // 3. Verify /verifications multi-target summary + modal & zero clipping at 1920x1080
            browser.setViewport(1920, 1080, false);
            browser.open(base + "/verifications?project=" + project.project());
            JsonNode verCheck = browser.evaluate("""
                    (() => {
                      const moreBtn = document.querySelector("[data-open-verification-targets]");
                      const visiblePrimary = moreBtn ? moreBtn.closest(".verification-targets").querySelectorAll(".verification-targets-primary").length : 0;
                      const hiddenFull = moreBtn ? Boolean(moreBtn.closest(".verification-targets").querySelector(".verification-targets-full[hidden]")) : false;
                      moreBtn.click();
                      const dlg = document.getElementById("modal-verification-targets");
                      const items = dlg ? dlg.querySelectorAll("#verification-targets-modal-list > li").length : 0;
                      const dr = dlg ? dlg.getBoundingClientRect() : null;
                      return {
                        btnText: moreBtn.textContent.trim(),
                        visiblePrimary,
                        hiddenFull,
                        modalOpen: Boolean(dlg && dlg.open),
                        modalItemCount: items,
                        modalInViewport: Boolean(dr && dr.top >= 0 && dr.bottom <= window.innerHeight)
                      };
                    })()""");
            assertThat(verCheck.get("btnText").asString()).contains("7");
            assertThat(verCheck.get("visiblePrimary").asInt()).isEqualTo(1);
            assertThat(verCheck.get("hiddenFull").asBoolean()).isTrue();
            assertThat(verCheck.get("modalOpen").asBoolean()).isTrue();
            assertThat(verCheck.get("modalItemCount").asInt()).isEqualTo(8);
            assertThat(verCheck.get("modalInViewport").asBoolean()).isTrue();
            if (captureDir != null) {
                browser.captureViewport(captureDir.resolve("desktop-1920x1080-verifications-modal.png"));
            }

            // 4. Verify /history compact row height with huge JSON + expanding <details> never overlaps header
            browser.open(base + "/history?project=" + project.project());
            JsonNode histCheck = browser.evaluate("""
                    (() => {
                      const rows = [...document.querySelectorAll(".history-table.veridger-grid .tabulator-row")];
                      const maxBefore = Math.max(...rows.map((r) => Math.round(r.getBoundingClientRect().height)));
                      const details = document.querySelector(".history-table .table-text-preview");
                      const hugeJsonRow = details ? details.closest(".tabulator-row") : null;
                      const hugeJsonRowHeight = hugeJsonRow ? Math.round(hugeJsonRow.getBoundingClientRect().height) : -1;
                      const headerRect = document.querySelector(".history-table .tabulator-header").getBoundingClientRect();
                      let overlapHeader = false;
                      if (details) {
                        details.querySelector("summary").click();
                        const sr = details.querySelector("summary").getBoundingClientRect();
                        overlapHeader = sr.top < headerRect.bottom - 1;
                      }
                      const jsonBtn = document.querySelector("[data-open-history-json]");
                      return {
                        maxBefore,
                        hugeJsonRowHeight,
                        hasDetails: Boolean(details),
                        overlapHeader,
                        hasJsonBtn: Boolean(jsonBtn)
                      };
                    })()""");
            assertThat(histCheck.get("maxBefore").asInt()).as("/history all rows stay compact").isLessThan(210);
            assertThat(histCheck.get("hugeJsonRowHeight").asInt()).as("/history row with 2KB+ JSON stays compact").isBetween(40, 150);
            assertThat(histCheck.get("hasDetails").asBoolean()).isTrue();
            assertThat(histCheck.get("overlapHeader").asBoolean()).as("expanded details never overlaps header").isFalse();
            assertThat(histCheck.get("hasJsonBtn").asBoolean()).isTrue();
            if (captureDir != null) {
                browser.evaluate("document.querySelector('.history-table .table-text-preview')?.scrollIntoView({block: 'center'});");
                browser.captureViewport(captureDir.resolve("desktop-1920x1080-history-expanded.png"));
            }

            // 5. Verify /projects hides /project-attributes button & Quick links opens unclipped top-layer modal
            browser.open(base + "/projects");
            JsonNode projCheck = browser.evaluate("""
                    (() => {
                      const hasAttrBtn = Boolean(document.querySelector('a[href="/project-attributes"]'));
                      const btn = document.querySelector("[data-open-project-links]");
                      btn.click();
                      const dlg = document.getElementById("modal-project-links");
                      const links = dlg ? [...dlg.querySelectorAll("#modal-project-links-grid a")] : [];
                      const dr = dlg ? dlg.getBoundingClientRect() : null;
                      return {
                        hasAttrBtn,
                        modalOpen: Boolean(dlg && dlg.open),
                        linkCount: links.length,
                        modalInViewport: Boolean(dr && dr.top >= 0 && dr.bottom <= window.innerHeight && dr.left >= 0 && dr.right <= window.innerWidth)
                      };
                    })()""");
            assertThat(projCheck.get("hasAttrBtn").asBoolean()).isFalse();
            assertThat(projCheck.get("modalOpen").asBoolean()).isTrue();
            assertThat(projCheck.get("linkCount").asInt()).isGreaterThanOrEqualTo(10);
            assertThat(projCheck.get("modalInViewport").asBoolean()).isTrue();
            if (captureDir != null) {
                browser.captureViewport(captureDir.resolve("desktop-1920x1080-projects-links-modal.png"));
            }

            // 6. Verify the description of a milestone: Korean single-tilde range text has ZERO bogus strikethrough
            browser.open(base + "/milestones?project=" + project.project());
            browser.open(base + browser.evaluate("document.querySelector('.milestone-name').getAttribute('href')").asString());
            JsonNode msCheck = browser.evaluate("""
                    (() => {
                      const dels = [...document.querySelectorAll(".md-prose del")].map((d) => d.textContent.trim());
                      const text = document.querySelector("main").textContent;
                      return { dels, hasRange1: text.includes("WS-1~WS-6"), hasRange2: text.includes("ITEM13~15") };
                    })()""");
            assertThat(msCheck.get("hasRange1").asBoolean()).isTrue();
            assertThat(msCheck.get("hasRange2").asBoolean()).isTrue();
            assertThat(msCheck.get("dels").size()).isEqualTo(1);
            assertThat(msCheck.get("dels").get(0).asString()).isEqualTo("취소선");

            // 7. Verify issue detail '최근 변경' <details> expands cleanly without overlapping or clipping header/rows
            browser.open(base + "/issues/" + longIssue);
            JsonNode detailHist = browser.evaluate("""
                    (() => {
                      const details = document.querySelector(".veridger-grid .table-text-preview");
                      const grid = details?.closest(".veridger-grid");
                      const wrap = details?.closest(".table-wrap");
                      const header = grid?.querySelector(".tabulator-header");
                      if (!details || !grid || !wrap || !header) { return { found: false }; }
                      details.querySelector("summary").click();
                      details.scrollIntoView({block: "center"});
                      const sr = details.querySelector("summary").getBoundingClientRect();
                      const hr = header.getBoundingClientRect();
                      const wr = wrap.getBoundingClientRect();
                      const rows = [...grid.querySelectorAll(".tabulator-row")];
                      const clippedRows = rows.filter((r) => {
                        const rr = r.getBoundingClientRect();
                        return rr.top < hr.bottom - 1 || rr.bottom > wr.bottom + 2;
                      }).length;
                      return {
                        found: true,
                        overlapHeader: sr.top < hr.bottom - 1,
                        headerClipped: hr.top < wr.top - 1 || hr.height < 30,
                        wrapScrollTop: Math.round(wrap.scrollTop),
                        rowCount: rows.length,
                        clippedRows
                      };
                    })()""");
            assertThat(detailHist.get("found").asBoolean()).isTrue();
            assertThat(detailHist.get("overlapHeader").asBoolean()).isFalse();
            assertThat(detailHist.get("headerClipped").asBoolean()).as("header is never vertically clipped").isFalse();
            assertThat(detailHist.get("wrapScrollTop").asInt()).as("table-wrap never scrolls vertically").isZero();
            assertThat(detailHist.get("rowCount").asInt()).isEqualTo(2);
            assertThat(detailHist.get("clippedRows").asInt()).as("all rows stay visible inside table-wrap").isZero();
            if (captureDir != null) {
                browser.captureViewport(captureDir.resolve("desktop-1920x1080-issue-detail-expanded.png"));
            }

            // 8. Verify footer manual toggle: Desktop -> Mobile -> Auto
            browser.open(base + "/issues?project=" + project.project());
            browser.submit("""
                    document.querySelector('.view-mode-switch button[value="mobile"]').click();
                    """);
            JsonNode forcedMobile = browser.evaluate("""
                    (() => ({
                      mode: document.documentElement.getAttribute("data-view-mode"),
                      hasAutoReset: Boolean(document.querySelector('.view-mode-switch button[value="auto"]')),
                      bottomNavVisible: getComputedStyle(document.getElementById("bottom-nav")).display !== "none",
                      gridCount: document.querySelectorAll(".veridger-grid").length
                    }))()""");
            assertThat(forcedMobile.get("mode").asString()).isEqualTo("mobile");
            assertThat(forcedMobile.get("hasAutoReset").asBoolean()).isTrue();
            assertThat(forcedMobile.get("bottomNavVisible").asBoolean()).isTrue();
            assertThat(forcedMobile.get("gridCount").asInt()).isZero();

            browser.submit("""
                    document.querySelector('.view-mode-switch button[value="auto"]').click();
                    """);
            JsonNode restoredDesktop = browser.evaluate("""
                    (() => ({
                      mode: document.documentElement.getAttribute("data-view-mode"),
                      hasAutoReset: Boolean(document.querySelector('.view-mode-switch button[value="auto"]')),
                      gridCount: document.querySelectorAll(".veridger-grid").length
                    }))()""");
            assertThat(restoredDesktop.get("mode").asString()).isEqualTo("desktop");
            assertThat(restoredDesktop.get("hasAutoReset").asBoolean()).isFalse();
            assertThat(restoredDesktop.get("gridCount").asInt()).isPositive();

            // 9. Verify real Mobile UA (390x844, Sec-CH-UA-Mobile: ?1) dedicated mobile shell
            browser.setViewport(390, 844, true);
            for (String screen : List.of("overview", "issues", "verifications", "history", "projects")) {
                browser.open(base + desktopScreens.get(screen));
                JsonNode mob = browser.evaluate("""
                        (() => ({
                          mode: document.documentElement.getAttribute("data-view-mode"),
                          headerCount: document.querySelectorAll("header.topbar").length,
                          overflow: document.documentElement.scrollWidth - window.innerWidth,
                          bottomNavVisible: getComputedStyle(document.getElementById("bottom-nav")).display !== "none",
                          quickNavCount: document.querySelectorAll(".vg-quick-actions, .topbar-quick-nav").length,
                          gridCount: document.querySelectorAll(".veridger-grid").length
                        }))()""");
                assertThat(mob.get("mode").asString()).as("mobile UA " + screen).isEqualTo("mobile");
                assertThat(mob.get("headerCount").asInt()).as("mobile single topbar " + screen).isEqualTo(1);
                assertThat(mob.get("overflow").asInt()).as("mobile overflow " + screen).isLessThanOrEqualTo(0);
                assertThat(mob.get("bottomNavVisible").asBoolean()).as("mobile bottom nav " + screen).isTrue();
                assertThat(mob.get("quickNavCount").asInt()).as("mobile no quick nav " + screen).isZero();
                assertThat(mob.get("gridCount").asInt()).as("mobile uses stacked cards not Tabulator " + screen).isZero();
                if (captureDir != null) {
                    browser.captureViewport(captureDir.resolve("mobile-390x844-" + screen + ".png"));
                }
            }
            assertThat(browser.cspViolations()).as("zero CSP violations across desktop and mobile audit").isEmpty();
            assertThat(second.project()).isNotBlank();
        }
    }

    /** The screens of the desktop sweep: name to address. */
    private static Map<String, String> desktopScreens(String project, String longIssue) {
        Map<String, String> screens = new LinkedHashMap<>();
        screens.put("overview", "/?project=" + project);
        screens.put("issues", "/issues?project=" + project);
        screens.put("specs", "/specs?project=" + project);
        screens.put("tasks", "/tasks?project=" + project);
        screens.put("milestones", "/milestones?project=" + project);
        screens.put("verifications", "/verifications?project=" + project);
        screens.put("criteria", "/criteria?project=" + project);
        screens.put("deliverables", "/deliverables?project=" + project);
        screens.put("adrs", "/adrs?project=" + project);
        screens.put("history", "/history?project=" + project);
        screens.put("projects", "/projects");
        screens.put("issue-detail", "/issues/" + longIssue);
        screens.put("grants", "/grants");
        screens.put("oauth", "/oauth");
        screens.put("attachments", "/attachments");
        return screens;
    }

    /** The admin token as a JavaScript string literal. */
    private static String quotedToken() {
        String text = AdminTestSettings.TOKEN;
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
