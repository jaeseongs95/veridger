// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.ProvidedPreset;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.MultiValueMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.Shown;
import org.veridger.testing.TestOwners;

/**
 * Verifies the v4.0.0 session-centric /grants access console: direct 1-step session grants without keys/tokens,
 * unified session cards in EN & KO, atomic single-transaction /grants/sync (add + remove + no-op + clear), CSRF
 * enforcement, and HTML 4xx recovery with preserved input.
 */
@VeridgerKind("INT")
@AdminTest
class GrantsUxTest {

    private static final AtomicInteger SEQUENCE = new AtomicInteger();
    private static final Pattern SHOWN_GRANTS = Pattern.compile("data-grants=\"([^\"]*)\"");

    @Autowired
    private MockMvc mvc;

    @Autowired
    private Seeds seeds;

    @Autowired
    private GrantService grants;

    @Autowired
    private JdbcClient jdbc;

    private static String author(String prefix) {
        return "agent:" + prefix + "-" + SEQUENCE.incrementAndGet();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7712")
    @Test
    @DisplayName("GUX-01: /grants groups granted sessions into session cards in EN and KO without key or token ceremony")
    void gux01_sessionCardsRenderInEnAndKo() throws Exception {
        Seeded project = seeds.project();
        String stem = "gux01-" + SEQUENCE.incrementAndGet();
        String firstAuthor = "agent:" + stem + "-first";
        String secondAuthor = "agent:" + stem + "-second";
        Browser browser = Browser.signedIn(mvc);

        browser.perform(browser.form("/grants/author", Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "author", firstAuthor, "project",
                project.project(), "scopes", "issue_create", "scopes", "task_create"), browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection());
        browser.perform(browser.form("/grants/author", Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "author", secondAuthor, "project",
                project.project(), "scopes", "spec_create"), browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection());

        String enHtml = browser.perform(browser.get("/grants").param("q", stem).header(HttpHeaders.ACCEPT_LANGUAGE, "en"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(enHtml).contains("data-session-id", "/grants/sync", "/grants/author")
                .contains(firstAuthor, secondAuthor)
                .contains("aria-label=\"Help for Verify\"", "completed specification, task, or criterion to Active")
                .doesNotContain("/grants/preview", "/grants/tokens", "/grants/keys/revoke");

        String koHtml = browser.perform(browser.get("/grants").header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(koHtml).contains("세션 권한 관리", "세션 목록", "변경 저장",
                "aria-label=\"검증 권한 도움말\"", "완료 보고된 명세·작업·출시 기준을 진행 중으로");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7713")
    @Test
    @DisplayName("GRX-17: the detail of a session shows the decision record permissions as a group of its own, in the table of"
            + " each project and in the editor, in English and Korean")
    void grx17_decisionRecordPermissionsAreAGroupOfTheDetail() throws Exception {
        Seeded project = seeds.project();
        String session = author("grx17");
        Browser browser = Browser.signedIn(mvc);
        browser.perform(browser.form("/grants/author", Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "author", session, "project",
                project.project(), "scopes", "issue_create", "scopes", "adr_create"), browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection());

        String enHtml = browser.perform(browser.get("/grants").param("q", session).param("session", session)
                .header(HttpHeaders.ACCEPT_LANGUAGE, "en")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        assertThat(enHtml).containsSubsequence(">Project</th>", ">Read</th>", ">Milestones</th>", ">Decisions</th>", ">Verify</th>")
                .containsSubsequence("Read: </span>", "Milestones: </span>", "Decisions: </span>", ">1 of 2<")
                .contains("data-scope-preset=\"view\" data-scope-preset-scopes=\"read\" data-scope-preset-name=\"View\"")
                .contains("data-scope-group=\"adr\"", "All decision record permissions");

        String koHtml = browser.perform(browser.get("/grants").param("q", session).param("session", session)
                .header(HttpHeaders.ACCEPT_LANGUAGE, "ko")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        assertThat(koHtml).containsSubsequence(">프로젝트</th>", ">조회</th>", ">마일스톤</th>", ">결정 기록</th>")
                .contains("data-scope-preset=\"view\" data-scope-preset-scopes=\"read\" data-scope-preset-name=\"조회\"")
                .contains("data-scope-group=\"adr\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9751")
    @Test
    @DisplayName("the detail of a session shows the test and work rule permissions, and names the choice of each project: the"
            + " provided preset when it is exactly that, or else the number of permissions, in English and Korean")
    void theDetailNamesThePresetAndShowsTestsAndRules() throws Exception {
        Seeded reviewed = seeds.project();
        Seeded own = seeds.project();
        String session = author("preset-name");
        Browser browser = Browser.signedIn(mvc);
        MultiValueMap<String, String> review = Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "author", session, "project", reviewed.project());
        ProvidedPreset.REVIEW.scopes().forEach(scope -> review.add("scopes", scope.token()));
        browser.perform(browser.form("/grants/author", review, browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection());
        browser.perform(browser.form("/grants/author", Form.of("author", session, "project", own.project(), "scopes", "read",
                "scopes", "test_upload", "scopes", "rule_propose"), browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection());

        String en = detail(browser, session, "en");
        assertThat(en).containsSubsequence(">Verification records</th>", ">Tests</th>", ">Work rules</th>", ">Verify</th>")
                .contains("<span class=\"matrix-preset\">Review</span>", "<span class=\"matrix-preset\">Custom · 3</span>")
                .containsSubsequence("Tests: </span>", ">1 of 3<", "Work rules: </span>", ">1 of 2<");
        assertThat(detail(browser, session, "ko")).containsSubsequence(">검증 기록</th>", ">테스트</th>", ">작업 규칙</th>")
                .contains("<span class=\"matrix-preset\">검수</span>", "<span class=\"matrix-preset\">사용자 지정 · 3개</span>");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9752")
    @Test
    @DisplayName("a refused change of the permissions comes back with what was chosen and typed, against what the session still"
            + " holds, so the page can say what is not saved yet")
    void aRefusedSyncKeepsTheChoiceAndTheStoredGrants() throws Exception {
        Seeded project = seeds.project();
        String session = author("refused");
        Browser browser = Browser.signedIn(mvc);
        browser.perform(browser.form("/grants/author", Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "author", session, "project",
                project.project(), "scopes", "read", "note", "stored note"), browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection());

        String html = browser.perform(browser.form("/grants/sync", Form.of("author", session, "project", project.project(),
                "scopes", "read", "scopes", "verify", "expiresAt", "tomorrow", "note", "typed note", "returnTo",
                "/grants?q=" + session + "&session=" + session), browser.csrfOf("/grants")))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();

        assertThat(html).contains("data-initial-scopes=\"read\"", "data-initial-note=\"stored note\"", "value=\"tomorrow\"",
                "value=\"typed note\"")
                .containsPattern("<input type=\"checkbox\" name=\"scopes\" value=\"verify\" checked=\"checked\">");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10076")
    @Test
    @DisplayName("the permission editor that was opened before a permission was taken back does not grant it again: the save is"
            + " refused, also when it is sent again, and the editor opened again saves")
    void anEditorOpenedBeforeARevocationDoesNotGrantAgain() throws Exception {
        Seeded project = seeds.project();
        String session = author("stale-editor");
        Browser browser = Browser.signedIn(mvc);
        browser.perform(browser.form("/grants/author", Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "author", session, "project",
                project.project(), "scopes", "issue_create", "scopes", "task_create"), browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection());
        String opened = shownOnThePage(browser, session);
        grants.revoke(new RevokeCommand(session, project.project(), "task_create"), TestOwners.OWNER);

        String refused = browser.perform(browser.form("/grants/sync", Form.of("author", session, "project", project.project(),
                "scopes", "issue_create", "scopes", "task_create", "scopes", "verify", "shownGrants", opened, "returnTo",
                "/grants?q=" + session + "&session=" + session), browser.csrfOf("/grants"))
                .header(HttpHeaders.ACCEPT_LANGUAGE, "en")).andExpect(status().isConflict()).andReturn().getResponse()
                .getContentAsString();
        assertThat(refused).contains("name=\"shownGrants\" id=\"edit-scopes-shown\" value=\"" + opened + "\"",
                ">Load latest</a>");
        assertThat(grants.live(session)).extracting(grant -> grant.scope().token()).containsExactly("issue_create");

        browser.perform(browser.form("/grants/sync", Form.of("author", session, "project", project.project(), "scopes",
                "issue_create", "scopes", "verify", "shownGrants", shownOnThePage(browser, session)),
                browser.csrfOf("/grants"))).andExpect(status().is3xxRedirection());
        assertThat(grants.live(session)).extracting(grant -> grant.scope().token())
                .containsExactlyInAnyOrder("issue_create", "verify");
    }

    /** What the button of the only project of the session gives the permission editor as shown. */
    private String shownOnThePage(Browser browser, String session) throws Exception {
        Matcher shown = SHOWN_GRANTS.matcher(detail(browser, session, "en"));
        return shown.find() ? shown.group(1) : "";
    }

    private String detail(Browser browser, String session, String language) throws Exception {
        return browser.perform(browser.get("/grants").param("q", session).param("session", session)
                .header(HttpHeaders.ACCEPT_LANGUAGE, language)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7714")
    @Test
    @DisplayName("GRX-18: the detail of a session shows the verification record permission as a group of its own, in the table"
            + " of each project and in the editor, in English and Korean")
    void grx18_verificationRecordPermissionIsAGroupOfTheDetail() throws Exception {
        Seeded project = seeds.project();
        String session = author("grx18");
        Browser browser = Browser.signedIn(mvc);
        browser.perform(browser.form("/grants/author", Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "author", session, "project",
                project.project(), "scopes", "issue_create", "scopes", "verification_record"), browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection());

        String enHtml = browser.perform(browser.get("/grants").param("q", session).param("session", session)
                .header(HttpHeaders.ACCEPT_LANGUAGE, "en")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        assertThat(enHtml).containsSubsequence(">Decisions</th>", ">Verification records</th>", ">Verify</th>")
                .containsSubsequence("Verification records: </span>", ">All<")
                .contains("data-scope-group=\"verification\"", "All verification record permissions");

        String koHtml = browser.perform(browser.get("/grants").param("q", session).param("session", session)
                .header(HttpHeaders.ACCEPT_LANGUAGE, "ko")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        assertThat(koHtml).containsSubsequence(">결정 기록</th>", ">검증 기록</th>")
                .contains("data-scope-group=\"verification\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7715")
    @Test
    @DisplayName("GUX-02: POST /grants/sync atomically adds new scopes, revokes removed scopes, keeps unchanged grant IDs, and records both audit entries")
    void gux02_syncAtomicallyAddsAndRevokesScopes() throws Exception {
        Seeded project = seeds.project();
        String session = author("sync");
        Browser browser = Browser.signedIn(mvc);

        browser.perform(browser.form("/grants/author", Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "author", session, "project",
                project.project(), "scopes", "issue_create", "scopes", "spec_create", "scopes", "task_create", "note", "initial"),
                browser.csrfOf("/grants"))).andExpect(status().is3xxRedirection());

        Long originalIssueId = grants.live(session).stream()
                .filter(g -> "issue_create".equals(g.scope().token())).findFirst().orElseThrow().id();
        Long originalTaskId = grants.live(session).stream()
                .filter(g -> "task_create".equals(g.scope().token())).findFirst().orElseThrow().id();

        MultiValueMap<String, String> syncForm = Form.of("author", session, "project", project.project(),
                "scopes", "issue_create", "scopes", "task_create", "scopes", "deliverable_create", "scopes", "verify",
                "note", "initial", "shownGrants", seeds.shownGrants(session));
        browser.perform(browser.form("/grants/sync", syncForm, browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("flashKey", "flash.grantSynced"));

        List<SessionGrant> after = grants.live(session);
        assertThat(after).extracting(g -> g.scope().token())
                .containsExactlyInAnyOrder("issue_create", "task_create", "deliverable_create", "verify");
        assertThat(after.stream().filter(g -> "issue_create".equals(g.scope().token())).findFirst().orElseThrow().id())
                .isEqualTo(originalIssueId);
        assertThat(after.stream().filter(g -> "task_create".equals(g.scope().token())).findFirst().orElseThrow().id())
                .isEqualTo(originalTaskId);

        List<@Nullable String> ops = jdbc.sql("SELECT operation FROM owner_audit WHERE subject = :sub ORDER BY id")
                .param("sub", session + "|" + project.project()).query(String.class).list();
        assertThat(ops).containsExactly("GRANT_ISSUED", "GRANT_REVOKED", "GRANT_ISSUED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7716")
    @Test
    @DisplayName("GUX-03: POST /grants/sync handles no-op without audit churn and allows clearing all scopes")
    void gux03_syncNoOpAndClearAll() throws Exception {
        Seeded project = seeds.project();
        String session = author("sync-edge");
        Browser browser = Browser.signedIn(mvc);

        browser.perform(browser.form("/grants/author", Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "author", session, "project",
                project.project(), "scopes", "issue_create", "scopes", "task_create"), browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection());

        int auditBefore = jdbc.sql("SELECT COUNT(*) FROM owner_audit WHERE subject = :sub")
                .param("sub", session + "|" + project.project()).query(Integer.class).single();

        browser.perform(browser.form("/grants/sync", Form.of("author", session, "project", project.project(),
                "scopes", "issue_create", "scopes", "task_create", "shownGrants", seeds.shownGrants(session)),
                browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("flashKey", "flash.grantUnchanged"));

        int auditAfterNoOp = jdbc.sql("SELECT COUNT(*) FROM owner_audit WHERE subject = :sub")
                .param("sub", session + "|" + project.project()).query(Integer.class).single();
        assertThat(auditAfterNoOp).isEqualTo(auditBefore);

        browser.perform(browser.form("/grants/sync", Form.of("author", session, "project", project.project(),
                "shownGrants", seeds.shownGrants(session)), browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("flashKey", "flash.grantSynced"));
        assertThat(grants.live(session)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9753")
    @Test
    @DisplayName("POST /grants/sync stores a new expiry alone for the permissions that stay, and says that it saved")
    void syncStoresTheExpiryAlone() throws Exception {
        Seeded project = seeds.project();
        String session = author("sync-expiry");
        Browser browser = Browser.signedIn(mvc);
        browser.perform(browser.form("/grants/author", Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "author", session, "project",
                project.project(), "scopes", "issue_create", "scopes", "read", "expiresAt", "2099-12-31T00:00:00Z"),
                browser.csrfOf("/grants"))).andExpect(status().is3xxRedirection());

        browser.perform(browser.form("/grants/sync", Form.of("author", session, "project", project.project(),
                "scopes", "issue_create", "scopes", "read", "expiresAt", "2099-06-30T00:00:00Z", "note", "",
                "shownGrants", seeds.shownGrants(session)), browser.csrfOf("/grants"))).andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("flashKey", "flash.grantSynced"));

        assertThat(grants.live(session)).hasSize(2)
                .allSatisfy(grant -> assertThat(grant.expiresAt()).isEqualTo(Instant.parse("2099-06-30T00:00:00Z")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9754")
    @Test
    @DisplayName("POST /grants/sync with an emptied expiry removes the expiry and keeps the note, with an emptied note or one of "
            + "spaces removes the note and keeps the expiry, and says that it saved")
    void syncRemovesAnEmptiedExpiryOrNote() throws Exception {
        Seeded project = seeds.project();
        Browser browser = Browser.signedIn(mvc);
        String expiry = "2099-12-31T00:00:00Z";
        for (String[] sent : new String[][] {{"", "kept"}, {expiry, ""}, {expiry, "   "}}) {
            String session = author("sync-remove");
            browser.perform(browser.form("/grants/author", Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "author", session, "project",
                    project.project(), "scopes", "issue_create", "expiresAt", expiry, "note", "kept"),
                    browser.csrfOf("/grants"))).andExpect(status().is3xxRedirection());

            browser.perform(browser.form("/grants/sync", Form.of("author", session, "project", project.project(),
                    "scopes", "issue_create", "expiresAt", sent[0], "note", sent[1], "shownGrants", seeds.shownGrants(session)),
                    browser.csrfOf("/grants")))
                    .andExpect(status().is3xxRedirection()).andExpect(flash().attribute("flashKey", "flash.grantSynced"));

            assertThat(grants.live(session)).singleElement().satisfies(grant -> {
                assertThat(grant.expiresAt()).isEqualTo(sent[0].isEmpty() ? null : Instant.parse(expiry));
                assertThat(grant.note()).isEqualTo(sent[1].isBlank() ? null : "kept");
            });
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9755")
    @Test
    void takingAwayOnePermissionKeepsTheOtherWithItsMetadata() throws Exception {
        Seeded project = seeds.project();
        String session = author("split");
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/grants");
        browser.perform(browser.form("/grants/author", Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "author", session, "project",
                project.project(), "scopes", "issue_create", "scopes", "issue_update", "note", "original"), csrf))
                .andExpect(status().is3xxRedirection());
        var original = grants.live(session).stream().filter(grant -> "issue_create".equals(grant.scope().token()))
                .findFirst().orElseThrow();

        String html = browser.perform(browser.get("/grants").header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(html).contains("이슈 생성", "이슈 수정", "명세 작성", "명세 수정")
                .contains("data-scope-chip=\"issue_create\"", "data-scope-chip=\"issue_update\"")
                .contains("이슈 전체", "명세 전체", "작업 전체", "출시 기준 전체", "산출물 전체", "마일스톤 전체")
                .doesNotContain("data-scope-group=\"verify\"");

        browser.perform(browser.form("/grants/sync", Form.of("author", session, "project", project.project(),
                "scopes", "issue_create", "shownGrants", seeds.shownGrants(session)), browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection());
        assertThat(grants.live(session)).singleElement().satisfies(grant -> {
            assertThat(grant.id()).isEqualTo(original.id());
            assertThat(grant.scope().token()).isEqualTo("issue_create");
            assertThat(grant.note()).isEqualTo("original");
            assertThat(grant.grantedAt()).isEqualTo(original.grantedAt());
            assertThat(grant.expiresAt()).isEqualTo(original.expiresAt());
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7717")
    @Test
    @DisplayName("GUX-04: POST /grants/sync enforces CSRF (403 without token) and owner authentication")
    void gux04_syncRequiresCsrfAndOwnerSession() throws Exception {
        Seeded project = seeds.project();
        Browser browser = Browser.signedIn(mvc);

        browser.perform(browser.form("/grants/sync",
                Form.of("author", author("no-csrf"), "project", project.project(), "scopes", "issue_create"), null)
                .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());

        Browser anonymous = new Browser(mvc);
        anonymous.perform(anonymous.form("/grants/sync",
                Form.of("author", author("anon"), "project", project.project(), "scopes", "issue_create"),
                anonymous.csrfOf("/login")).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7718")
    @Test
    @DisplayName("GUX-05: POST /grants/author returns HTML 404 on unknown project with preserved author input and zero grants")
    void gux05_grantAuthorHtmlRecoveryOnUnknownProject() throws Exception {
        String badProjSession = author("badproj");
        Browser browser = Browser.signedIn(mvc);

        String recoveryHtml = browser.perform(browser.form("/grants/author",
                Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "author", badProjSession, "project", "no-such-project-gux", "scopes", "issue_create"),
                browser.csrfOf("/grants")))
                .andExpect(status().isNotFound())
                .andReturn().getResponse().getContentAsString();
        assertThat(recoveryHtml).contains("Could not save the form").contains("value=\"" + badProjSession + "\"");
        assertThat(grants.live(badProjSession)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7719")
    @Test
    @DisplayName("GUX-06: /grants renders split host and sessionId inputs for a grant, strips duplicate host prefix, revokes only a named session, and preserves custom host on 4xx")
    void gux06_splitHostAndSessionIdInputs() throws Exception {
        Seeded project = seeds.project();
        String sid = "split-" + SEQUENCE.incrementAndGet();
        String customSid = "custom-" + SEQUENCE.incrementAndGet();
        Browser browser = Browser.signedIn(mvc);

        String page = browser.perform(browser.get("/grants").header(HttpHeaders.ACCEPT_LANGUAGE, "en"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(page).contains("id=\"enrolled-host\"", "id=\"enrolled-session-id\"")
                .as("a revocation starts from the session of the list, not from a typed ID")
                .doesNotContain("id=\"revoke-host\"", "id=\"revoke-session-id\"");

        // Grant using split host + sessionId (with redundant host prefix pasted in sessionId)
        browser.perform(browser.form("/grants/author", Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "host", "codex", "sessionId", "codex:" + sid,
                "project", project.project(), "scopes", "issue_create", "scopes", "task_create"), browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection());
        assertThat(grants.live("codex:" + sid)).extracting(g -> g.scope().token())
                .containsExactlyInAnyOrder("issue_create", "task_create");

        // Grant using custom host
        browser.perform(browser.form("/grants/author", Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "host", "custom", "customHost", "agent",
                "sessionId", customSid, "project", project.project(), "scopes", "spec_create"), browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection());
        assertThat(grants.live("agent:" + customSid)).extracting(g -> g.scope().token()).containsExactly("spec_create");

        // Session card renders host badge and session id cleanly
        String withCards = browser.perform(browser.get("/grants").param("q", sid).header(HttpHeaders.ACCEPT_LANGUAGE, "en"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(withCards).contains("badge-host", "codex", sid, "data-author=\"codex:" + sid + "\"");

        // A revocation names the session: split host and session fields name none and revoke nothing
        browser.perform(browser.form("/grants/revoke", Form.of("host", "codex", "sessionId", sid,
                "project", project.project()), browser.csrfOf("/grants")))
                .andExpect(status().is4xxClientError());
        assertThat(grants.live("codex:" + sid)).hasSize(2);
        browser.perform(browser.form("/grants/revoke", Form.of("author", "codex:" + sid,
                "project", project.project()), browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection());
        assertThat(grants.live("codex:" + sid)).isEmpty();

        // Locked session-card submission (host disabled/omitted, combined hidden author preserved) works for grant & revoke
        browser.perform(browser.form("/grants/author", Form.of("alias", "Test session", "shownAlias", Shown.of("Test session"),
                "author", "codex:" + sid, "sessionId", sid,
                "project", project.project(), "scopes", "deliverable_create"), browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection());
        assertThat(grants.live("codex:" + sid)).extracting(g -> g.scope().token()).containsExactly("deliverable_create");
        browser.perform(browser.form("/grants/revoke", Form.of("author", "codex:" + sid, "sessionId", sid,
                "project", project.project()), browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection());
        assertThat(grants.live("codex:" + sid)).isEmpty();

        // HTML 4xx preserves custom host and sessionId in recovery modal
        String recovery = browser.perform(browser.form("/grants/author", Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "host", "custom",
                "customHost", "myhost", "sessionId", "rec-01", "project", "no-such-proj-split", "scopes", "issue_create"),
                browser.csrfOf("/grants")))
                .andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        assertThat(recovery).contains("value=\"myhost\"", "value=\"rec-01\"", "value=\"myhost:rec-01\"");
    }
}
