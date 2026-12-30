// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.FlashMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.model.LedgerSession;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.SessionAliasService;
import org.veridger.application.admin.Shown;
import org.veridger.testing.TestOwners;

/**
 * GRX-14 to GRX-16: the forms of the session grants page and of the OAuth console against the server. Each change goes back to
 * the page of the list it was sent from (its narrowing, order, page and selected session), and only to that page of that list;
 * a refusal shows the same page again with the form open; the dangerous changes need the name typed again, also when the
 * browser's check is passed by.
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class GrantsOAuthFormsTest {

    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    private final MockMvc mvc;
    private final Seeds seeds;
    private final GrantService grants;
    private final SessionAliasService aliases;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7696")
    @Test
    @DisplayName("GRX-14: every change of the grants page goes back to the page it was sent from with the session of the form selected (a deletion without one); another address, a path that is not the list or an unknown parameter goes back to the list without a narrowing")
    void grx14_changesGoBackToThePageTheyCameFrom() throws Exception {
        Seeded project = seeds.project();
        String host = "gof" + SEQUENCE.incrementAndGet();
        String author = host + ":one";
        String page = "/grants?host=" + host + "&status=granted&sort=recent&limit=25";
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/grants");

        owner.perform(owner.form("/grants/author", Form.of("author", author, "alias", "Form one", "shownAlias", Form.UNNAMED, "project",
                        project.project(), "scopes", "issue_create", "returnTo", page), csrf))
                .andExpect(redirectedUrl("/grants?host=" + host + "&status=granted&sort=recent&session=" + author
                        + "&limit=25"));
        String selected = "/grants?host=" + host + "&session=" + author + "&limit=25";
        owner.perform(owner.form("/grants/alias", Form.of("author", author, "alias", "Form one again", "shownAlias", Shown.of("Form one"),
                        "returnTo", selected), csrf))
                .andExpect(redirectedUrl(selected));
        owner.perform(owner.form("/grants/sync", Form.of("author", author, "project", project.project(), "scopes", "issue_create",
                        "scopes", "verify", "shownGrants", seeds.shownGrants(author), "returnTo", selected), csrf))
                .andExpect(redirectedUrl(selected));
        owner.perform(owner.form("/grants/revoke", Form.of("author", author, "project", project.project(), "scope",
                        "verify", "returnTo", selected), csrf))
                .andExpect(redirectedUrl(selected));

        for (String other : List.of("https://evil.example/grants?host=" + host, "//evil.example/grants",
                "/grants/../oauth?host=" + host, "/grantsx?host=" + host, "/grants?host=" + host + "&next=//evil.example",
                "/grants?host=" + host + "#top")) {
            owner.perform(owner.form("/grants/alias", Form.of("author", author, "alias", "Form one", "shownAlias",
                            Shown.of(aliases.sessionsFor(List.of(author)).getLast().alias()), "returnTo", other),
                            csrf))
                    .andExpect(redirectedUrl("/grants?limit=25"));
        }
        owner.perform(owner.form("/grants/author", Form.of("author", author, "project", seeds.project().project(), "scopes",
                        "task_create", "returnTo", "//evil.example/grants"), csrf))
                .andExpect(redirectedUrl("/grants?session=" + author + "&limit=25"));
        assertThat(aliases.sessionsFor(List.of(author))).extracting(LedgerSession::alias).containsOnly("Form one");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7697")
    @Test
    @DisplayName("GRX-15: a refused change shows the page it was sent from again with its form open and the narrowing kept; a deletion needs the name of the session typed again, checked by the server: another name, none, or a stale generation deletes nothing")
    void grx15_refusalsKeepThePageAndDeletionNeedsTheName() throws Exception {
        Seeded project = seeds.project();
        String host = "gof" + SEQUENCE.incrementAndGet();
        String author = host + ":named";
        aliases.grant(new GrantCommand(author, project.project(), List.of("issue_create"), null, null), "Typed name",
                Shown.of((Object) null), TestOwners.OWNER);
        String unnamed = host + ":unnamed";
        String selected = "/grants?host=" + host + "&session=" + author + "&limit=25";
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/grants");

        Page refused = Page.of(owner.perform(owner.form("/grants/alias", Form.of("author", author, "alias", " ", "returnTo",
                        selected), csrf))
                .andExpect(status().isBadRequest()));
        assertThat(refused.fieldErrors()).containsKey("alias");
        assertThat(refused.text("/aliasForm/author")).isEqualTo(author);
        assertThat(refused.text("/returnTo")).isEqualTo(selected);
        assertThat(refused.texts("/filter/host", "")).containsExactly(host);
        assertThat(refused.texts("/rows", "/author")).contains(author);

        owner.perform(owner.form("/grants/author", Form.of("author", unnamed, "alias", "", "project", project.project(),
                        "scopes", "issue_create", "returnTo", selected), csrf))
                .andExpect(status().isBadRequest());
        assertThat(grants.live(unnamed)).isEmpty();
        String withoutName = host + ":without-name";
        grants.grant(new GrantCommand(withoutName, project.project(), List.of("issue_create"), null, null), TestOwners.OWNER);
        owner.perform(owner.form("/grants/author", Form.of("author", withoutName, "alias", "", "project",
                seeds.project().project(), "scopes", "task_create", "returnTo", selected), csrf))
                .andExpect(status().isBadRequest());
        assertThat(grants.live(withoutName)).as("a listed session without a name needs one too").hasSize(1);
        String shownGrants = seeds.shownGrants(author);
        owner.perform(owner.form("/grants/author", Form.of("author", author, "project", seeds.project().project(), "scopes",
                "task_create", "returnTo", selected), csrf)).andExpect(status().is3xxRedirection());
        assertThat(grants.live(author)).as("a named session keeps its name without the field").hasSize(2);
        owner.perform(owner.form("/grants/sync", Form.of("author", author, "project", project.project(), "scopes",
                "issue_create", "shownGrants", shownGrants, "returnTo", selected), csrf))
                .andExpect(status().is3xxRedirection());
        assertThat(owner.page(selected).text("/sessionDetail/label")).isEqualTo("Typed name");
        Page elsewhere = owner.page("/grants?host={host}&limit=1&session={session}", host, author);
        assertThat(elsewhere.texts("/rows", "/author")).containsExactly(withoutName);
        assertThat(elsewhere.text("/sessionDetail/session/author"))
                .as("a selected session on another page of the list still has its detail").isEqualTo(author);

        for (String typed : new String[] {"Typed", "typed name", "", author}) {
            Page page = Page.of(owner.perform(owner.form("/grants/session/delete", Form.of("author", author, "sessionNo", "1",
                            "confirmName", typed, "returnTo", selected), csrf))
                    .andExpect(status().isBadRequest()));
            assertThat(page.refusal()).as("the refusal of %s", typed).isNotBlank();
            assertThat(page.text("/deleteSessionForm/author")).isEqualTo(author);
            assertThat(page.text("/sessionDetail/label")).isEqualTo("Typed name");
        }
        owner.perform(owner.form("/grants/session/delete", Form.of("author", author, "sessionNo", "1"), csrf))
                .andExpect(status().isBadRequest());
        owner.perform(owner.form("/grants/session/delete", Form.of("sessionNo", "1", "confirmName", "Typed name"), csrf))
                .andExpect(status().isBadRequest());
        owner.perform(owner.form("/grants/session/delete", Form.of("author", author, "sessionNo", "2", "confirmName",
                "Typed name"), csrf)).andExpect(status().isConflict());
        assertThat(grants.live(author)).hasSize(2);

        owner.perform(owner.form("/grants/session/delete", Form.of("author", author, "sessionNo", "1", "confirmName",
                        "  Typed name ", "returnTo", selected), csrf))
                .andExpect(redirectedUrl("/grants?host=" + host + "&limit=25"));
        assertThat(grants.live(author)).isEmpty();
        owner.perform(owner.form("/grants/author", Form.of("author", author, "alias", "", "project", project.project(),
                "scopes", "issue_create", "returnTo", selected), csrf)).andExpect(status().isBadRequest());
        assertThat(grants.live(author)).as("a deleted session is granted again only with a name").isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7698")
    @Test
    @DisplayName("GRX-16: the OAuth console names the refused lines of the redirect URIs and keeps the registration open; it shows the credentials once and never caches the page; the client list shows the active clients by default and every one with all, a page at a time; a revocation of a client needs its name, and every form goes back to the page of the console it came from")
    void grx16_oauthConsoleForms() throws Exception {
        String name = "Forms client " + SEQUENCE.incrementAndGet();
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/oauth");

        Page refused = Page.of(owner.perform(owner.form("/oauth/clients", Form.of("clientName", name, "redirectUrisText",
                        "https://ok.example/cb\nftp://bad.example/cb\nhttp://remote.example/cb\n\nhttp://127.0.0.1:9/cb",
                        "authMethod", "none", "returnTo", "/oauth?clients=all&limit=25"), csrf))
                .andExpect(status().isBadRequest()));
        assertThat(refused.fieldErrors().get("redirectUrisText")).contains("Line 2, 3: use the scheme https");
        assertThat(refused.text("/registerForm/redirectUrisText")).contains("ftp://bad.example/cb");
        assertThat(refused.text("/returnTo")).isEqualTo("/oauth?clients=all&limit=25");
        Page korean = Page.of(owner.perform(owner.form("/oauth/clients", Form.of("clientName", name, "redirectUrisText",
                        "ftp://bad.example/cb", "authMethod", "none"), csrf).header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isBadRequest()));
        assertThat(korean.fieldErrors().get("redirectUrisText")).contains("1번째 줄:");
        Page badMethod = Page.of(owner.perform(owner.form("/oauth/clients", Form.of("clientName", name, "redirectUrisText",
                        "https://ok.example/cb", "authMethod", "no_such_method"), csrf))
                .andExpect(status().isBadRequest()));
        assertThat(badMethod.fieldErrors().get("authMethod")).isNotBlank();

        FlashMap created = owner.perform(owner.form("/oauth/clients", Form.of("clientName", name, "redirectUrisText",
                        "https://forms.example.test/cb", "authMethod", "client_secret_basic", "returnTo",
                        "/oauth?clients=all&limit=25"), csrf))
                .andExpect(redirectedUrl("/oauth?clients=all&limit=25")).andReturn().getFlashMap();
        Page once = Page.of(mvc.perform(owner.get("/oauth").flashAttrs(created)).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store"))));
        assertThat(once.text("/createdOAuthClient/clientSecret")).startsWith("ocs_");
        Page again = owner.page("/oauth");
        assertThat(again.at("/createdOAuthClient").isMissingNode()).as("shown once").isTrue();
        assertThat(again.everything()).doesNotContain("ocs_");
        String clientId = again.entry("/clients", "/clientName", name).at("/clientId").asString();

        owner.perform(owner.form("/oauth/clients", Form.of("clientName", name + " second", "redirectUrisText",
                "https://forms.example.test/cb", "authMethod", "none"), csrf)).andExpect(status().is3xxRedirection());
        Page first = owner.page("/oauth?limit=1");
        String next = Objects.requireNonNull(first.text("/clientPaging/nextHref"), "a next page of the clients");
        assertThat(next).as("the next page carries a cursor of the clients").containsPattern("[?&]cursor=c1\\.");
        Page second = Page.of(owner.perform(owner.get(next)).andExpect(status().isOk()));
        assertThat(second.texts("/clients", "/clientId")).hasSize(1)
                .doesNotContainAnyElementsOf(first.texts("/clients", "/clientId"));

        owner.perform(owner.form("/oauth/clients/revoke", Form.of("clientId", clientId, "confirmName", "Forms client",
                "returnTo", "/oauth?clients=all"), csrf)).andExpect(status().isBadRequest());
        owner.perform(owner.form("/oauth/clients/revoke", Form.of("clientId", clientId, "confirmName", name, "returnTo",
                        "/oauth?clients=all&cursor=c1.x"), csrf))
                .andExpect(redirectedUrl("/oauth?clients=all&limit=25&cursor=c1.x"));
        assertThat(owner.page("/oauth").texts("/clients", "/clientId")).as("the active clients").doesNotContain(clientId);
        assertThat(owner.page("/oauth?clients=all").texts("/clients", "/clientId")).as("every client").contains(clientId);
        owner.perform(owner.form("/oauth/grants/revoke", Form.of("familyId", "no-such-family", "returnTo",
                "/oauth?connections=all"), csrf)).andExpect(status().isNotFound());
    }
}
