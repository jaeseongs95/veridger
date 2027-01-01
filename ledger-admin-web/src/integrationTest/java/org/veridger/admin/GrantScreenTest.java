// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.domain.model.SessionGrant;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.SessionAliasService;
import org.veridger.domain.model.LedgerSession;
import org.veridger.testing.TestOwners;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.util.MultiValueMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.Page;
import org.veridger.application.admin.Shown;
import org.veridger.testplatform.database.TestSql;

/**
 * ADM-064 to ADM-076 (v4.0.0 direct session grants): the grant screen issues, syncs, and revokes scopes directly for
 * {@code <vendor>:<session_id>} authors after the owner signs in, recording every operation in
 * {@code owner_audit} without per-session keys or Bearer tokens.
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class GrantScreenTest {

    private final MockMvc mvc;

    private final Seeds seeds;

    private final GrantService grants;

    private final TestSql jdbc;

    private final SessionAliasService aliases;

    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    private static String newAuthor() {
        return "gemini:grant-screen-" + SEQUENCE.incrementAndGet();
    }

    private ResultActions post(Browser browser, String uri, MultiValueMap<String, String> fields) throws Exception {
        return browser.perform(browser.form(uri, fields, browser.csrfOf("/grants")).accept(MediaType.APPLICATION_JSON));
    }

    private static MultiValueMap<String, String> issue(String author, Seeded project) {
        return Form.of("author", author, "alias", "Test session", "shownAlias", Form.UNNAMED, "project", project.project(), "scopes", "issue_create", "scopes", "task_create");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7689")
    @Test
    @DisplayName("ADM-069: a refused grant for an unknown project leaves zero grants and zero audit rows; retrying with a real project succeeds")
    void adm069_retryAfterARefusedGrant() throws Exception {
        Seeded project = seeds.project();
        String author = newAuthor();
        Browser browser = Browser.signedIn(mvc);

        post(browser, "/grants/author", Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "author", author, "project", "no-such-project", "scopes", "issue_create"))
                .andExpect(status().isNotFound());
        assertThat(grants.live(author)).isEmpty();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM owner_audit WHERE subject LIKE :author")
                .param("author", author + "%").query(Integer.class).single()).isZero();

        browser.perform(browser.form("/grants/author",
                Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "author", author, "project", project.project(), "scopes", "issue_create"),
                browser.csrfOf("/grants"))).andExpect(status().is3xxRedirection());
        assertThat(grants.live(author)).extracting(g -> g.scope().token()).containsExactly("issue_create");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7690")
    @Test
    @DisplayName("ADM-067: grant, revoke and a common code change are recorded with the signed-in owner (token:owner), not with the fixed role")
    void adm067_auditActorOfTheToken() throws Exception {
        Seeded project = seeds.project();
        String author = newAuthor();
        Browser browser = Browser.signedIn(mvc);

        browser.perform(browser.form("/grants/author", issue(author, project), browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection());
        browser.perform(browser.form("/grants/revoke", Form.of("author", author, "project", project.project(), "scope",
                "task_create"), browser.csrfOf("/grants"))).andExpect(status().is3xxRedirection());
        String audited = "AUDITED_" + project.code();
        browser.perform(browser.form("/codes", Form.of("group", "ISSUE_CATEGORY", "code", audited, "nameKo", "감사",
                "nameEn", "Audited", "state", "ACTIVE"), browser.csrfOf("/codes")))
                .andExpect(status().is3xxRedirection());

        List<@Nullable String> rows = jdbc.sql("SELECT operation || ' ' || actor FROM owner_audit WHERE subject IN (:subjects) "
                + "ORDER BY id").param("subjects", List.of(author + "|" + project.project(), author,
                        "ISSUE_CATEGORY/" + audited)).query(String.class).list();
        assertThat(rows).containsExactly("GRANT_ISSUED token:owner", "SESSION_ALIAS_SET token:owner",
                "GRANT_REVOKED token:owner", "CODE_SET token:owner");
        assertThat(grants.live(author)).allMatch(g -> "user:owner".equals(g.grantedBy().value()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7691")
    @Test
    void sessionAliasIsRequiredAndUpdatesTheDisplayOfExistingRecords() throws Exception {
        Seeded project = seeds.project();
        String author = newAuthor();
        grants.grant(new GrantCommand(author, project.project(), List.of("issue_create"), null, null), TestOwners.OWNER);
        String issueId = seeds.issue(project, author, "Issued before assigning an alias");
        Browser browser = Browser.signedIn(mvc);
        String historyUrl = "/history?project=" + project.project();
        Page unnamed = browser.page(historyUrl);
        assertThat(unnamed.everything()).contains(author);
        assertThat(unnamed.entry("/app/sessions", "/author", author).path("alias").isNull()).as("a session without a name has none to show")
                .isTrue();

        String newAuthor = newAuthor();
        var fields = Form.of("author", newAuthor, "project", project.project(), "scopes", "issue_create", "alias", " ");
        post(browser, "/grants/author", fields).andExpect(status().is4xxClientError());
        assertThat(grants.live(newAuthor)).isEmpty();

        post(browser, "/grants/alias", Form.of("author", author, "shownAlias", Form.UNNAMED, "alias", "   Review <team>   "))
                .andExpect(status().is3xxRedirection());
        for (String url : List.of("/grants?q=" + author, historyUrl, "/issues/" + issueId)) {
            assertThat(browser.page(url).entry("/app/sessions", "/author", author).at("/alias").asString()).as(url)
                    .isEqualTo("Review <team>");
        }
        var rename = Form.of("author", author, "alias", "Updated alias", "shownAlias", Shown.of("Review <team>"));
        post(browser, "/grants/alias", rename).andExpect(status().is3xxRedirection());
        assertThat(browser.page(historyUrl).entry("/app/sessions", "/author", author).at("/alias").asString())
                .isEqualTo("Updated alias");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7692")
    @Test
    void fullRevocationKeepsTheSessionAndRegrantUsesANewGeneration() throws Exception {
        Seeded project = seeds.project();
        String author = newAuthor();
        Browser browser = Browser.signedIn(mvc);
        String historyUrl = "/history?project=" + project.project();
        post(browser, "/grants/author", Form.of("author", author, "shownAlias", Form.UNNAMED, "alias", "Review team one", "project",
                project.project(), "scopes", "issue_create", "scopes", "task_create")).andExpect(status().is3xxRedirection());
        String oldIssue = seeds.issue(project, author, "Issue recorded by the first session generation");
        post(browser, "/grants/revoke", Form.of("author", author, "project", project.project(), "scope", "task_create"))
                .andExpect(status().is3xxRedirection());
        assertThat(sessionRows(author)).singleElement().satisfies(row -> assertThat(row).containsEntry("use_yn", "Y"));
        post(browser, "/grants/revoke", Form.of("author", author)).andExpect(status().is3xxRedirection());
        assertThat(grants.live(author)).isEmpty();
        assertThat(sessionRows(author)).singleElement().satisfies(row -> assertThat(row)
                .containsEntry("use_yn", "N").containsEntry("del_yn", "N"));
        assertThat(grantsPage(browser, author).entry("/rows", "/author", author).at("/alias").asString())
                .isEqualTo("Review team one");

        post(browser, "/grants/session/delete", Form.of("author", author, "sessionNo", "1", "confirmName", "Review team one"))
                .andExpect(status().is3xxRedirection());
        assertThat(grantsPage(browser, author).texts("/rows", "/author")).doesNotContain(author);
        assertThat(sessionNames(browser.page(historyUrl), author)).containsExactly("1 Review team one");

        seeds.tick();
        post(browser, "/grants/author", Form.of("author", author, "shownAlias", Form.UNNAMED, "alias", "Review team two", "project",
                project.project(), "scopes", "issue_create")).andExpect(status().is3xxRedirection());
        seeds.issue(project, author, "Issue recorded after regrant");
        post(browser, "/grants/session/delete", Form.of("author", author, "sessionNo", "1", "confirmName", "Review team two"))
                .andExpect(status().isConflict());
        assertThat(grants.live(author)).extracting(SessionGrant::sessionNo).containsExactly(2L);
        assertThat(sessionRows(author)).satisfiesExactly(
                row -> assertThat(row).containsEntry("session_no", 1L).containsEntry("alias", "Review team one")
                        .containsEntry("use_yn", "N").containsEntry("del_yn", "Y"),
                row -> assertThat(row).containsEntry("session_no", 2L).containsEntry("alias", "Review team two")
                        .containsEntry("use_yn", "Y").containsEntry("del_yn", "N"));
        assertThat(sessionNames(browser.page(historyUrl), author))
                .containsExactlyInAnyOrder("1 Review team one", "2 Review team two");
        // the page of the old issue is told both generations; which name a record shows follows from when it was written
        assertThat(sessionNames(browser.page("/issues/" + oldIssue), author))
                .containsExactlyInAnyOrder("1 Review team one", "2 Review team two");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7693")
    @Test
    void scopedAliasReadReturnsOnlyTheRequestedAuthorsAcrossBatches() {
        Seeded project = seeds.project();
        String first = newAuthor();
        String last = newAuthor();
        String unrelated = newAuthor();
        for (String author : List.of(first, last, unrelated)) {
            aliases.grant(new GrantCommand(author, project.project(), List.of("issue_create"), null, null), author,
                    Shown.of((Object) null), TestOwners.OWNER);
        }
        List<String> authors = new ArrayList<>();
        authors.add(first);
        IntStream.range(0, 499).mapToObj(i -> "codex:missing-alias-test-" + i).forEach(authors::add);
        authors.add(last);

        assertThat(aliases.sessionsFor(List.of())).isEmpty();
        assertThat(aliases.sessionsFor(authors)).extracting(LedgerSession::author).containsExactly(first, last);
    }

    private List<java.util.Map<String, @Nullable Object>> sessionRows(String author) {
        return jdbc.sql("SELECT session_no, alias, use_yn, del_yn FROM ledger_session "
                + "WHERE author_id = :author ORDER BY session_no").param("author", author).query().listOfRows();
    }

    private Page grantsPage(Browser browser, String author) throws Exception {
        return browser.page("/grants?q={q}", author);
    }

    /** The generations of the session that the page names, each as its number and its name. */
    private static List<String> sessionNames(Page page, String author) {
        return page.at("/app/sessions").valueStream().filter(session -> author.equals(session.at("/author").asString()))
                .map(session -> session.at("/number").asLong() + " " + session.at("/alias").asString()).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7694")
    @Test
    @DisplayName("ADM-076: adding a project is recorded in the owner audit trail with the signed-in owner")
    void adm076_aNewProjectIsAudited() throws Exception {
        int number = SEQUENCE.incrementAndGet();
        String id = "audit-project-" + number;
        Browser browser = Browser.signedIn(mvc);

        browser.perform(browser.form("/projects", Form.of("id", id, "code", "AUDITP" + number, "title", "Audited"),
                browser.csrfOf("/projects"))).andExpect(status().is3xxRedirection());

        assertThat(jdbc.sql("SELECT operation || ' ' || actor || ' ' || detail FROM owner_audit WHERE subject = :id")
                .param("id", id).query(String.class).list())
                .containsExactly("PROJECT_ADDED token:owner code=AUDITP" + number);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7695")
    @Test
    @DisplayName("ADM-077: the retired key, token and preview routes of /grants are gone")
    void adm077_retiredRoutesAreGone() throws Exception {
        String author = newAuthor();
        Browser browser = Browser.signedIn(mvc);

        for (String retired : List.of("/grants/preview", "/grants/keys/revoke", "/grants/tokens",
                "/grants/tokens/revoke")) {
            post(browser, retired, Form.of("author", author)).andExpect(status().is4xxClientError());
        }
    }
}
