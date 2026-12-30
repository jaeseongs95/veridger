// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.SessionListSort;
import org.veridger.application.admin.SessionListStatus;

/**
 * GRX-07 to GRX-09: the address a form of the grants list or of the OAuth console goes back to. Only the path of the list itself
 * with parameters the list knows is read from the text the form carried, and the address the answer goes to is made again from
 * the values read; any other text leads to the list without a narrowing.
 */
@VeridgerKind("UNIT")
class ReturnTargetTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0408")
    @Test
    @DisplayName("GRX-07: a page of the grants list is read back with its narrowing, order, page and selection, and the address made from it is the canonical, encoded address of that page")
    void grx07_aPageOfTheListIsReadBack() {
        GrantsFilter shown = GrantsFilter.returnedTo("/grants?q=night+ly&host=claude&project=P1&scope=issue,verify"
                + "&scope=task&status=expiring&sort=recent&limit=25&cursor=s2.abc&back=-,s2.x&session=claude:s%201");

        assertThat(shown).isEqualTo(new GrantsFilter("night ly", List.of("claude"), "P1", List.of("issue,verify", "task"),
                "expiring", "recent", 25, "s2.abc", "-,s2.x", "claude:s 1"));
        assertThat(shown.narrowing().status()).isEqualTo(SessionListStatus.EXPIRING);
        assertThat(shown.narrowing().sort()).isEqualTo(SessionListSort.RECENT);
        assertThat(shown.href()).isEqualTo("/grants?q=night%20ly&host=claude&project=P1&scope=issue,verify,task"
                + "&status=expiring&sort=recent&session=claude:s%201&limit=25&cursor=s2.abc&back=-,s2.x");
        assertThat(GrantsFilter.returnedTo(shown.href())).as("the address made is read back as the same page")
                .isEqualTo(new GrantsFilter("night ly", List.of("claude"), "P1", List.of("issue,verify,task"), "expiring",
                        "recent", 25, "s2.abc", "-,s2.x", "claude:s 1"));
        assertThat(shown.selecting(null).href()).doesNotContain("session=");
        assertThat(shown.selecting("codex:a&b=c").href()).as("a selected author is a value, never a parameter")
                .contains("session=codex:a%26b%3Dc").doesNotContain("&b=c");
        assertThat(GrantsFilter.returnedTo("/grants")).isEqualTo(GrantsFilter.NONE);
        assertThat(GrantsFilter.returnedTo("/grants?")).isEqualTo(GrantsFilter.NONE);
        assertThat(GrantsFilter.returnedTo("/grants?limit=x&q=")).as("a value that is no number or is blank is absent")
                .isEqualTo(GrantsFilter.NONE);
        assertThat(GrantsFilter.returnedTo("/grants?&&q=a&&status")).as("empty pairs are skipped, a name alone is blank")
                .isEqualTo(new GrantsFilter("a", null, null, null, null, null, null, null, null, null));
        assertThat(GrantsFilter.NONE.href()).isEqualTo("/grants?limit=25");
        assertThat(GrantsFilter.NONE.allWithStatus(SessionListStatus.NONE).href())
                .isEqualTo("/grants?status=none&limit=25");
        assertThat(GrantsFilter.NONE.allWithStatus(SessionListStatus.ANY).href()).isEqualTo("/grants?limit=25");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0409")
    @ParameterizedTest
    @ValueSource(strings = {"https://evil.example/grants", "//evil.example/grants", "/grants/../oauth", "/grantsx",
        "/grants/session/delete", "/oauth?clients=all", "grants?q=a", "/grants?q=a#frag", "/grants?q=a\\b",
        "/grants?q=a\r\nLocation:x", "/grants?q=a\u007fb", "/grants?evil=1", "/grants?evil", "/grants?%zz=a", "/grants?q=%zz", "/grants?q=%E0%A4%A", " /grants", ""})
    @DisplayName("GRX-08: any other text than a page of the grants list (another site, another path, a path that climbs, a fragment, a backslash, a control character, an unknown parameter, a broken encoding) leads back to the list without a narrowing")
    void grx08_anyOtherTextLeadsToTheList(String returnTo) {
        GrantsFilter shown = GrantsFilter.returnedTo(returnTo);

        assertThat(shown).isEqualTo(GrantsFilter.NONE);
        assertThat(shown.href()).startsWith("/grants?").doesNotContain("evil", "//", "#", "\r", "\n");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0407")
    @Test
    @DisplayName("GRX-08: a missing or too long return address leads back to the list; an address of the longest length is read")
    void grx08_missingOrTooLong() {
        assertThat(GrantsFilter.returnedTo(null)).isEqualTo(GrantsFilter.NONE);
        String prefix = "/grants?q=";
        String longest = prefix + "a".repeat(ReturnTo.MAX_LENGTH - prefix.length());
        assertThat(GrantsFilter.returnedTo(longest).q()).hasSize(ReturnTo.MAX_LENGTH - prefix.length());
        assertThat(GrantsFilter.returnedTo(longest + "a")).isEqualTo(GrantsFilter.NONE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0406")
    @Test
    @DisplayName("GRX-09: the OAuth console reads back its own page (the choices of both lists, the page of each, the rows a page holds) and nothing else; its links keep the place of the other list")
    void grx09_theOAuthConsoleReadsBackItsOwnPage() {
        OAuthConsoleFilter shown = OAuthConsoleFilter.returnedTo(
                "/oauth?clients=all&cursor=c1.a&back=-&connections=all&ccursor=c1.b&cback=-&limit=25");

        assertThat(shown).isEqualTo(new OAuthConsoleFilter("all", "c1.a", "-", "all", "c1.b", "-", 25, null, null, null, null, null, null, null, null));
        assertThat(shown.query().allClients()).isTrue();
        assertThat(shown.query().allConnections()).isTrue();
        assertThat(shown.query().clientCursor()).isEqualTo("c1.a");
        assertThat(shown.query().connectionCursor()).isEqualTo("c1.b");
        assertThat(shown.query().limit()).isEqualTo(25);
        assertThat(shown.href()).isEqualTo("/oauth?clients=all&connections=all&ccursor=c1.b&cback=-&limit=25"
                + "&cursor=c1.a&back=-");
        assertThat(shown.clientLinkParameters()).containsEntry("ccursor", "c1.b").doesNotContainKey("cursor");
        assertThat(shown.connectionLinkParameters()).containsEntry("cursor", "c1.a").doesNotContainKey("ccursor");
        for (String other : Arrays.<@Nullable String>asList("https://evil.example/oauth", "//evil.example/oauth",
                "/oauth/clients", "/grants?q=a", "/oauth?session=x", "/oauth?clients=all#x", null)) {
            assertThat(OAuthConsoleFilter.returnedTo(other)).as(other).isEqualTo(OAuthConsoleFilter.NONE);
        }
        OAuthConsoleFilter live = new OAuthConsoleFilter("live", null, null, " ", null, null, null, null, null, null, null, null, null, null, null);
        assertThat(live.allClients()).as("only all lists every row").isFalse();
        assertThat(live.query().allConnections()).isFalse();
        assertThat(live.query().clientCursor()).isNull();
        assertThat(live.href()).isEqualTo("/oauth?limit=25");
    }
}
