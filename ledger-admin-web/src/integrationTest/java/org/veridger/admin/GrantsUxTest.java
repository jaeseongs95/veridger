// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.RequiredArgsConstructor;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.MultiValueMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.Page;
import org.veridger.application.admin.Shown;
import org.veridger.domain.rule.Scope;
import org.veridger.testing.TestOwners;
import org.veridger.testplatform.database.TestSql;
import tools.jackson.databind.JsonNode;

/**
 * Verifies the v4.0.0 session-centric /grants access console: direct 1-step session grants without keys/tokens,
 * unified session cards in EN & KO, atomic single-transaction /grants/sync (add + remove + no-op + clear), CSRF
 * enforcement, and HTML 4xx recovery with preserved input.
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class GrantsUxTest {

    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    private final MockMvc mvc;

    private final Seeds seeds;

    private final GrantService grants;

    private final TestSql jdbc;

    private static String author(String prefix) {
        return "agent:" + prefix + "-" + SEQUENCE.incrementAndGet();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7712")
    @Test
    @DisplayName("GUX-01: /grants lists the granted sessions and tells the page of no key or token route")
    void gux01_grantedSessionsAreListed() throws Exception {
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

        Page page = browser.page("/grants?q={q}", stem);
        assertThat(page.component()).isEqualTo("grants");
        assertThat(page.texts("/rows", "/author")).containsExactlyInAnyOrder(firstAuthor, secondAuthor);
        assertThat(page.texts("/scopes", "")).contains("verify");
        assertThat(page.everything()).doesNotContain("/grants/preview", "/grants/tokens", "/grants/keys/revoke");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7713")
    @Test
    @DisplayName("GRX-17: the page of a selected session is given what each project holds and the whole group of decision"
            + " record permissions")
    void grx17_decisionRecordPermissionsAreGivenToThePage() throws Exception {
        Seeded project = seeds.project();
        String session = author("grx17");
        Browser browser = Browser.signedIn(mvc);
        browser.perform(browser.form("/grants/author", Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "author", session, "project",
                project.project(), "scopes", "issue_create", "scopes", "adr_create"), browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection());

        Page page = detail(browser, session);
        assertThat(page.texts("/sessionDetail/card/projects/0/scopes", "")).containsExactlyInAnyOrder("issue_create", "adr_create");
        assertThat(page.texts("/scopes", "")).filteredOn(scope -> scope.startsWith("adr_")).hasSize(2);
        assertThat(page.entry("/providedPresets", "/name", "view").at("/scopes").valueStream().map(JsonNode::asString))
                .containsExactly("read");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9751")
    @Test
    @DisplayName("the page of a selected session is given the test and work rule permissions each project holds and the"
            + " provided presets to name the choice by")
    void theDetailIsGivenThePresetsAndTheHeldPermissions() throws Exception {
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

        Page page = detail(browser, session);
        assertThat(page.entry("/sessionDetail/card/projects", "/project", reviewed.project()).at("/scopes").valueStream()
                .map(JsonNode::asString))
                .containsExactlyInAnyOrderElementsOf(ProvidedPreset.REVIEW.scopes().stream().map(Scope::token).toList());
        assertThat(page.entry("/providedPresets", "/name", "review").at("/scopes").valueStream().map(JsonNode::asString))
                .containsExactlyInAnyOrderElementsOf(ProvidedPreset.REVIEW.scopes().stream().map(Scope::token).toList());
        assertThat(page.entry("/sessionDetail/card/projects", "/project", own.project()).at("/scopes").valueStream()
                .map(JsonNode::asString)).containsExactlyInAnyOrder("read", "test_upload", "rule_propose");
        assertThat(page.texts("/scopes", "")).filteredOn(scope -> scope.startsWith("test_")).hasSize(3);
        assertThat(page.texts("/scopes", "")).filteredOn(scope -> scope.startsWith("rule_")).hasSize(2);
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

        Page page = Page.of(browser.perform(browser.form("/grants/sync", Form.of("author", session, "project", project.project(),
                "scopes", "read", "scopes", "verify", "expiresAt", "tomorrow", "note", "typed note", "returnTo",
                "/grants?q=" + session + "&session=" + session), browser.csrfOf("/grants")))
                .andExpect(status().isBadRequest()));

        assertThat(page.texts("/syncForm/scopes", "")).containsExactly("read", "verify");
        assertThat(page.text("/syncForm/expiresAt")).isEqualTo("tomorrow");
        assertThat(page.text("/syncForm/note")).isEqualTo("typed note");
        assertThat(page.texts("/sessionDetail/card/projects/0/scopes", "")).containsExactly("read");
        assertThat(page.text("/sessionDetail/card/projects/0/note")).isEqualTo("stored note");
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

        Page refused = Page.of(browser.perform(browser.form("/grants/sync", Form.of("author", session, "project", project.project(),
                "scopes", "issue_create", "scopes", "task_create", "scopes", "verify", "shownGrants", opened, "returnTo",
                "/grants?q=" + session + "&session=" + session), browser.csrfOf("/grants")))
                .andExpect(status().isConflict()));
        assertThat(refused.text("/syncForm/shownGrants")).isEqualTo(opened);
        assertThat(refused.flag("/formOutdated")).as("the page offers to load the latest").isTrue();
        assertThat(grants.live(session)).extracting(grant -> grant.scope().token()).containsExactly("issue_create");

        browser.perform(browser.form("/grants/sync", Form.of("author", session, "project", project.project(), "scopes",
                "issue_create", "scopes", "verify", "shownGrants", shownOnThePage(browser, session)),
                browser.csrfOf("/grants"))).andExpect(status().is3xxRedirection());
        assertThat(grants.live(session)).extracting(grant -> grant.scope().token())
                .containsExactlyInAnyOrder("issue_create", "verify");
    }

    /** What the permission editor of the only project of the session is opened with as shown. */
    private String shownOnThePage(Browser browser, String session) throws Exception {
        return Objects.requireNonNull(detail(browser, session).text("/sessionDetail/card/projects/0/grantIds"));
    }

    private Page detail(Browser browser, String session) throws Exception {
        return browser.page("/grants?q={q}&session={session}", session, session);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7714")
    @Test
    @DisplayName("GRX-18: the page of a selected session is given the verification record permission it holds, in a group of"
            + " its own")
    void grx18_verificationRecordPermissionIsGivenToThePage() throws Exception {
        Seeded project = seeds.project();
        String session = author("grx18");
        Browser browser = Browser.signedIn(mvc);
        browser.perform(browser.form("/grants/author", Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "author", session, "project",
                project.project(), "scopes", "issue_create", "scopes", "verification_record"), browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection());

        Page page = detail(browser, session);
        assertThat(page.texts("/sessionDetail/card/projects/0/scopes", ""))
                .containsExactlyInAnyOrder("issue_create", "verification_record");
        assertThat(page.texts("/scopes", "")).filteredOn(scope -> scope.startsWith("verification_"))
                .containsExactly("verification_record");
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
    @DisplayName("taking one permission away leaves the other with its id, note and times")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7718")
    @Test
    @DisplayName("GUX-05: POST /grants/author returns the page with a 404 on an unknown project with preserved author input and zero grants")
    void gux05_grantAuthorHtmlRecoveryOnUnknownProject() throws Exception {
        String badProjSession = author("badproj");
        Browser browser = Browser.signedIn(mvc);

        Page recovery = Page.of(browser.perform(browser.form("/grants/author",
                Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "author", badProjSession, "project", "no-such-project-gux", "scopes", "issue_create"),
                browser.csrfOf("/grants")))
                .andExpect(status().isNotFound()));
        assertThat(recovery.refusal()).isNotBlank();
        assertThat(recovery.text("/authorGrantForm/author")).isEqualTo(badProjSession);
        assertThat(grants.live(badProjSession)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7719")
    @Test
    @DisplayName("GUX-06: a grant takes the host and the session ID apart, strips a duplicate host prefix, revokes only a named session, and keeps a custom host on 4xx")
    void gux06_splitHostAndSessionIdInputs() throws Exception {
        Seeded project = seeds.project();
        String sid = "split-" + SEQUENCE.incrementAndGet();
        String customSid = "custom-" + SEQUENCE.incrementAndGet();
        Browser browser = Browser.signedIn(mvc);

        assertThat(browser.page("/grants").texts("/knownHosts", "")).contains("codex");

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

        // the row of the session tells its host apart from its ID
        assertThat(browser.page("/grants?q={q}", sid).entry("/rows", "/author", "codex:" + sid).at("/card/host").asString())
                .isEqualTo("codex");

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
        Page recovery = Page.of(browser.perform(browser.form("/grants/author", Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "host", "custom",
                "customHost", "myhost", "sessionId", "rec-01", "project", "no-such-proj-split", "scopes", "issue_create"),
                browser.csrfOf("/grants")))
                .andExpect(status().isNotFound()));
        assertThat(recovery.text("/authorGrantForm/customHost")).isEqualTo("myhost");
        assertThat(recovery.text("/authorGrantForm/sessionId")).isEqualTo("rec-01");
        assertThat(recovery.text("/authorGrantForm/resolvedAuthor")).isEqualTo("myhost:rec-01");
    }
}
