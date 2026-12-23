// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.apptest.Refusals.refusal;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.AttentionService;
import org.veridger.application.read.AttentionService.AttentionQuery;
import org.veridger.application.read.AttentionService.HydratedItem;
import org.veridger.application.read.CatalogService;
import org.veridger.application.read.CatalogService.ProjectsQuery;
import org.veridger.application.read.DetailService;
import org.veridger.application.read.GetService;
import org.veridger.application.read.GetWithDetailsService;
import org.veridger.application.read.Page;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;

/**
 * the read services that a tool calls once (ARC-021): the choice and the checks that the
 * {@code ledger_get}, {@code ledger_attention} and {@code ledger_projects} tools made themselves are made here.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class ReadToolServicesTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8622")
    @Test
    @DisplayName("get with details answers the lookup and the details of what was found; asked without them (false, null) it answers the lookup and no details")
    void getWithAndWithoutDetails(Scenario s) {
        SaveResult issue = s.newIssue("detailed issue");
        SaveResult spec = s.newSpec("detailed spec");
        GetWithDetailsService service = s.bean(GetWithDetailsService.class);
        List<String> ids = List.of(issue.id(), spec.id(), s.issueId(99));

        GetWithDetailsService.Detailed detailed = service.get(ids, true);

        GetService.Result lookup = s.bean(GetService.class).get(ids);
        assertThat(detailed.result()).isEqualTo(lookup);
        assertThat(detailed.result().notFound()).containsExactly(s.issueId(99));
        assertThat(detailed.details()).isEqualTo(s.bean(DetailService.class).details(lookup.items()));
        var details = Objects.requireNonNull(detailed.details());
        assertThat(details.issues()).extracting(DetailService.IssueDetail::id)
                .containsExactly(issue.id());
        assertThat(details.specs()).extracting(DetailService.SpecDetail::id).containsExactly(spec.id());
        assertThat(service.get(ids, false)).isEqualTo(new GetWithDetailsService.Detailed(lookup, null, null));
        assertThat(service.get(ids, null)).isEqualTo(new GetWithDetailsService.Detailed(lookup, null, null));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8623")
    @Test
    @DisplayName("details for more than 10 ids are refused at ids before anything is read; 10 ids with details and any number without are accepted; an empty or missing list is refused as before")
    void theLimitOfIdsWithDetails(Scenario s) {
        SaveResult issue = s.newIssue("one of ten");
        GetWithDetailsService service = s.bean(GetWithDetailsService.class);
        List<String> eleven = IntStream.rangeClosed(101, 111).mapToObj(s::issueId).toList();
        List<String> ten = Stream.concat(Stream.of(issue.id()), eleven.stream().limit(9)).toList();

        LedgerException tooMany = Expect.failure(() -> service.get(eleven, true), ValidationCode.VALIDATION_FAILED);

        assertThat(Expect.firstIssue(tooMany).path()).isEqualTo("ids");
        assertThat(Expect.firstIssue(tooMany).reason()).isEqualTo(ValidationReason.MUST_HOLD_ITEMS);
        assertThat(Expect.firstIssue(tooMany).reasonArgs()).containsExactly("1", "10");
        assertThat(Objects.requireNonNull(service.get(ten, true).details()).issues())
                .extracting(DetailService.IssueDetail::id)
                .containsExactly(issue.id());
        assertThat(service.get(eleven, false).result().notFound()).hasSize(11);
        assertThat(service.get(eleven, null).result().notFound()).hasSize(11);
        LedgerException missing = Expect.failure(() -> service.get(null, true), ValidationCode.VALIDATION_FAILED);
        LedgerException empty = Expect.failure(() -> service.get(List.of(), true), ValidationCode.VALIDATION_FAILED);
        assertThat(missing).satisfies(refusal("ids", ValidationReason.MUST_HOLD_ITEMS, "1", "200"));
        assertThat(empty).satisfies(refusal("ids", ValidationReason.MUST_HOLD_ITEMS, "1", "200"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8624")
    @Test
    @DisplayName("an attention page with context has the title, owner and update time of its items; asked without it (false, null) it has the items of the plain page and nothing is looked up")
    void attentionPageWithAndWithoutContext(Scenario s) {
        SaveResult first = s.newIssue("open issue");
        SaveResult second = s.newIssue("another open issue");
        AttentionService service = s.bean(AttentionService.class);
        AttentionQuery whole = new AttentionQuery(s.projectId(), "OPEN_NO_OWNER", 1000, null);
        AttentionQuery firstPage = new AttentionQuery(s.projectId(), "OPEN_NO_OWNER", 1, null);

        Page<HydratedItem> contextual = service.attentionPage(whole, true);

        assertThat(contextual).isEqualTo(service.attentionWithContext(whole));
        assertThat(contextual.items()).extracting(HydratedItem::id).containsExactlyInAnyOrder(first.id(),
                second.id());
        assertThat(contextual.items()).allSatisfy(item -> {
            assertThat(item.kind()).isEqualTo("OPEN_NO_OWNER");
            assertThat(item.title()).isNotNull();
            assertThat(item.updatedAt()).isNotNull();
        });
        for (Boolean includeContext : Arrays.asList(false, null)) {
            Page<HydratedItem> bare = service.attentionPage(whole, includeContext);
            assertThat(bare.items()).extracting(HydratedItem::id).containsExactlyInAnyOrder(first.id(), second.id());
            assertThat(bare.items()).allSatisfy(item -> {
                assertThat(item.kind()).isEqualTo("OPEN_NO_OWNER");
                assertThat(item.entity()).isEqualTo("issue");
                assertThat(item.projectId()).isEqualTo(s.projectId());
                assertThat(item.title()).isNull();
                assertThat(item.owner()).isNull();
                assertThat(item.updatedAt()).isNull();
            });
            Page<AttentionService.Item> plain = service.attention(firstPage);
            Page<HydratedItem> cut = service.attentionPage(firstPage, includeContext);
            assertThat(plain.truncated()).isTrue();
            assertThat(cut.truncated()).isTrue();
            assertThat(cut.nextCursor()).isEqualTo(plain.nextCursor()).isNotNull();
            assertThat(cut.items()).extracting(HydratedItem::id)
                    .containsExactlyElementsOf(plain.items().stream().map(AttentionService.Item::id).toList());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8625")
    @Test
    @DisplayName("a project listing has the active milestones of each project when asked (a project without one has an empty list) and null milestones when not (false, null); the paging is that of the project list")
    void projectListingWithAndWithoutMilestones(Scenario s) {
        String creator = s.actorWith("milestone_create");
        s.bean(BatchService.class).batch(creator, Scenario.uuid(), List.of(new BatchOpInput.Milestone(
                s.projectId(), "1.0.0", Scenario.REASON, true, "First milestone", null, null)));
        CatalogService catalog = s.bean(CatalogService.class);
        ProjectsQuery mine = new ProjectsQuery(1000, null, s.projectId(), null);
        CatalogService.ProjectView project = catalog.projects(mine).items().getFirst();

        assertThat(catalog.projectListing(mine, true).items()).singleElement().satisfies(listing -> {
            assertThat(listing.project()).isEqualTo(project);
            assertThat(listing.milestones()).singleElement().satisfies(m -> {
                assertThat(m.name()).isEqualTo("1.0.0");
                assertThat(m.description()).isEqualTo("First milestone");
                assertThat(m.status()).isEqualTo("ACTIVE");
            });
        });
        for (Boolean includeMilestones : Arrays.asList(false, null)) {
            assertThat(catalog.projectListing(mine, includeMilestones).items()).singleElement().satisfies(listing -> {
                assertThat(listing.project()).isEqualTo(project);
                assertThat(listing.milestones()).isNull();
            });
        }
        ProjectsQuery withoutMilestones = new ProjectsQuery(1000, null, s.otherProject(), null);
        assertThat(catalog.projectListing(withoutMilestones, true).items()).singleElement()
                .satisfies(listing -> assertThat(listing.milestones()).isEmpty());

        ProjectsQuery onePerPage = new ProjectsQuery(1, null);
        Page<CatalogService.ProjectView> plain = catalog.projects(onePerPage);
        Page<CatalogService.ProjectListing> listed = catalog.projectListing(onePerPage, true);
        assertThat(listed.truncated()).isEqualTo(plain.truncated());
        assertThat(listed.nextCursor()).isEqualTo(plain.nextCursor());
        assertThat(listed.items()).extracting(CatalogService.ProjectListing::project)
                .containsExactlyElementsOf(plain.items());
    }
}
