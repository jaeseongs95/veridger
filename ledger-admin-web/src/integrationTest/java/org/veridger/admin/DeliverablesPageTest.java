// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.CopyButton;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.DeliverableRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CodeValue;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.HtmlUtils;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * DLM-09 to DLM-14: the deliverables menu, the list of the deliverables of every project and the page of one deliverable, on an
 * installation without attachment settings (the files of an attachment are not read; the inline files are in
 * {@link AttachmentPagesTest}).
 */
@VeridgerKind("INT")
@AdminTest
class DeliverablesPageTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private Seeds seeds;

    @Autowired
    private RecordDeliverableService deliverables;

    @Autowired
    private PlatformTransactionManager transactions;

    @Autowired
    private IdAllocator ids;

    @Autowired
    private DeliverableRepository rows;

    /** A project with an issue deliverable (passed check, attachment) and a spec deliverable (no check, no attachment). */
    private record Recorded(Seeded project, String issue, String spec, long issueRow, long specRow) {
    }

    private Recorded record() {
        Seeded project = seeds.project();
        String issue = seeds.issue(project, "Issue with evidence");
        String spec = seeds.spec(project, "Spec with a <b>document</b>");
        long issueRow = deliverables.recordDeliverable(Seeds.AUTHOR, new RecordDeliverableCommand(UUID.randomUUID().toString(),
                "issue", issue, "code_change", "a".repeat(40), Seeds.REASON, "https://git.example/repo/commit/1",
                "Fixed the <script>alert(1)</script> issue", "https://ci.example/runs/1", "passed", null, false,
                seeds.archivedAttachment())).deliverableId();
        // a deliverable without an attachment: the record tools require one for a new deliverable, so it is a row as an
        // import leaves it
        long specRow = new TransactionTemplate(transactions).execute(_ -> {
            long id = ids.next(Counter.DELIVERABLE);
            rows.insert(Deliverable.record(id, DeliverableTarget.SPEC, spec, CodeValue.of("document"), "doc-1", null,
                    "Spec document", null, null, null, null, AuthorId.of(Seeds.AUTHOR), Instant.parse("2026-11-20T10:00:00Z")));
            return id;
        });
        return new Recorded(project, issue, spec, issueRow, specRow);
    }

    private static String page(Browser browser, String uri) throws Exception {
        return page(browser, uri, "en");
    }

    private static String page(Browser browser, String uri, String language) throws Exception {
        return browser.perform(browser.get(uri).header(HttpHeaders.ACCEPT_LANGUAGE, language)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString().replaceAll("\\s+", " ");
    }

    /** The page of one deliverable opened with {@code from} as the query parameter, exactly as given (encoded once). */
    private static String detail(Browser browser, long id, String from) throws Exception {
        return browser.perform(browser.get("/deliverables/{id}?from={from}", id, from)
                .header(HttpHeaders.ACCEPT_LANGUAGE, "en")).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString().replaceAll("\\s+", " ");
    }

    /** The table row of one deliverable. */
    private static String row(String page, long id) {
        Matcher row = Pattern.compile("<tr[^>]*data-deliverable-id=\"" + id + "\"[^>]*>.*?</tr>").matcher(page);
        assertThat(row.find()).as("the row of deliverable %d", id).isTrue();
        return row.group();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7615")
    @Test
    @DisplayName("DLM-09: the menu has Deliverables between Release gates and History in the work group, current on the list and on "
            + "the page of one deliverable, with the breadcrumb of its name, in English and in Korean")
    void dlm09_menu() throws Exception {
        Recorded r = record();
        Browser browser = Browser.signedIn(mvc);

        String list = page(browser, "/deliverables");
        String korean = page(browser, "/deliverables", "ko");
        String detail = page(browser, "/deliverables/" + r.specRow());

        assertThat(list).containsSubsequence("href=\"/criteria\"", "href=\"/deliverables\" aria-current=\"page\"",
                "<span>Deliverables</span>", "href=\"/history\"");
        assertThat(list).contains("<span aria-current=\"page\">Deliverables</span>", "<h1>Deliverables</h1>");
        assertThat(korean).contains("<span>산출물</span>", "<h1>산출물</h1>",
                "이슈·명세·작업에 기록된 산출물과 점검 결과, 증빙 첨부를 모아 봅니다.");
        assertThat(detail).contains("href=\"/deliverables\" aria-current=\"page\"");
        assertThat(page(browser, "/history")).doesNotContain("href=\"/deliverables\" aria-current");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7616")
    @Test
    @DisplayName("DLM-10: the list of a project shows each deliverable newest first with its time linked to its page (the list address "
            + "in from), the project, the target badge with the id linked to the target and its title, the kind, the summary as text, "
            + "the check badge or a dash, the attachment buttons of the history dialog or a dash, and who recorded it")
    void dlm10_list() throws Exception {
        Recorded r = record();
        Browser browser = Browser.signedIn(mvc);

        String list = page(browser, "/deliverables?project=" + r.project().project());

        assertThat(list).containsSubsequence("data-deliverable-id=\"" + r.specRow() + "\"",
                "data-deliverable-id=\"" + r.issueRow() + "\"");
        assertThat(list).contains("<p class=\"list-totals results-count\">2 shown · 2 matching</p>");
        String issueRow = row(list, r.issueRow());
        String from = "/deliverables?project%3D" + r.project().project() + "%26limit%3D50";
        assertThat(issueRow).contains("href=\"/deliverables/" + r.issueRow() + "?from=" + from + "\"",
                "<span class=\"sr-only\"> — Open deliverable #" + r.issueRow() + "</span>",
                "href=\"/deliverables?project=" + r.project().project() + "\">" + r.project().code() + "</a>",
                ">Issue</span>", "href=\"/issues/" + r.issue() + "\">" + r.issue() + "</a>", ">Issue with evidence</span>",
                ">Code change</span>", "Fixed the &lt;script&gt;alert(1)&lt;/script&gt; issue",
                "class=\"badge\" data-state=\"passed\">Passed</span>",
                "data-attachment-url=\"/attachments/", "/details?preview=false\"", "data-attachment-details",
                "aria-controls=\"modal-history-attachment\"", Seeds.AUTHOR);
        assertThat(issueRow).as("the buttons of each row have their own names")
                .containsPattern("aria-label=\"[^\":]+: " + r.issue() + " / " + r.issueRow() + "\" title=\"")
                .containsPattern("data-attachment-details[^>]*aria-label=\"[^\":]+: " + r.issue() + " / " + r.issueRow() + "\"");
        assertThat(issueRow).as("the kind badge stays on one line").contains(
                "<td class=\"cell-nowrap col-p1\" role=\"cell\"><span class=\"cell-label\">Kind</span><span class=\"badge\" title=\"code_change\">Code change</span></td>");
        assertThat(issueRow).doesNotContain("<script>");
        String specRow = row(list, r.specRow());
        assertThat(specRow).contains(">Spec</span>", "href=\"/specs/detail?id=" + r.spec() + "\"",
                "Spec with a &lt;b&gt;document&lt;/b&gt;", ">Document</span>", "Spec document");
        assertThat(specRow).doesNotContain("data-attachment-url", "data-state=").contains("class=\"muted\">—</span>");
        assertThat(list).contains("<dialog id=\"modal-history-attachment\"", "data-attachment-body");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7617")
    @Test
    @DisplayName("DLM-11: each filter of the form narrows the list and is kept in the form; the kinds, checks with No check and the "
            + "attachment choices are offered; a filter with no match shows the empty state with the reset link; a filter value "
            + "outside its set is 400")
    void dlm11_filters() throws Exception {
        Recorded r = record();
        Browser browser = Browser.signedIn(mvc);
        String base = "/deliverables?project=" + r.project().project();

        String specs = page(browser, base + "&target=spec&kind=document&check=none&attachment=no&targetId=" + r.spec());
        assertThat(specs).contains("data-deliverable-id=\"" + r.specRow() + "\"")
                .doesNotContain("data-deliverable-id=\"" + r.issueRow() + "\"");
        assertThat(specs).contains("<option value=\"spec\" selected=\"selected\">Spec</option>",
                "<option value=\"document\" selected=\"selected\">Document</option>",
                "<option value=\"none\" selected=\"selected\">No check</option>",
                "<option value=\"no\" selected=\"selected\">Without attachment</option>",
                "value=\"" + r.spec() + "\"", "<option value=\"passed\">Passed</option>",
                "<option value=\"yes\">With attachment</option>", "<option value=\"code_change\">Code change</option>",
                "Reset filters");
        assertThat(page(browser, base + "&attachment=yes&check=passed")).contains("data-deliverable-id=\"" + r.issueRow() + "\"")
                .doesNotContain("data-deliverable-id=\"" + r.specRow() + "\"");
        assertThat(page(browser, "/deliverables?targetId=" + r.issue())).contains("data-deliverable-id=\"" + r.issueRow() + "\"");

        String empty = page(browser, base + "&check=failed");
        assertThat(empty).contains("No rows.", "No items match the current filters.", "href=\"/deliverables\"")
                .doesNotContain("data-deliverable-id");
        browser.perform(browser.get("/deliverables?check=maybe").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        browser.perform(browser.get("/deliverables?kind=no_such_kind").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].path").value("kind"));
        String unknownKind = browser.perform(browser.get("/deliverables?kind=no_such_kind")
                        .header(HttpHeaders.ACCEPT_LANGUAGE, "en")).andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString().replaceAll("\\s+", " ");
        assertThat(unknownKind).as("a kind that is not a code is refused on the error page, naming the filter and the refused "
                + "value in its alert, not listed as an empty page")
                .contains("<span class=\"badge\">VALIDATION_FAILED</span>",
                        "role=\"alert\">kind: unknown value no_such_kind</p>")
                .doesNotContain("No rows.", "data-deliverable-id");
        browser.perform(browser.get("/deliverables?target=criterion")).andExpect(status().isBadRequest());
        browser.perform(browser.get("/deliverables?targetId=" + "x".repeat(121))).andExpect(status().isBadRequest());
        browser.perform(browser.get("/deliverables?milestone=1.0")).andExpect(status().isBadRequest());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7618")
    @Test
    @DisplayName("DLM-12: the page of one deliverable has its number, the target badge, id link and title, the project, who recorded it "
            + "and when, the deliverable card, the note that no file is archived, the way back to the list it came from and the "
            + "link to the target")
    void dlm12_detail() throws Exception {
        Recorded r = record();
        Browser browser = Browser.signedIn(mvc);
        String from = "/deliverables?project=" + r.project().project() + "&check=none&limit=25";

        String spec = detail(browser, r.specRow(), from);

        assertThat(spec).contains("<h1>Deliverable #" + r.specRow() + "</h1>", "<title>Deliverable #" + r.specRow(),
                ">Spec</span>", "href=\"/specs/detail?id=" + r.spec() + "\"", "Spec with a &lt;b&gt;document&lt;/b&gt;",
                "href=\"/deliverables?project=" + r.project().project() + "\">" + r.project().code() + "</a>",
                "id=\"deliverable-back\" href=\"" + HtmlUtils.htmlEscape(from) + "\">Back to the list</a>",
                "id=\"deliverable-open-target\" class=\"button secondary btn-sm\" href=\"/specs/detail?id=" + r.spec() + "\"",
                "class=\"deliverable-card\"", "<code>doc-1</code>", "Spec document",
                "<h2 id=\"deliverable-attachment-heading\">Attached files</h2>",
                "<p class=\"hint\">No file archived on the server</p>", Seeds.AUTHOR);
        assertThat(CopyButton.of(spec)).as("the copy button of the reference looks like the other copy buttons of the attachments, "
                        + "and its name tells what it copies")
                .containsExactly(new CopyButton(CopyButton.LOOK, "doc-1", "Copy: doc-1", "Copy"));
        assertThat(spec).doesNotContain("data-attachment-content", "deliverable-target-missing");
        String korean = page(browser, "/deliverables/" + r.specRow(), "ko");
        assertThat(korean).contains("<h1>산출물 #" + r.specRow() + "</h1>", ">목록으로</a>", ">대상 열기</a>",
                "서버에 보관된 파일 없음");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7619")
    @Test
    @DisplayName("DLM-13: the way back from the page of one deliverable is the list it came from only for an address of the "
            + "deliverable list; another page, another site, a scheme-relative or a backslash address is the first page of the list; "
            + "an attachment that the installation cannot read is said so on the page, and the deliverable card (here and on the "
            + "page of the issue) says that attachments are not configured rather than that the file is missing or damaged")
    void dlm13_backLinkAndAttachment() throws Exception {
        Recorded r = record();
        Browser browser = Browser.signedIn(mvc);
        assertThat(detail(browser, r.issueRow(), "/deliverables?check=passed")).as("an address of the list is kept")
                .contains("id=\"deliverable-back\" href=\"/deliverables?check=passed\"");
        for (String other : new String[] {"https://evil.example/deliverables", "//evil.example/deliverables", "/history",
                "/deliverablesX", "/deliverables/../history", "/deliverables?x=\\..\\history", "/deliverables?a=\tb", ""}) {
            assertThat(detail(browser, r.issueRow(), other)).as("from %s", other)
                    .contains("id=\"deliverable-back\" href=\"/deliverables\"");
        }
        String issue = page(browser, "/deliverables/" + r.issueRow());
        assertThat(issue).contains("id=\"deliverable-back\" href=\"/deliverables\"",
                "href=\"https://git.example/repo/commit/1\" title=\"https://git.example/repo/commit/1\" rel=\"noopener noreferrer\"",
                "class=\"badge\" data-state=\"passed\">Passed</span>", "data-attachment-content",
                "Attachments are not configured on this installation");
        String notConfigured = "<span class=\"hint\">Attachments are not configured on this installation";
        assertThat(issue).as("the card of the deliverable agrees with the attachment section").contains(notConfigured)
                .doesNotContain("missing or damaged", "attachments-check");
        assertThat(page(browser, "/issues/" + r.issue())).as("the same card on the page of the issue").contains(notConfigured)
                .doesNotContain("missing or damaged");
        assertThat(page(browser, "/deliverables/" + r.issueRow(), "ko")).contains("<span class=\"hint\">이 설치에는 첨부가 설정되어")
                .doesNotContain("없거나 손상");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7620")
    @Test
    @DisplayName("DLM-14: the list and the page of one deliverable need the sign-in; an id that is not a number is 400 and an unknown "
            + "id is 404 (a page for a browser, a problem for a client)")
    void dlm14_accessAndErrors() throws Exception {
        Browser anonymous = new Browser(mvc);
        anonymous.perform(anonymous.get("/deliverables")).andExpect(status().is3xxRedirection());
        anonymous.perform(anonymous.get("/deliverables/1")).andExpect(status().is3xxRedirection());
        Browser browser = Browser.signedIn(mvc);

        browser.perform(browser.get("/deliverables/abc").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        browser.perform(browser.get("/deliverables/999999999999").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
        String html = browser.perform(browser.get("/deliverables/999999999999")).andExpect(status().isNotFound()).andReturn()
                .getResponse().getContentAsString();
        assertThat(html).contains("NOT_FOUND").contains("class=\"skip-link\"");
    }
}
