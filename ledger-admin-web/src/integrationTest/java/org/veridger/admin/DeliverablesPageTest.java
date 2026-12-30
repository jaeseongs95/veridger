// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Page;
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
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import tools.jackson.databind.JsonNode;

/**
 * DLM-10 to DLM-14: the list of the deliverables of every project and the page of one deliverable, on an
 * installation without attachment settings (the files of an attachment are not read; the inline files are in
 * {@link AttachmentPagesTest}).
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class DeliverablesPageTest {

    private final MockMvc mvc;

    private final Seeds seeds;

    private final RecordDeliverableService deliverables;

    private final PlatformTransactionManager transactions;

    private final IdAllocator ids;

    private final DeliverableRepository rows;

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

    /** The page of one deliverable opened with {@code from} as the query parameter, exactly as given (encoded once). */
    private static Page detail(Browser browser, long id, String from) throws Exception {
        return browser.page("/deliverables/{id}?from={from}", id, from);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7616")
    @Test
    @DisplayName("DLM-10: the list of a project is given each deliverable newest first with its number, project, target, target id "
            + "and title, kind, summary as recorded, check result or none, attachment or none, who recorded it, and the list address")
    void dlm10_list() throws Exception {
        Recorded r = record();
        Browser browser = Browser.signedIn(mvc);

        Page list = browser.page("/deliverables?project=" + r.project().project());

        assertThat(list.component()).isEqualTo("deliverables");
        assertThat(list.texts("/page/items", "/id")).containsExactly(Long.toString(r.specRow()), Long.toString(r.issueRow()));
        assertThat(list.at("/page/matchingCount").asInt()).isEqualTo(2);
        assertThat(list.text("/listHref")).isEqualTo("/deliverables?project=" + r.project().project() + "&limit=25");
        assertThat(list.text("/projectNames/" + r.project().project())).isNotBlank();

        JsonNode issueRow = list.entry("/page/items", "/id", Long.toString(r.issueRow()));
        assertThat(issueRow.path("projectId").asString()).isEqualTo(r.project().project());
        assertThat(issueRow.path("target").asString()).isEqualTo("issue");
        assertThat(issueRow.path("targetId").asString()).isEqualTo(r.issue());
        assertThat(issueRow.path("targetTitle").asString()).isEqualTo("Issue with evidence");
        assertThat(issueRow.path("kind").asString()).isEqualTo("code_change");
        assertThat(issueRow.path("summary").asString()).isEqualTo("Fixed the <script>alert(1)</script> issue");
        assertThat(issueRow.path("checkResult").asString()).isEqualTo("passed");
        assertThat(issueRow.path("attachmentId").asString()).isNotBlank();
        assertThat(issueRow.path("by").asString()).isEqualTo(Seeds.AUTHOR);

        JsonNode specRow = list.entry("/page/items", "/id", Long.toString(r.specRow()));
        assertThat(specRow.path("target").asString()).isEqualTo("spec");
        assertThat(specRow.path("targetId").asString()).isEqualTo(r.spec());
        assertThat(specRow.path("targetTitle").asString()).isEqualTo("Spec with a <b>document</b>");
        assertThat(specRow.path("kind").asString()).isEqualTo("document");
        assertThat(specRow.path("summary").asString()).isEqualTo("Spec document");
        assertThat(specRow.path("checkResult").isNull()).isTrue();
        assertThat(specRow.path("attachmentId").isNull()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7617")
    @Test
    @DisplayName("DLM-11: each filter narrows the list and comes back to the page; the kinds, checks with No check and the "
            + "attachment choices are offered; a filter with no match gives an empty list and the reset address; a filter value "
            + "outside its set is 400")
    void dlm11_filters() throws Exception {
        Recorded r = record();
        Browser browser = Browser.signedIn(mvc);
        String base = "/deliverables?project=" + r.project().project();

        Page specs = browser.page(base + "&target=spec&kind=document&check=none&attachment=no&targetId=" + r.spec());
        assertThat(specs.texts("/page/items", "/id")).containsExactly(Long.toString(r.specRow()));
        assertThat(specs.texts("/filter/target", "")).containsExactly("spec");
        assertThat(specs.texts("/filter/kind", "")).containsExactly("document");
        assertThat(specs.texts("/filter/check", "")).containsExactly("none");
        assertThat(specs.text("/filter/attachment")).isEqualTo("no");
        assertThat(specs.text("/filter/targetId")).isEqualTo(r.spec());
        assertThat(specs.flag("/hasFilters")).isTrue();
        assertThat(specs.texts("/kinds", "/code")).contains("code_change", "document");
        assertThat(specs.texts("/checks", "")).containsExactly("passed", "failed", "cancelled", "none");
        assertThat(specs.texts("/attachmentChoices", "")).containsExactly("yes", "no");
        assertThat(specs.texts("/targets", "")).contains("issue", "spec", "task");
        assertThat(browser.page(base + "&attachment=yes&check=passed").texts("/page/items", "/id"))
                .containsExactly(Long.toString(r.issueRow()));
        assertThat(browser.page("/deliverables?targetId=" + r.issue()).texts("/page/items", "/id"))
                .containsExactly(Long.toString(r.issueRow()));

        Page empty = browser.page(base + "&check=failed");
        assertThat(empty.texts("/page/items", "/id")).isEmpty();
        assertThat(empty.flag("/hasFilters")).isTrue();
        assertThat(empty.text("/resetHref")).isEqualTo(base);
        browser.perform(browser.get("/deliverables?check=maybe").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        browser.perform(browser.get("/deliverables?kind=no_such_kind").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].path").value("kind"));
        Page unknownKind = Page.of(browser.perform(browser.get("/deliverables?kind=no_such_kind")
                .header(HttpHeaders.ACCEPT_LANGUAGE, "en")).andExpect(status().isBadRequest()));
        assertThat(unknownKind.component()).as("a kind that is not a code is refused on the error page, not listed as an empty page")
                .isEqualTo("error");
        assertThat(unknownKind.text("/code")).isEqualTo("VALIDATION_FAILED");
        assertThat(unknownKind.text("/detail")).isEqualTo("kind: unknown value no_such_kind");
        assertThat(unknownKind.at("/page").isMissingNode()).isTrue();
        browser.perform(browser.get("/deliverables?target=verification")).andExpect(status().isBadRequest());
        browser.perform(browser.get("/deliverables?targetId=" + "x".repeat(121))).andExpect(status().isBadRequest());
        browser.perform(browser.get("/deliverables?milestone=1.0")).andExpect(status().isBadRequest());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7618")
    @Test
    @DisplayName("DLM-12: the page of one deliverable is given its number, target, target id and title, project, who recorded it "
            + "and when, the recorded reference and summary, no attachment and the way back to the list it came from")
    void dlm12_detail() throws Exception {
        Recorded r = record();
        Browser browser = Browser.signedIn(mvc);
        String from = "/deliverables?project=" + r.project().project() + "&check=none&limit=25";

        Page spec = detail(browser, r.specRow(), from);

        assertThat(spec.component()).isEqualTo("deliverable");
        assertThat(spec.at("/deliverableDetail/deliverable/id").asLong()).isEqualTo(r.specRow());
        assertThat(spec.text("/deliverableDetail/target")).isEqualTo("spec");
        assertThat(spec.text("/deliverableDetail/targetId")).isEqualTo(r.spec());
        assertThat(spec.text("/deliverableDetail/targetTitle")).isEqualTo("Spec with a <b>document</b>");
        assertThat(spec.text("/deliverableDetail/projectId")).isEqualTo(r.project().project());
        assertThat(spec.text("/projectName")).isNotBlank();
        assertThat(spec.text("/deliverableDetail/deliverable/deliverableRef")).isEqualTo("doc-1");
        assertThat(spec.text("/deliverableDetail/deliverable/summary")).isEqualTo("Spec document");
        assertThat(spec.text("/deliverableDetail/deliverable/by")).isEqualTo(Seeds.AUTHOR);
        assertThat(spec.text("/deliverableDetail/deliverable/at")).isEqualTo("2026-11-20T10:00:00Z");
        assertThat(spec.text("/attachment")).isNull();
        assertThat(spec.text("/backHref")).isEqualTo(from);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7619")
    @Test
    @DisplayName("DLM-13: the way back from the page of one deliverable is the list it came from only for an address of the "
            + "deliverable list; another page, another site, a scheme-relative or a backslash address is the first page of the list; "
            + "an attachment that the installation cannot read is told as not configured")
    void dlm13_backLinkAndAttachment() throws Exception {
        Recorded r = record();
        Browser browser = Browser.signedIn(mvc);
        assertThat(detail(browser, r.issueRow(), "/deliverables?check=passed").text("/backHref"))
                .as("an address of the list is kept").isEqualTo("/deliverables?check=passed");
        for (String other : new String[] {"https://evil.example/deliverables", "//evil.example/deliverables", "/history",
                "/deliverablesX", "/deliverables/../history", "/deliverables?x=\\..\\history", "/deliverables?a=\tb", ""}) {
            assertThat(detail(browser, r.issueRow(), other).text("/backHref")).as("from %s", other).isEqualTo("/deliverables");
        }
        Page issue = browser.page("/deliverables/" + r.issueRow());
        assertThat(issue.text("/backHref")).isEqualTo("/deliverables");
        assertThat(issue.text("/deliverableDetail/deliverable/location")).isEqualTo("https://git.example/repo/commit/1");
        assertThat(issue.text("/deliverableDetail/deliverable/checkResult")).isEqualTo("passed");
        assertThat(issue.text("/attachment/state")).isEqualTo("NOT_CONFIGURED");
        assertThat(issue.at("/attachedFiles").size()).isZero();
        assertThat(browser.page("/issues/" + r.issue()).at("/attachedFiles").size()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7620")
    @Test
    @DisplayName("DLM-14: an id that is not a number is 400 and an unknown "
            + "id is 404 (a page for a browser, a problem for a client)")
    void dlm14_errors() throws Exception {
        Browser browser = Browser.signedIn(mvc);

        browser.perform(browser.get("/deliverables/abc").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        browser.perform(browser.get("/deliverables/999999999999").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
        Page page = Page.of(browser.perform(browser.get("/deliverables/999999999999")).andExpect(status().isNotFound()));
        assertThat(page.component()).isEqualTo("error");
        assertThat(page.text("/code")).isEqualTo("NOT_FOUND");
        assertThat(page.at("/status").asInt()).isEqualTo(404);
    }
}
