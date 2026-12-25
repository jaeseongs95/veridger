// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.application.admin.SessionAliasService;
import org.veridger.application.admin.SessionCursor;
import org.veridger.application.admin.SessionListFilter;
import org.veridger.application.admin.SessionListKey;
import org.veridger.application.admin.SessionListSort;
import org.veridger.application.admin.SessionListStatus;
import org.veridger.testing.TestOwners;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.util.UriComponents;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.Shown;

/**
 * the grants list reads and shows the sessions one keyset page at a time, with the
 * search, the host and the project and permission filters as request parameters, and the counts of the whole list from
 * aggregates. The tests give their sessions a host of their own, so that the page they ask for does not depend on what other
 * tests left in the shared database. No test compares a time.
 */
@VeridgerKind("INT")
@AdminTest
class GrantsPagingTest {

    private static final AtomicInteger SEQUENCE = new AtomicInteger();
    private static final Pattern CARD = Pattern.compile("data-session-id=\"([^\"]*)\"");
    private static final Pattern HREF = Pattern.compile("href=\"([^\"]*)\"");

    @Autowired
    private MockMvc mvc;

    @Autowired
    private Seeds seeds;

    @Autowired
    private GrantService grants;

    @Autowired
    private SessionAliasService aliases;

    @Autowired
    private JdbcClient jdbc;

    /** A host name no other test uses: lower case letters and digits. */
    private static String newHost() {
        return "pgt" + SEQUENCE.incrementAndGet();
    }

    private void grant(String author, Seeded project, String... scopes) {
        grants.grant(new GrantCommand(author, project.project(), List.of(scopes), null, null), TestOwners.OWNER);
    }

    /** Grants {@code issue} to {@code author} on {@code project} under the name {@code alias}. */
    private void grantNamed(String author, String alias, Seeded project) {
        aliases.grant(new GrantCommand(author, project.project(), List.of("issue_create"), null, null), alias, Shown.of((Object) null), TestOwners.OWNER);
    }

    private static MockHttpServletRequestBuilder request(Browser browser, String... parameters) {
        MockHttpServletRequestBuilder request = browser.get("/grants").header(HttpHeaders.ACCEPT_LANGUAGE, "en");
        for (int i = 0; i < parameters.length; i += 2) {
            request.param(parameters[i], parameters[i + 1]);
        }
        return request;
    }

    private static String html(Browser browser, MockHttpServletRequestBuilder request) throws Exception {
        return browser.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private static String list(Browser browser, String... parameters) throws Exception {
        return html(browser, request(browser, parameters));
    }

    /** The session IDs of the cards of a page, in the order of the page. */
    private static List<String> cards(String page) {
        Matcher matcher = CARD.matcher(page);
        List<String> authors = new ArrayList<>();
        while (matcher.find()) {
            authors.add(matcher.group(1));
        }
        return authors;
    }

    /** The link of the pager with the given {@code rel} (previous or next), or null when the page shows none. */
    private static @Nullable String link(String page, String rel) {
        Matcher tag = Pattern.compile("<a[^>]*rel=\"" + rel + "\"[^>]*>").matcher(page);
        if (!tag.find()) {
            return null;
        }
        Matcher href = HREF.matcher(tag.group());
        return href.find() ? href.group(1).replace("&amp;", "&") : null;
    }

    /** Follows the link of {@code page} whose rel is {@code rel}; the page must have one. */
    private static String followLink(Browser browser, String page, String rel) throws Exception {
        return follow(browser, Objects.requireNonNull(link(page, rel), () -> "a link with rel=" + rel));
    }

    /** Follows a link of a page the way a browser does: the same path, the decoded parameters of the link. */
    private static String follow(Browser browser, String href) throws Exception {
        UriComponents uri = UriComponentsBuilder.fromUriString(href).build();
        MockHttpServletRequestBuilder request = browser.get(Objects.requireNonNull(uri.getPath())).header(HttpHeaders.ACCEPT_LANGUAGE, "en");
        uri.getQueryParams().forEach((name, values) -> values
                .forEach(value -> request.param(name, UriUtils.decode(value, StandardCharsets.UTF_8))));
        return html(browser, request);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7704")
    @Test
    @DisplayName("the grants list pages forward and back by author, a page holds the limit, and the last page has no next link")
    void pagesForwardAndBack() throws Exception {
        Seeded project = seeds.project();
        String host = newHost();
        List<String> authors = IntStream.rangeClosed(1, 5).mapToObj(i -> host + ":s" + i).toList();
        authors.forEach(author -> grant(author, project, "issue_create"));
        Browser browser = Browser.signedIn(mvc);

        String first = list(browser, "host", host, "limit", "2");
        assertThat(cards(first)).containsExactly(authors.get(0), authors.get(1));
        assertThat(link(first, "prev")).isNull();
        assertThat(link(first, "next")).contains("host=" + host).contains("limit=2");
        assertThat(first).contains("2 shown").contains("5 matching");

        String second = followLink(browser, first, "next");
        assertThat(cards(second)).containsExactly(authors.get(2), authors.get(3));
        assertThat(link(second, "prev")).isNotNull();

        String third = followLink(browser, second, "next");
        assertThat(cards(third)).containsExactly(authors.get(4));
        assertThat(link(third, "next")).as("the last page has no next link").isNull();
        assertThat(third).contains("1 shown").contains("5 matching");

        String back = followLink(browser, third, "prev");
        assertThat(cards(back)).containsExactly(authors.get(2), authors.get(3));
        String start = followLink(browser, back, "prev");
        assertThat(cards(start)).containsExactly(authors.get(0), authors.get(1));
        assertThat(link(start, "prev")).as("the first page has no previous link").isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7705")
    @Test
    @DisplayName("a page that holds exactly the limit has no next link, a cursor past the end and an unmatched search give an empty page, limit is kept within 1 and 100")
    void boundariesAndEmptyPages() throws Exception {
        Seeded project = seeds.project();
        String host = newHost();
        String one = host + ":one";
        String two = host + ":two";
        grant(one, project, "issue_create");
        grant(two, project, "issue_create");
        Browser browser = Browser.signedIn(mvc);

        String exact = list(browser, "host", host, "limit", "2");
        assertThat(cards(exact)).containsExactly(one, two);
        assertThat(link(exact, "next")).as("two rows and a limit of two: no page after").isNull();

        String earlier = list(browser, "host", host, "cursor", host + ":zzz");
        assertThat(cards(earlier)).as("a cursor of an earlier version starts at the first page").containsExactly(one, two);
        String past = list(browser, "host", host, "cursor", SessionCursor.encode(SessionListSort.ALIAS,
                new SessionListKey("zzz", null, host + ":zzz")));
        assertThat(cards(past)).isEmpty();
        assertThat(link(past, "next")).isNull();
        assertThat(link(past, "prev")).isNotNull();
        assertThat(past).contains("class=\"pager\"");
        assertThat(past).contains("0 shown").contains("2 matching");
        assertThat(past).doesNotContainPattern("<div[^>]*id=\"session-filter-empty\"[^>]*hidden");

        String none = list(browser, "host", host, "q", "no-such-session-text");
        assertThat(cards(none)).isEmpty();
        assertThat(none).as("an empty first page hides the pager").doesNotContain("class=\"pager\"");
        assertThat(none).contains("0 shown").contains("0 matching");
        assertThat(none).doesNotContainPattern("<div[^>]*id=\"session-filter-empty\"[^>]*hidden");
        assertThat(none).as("sessions exist, so this is a result without a match and not the first-use notice")
                .doesNotContain("No granted sessions yet.");

        assertThat(cards(list(browser, "host", host, "limit", "0"))).as("a limit below 1 is 1").hasSize(1);
        assertThat(cards(list(browser, "host", host, "limit", "1000"))).as("a limit above 100 is 100").hasSize(2);
        assertThat(cards(list(browser, "host", host))).as("without a limit the page is the default one").hasSize(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7706")
    @Test
    @DisplayName("the search matches the session ID or the alias in any case and takes % and _ literally, the host filter takes the exact host")
    void searchAndHost() throws Exception {
        Seeded project = seeds.project();
        String host = newHost();
        String other = host + "x";
        grantNamed(host + ":alpha", "Nightly Review", project);
        grantNamed(host + ":beta", "Weekly", project);
        grantNamed(other + ":alpha", "Nightly Review", project);
        Browser browser = Browser.signedIn(mvc);

        assertThat(cards(list(browser, "host", host, "q", "nightly"))).containsExactly(host + ":alpha");
        assertThat(cards(list(browser, "host", host, "q", "WEEKLY"))).containsExactly(host + ":beta");
        assertThat(cards(list(browser, "host", host, "q", "ALPH"))).containsExactly(host + ":alpha");
        assertThat(cards(list(browser, "host", host, "q", "al_ha"))).as("_ is not a wildcard").isEmpty();
        assertThat(cards(list(browser, "host", host, "q", "%"))).as("% is not a wildcard").isEmpty();
        assertThat(cards(list(browser, "host", host))).containsExactly(host + ":alpha", host + ":beta");
        assertThat(cards(list(browser, "host", other))).as("a host that starts with another host is not it")
                .containsExactly(other + ":alpha");
        assertThat(cards(list(browser, "q", other + ":alpha"))).containsExactly(other + ":alpha");
        assertThat(list(browser, "host", host)).contains("<option value=\"" + host + "\" selected=\"selected\">");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7707")
    @Test
    @DisplayName("the project name and permission filters keep the sessions that hold a live grant that fits both, a bundle grant holds the permissions it covers, a revoked grant holds none")
    void projectAndPermissionFilters() throws Exception {
        Seeded first = seeds.project();
        Seeded second = seeds.project();
        String host = newHost();
        String onFirst = host + ":on-first";
        String onSecond = host + ":on-second";
        String verifier = host + ":verifier";
        String split = host + ":split";
        String former = host + ":former";
        grant(onFirst, first, "issue_create");
        grant(onSecond, second, "issue_create");
        grant(verifier, first, "verify");
        grant(verifier, second, "task_create");
        grant(split, first, "task_create");
        grant(former, first, "verify");
        grants.revoke(new RevokeCommand(former, first.project(), "verify"), TestOwners.OWNER);
        Browser browser = Browser.signedIn(mvc);
        // Seeds gives a project no display name, so the name a project shows is its code (ADM<n>); "Project <n>" is its title.
        String firstName = first.code().toLowerCase(Locale.ROOT);
        String secondName = second.code().toLowerCase(Locale.ROOT);

        assertThat(cards(list(browser, "host", host, "project", firstName)))
                .as("the sessions with a live grant on the first project: not the one whose grant was revoked")
                .containsExactly(onFirst, split, verifier);
        assertThat(cards(list(browser, "host", host, "project", secondName.toUpperCase(Locale.ROOT))))
                .containsExactly(onSecond, verifier);
        assertThat(cards(list(browser, "host", host, "project", "no such project name"))).isEmpty();

        assertThat(cards(list(browser, "host", host, "scope", "verify"))).as("the revoked grant holds nothing")
                .containsExactly(verifier);
        assertThat(cards(list(browser, "host", host, "scope", "issue_create")))
                .as("the bundle grant issue holds issue_create").containsExactly(onFirst, onSecond);
        assertThat(cards(list(browser, "host", host, "scope", "task_create"))).containsExactly(split, verifier);
        assertThat(cards(list(browser, "host", host, "scope", "verify", "scope", "issue_create")))
                .as("any of the permissions chosen").containsExactly(onFirst, onSecond, verifier);
        assertThat(cards(list(browser, "host", host, "scope", "verify,issue_create")))
                .as("the permissions as one comma separated value, as the links of the pager carry them")
                .containsExactly(onFirst, onSecond, verifier);
        assertThat(cards(list(browser, "host", host, "scope", "no_such_permission")))
                .as("a permission that does not exist narrows nothing")
                .containsExactly(former, onFirst, onSecond, split, verifier);

        assertThat(cards(list(browser, "host", host, "project", secondName, "scope", "verify")))
                .as("one live grant must fit the project and the permission").isEmpty();
        assertThat(cards(list(browser, "host", host, "project", firstName, "scope", "verify")))
                .containsExactly(verifier);

        String paged = list(browser, "host", host, "scope", "verify,issue_create", "limit", "2");
        assertThat(cards(paged)).containsExactly(onFirst, onSecond);
        assertThat(link(paged, "next")).contains("scope=");
        assertThat(cards(followLink(browser, paged, "next"))).containsExactly(verifier);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7708")
    @Test
    @DisplayName("a deleted session is not listed, a session of two generations is listed once, and the counts are those of the whole list, not of the page")
    void generationsAndCountsOfTheWholeList() throws Exception {
        Seeded project = seeds.project();
        String host = newHost();
        String kept = host + ":kept";
        String gone = host + ":gone";
        String again = host + ":again";
        grant(kept, project, "issue_create", "task_create");
        grant(gone, project, "issue_create");
        grant(again, project, "issue_create", "issue_update", "verify");
        grants.deleteSession(gone, 1, TestOwners.OWNER);
        grants.deleteSession(again, 1, TestOwners.OWNER);
        seeds.tick();
        grant(again, project, "issue_create");
        Browser browser = Browser.signedIn(mvc);

        assertThat(cards(list(browser, "host", host))).containsExactly(again, kept);
        assertThat(grants.sessionCountsByHost()).containsEntry(host, 2);

        int sessions = grants.sessionCountsByHost().values().stream().mapToInt(Integer::intValue).sum();
        browser.perform(request(browser, "host", host, "limit", "1")).andExpect(status().isOk())
                .andExpect(model().attribute("sessionTotal", sessions))
                .andExpect(model().attribute("matchingCount", 2))
                .andExpect(model().attribute("grantedCount", grants.countSessions(SessionListFilter.ALL.withStatus(
                        SessionListStatus.GRANTED))))
                .andExpect(model().attribute("noneCount", sessions - grants.countSessions(SessionListFilter.ALL.withStatus(
                        SessionListStatus.GRANTED))));
        assertThat(grants.countSessions(SessionListFilter.ALL)).isEqualTo(sessions);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7709")
    @Test
    @DisplayName("the summary counts the listed sessions that hold a live grant and those that hold none, over the whole list; each count links to the list of that status")
    void summaryCountsSessionsWithAndWithoutLiveGrants() throws Exception {
        Seeded project = seeds.project();
        String host = newHost();
        SessionListFilter granted = SessionListFilter.ALL.withStatus(SessionListStatus.GRANTED);
        SessionListFilter none = SessionListFilter.ALL.withStatus(SessionListStatus.NONE);
        int grantedBefore = grants.countSessions(granted);
        int noneBefore = grants.countSessions(none);

        grant(host + ":holds", project, "issue_create", "verify");
        grant(host + ":revoked", project, "issue_create");
        grants.revoke(new RevokeCommand(host + ":revoked", project.project(), null), TestOwners.OWNER);

        assertThat(grants.countSessions(granted)).isEqualTo(grantedBefore + 1);
        assertThat(grants.countSessions(none)).as("a session whose grants were all revoked holds none")
                .isEqualTo(noneBefore + 1);
        Browser browser = Browser.signedIn(mvc);
        String page = list(browser, "host", host);
        assertThat(page).as("the counts lead to the whole list of each status")
                .contains("href=\"/grants?status=granted&amp;limit=50\"", "href=\"/grants?status=none&amp;limit=50\"");
        assertThat(cards(list(browser, "host", host, "status", "none"))).containsExactly(host + ":revoked");
        assertThat(cards(list(browser, "host", host, "status", "granted"))).containsExactly(host + ":holds");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7710")
    @Test
    @DisplayName("more sessions than a page: the default page holds 50, the limit 100 holds them all, a form that is shown again names its session even when the page does not list it")
    void defaultPageAndFormRecovery() throws Exception {
        String host = newHost();
        List<String> authors = IntStream.rangeClosed(1, 55).mapToObj(i -> host + ":p" + String.format("%03d", i))
                .toList();
        jdbc.sql("INSERT INTO ledger_session (author_id, session_no, alias, use_yn, del_yn, history_after_id) "
                + "SELECT CAST(:host AS text) || ':p' || lpad(n::text, 3, '0'), 1, NULL, 'N', 'N', 0 "
                + "FROM generate_series(1, :sessions) AS n").param("host", host).param("sessions", authors.size()).update();
        Browser browser = Browser.signedIn(mvc);

        String page = list(browser, "host", host);
        assertThat(cards(page)).hasSize(50).containsExactlyElementsOf(authors.subList(0, 50));
        assertThat(cards(followLink(browser, page, "next"))).containsExactlyElementsOf(authors.subList(50, 55));
        assertThat(cards(list(browser, "host", host, "limit", "100"))).hasSize(55);
        assertThat(cards(list(browser, "host", host, "limit", "500"))).as("100 at most").hasSize(55);

        String last = authors.getLast();
        jdbc.sql("UPDATE ledger_session SET alias = 'Recovered label' WHERE author_id = :author")
                .param("author", last).update();
        String recovery = browser.perform(browser.form("/grants/alias", Form.of("author", last, "alias", " "),
                browser.csrfOf("/grants"))).andExpect(status().is4xxClientError()).andReturn().getResponse()
                .getContentAsString();
        assertThat(recovery).contains("id=\"session-alias-author-label\" class=\"hint\">Recovered label<");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7711")
    @Test
    @DisplayName("the list needs the owner's sign-in; a grant still needs the CSRF token and its page goes back to the list")
    void signInAndCsrf() throws Exception {
        Seeded project = seeds.project();
        String author = newHost() + ":guarded";
        Browser anonymous = new Browser(mvc);
        anonymous.perform(anonymous.get("/grants").param("q", "guarded")).andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, containsString("/login")));

        Browser browser = Browser.signedIn(mvc);
        browser.perform(browser.form("/grants/author", Form.of("author", author, "alias", "Guarded", "shownAlias", Form.UNNAMED, "project",
                project.project(), "scopes", "issue_create"), null).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());
        assertThat(grants.live(author)).isEmpty();

        browser.perform(browser.form("/grants/author", Form.of("author", author, "alias", "Guarded", "shownAlias", Form.UNNAMED, "project",
                project.project(), "scopes", "issue_create"), browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, "/grants?session=" + author + "&limit=50"));
        assertThat(cards(list(browser, "q", author))).containsExactly(author);
    }
}
