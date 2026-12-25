// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Seeds;
import org.veridger.application.admin.GrantService;
import org.veridger.domain.model.SessionGrant;

/** The session grants of the JSON API: listing, granting and revoking, each with the result of its command. */
@VeridgerKind("INT")
@AdminTest
class GrantsApiTest {

    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    @Autowired
    private MockMvc mvc;

    @Autowired
    private Seeds seeds;

    @Autowired
    private GrantService grants;

    @Autowired
    private JdbcClient jdbc;

    private static String newAuthor() {
        return "agent:grants-api-" + SEQUENCE.incrementAndGet();
    }

    private static ResultActions post(Browser owner, String address, String body) throws Exception {
        return owner.perform(owner.json(address, owner.csrfOf("/grants"), body));
    }

    private static ResultActions list(Browser owner, String author) throws Exception {
        return owner.perform(owner.get("/api/grants").param("author", author).accept(MediaType.APPLICATION_JSON));
    }

    private static String grant(String author, String project, String scopes, String more) {
        return """
                {"author": "%s", "project": "%s", "scopes": [%s]%s}""".formatted(author, project, scopes, more);
    }

    private List<String> live(String author) {
        return grants.live(author).stream().map(grant -> grant.projectId().value() + " " + grant.scope().token()).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10191")
    @Test
    @DisplayName("a grant is stored for each scope with the expiry and the note, recorded under the signed-in owner, and listed"
            + " with its id, the expiry in UTC, or null when it has no end")
    void grantsAndLists() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String author = newAuthor();
        String limited = seeds.project().project();
        String endless = seeds.project().project();

        post(owner, "/api/grants", grant(author, limited, "\"task_create\"",
                ", \"expiresAt\": \"2099-01-02T03:04:05+09:00\", \"note\": \"for the release\""))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.grantIds.length()").value(1));
        post(owner, "/api/grants", grant(author, endless, "\"task_create\", \"issue_create\"", ""))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.grantIds.length()").value(2));

        SessionGrant stored = grants.live(author).stream().filter(grant -> limited.equals(grant.projectId().value()))
                .findFirst().orElseThrow();
        assertThat(stored.expiresAt()).isEqualTo(Instant.parse("2099-01-01T18:04:05Z"));
        assertThat(stored.note()).isEqualTo("for the release");
        assertThat(live(author)).containsExactlyInAnyOrder(limited + " task_create", endless + " task_create",
                endless + " issue_create");
        assertThat(jdbc.sql("SELECT actor FROM owner_audit WHERE operation = 'GRANT_ISSUED' AND subject = :subject")
                .param("subject", author + "|" + limited).query(String.class).list()).containsExactly("token:owner");
        list(owner, author).andExpect(status().isOk()).andExpect(jsonPath("$.grants.length()").value(3))
                .andExpect(jsonPath("$.grants[?(@.id == " + stored.id() + ")].project").value(limited))
                .andExpect(jsonPath("$.grants[?(@.id == " + stored.id() + ")].author").value(author))
                .andExpect(jsonPath("$.grants[?(@.id == " + stored.id() + ")].scope").value("task_create"))
                .andExpect(jsonPath("$.grants[?(@.id == " + stored.id() + ")].expiresAt").value("2099-01-01T18:04:05Z"))
                .andExpect(jsonPath("$.grants[?(@.id == " + stored.id() + ")].note").value("for the release"))
                .andExpect(jsonPath("$.grants[?(@.expiresAt == null)].project").value(contains(endless, endless)));
        owner.perform(owner.get("/api/grants").accept(MediaType.APPLICATION_JSON)).andExpect(status().isOk())
                .andExpect(jsonPath("$.grants[?(@.author == '" + author + "')].id").value(hasSize(3)))
                .andExpect(jsonPath("$.grants[?(@.author == '" + Seeds.AUTHOR + "')]").isNotEmpty());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10192")
    @Test
    @DisplayName("an author that is named but empty is refused, not read as every author")
    void anEmptyAuthorIsNotEveryAuthor() throws Exception {
        list(Browser.signedIn(mvc), "").andExpect(status().isBadRequest());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10193")
    @Test
    @DisplayName("a scope named twice is one grant, and granting a live scope again closes the old grant and leaves one with the"
            + " new expiry")
    void grantingAgainReplaces() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String author = newAuthor();
        String project = seeds.project().project();
        post(owner, "/api/grants", grant(author, project, "\"read\", \"read\"", ""))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.grantIds.length()").value(1));
        long first = grants.live(author).getFirst().id();

        post(owner, "/api/grants", grant(author, project, "\"read\"", ", \"expiresAt\": \"2099-01-01T00:00:00Z\""))
                .andExpect(status().isCreated());

        assertThat(grants.live(author)).singleElement().satisfies(grant -> {
            assertThat(grant.id()).isNotEqualTo(first);
            assertThat(grant.expiresAt()).isEqualTo(Instant.parse("2099-01-01T00:00:00Z"));
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10194")
    @Test
    @DisplayName("an unknown scope, no scope, an expiry without a zone, a past expiry and an empty one are refused by the name of"
            + " the input, and none of them grants anything")
    void refusesBadInput() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String author = newAuthor();
        String project = seeds.project().project();
        record Bad(String scopes, String more, String path) {
        }
        for (Bad bad : List.of(
                new Bad("\"read\", \"everything\"", "", "scopes"),
                new Bad("", "", "scopes"),
                new Bad("\"read\"", ", \"expiresAt\": \"2099-01-01T00:00:00\"", "expiresAt"),
                new Bad("\"read\"", ", \"expiresAt\": \"2001-01-01T00:00:00Z\"", "expiresAt"),
                new Bad("\"read\"", ", \"expiresAt\": \"\"", "expiresAt"))) {
            post(owner, "/api/grants", grant(author, project, bad.scopes(), bad.more()))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.errors[0].path").value(bad.path()));
        }
        assertThat(grants.live(author)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10195")
    @Test
    @DisplayName("a grant whose expiry has a misspelled name is refused, so it does not become a grant without an end")
    void refusesAMisspelledExpiry() throws Exception {
        String author = newAuthor();

        post(Browser.signedIn(mvc), "/api/grants", grant(author, seeds.project().project(), "\"read\"",
                ", \"expires\": \"2099-01-01T00:00:00Z\"")).andExpect(status().isBadRequest());

        assertThat(grants.live(author)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10196")
    @Test
    @DisplayName("the grant form of the page that leaves the expiry empty still issues a grant without an end")
    void theFormWithoutAnExpiryGrantsWithoutAnEnd() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String author = newAuthor();

        owner.perform(owner.form("/grants/author", Form.of("author", author, "alias", "Test session", "shownAlias",
                Form.UNNAMED, "project", seeds.project().project(), "scopes", "read", "expiresAt", "", "note", ""),
                owner.csrfOf("/grants"))).andExpect(status().is3xxRedirection());

        assertThat(grants.live(author)).singleElement().satisfies(grant -> assertThat(grant.expiresAt()).isNull());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10197")
    @Test
    @DisplayName("a revocation closes one scope, a project or everything of the author and says how many; again it closes none;"
            + " a scope without its project is refused and closes nothing")
    void revokes() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String author = newAuthor();
        String one = seeds.project().project();
        String two = seeds.project().project();
        post(owner, "/api/grants", grant(author, one, "\"read\", \"task_create\", \"issue_create\"", ""))
                .andExpect(status().isCreated());
        post(owner, "/api/grants", grant(author, two, "\"read\", \"task_create\"", "")).andExpect(status().isCreated());

        post(owner, "/api/grants/revoke", "{\"author\": \"" + author + "\", \"scope\": \"read\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].path").value("project"));
        post(owner, "/api/grants/revoke", "{\"author\": \"" + author + "\", \"project\": \"\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].path").value("project"));
        post(owner, "/api/grants/revoke", "{\"author\": \"" + author + "\", \"project\": \"" + one + "\", \"scope\": \" \"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].path").value("scope"));
        assertThat(live(author)).hasSize(5);

        String scope = "{\"author\": \"" + author + "\", \"project\": \"" + one + "\", \"scope\": \"read\"}";
        post(owner, "/api/grants/revoke", scope).andExpect(status().isOk()).andExpect(jsonPath("$.revoked").value(1));
        post(owner, "/api/grants/revoke", scope).andExpect(status().isOk()).andExpect(jsonPath("$.revoked").value(0));
        assertThat(live(author)).containsExactlyInAnyOrder(one + " task_create", one + " issue_create", two + " read",
                two + " task_create");

        post(owner, "/api/grants/revoke", "{\"author\": \"" + author + "\", \"project\": \"" + one + "\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.revoked").value(2));
        assertThat(live(author)).containsExactlyInAnyOrder(two + " read", two + " task_create");

        post(owner, "/api/grants/revoke", "{\"author\": \"" + author + "\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.revoked").value(2));
        assertThat(live(author)).isEmpty();
    }
}
