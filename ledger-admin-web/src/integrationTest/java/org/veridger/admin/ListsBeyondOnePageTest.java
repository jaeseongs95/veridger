// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTestInfrastructure;
import org.veridger.application.read.CatalogService;
import org.veridger.application.admin.ChoiceLists;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.testing.TestOwners;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testplatform.database.TestSql;

/**
 * ADM-078: the lists of the console that are not paged (the projects of the pages and of the filter forms, the
 * projects of the overview, the common codes) hold every row, not the first {@link ChoiceLists#ALL}. The test keeps more rows
 * than that, so it uses the context of {@link PasskeyRegistrationTest}, whose tests read no list: the rows do not reach the
 * other test classes.
 */
@VeridgerKind("INT")
@AdminTest
@TestPropertySource(properties = AdminTestInfrastructure.OWNER_PASSKEY_PROPERTY + "=false")
@RequiredArgsConstructor
class ListsBeyondOnePageTest {

    /** More rows than one page of the lists ({@link ChoiceLists#ALL}). */
    private static final int ROWS = ChoiceLists.ALL + 5;
    /** The number of the last row, as the codes of the rows hold it. */
    private static final String LAST = "%04d".formatted(ROWS);

    private final MockMvc mvc;

    private final ChoiceLists choices;

    /** The context is shared by the tests of this class; its schema is filled once, before them. */
    @BeforeAll
    static void fill(ApplicationContext context) {
        TestSql jdbc = context.getBean(TestSql.class);
        jdbc.sql("""
                INSERT INTO project (id, code, title, version, created_by)
                SELECT 'zl' || lpad(n::text, 4, '0'), 'ZL' || lpad(n::text, 4, '0'), 'Project ' || n, 0, 'user:owner'
                FROM generate_series(1, :rows) AS n""").param("rows", ROWS).update();
        // the codes go in as the product adds them, which raises the code revision that the kept catalogs are checked against
        context.getBean(CommonCodeService.class).seed(IntStream.rangeClosed(1, ROWS)
                .mapToObj(n -> new CodeCommand(CodeGroup.ISSUE_CATEGORY.name(), "K%04d".formatted(n), "k", "k", null,
                        null, 1000 + n, CodeState.ACTIVE.name(), null, null))
                .toList(), TestOwners.OWNER);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7727")
    @Test
    @DisplayName("ADM-078: the project list of the console and the project choice of the filter forms hold every project, also the last one past the first page")
    void adm075_projectsAreAllListed() throws Exception {
        String last = "ZL" + LAST;

        assertThat(choices.project(null).projects()).extracting(CatalogService.ProjectView::code).contains(last)
                .hasSizeGreaterThanOrEqualTo(ROWS);
        Browser owner = Browser.signedIn(mvc);
        assertThat(owner.page("/projects").texts("/projects", "/code")).contains(last).hasSizeGreaterThanOrEqualTo(ROWS);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7728")
    @Test
    @DisplayName("ADM-078: the overview names every project, also the last one past the first page")
    void adm075_overviewHasAllProjects() throws Exception {
        Browser owner = Browser.signedIn(mvc);

        String json = owner.perform(owner.get("/api/overview").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        List<String> codes = JsonPath.read(json, "$.projects[*].code");
        assertThat(codes).contains("ZL" + LAST).hasSizeGreaterThanOrEqualTo(ROWS);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7729")
    @Test
    @DisplayName("ADM-078: the common code list of the console and the active codes of a group hold every code, also the last one past the first page")
    void adm075_codesAreAllListed() throws Exception {
        String last = "K" + LAST;

        assertThat(choices.codes(CodeGroup.ISSUE_CATEGORY)).extracting(CatalogService.CodeView::code).contains(last)
                .hasSizeGreaterThanOrEqualTo(ROWS);
        Browser owner = Browser.signedIn(mvc);
        assertThat(owner.page("/codes").texts("/codes", "/code")).contains(last).hasSizeGreaterThanOrEqualTo(ROWS);
    }
}
