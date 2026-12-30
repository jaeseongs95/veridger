// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.admin.support.Seeds;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.JsonNode;

/** How a person comes to a record without going through the pages of a list: by its title, its number or what links to it. */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class FindingRecordsTest {

    private final MockMvc mvc;

    private final Seeds seeds;

    private final LinkService links;

    private final ProjectAttributeService attributes;

    private final GrantService grants;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10516")
    @Test
    @DisplayName("the lists of issues, specifications and tasks are narrowed to a part of the title or the id, whatever its case, a "
            + "wildcard counts as itself, the next page and the count keep the text, and a text of more than 200 characters is refused")
    void theListsAreSearchedByTitleAndId() throws Exception {
        Seeded project = seeds.project();
        String percent = seeds.issue(project, "Keeps 100%_of the FILE name");
        seeds.saveAll(IntStream.rangeClosed(1, 3).mapToObj(number -> Seeds.newIssue(project, "Loses file " + number)).toList());
        String spec = seeds.spec(project, "File names");
        String task = seeds.task(project, "Shorten file names");
        seeds.task(project, "Something else");
        Browser owner = Browser.signedIn(mvc);

        Page files = owner.page("/issues?project={project}&q={text}&limit=2", project.project(), "file");
        assertThat(files.at("/page/items")).hasSize(2);
        assertThat(files.at("/page/matchingCount").asInt()).isEqualTo(4);
        assertThat(files.text("/filter/q")).isEqualTo("file");
        assertThat(files.flag("/hasFilters")).isTrue();
        Page rest = owner.page(String.valueOf(files.text("/paging/nextHref")));
        assertThat(rest.text("/filter/q")).isEqualTo("file");
        assertThat(rest.at("/page/items")).hasSize(2);

        assertThat(owner.page("/issues?project={project}&q={text}", project.project(), "%_").texts("/page/items", "/id"))
                .containsExactly(percent);
        assertThat(owner.page("/specs?project={project}&q={text}", project.project(), "NAMES").texts("/page/items", "/id"))
                .containsExactly(spec);
        assertThat(owner.page("/tasks?project={project}&q={text}", project.project(), task.toLowerCase(Locale.ROOT))
                .texts("/page/items", "/id")).containsExactly(task);
        owner.perform(owner.get("/issues?project={project}&q={text}", project.project(), "x".repeat(201)))
                .andExpect(status().isBadRequest());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10517")
    @Test
    @DisplayName("the search of the console gives a record whose number ends with the text first, then those with the text in the number, "
            + "the title or the body, each once and at most twenty, says whether there are more, and answers only the owner")
    void theSearchFindsByNumberAndText() throws Exception {
        Seeded project = seeds.project();
        String first = seeds.issue(project, "The first record");
        String named = seeds.task(project, "Follows " + first + " and more");
        attributes.set(project.project(), List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null, TestOwners.OWNER);
        grants.grant(new GrantCommand(Seeds.AUTHOR, project.project(), List.of("test_sync"), null, null), TestOwners.OWNER);
        seeds.milestone(project, "1.0");
        String testCase = seeds.testCase(project, "UNIT", "Checks the quokka", "1.0");
        seeds.saveAll(IntStream.rangeClosed(1, 21).mapToObj(number -> Seeds.newIssue(project, "Wombat " + number)).toList());
        Browser owner = Browser.signedIn(mvc);

        assertThat(found(owner, first.toLowerCase(Locale.ROOT), "id")).containsExactly(first, named);
        assertThat(found(owner, testCase, "entity")).containsExactly("test_case");
        assertThat(found(owner, "quokka&project=" + project.project(), "title")).containsExactly("Checks the quokka");
        String many = search(owner, "wombat");
        assertThat(JsonPath.<List<String>>read(many, "$.items[*].id")).hasSize(20).doesNotHaveDuplicates();
        assertThat(JsonPath.<Boolean>read(many, "$.more")).isTrue();
        owner.perform(owner.get("/api/search?q=").accept(MediaType.APPLICATION_JSON)).andExpect(status().isBadRequest());
        Browser stranger = new Browser(mvc);
        stranger.perform(stranger.get("/api/search?q=wombat").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized());
    }

    private static String search(Browser owner, String query) throws Exception {
        return owner.perform(owner.get("/api/search?q=" + query).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private static List<String> found(Browser owner, String query, String field) throws Exception {
        return JsonPath.read(search(owner, query), "$.items[*]." + field);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10518")
    @Test
    @DisplayName("the page of a record gives the title and the state of each record that it names, and a list gives the milestones of a "
            + "row with the newest first")
    void linkedRecordsHaveTheirTitles() throws Exception {
        Seeded project = seeds.project();
        String issue = seeds.issue(project, "The issue");
        String task = seeds.task(project, "The work on it");
        String spec = seeds.spec(project, "What it should do");
        link("issue_task", issue, task);
        link("issue_spec", issue, spec);
        Browser owner = Browser.signedIn(mvc);
        // by name the second one would stand first
        for (String milestone : List.of("9.0.0", "10.0.0")) {
            seeds.milestone(project, milestone);
            String address = "/issues/" + issue + "/milestones";
            owner.perform(owner.form(address, Form.of("id", issue, "name", milestone), owner.csrfOf("/issues/" + issue)))
                    .andExpect(status().is3xxRedirection());
        }

        Page page = owner.page("/issues/" + issue);
        assertThat(page.entry("/linkedRecords", "/id", task).path("title").asString()).isEqualTo("The work on it");
        assertThat(page.entry("/linkedRecords", "/id", task).path("state").asString()).isEqualTo("PLANNED");
        assertThat(page.entry("/linkedRecords", "/id", spec).path("entity").asString()).isEqualTo("spec");
        assertThat(owner.page("/tasks/detail?id=" + task).texts("/linkedRecords", "/title")).containsExactly("The issue");

        assertThat(owner.page("/issues?project=" + project.project()).at("/page/items/0/milestones").valueStream()
                .map(JsonNode::asString)).containsExactly("10.0.0", "9.0.0");
    }

    private void link(String kind, String from, String to) {
        links.link(Seeds.AUTHOR, new LinkCommand(UUID.randomUUID().toString(), kind, from, to, Seeds.REASON, false));
    }
}
