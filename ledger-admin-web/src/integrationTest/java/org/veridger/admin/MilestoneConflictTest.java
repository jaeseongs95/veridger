// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.MultiValueMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.MilestoneService;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.OwnerAuditRepository;
import org.veridger.domain.rule.MilestoneStatus;

/**
 * The milestone pages send the version of the milestone that they show, on every way that changes one. A page that was opened before
 * somebody else changed the milestone does not overwrite that change.
 */
@VeridgerKind("INT")
@AdminTest
class MilestoneConflictTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private Seeds seeds;
    @Autowired
    private MilestoneService milestones;
    @Autowired
    private MilestoneRepository rows;
    @Autowired
    private OwnerAuditRepository audits;

    /** A milestone that a page showed with version 0 and that another window has changed since. */
    private String changedMeanwhile(Seeded project) {
        milestones.add(project.project(), "Spring", null);
        String id = seeds.milestoneId(project, "Spring");
        milestones.update(project.project(), seeds.readMilestone(project, id), "Summer", "from another window");
        return id;
    }

    /** A form of the list or of the page of the milestone. */
    private static MultiValueMap<String, String> form(Seeded project, String id, String version, String... fields) {
        MultiValueMap<String, String> form = Form.of(fields);
        form.add("project", project.project());
        form.add("milestoneId", id);
        form.add("version", version);
        form.add("tab", "ACTIVE");
        form.add("kind", "issue");
        return form;
    }

    private static String page(Seeded project) {
        return "/milestones?project=" + project.project();
    }

    private MilestoneRepository.Stored stored(Seeded project, String id) {
        return rows.findById(project.project(), id).orElseThrow();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10107")
    @ParameterizedTest
    @ValueSource(strings = {"/milestones/edit", "/milestones/workspace/edit"})
    @DisplayName("an edit of a milestone that another window changed is refused; the form keeps what was typed and the version it was opened with, says so and offers the latest version")
    void anEditFromAnOldPageIsRefused(String action) throws Exception {
        Seeded project = seeds.project();
        String id = changedMeanwhile(project);
        var before = stored(project, id);
        int audited = audits.findBySubjectOrderById(project.project()).size();
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf(page(project));
        MultiValueMap<String, String> form = form(project, id, "0", "name", "Autumn", "description", "typed in the old window");

        String refused = browser.perform(browser.form(action, form, csrf)).andExpect(status().isConflict())
                .andReturn().getResponse().getContentAsString();
        String dialog = refused.substring(refused.indexOf("<dialog id=\"modal-milestone-edit\""));
        dialog = dialog.substring(0, dialog.indexOf("</dialog>"));
        assertThat(dialog).contains("name=\"version\" value=\"0\"", "value=\"Autumn\"", "typed in the old window", "data-milestone-conflict",
                "Somebody else changed this milestone after you opened it.", ">Load latest</a>");

        form.remove("version");
        browser.perform(browser.form(action, form, csrf)).andExpect(status().isBadRequest());
        assertThat(stored(project, id)).isEqualTo(before);
        assertThat(audits.findBySubjectOrderById(project.project())).hasSize(audited);

        form.set("version", "1");
        browser.perform(browser.form(action, form, csrf)).andExpect(status().is3xxRedirection());
        assertThat(stored(project, id).name()).isEqualTo("Autumn");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10108")
    @ParameterizedTest
    @ValueSource(strings = {"/milestones/status", "/milestones/workspace/status"})
    @DisplayName("a change of the status of a milestone that another window changed is refused; the page shows the milestone as it is now and says so")
    void aStatusFromAnOldPageIsRefused(String action) throws Exception {
        Seeded project = seeds.project();
        String id = changedMeanwhile(project);

        refusedThenSaved(project, id, action, form(project, id, "0", "status", "CLOSED", "force", "true"), "version");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10109")
    @Test
    @DisplayName("a change of the status of a selection in which another window changed one milestone is refused as a whole; the page shows the milestones as they are now and says so")
    void aSelectionFromAnOldPageIsRefused() throws Exception {
        Seeded project = seeds.project();
        String changed = changedMeanwhile(project);
        milestones.add(project.project(), "Winter", null);
        String untouched = seeds.milestoneId(project, "Winter");
        MultiValueMap<String, String> form = Form.of("project", project.project(), "tab", "ACTIVE", "status", "CLOSED", "force", "true",
                "milestoneIds", untouched, "versions", "0", "milestoneIds", changed, "versions", "0");

        refusedThenSaved(project, changed, "/milestones/status/bulk", form, "versions");
        assertThat(stored(project, untouched).status()).isEqualTo(MilestoneStatus.CLOSED);
    }

    /** Sends the form of the old page, then the same without a version, then with the version that is there. */
    private void refusedThenSaved(Seeded project, String id, String action, MultiValueMap<String, String> form,
            String field) throws Exception {
        var before = rows.list(List.of(project.project()), true);
        int audited = audits.findBySubjectOrderById(project.project()).size();
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf(page(project));

        String refused = browser.perform(browser.form(action, form, csrf)).andExpect(status().isConflict())
                .andReturn().getResponse().getContentAsString();
        assertThat(refused).contains("data-milestone-conflict", "Somebody else changed a milestone after you opened this page.",
                "Summer", "name=\"version\" value=\"1\"");

        List<String> versions = Objects.requireNonNull(form.remove(field));
        browser.perform(browser.form(action, form, csrf)).andExpect(status().isBadRequest());
        assertThat(rows.list(List.of(project.project()), true)).isEqualTo(before);
        assertThat(audits.findBySubjectOrderById(project.project())).hasSize(audited);

        versions.set(versions.size() - 1, "1");
        form.put(field, versions);
        browser.perform(browser.form(action, form, csrf)).andExpect(status().is3xxRedirection());
        assertThat(stored(project, id).status()).isEqualTo(MilestoneStatus.CLOSED);
    }
}
