// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.FlashMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.model.LedgerSession;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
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
class GrantsOAuthFormsTest {

    private static final AtomicInteger SEQUENCE = new AtomicInteger();
    private static final Pattern CLIENT_ID = Pattern.compile("data-client-id=\"(oc_[^\"]++)\"");

    @Autowired
    private MockMvc mvc;
    @Autowired
    private Seeds seeds;
    @Autowired
    private GrantService grants;
    @Autowired
    private SessionAliasService aliases;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7696")
    @Test
    @DisplayName("GRX-14: every change of the grants page goes back to the page it was sent from with the session of the form selected (a deletion without one), and puts the focus on the control that started it; another address, a path that is not the list or an unknown parameter goes back to the list without a narrowing")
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
                        + "&limit=25"))
                .andExpect(flash().attribute("focusTarget", "edit-scopes-" + project.project()));
        String selected = "/grants?host=" + host + "&session=" + author + "&limit=25";
        FlashMap renamed = owner.perform(owner.form("/grants/alias", Form.of("author", author, "alias", "Form one again", "shownAlias", Shown.of("Form one"),
                        "returnTo", selected), csrf))
                .andExpect(redirectedUrl(selected)).andExpect(flash().attribute("focusTarget", "session-alias-edit"))
                .andReturn().getFlashMap();
        String shown = mvc.perform(owner.get(selected).flashAttrs(renamed)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertThat(shown).as("the page marks the control that started the change, and only it")
                .containsPattern("id=\"session-alias-edit\"[^>]*data-form-result=\"true\" data-grants-focus=\"true\"")
                .doesNotContainPattern("id=\"session-detail-title\"[^>]*data-grants-focus");
        owner.perform(owner.form("/grants/sync", Form.of("author", author, "project", project.project(), "scopes", "issue_create",
                        "scopes", "verify", "shownGrants", seeds.shownGrants(author), "returnTo", selected), csrf))
                .andExpect(redirectedUrl(selected))
                .andExpect(flash().attribute("focusTarget", "edit-scopes-" + project.project()));
        owner.perform(owner.form("/grants/revoke", Form.of("author", author, "project", project.project(), "scope",
                        "verify", "returnTo", selected), csrf))
                .andExpect(redirectedUrl(selected)).andExpect(flash().attribute("focusTarget", "session-detail-title"));

        for (String other : List.of("https://evil.example/grants?host=" + host, "//evil.example/grants",
                "/grants/../oauth?host=" + host, "/grantsx?host=" + host, "/grants?host=" + host + "&next=//evil.example",
                "/grants?host=" + host + "#top")) {
            owner.perform(owner.form("/grants/alias", Form.of("author", author, "alias", "Form one", "shownAlias",
                            Shown.of(aliases.sessionsFor(List.of(author)).getLast().alias()), "returnTo", other),
                            csrf))
                    .andExpect(redirectedUrl("/grants?limit=50"));
        }
        owner.perform(owner.form("/grants/author", Form.of("author", author, "project", seeds.project().project(), "scopes",
                        "task_create", "returnTo", "//evil.example/grants"), csrf))
                .andExpect(redirectedUrl("/grants?session=" + author + "&limit=50"));
        assertThat(aliases.sessionsFor(List.of(author))).extracting(LedgerSession::alias).containsOnly("Form one");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7697")
    @Test
    @DisplayName("GRX-15: a refused change shows the page it was sent from again with its form open and the narrowing kept; a deletion needs the name of the session typed again, checked by the server: another name, none, or a stale generation deletes nothing; it needs the CSRF token")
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

        String refused = owner.perform(owner.form("/grants/alias", Form.of("author", author, "alias", " ", "returnTo",
                        selected), csrf))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertThat(refused).contains("id=\"modal-session-alias\"", "data-open-on-load=\"true\"",
                "name=\"returnTo\" value=\"/grants?host=" + host + "&amp;session=" + author + "&amp;limit=25\"",
                "<option value=\"" + host + "\" selected=\"selected\">", "data-session-id=\"" + author + "\"");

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
        assertThat(owner.perform(owner.get(selected)).andReturn().getResponse().getContentAsString())
                .contains("Typed name");
        String elsewhere = owner.perform(owner.get("/grants?host=" + host + "&limit=1&session=" + author))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(elsewhere).as("a selected session on another page of the list still has its detail")
                .contains("data-session-id=\"" + withoutName + "\"", "id=\"session-detail-title\"",
                        "data-author=\"" + author + "\"")
                .doesNotContain("data-session-id=\"" + author + "\"");

        for (String typed : new String[] {"Typed", "typed name", "", author}) {
            String page = owner.perform(owner.form("/grants/session/delete", Form.of("author", author, "sessionNo", "1",
                            "confirmName", typed, "returnTo", selected), csrf))
                    .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
            assertThat(page).contains("id=\"modal-delete-session\"", "data-expected=\"Typed name\"",
                    "aria-invalid=\"true\"");
        }
        owner.perform(owner.form("/grants/session/delete", Form.of("author", author, "sessionNo", "1"), csrf))
                .andExpect(status().isBadRequest());
        owner.perform(owner.form("/grants/session/delete", Form.of("sessionNo", "1", "confirmName", "Typed name"), csrf))
                .andExpect(status().isBadRequest());
        owner.perform(owner.form("/grants/session/delete", Form.of("author", author, "sessionNo", "1", "confirmName",
                "Typed name"), null).accept(MediaType.APPLICATION_JSON)).andExpect(status().isForbidden());
        owner.perform(owner.form("/grants/session/delete", Form.of("author", author, "sessionNo", "2", "confirmName",
                "Typed name"), csrf)).andExpect(status().isConflict());
        assertThat(grants.live(author)).hasSize(2);

        owner.perform(owner.form("/grants/session/delete", Form.of("author", author, "sessionNo", "1", "confirmName",
                        "  Typed name ", "returnTo", selected), csrf))
                .andExpect(redirectedUrl("/grants?host=" + host + "&limit=25"))
                .andExpect(flash().attribute("focusTarget", "sessions-directory-title"));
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

        String refused = owner.perform(owner.form("/oauth/clients", Form.of("clientName", name, "redirectUrisText",
                        "https://ok.example/cb\nftp://bad.example/cb\nhttp://remote.example/cb\n\nhttp://127.0.0.1:9/cb",
                        "authMethod", "none", "returnTo", "/oauth?clients=all&limit=25"), csrf))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertThat(refused).contains("Line 2, 3: use the scheme https", "id=\"modal-register-client\"",
                "data-open-on-load=\"true\"", "ftp://bad.example/cb", "aria-invalid=\"true\"",
                "name=\"returnTo\" value=\"/oauth?clients=all&amp;limit=25\"");
        String korean = owner.perform(owner.form("/oauth/clients", Form.of("clientName", name, "redirectUrisText",
                        "ftp://bad.example/cb", "authMethod", "none"), csrf).header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertThat(korean).contains("1번째 줄:");
        String badMethod = owner.perform(owner.form("/oauth/clients", Form.of("clientName", name, "redirectUrisText",
                        "https://ok.example/cb", "authMethod", "no_such_method"), csrf))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        int methods = badMethod.indexOf("class=\"form-field oauth-auth-methods\"");
        assertThat(methods).as("the group of the authentication methods").isPositive();
        assertThat(badMethod.substring(methods, badMethod.indexOf('>', methods)))
                .as("the group names the sentence of its error").contains("aria-invalid=\"true\"")
                .contains("aria-describedby=\"oauth-auth-method-error\"");
        assertThat(badMethod).contains("id=\"oauth-auth-method-error\" class=\"field-error\"");

        FlashMap created = owner.perform(owner.form("/oauth/clients", Form.of("clientName", name, "redirectUrisText",
                        "https://forms.example.test/cb", "authMethod", "client_secret_basic", "returnTo",
                        "/oauth?clients=all&limit=25"), csrf))
                .andExpect(redirectedUrl("/oauth?clients=all&limit=25")).andReturn().getFlashMap();
        String once = mvc.perform(owner.get("/oauth").flashAttrs(created)).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn().getResponse().getContentAsString();
        assertThat(once).contains("data-secret-once", "id=\"created-oauth-client-secret\"", "ocs_");
        String again = owner.perform(owner.get("/oauth")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        assertThat(again).contains(name).doesNotContain("data-secret-once", "ocs_");
        String clientId = clientIdOf(again, name);

        owner.perform(owner.form("/oauth/clients", Form.of("clientName", name + " second", "redirectUrisText",
                "https://forms.example.test/cb", "authMethod", "none"), csrf)).andExpect(status().is3xxRedirection());
        String first = owner.perform(owner.get("/oauth").param("limit", "1")).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        Matcher next = Pattern.compile("href=\"(/oauth\\?[^\"]*+)\" rel=\"next\"").matcher(first);
        boolean hasNext = next.find();
        assertThat(hasNext).as("a next page of the clients").isTrue();
        assertThat(next.group(1)).as("the next page carries a cursor of the clients")
                .containsPattern("[?;]cursor=c1\\.");
        String second = owner.perform(owner.get(next.group(1).replace("&amp;", "&"))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(CLIENT_ID.matcher(second).results().map(found -> found.group(1)).toList()).hasSize(1)
                .doesNotContainAnyElementsOf(CLIENT_ID.matcher(first).results().map(found -> found.group(1)).toList());

        owner.perform(owner.form("/oauth/clients/revoke", Form.of("clientId", clientId, "confirmName", "Forms client",
                "returnTo", "/oauth?clients=all"), csrf)).andExpect(status().isBadRequest());
        owner.perform(owner.form("/oauth/clients/revoke", Form.of("clientId", clientId, "confirmName", name, "returnTo",
                        "/oauth?clients=all&cursor=c1.x"), csrf))
                .andExpect(redirectedUrl("/oauth?clients=all&limit=50&cursor=c1.x"));
        assertThat(owner.perform(owner.get("/oauth")).andReturn().getResponse().getContentAsString())
                .as("the active clients").doesNotContain("data-client-id=\"" + clientId + "\"")
                .doesNotContain("<code>" + clientId + "</code>");
        assertThat(owner.perform(owner.get("/oauth").param("clients", "all")).andReturn().getResponse()
                .getContentAsString()).as("every client").contains("<code>" + clientId + "</code>");
        owner.perform(owner.form("/oauth/grants/revoke", Form.of("familyId", "no-such-family", "returnTo",
                "/oauth?connections=all"), csrf)).andExpect(status().isNotFound());
    }

    /** The client id of the revoke button of the client named {@code name}: the button's tag holds both attributes. */
    private static String clientIdOf(String page, String name) {
        String named = "data-client-name=\"" + name + "\"";
        List<String> ids = CLIENT_ID.matcher(page).results()
                .filter(found -> page.substring(found.end(), page.indexOf('>', found.end())).contains(named))
                .map(found -> found.group(1)).toList();
        assertThat(ids).as("the row of %s", name).hasSize(1);
        return ids.getFirst();
    }
}
