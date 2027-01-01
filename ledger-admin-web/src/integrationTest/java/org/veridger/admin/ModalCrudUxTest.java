// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.concurrent.atomic.AtomicInteger;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.testing.TestOwners;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.MultiValueMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * What the server gives the dialogs of Projects ({@code /projects}), Grants ({@code /grants}) and Common Codes
 * ({@code /codes}): the rows they act on and the answer to a refused form. The dialogs themselves are tested with the pages
 * (frontend/test).
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class ModalCrudUxTest {

    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    private final MockMvc mvc;

    private final Seeds seeds;

    private final CommonCodeService codes;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7768")
    @Test
    @DisplayName("MUX-01: /projects lists the projects and answers a refused new project with 400, naming the wrong field on the same page")
    void mux01_projectsSearchAndModal() throws Exception {
        Seeded project = seeds.project();
        Browser browser = Browser.signedIn(mvc);

        assertThat(browser.page("/projects").entry("/projects", "/id", project.project()).path("code").asString())
                .isEqualTo(project.code());

        MultiValueMap<String, String> invalid = Form.of("id", "bad id", "code", "lowercase", "title", "Keep Title");
        Page refused = Page.of(browser.perform(browser.form("/projects", invalid, browser.csrfOf("/projects")))
                .andExpect(status().isBadRequest()));
        assertThat(refused.component()).isEqualTo("projects");
        assertThat(refused.refusal()).isNotBlank();
        assertThat(refused.fieldErrors()).containsKey("id");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7769")
    @Test
    @DisplayName("MUX-02: /codes gives the active and the inactive codes and answers a refused new code with 400, naming the wrong field on the same page")
    void mux02_codesSearchAndModals() throws Exception {
        String name = "MUX_OFF_" + seeds.project().code();
        codes.set(CommonCodeService.CodeCommand.of("ISSUE_CATEGORY", name, "비활성시험", "Inactive Test",
                null, null, 99, "INACTIVE"), TestOwners.OWNER);
        Browser browser = Browser.signedIn(mvc);

        assertThat(browser.page("/codes").entry("/codes", "/code", name).path("state").asString()).isEqualTo("INACTIVE");

        MultiValueMap<String, String> invalid = Form.of("group", "ISSUE_CATEGORY", "code", "bad code", "nameKo", "이름");
        Page refused = Page.of(browser.perform(browser.form("/codes", invalid, browser.csrfOf("/codes")))
                .andExpect(status().isBadRequest()));
        assertThat(refused.component()).isEqualTo("codes");
        assertThat(refused.fieldErrors()).containsKey("code");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7770")
    @Test
    @DisplayName("MUX-03: /grants shows the chosen session with its grants and answers a grant on an unknown project with 404 on the same page")
    void mux03_grantsSearchAndModals() throws Exception {
        Seeded project = seeds.project();
        String session = "agent:mux-" + SEQUENCE.incrementAndGet();
        Browser browser = Browser.signedIn(mvc);

        browser.perform(browser.form("/grants/author", Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "author", session, "project",
                project.project(), "scopes", "issue_create", "scopes", "task_create"), browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection());

        Page grants = Page.of(browser.perform(browser.get("/grants").param("q", session).param("session", session))
                .andExpect(status().isOk()));
        assertThat(grants.texts("/rows", "/author")).containsExactly(session);
        assertThat(grants.text("/sessionDetail/session/author")).isEqualTo(session);
        assertThat(grants.texts("/sessionDetail/card/projects", "/project")).containsExactly(project.project());

        String badSession = "agent:mux-err-" + SEQUENCE.incrementAndGet();
        Page refused = Page.of(browser.perform(browser.form("/grants/author",
                Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "author", badSession, "project", "no-such-proj-mux", "scopes", "issue_create"),
                browser.csrfOf("/grants")))
                .andExpect(status().isNotFound()));
        assertThat(refused.component()).isEqualTo("grants");
        assertThat(refused.refusal()).isNotBlank();
    }
}
