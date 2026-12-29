// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.test.web.servlet.ResultActions;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.AdminSessionService;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.CommonCodeService.CodeCommand;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.application.admin.ProjectService;
import org.veridger.application.admin.ProjectService.DefaultCommand;
import org.veridger.application.admin.ProjectService.RenameCommand;
import org.veridger.application.admin.SessionAliasService;
import org.veridger.application.admin.Shown;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.application.oauth.OAuthAdminService.UpdateManualClientCommand;
import org.veridger.application.oauth.OAuthSettingService;
import org.veridger.application.oauth.OAuthSettingService.UpdateSettingCommand;
import org.veridger.application.oauth.OAuthSettingService.YamlCeiling;
import org.veridger.application.oauth.OAuthTokenPolicyService;
import org.veridger.application.workrule.WorkRuleSetService;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.DefaultProjectRepository;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.ProjectId;
import org.veridger.testing.TestOwners;
import org.veridger.testplatform.database.TestSql;

/**
 * What a page showed travels with its form to the save: a value that changed after the page was read refuses the form, and the page of
 * the refusal still carries what the first page showed.
 */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class ChangedSinceReadWebTest {

    private static final YamlCeiling CEILING = new YamlCeiling(true, true, 100, OAuthSettingService.DEFAULT_PRUNE_RETENTION);

    private final MockMvc mvc;
    private final Seeds seeds;
    private final AdminSessionService sessions;
    private final ProjectService projects;
    private final DefaultProjectRepository defaultProject;
    private final TestSql jdbc;
    private final ProjectRepository storedProjects;
    private final OAuthSettingService settings;
    private final OAuthTokenPolicyService tokens;
    private final OAuthAdminService oauth;
    private final WorkRuleSetService sets;
    private final SessionAliasService aliases;
    private final GrantService grants;
    private final CommonCodeService codes;
    private final CommonCodeRepository storedCodes;

    /** A form that is on its page with what it showed. */
    private enum PageForm {
        SESSION_POLICY, DEFAULT_PROJECT, OAUTH_SETTINGS, TOKEN_POLICY, TOKEN_POLICY_RESET, RULE_SET_NAME, RULE_SET_ORDER
    }

    /** Where the form is, what it sends, and the change of another request. */
    private record Sent(String page, String action, MultiValueMap<String, String> fields, Runnable changeElsewhere) {
    }

    @AfterEach
    void restoreTheSettingsOfTheServer() {
        jdbc.inTransaction(() -> defaultProject.setDefaultProjectId(null));
        sessions.updatePolicy(AdminSessionService.DEFAULT_TTL_MINUTES, "minutes", sessions.currentPolicy().shown(),
                TestOwners.OWNER);
        changeSettings(null);
        tokens.resetPolicy(tokens.currentStoredPolicy().shown(), TestOwners.OWNER);
    }

    private void changeSettings(@Nullable Integer dcrMaxClients) {
        settings.update(new UpdateSettingCommand(OAuthOperationalState.ON, null, dcrMaxClients, null, List.of()),
                OAuthSettingService.shown(settings.readStored()), CEILING, TestOwners.OWNER, () -> { });
    }

    private void changeTokenPolicy(String access) {
        tokens.updatePolicy(access, "20d", tokens.currentStoredPolicy().shown(), TestOwners.OWNER);
    }

    private Sent open(PageForm form) {
        Seeded project = seeds.project();
        String code = "WS" + project.code();
        return switch (form) {
            case SESSION_POLICY -> new Sent("/sessions", "/sessions/policy", Form.of("ttlValue", "5", "ttlUnit", "hours"),
                    () -> sessions.updatePolicy(200, "minutes", sessions.currentPolicy().shown(), TestOwners.OWNER));
            case DEFAULT_PROJECT -> {
                String other = seeds.project().project();
                yield new Sent("/projects", "/projects/default",
                        Form.of("id", project.project(), "primary", "true", "version", versionOf(project.project())),
                        () -> projects.setDefault(new DefaultCommand(other, true, Long.valueOf(versionOf(other)),
                                Shown.of((Object) null)), TestOwners.OWNER));
            }
            case OAUTH_SETTINGS -> new Sent("/oauth?tab=settings", "/oauth/settings", Form.of("opState", "PAUSED", "returnTo", "/oauth?tab=settings"),
                    () -> changeSettings(33));
            case TOKEN_POLICY -> new Sent("/oauth", "/oauth/token-policy",
                    Form.of("accessTokenTtl", "2h", "refreshTokenTtl", "30d"), () -> changeTokenPolicy("3h"));
            case TOKEN_POLICY_RESET -> {
                changeTokenPolicy("4h");
                yield new Sent("/oauth", "/oauth/token-policy/reset", Form.of(), () -> changeTokenPolicy("5h"));
            }
            case RULE_SET_NAME -> {
                sets.addSharedSet(code, "Before", TestOwners.OWNER);
                yield new Sent("/rule-sets/" + code, "/rule-sets/" + code + "/rename", Form.of("name", "Mine"),
                        () -> sets.renameSharedSet(code, "Theirs", TestOwners.OWNER));
            }
            case RULE_SET_ORDER -> {
                String second = code + "B";
                sets.addSharedSet(code, "First", TestOwners.OWNER);
                sets.addSharedSet(second, "Second", TestOwners.OWNER);
                sets.linkSharedSet(project.project(), code, 10, TestOwners.OWNER);
                sets.linkSharedSet(project.project(), second, 20, TestOwners.OWNER);
                String page = "/projects/" + project.project() + "/rules";
                yield new Sent(page, page + "/sets/reorder", Form.of("orderedCodes", second + "," + code), () -> {
                    sets.unlinkSharedSet(project.project(), code, TestOwners.OWNER);
                    sets.linkSharedSet(project.project(), code, 30, TestOwners.OWNER);
                });
            }
        };
    }

    private String versionOf(String project) {
        return Long.toString(storedProjects.findById(ProjectId.of(project)).orElseThrow().version());
    }

    /** Sends the form; the owner has just signed in again, which the OAuth settings ask for once for every save. */
    private static ResultActions send(Browser owner, String action, MultiValueMap<String, String> fields, String csrf,
            MediaType accept) throws Exception {
        owner.perform(owner.form("/reauth/token", Form.of("token", AdminTestSettings.TOKEN, "returnTo", "/oauth"), csrf))
                .andExpect(status().is3xxRedirection());
        return owner.perform(owner.form(action, fields, csrf).accept(accept));
    }

    private static MultiValueMap<String, String> with(MultiValueMap<String, String> fields, String name, String value) {
        MultiValueMap<String, String> all = new LinkedMultiValueMap<>(fields);
        all.add(name, value);
        return all;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10132")
    @ParameterizedTest
    @EnumSource(PageForm.class)
    @DisplayName("A form whose values another request changed after the page was read is refused as a conflict that asks to open the page again; the page of the refusal keeps what the form showed, so sending it again is refused too; without it the form is incomplete; from the page read anew it is saved")
    void aFormIsRefusedWhenItsValuesChangedMeanwhile(PageForm form) throws Exception {
        Sent sent = open(form);
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/projects");
        String shown = owner.shown(sent.page(), sent.action());
        sent.changeElsewhere().run();

        String refused = send(owner, sent.action(), with(sent.fields(), "shown", shown), csrf, MediaType.TEXT_HTML)
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();
        assertThat(refused).contains("The content changed after you opened this page, so nothing was saved.", ">Load latest</a>");
        assertThat(Browser.shownIn(refused, sent.action())).as("the page of the refusal keeps the first reading").isEqualTo(shown);
        send(owner, sent.action(), with(sent.fields(), "shown", shown), csrf, MediaType.APPLICATION_JSON)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CHANGED_SINCE_READ"));
        send(owner, sent.action(), sent.fields(), csrf, MediaType.APPLICATION_JSON)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].path").value("shown"));

        String now = owner.shown(sent.page(), sent.action());
        assertThat(now).isNotEqualTo(shown);
        send(owner, sent.action(), with(sent.fields(), "shown", now), csrf, MediaType.TEXT_HTML)
                .andExpect(status().is3xxRedirection());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10133")
    @Test
    @DisplayName("The name of a session is changed only from the name that the page showed: the edit of a name that another request gave meanwhile is refused, its dialog opens again with the first reading, and the name of the other request stays")
    void aSessionNameIsChangedFromTheOneShown() throws Exception {
        Seeded project = seeds.project();
        String author = "claude:seen-" + UUID.randomUUID();
        grants.grant(new GrantCommand(author, project.project(), List.of("issue_create"), null, null), TestOwners.OWNER);
        Browser owner = Browser.signedIn(mvc);
        String page = "/grants?q=" + author + "&session=" + author;
        String shown = attribute(html(owner, page), "data-shown-alias");
        aliases.rename(author, "Theirs", shown, TestOwners.OWNER);

        String refused = owner.perform(owner.form("/grants/alias", Form.of("author", author, "alias", "Mine", "shownAlias", shown),
                owner.csrfOf("/grants"))).andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();

        assertThat(inputTag(refused, "session-alias-shown")).contains("value=\"" + shown + "\"");
        assertThat(aliases.sessionsFor(List.of(author)).getLast().alias()).isEqualTo("Theirs");
        String now = attribute(html(owner, page), "data-shown-alias");
        owner.perform(owner.form("/grants/alias", Form.of("author", author, "alias", "Mine", "shownAlias", now),
                owner.csrfOf("/grants"))).andExpect(status().is3xxRedirection());
        assertThat(aliases.sessionsFor(List.of(author)).getLast().alias()).isEqualTo("Mine");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10134")
    @Test
    @DisplayName("The dialog that adds a project to a session is refused on the project when the session has live permissions there, says to use the edit of that project, and leaves the permissions as they are; it is also refused when the session got a name after the page was read")
    void aProjectIsAddedOnlyToASessionWithoutPermissionsThere() throws Exception {
        Seeded project = seeds.project();
        String author = "claude:first-" + UUID.randomUUID();
        grants.grant(new GrantCommand(author, project.project(), List.of("issue_create"), "2099-01-01T00:00:00Z", "kept"),
                TestOwners.OWNER);
        Browser owner = Browser.signedIn(mvc);
        String shown = attribute(html(owner, "/grants?q=" + author + "&session=" + author), "data-shown-alias");

        String refused = owner.perform(owner.form("/grants/author", Form.of("author", author, "alias", "Mine", "shownAlias", shown,
                "project", project.project(), "scopes", "task_create"), owner.csrfOf("/grants")))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertThat(refused).contains("id=\"enrolled-project-error\"", "change them with Edit of that project");
        assertThat(grants.live(author)).singleElement().satisfies(grant -> {
            assertThat(grant.scope().token()).isEqualTo("issue_create");
            assertThat(grant.note()).isEqualTo("kept");
        });

        aliases.rename(author, "Theirs", shown, TestOwners.OWNER);
        String late = owner.perform(owner.form("/grants/author", Form.of("author", author, "alias", "Mine", "shownAlias", shown,
                "project", seeds.project().project(), "scopes", "task_create"), owner.csrfOf("/grants")))
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();
        assertThat(inputTag(late, "enrolled-shown-alias")).contains("value=\"" + shown + "\"");
        assertThat(grants.live(author)).hasSize(1);
        assertThat(aliases.sessionsFor(List.of(author)).getLast().alias()).isEqualTo("Theirs");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10135")
    @Test
    @DisplayName("An OAuth client is edited only from the name and the addresses that the page showed: after another edit the form is refused, its dialog opens again with the first reading, and the other edit stays")
    void aClientIsEditedFromTheValuesShown() throws Exception {
        List<String> redirects = List.of("https://studio.example.test/cb");
        String id = oauth.registerManualClient(new ManualClientCommand("Seen " + UUID.randomUUID(), redirects,
                OAuthClientAuthMethod.NONE), TestOwners.OWNER).client().clientId();
        Browser owner = Browser.signedIn(mvc);
        String shown = shownOfClient(owner, id);
        oauth.updateManualClient(new UpdateManualClientCommand(id, "Theirs", redirects), shown, TestOwners.OWNER);
        String csrf = owner.csrfOf("/oauth");
        MultiValueMap<String, String> edit = Form.of("clientId", id, "clientName", "Mine", "redirectUrisText", redirects.getFirst());

        String refused = owner.perform(owner.form("/oauth/clients/edit", with(edit, "shown", shown), csrf))
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();

        assertThat(Browser.shownIn(refused, "/oauth/clients/edit")).isEqualTo(shown);
        assertThat(oauth.findClient(id).orElseThrow().clientName()).isEqualTo("Theirs");
        owner.perform(owner.form("/oauth/clients/edit", with(edit, "shown", shownOfClient(owner, id)), csrf))
                .andExpect(status().is3xxRedirection());
        assertThat(oauth.findClient(id).orElseThrow().clientName()).isEqualTo("Mine");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10136")
    @Test
    @DisplayName("A common code is changed and retired only from the version that the page showed: after another change both forms are refused with VERSION_CONFLICT, the editor opens again as an edit with the first version, and the other change stays; the form that adds a code is refused when the code exists")
    void aCodeIsChangedFromTheVersionShown() throws Exception {
        String name = "WEB_" + seeds.project().code();
        codes.set(new CodeCommand("ISSUE_CATEGORY", name, "처음", "First", null, null, 60, "ACTIVE"), TestOwners.OWNER);
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/codes");
        String version = versionOnThePage(owner, name);
        codes.set(new CodeCommand("ISSUE_CATEGORY", name, "그쪽", "Theirs", null, null, 60, "ACTIVE"), TestOwners.OWNER);
        MultiValueMap<String, String> edit = Form.of("group", "ISSUE_CATEGORY", "code", name, "nameKo", "내 것", "nameEn", "Mine",
                "sortOrder", "60");

        for (String state : List.of("ACTIVE", "INACTIVE")) {
            String refused = owner.perform(owner.form("/codes", with(with(edit, "state", state), "version", version), csrf))
                    .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();
            assertThat(inputTag(refused, "code-version")).contains("value=\"" + version + "\"");
            assertThat(refused).as("the dialog is an edit again").contains("data-code-action=\"edit\" data-original-attrs");
        }
        String retirement = owner.perform(owner.form("/codes/state", with(with(edit, "state", "INACTIVE"), "version", version), csrf))
                .andExpect(status().isConflict()).andReturn().getResponse().getContentAsString();
        assertThat(inputTag(retirement, "code-state-version")).contains("value=\"" + version + "\"");
        owner.perform(owner.form("/codes", with(with(edit, "state", "ACTIVE"), "version", version), csrf)
                .accept(MediaType.APPLICATION_JSON)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        owner.perform(owner.form("/codes", with(edit, "state", "ACTIVE"), csrf).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DUPLICATE_KEY"));

        assertThat(storedCodes.find(CodeGroup.ISSUE_CATEGORY, CodeValue.of(name)).orElseThrow().nameEn()).isEqualTo("Theirs");
        owner.perform(owner.form("/codes", with(with(edit, "state", "INACTIVE"), "version", versionOnThePage(owner, name)), csrf))
                .andExpect(status().is3xxRedirection());
        assertThat(storedCodes.find(CodeGroup.ISSUE_CATEGORY, CodeValue.of(name)).orElseThrow().nameEn()).isEqualTo("Mine");
    }

    /** The values that the form {@code action} in the row of the project sends, without the token of the session. */
    private static Map<String, String> rowForm(String html, String action, String project) {
        String within = "(?:(?!</form>).)*?";
        Matcher form = Pattern.compile("<form[^>]* action=\"" + action + "\"" + within + "name=\"id\" value=\"" + project + "\""
                + within + "</form>", Pattern.DOTALL).matcher(html);
        assertThat(form.find()).as("the form " + action + " of " + project).isTrue();
        Map<String, String> values = new LinkedHashMap<>();
        Pattern.compile("name=\"([^\"]*)\" value=\"([^\"]*)\"").matcher(form.group()).results()
                .filter(input -> !"_csrf".equals(input.group(1))).forEach(input -> values.put(input.group(1), input.group(2)));
        return values;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10264")
    @ParameterizedTest
    @ValueSource(strings = {"/projects/verification", "/projects/active", "/projects/default"})
    @DisplayName("A switch in the row of a project is refused once the project was changed after the page was read; the page of the "
            + "refusal keeps the version it sent, so sending it again is refused too; without the version the form is incomplete; "
            + "from the page read anew it is saved and raises the version")
    void aSwitchOfARowIsRefusedOnceTheProjectChanged(String action) throws Exception {
        String project = seeds.project().project();
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/projects");
        Map<String, String> sent = rowForm(html(owner, "/projects"), action, project);
        projects.rename(new RenameCommand(project, "Theirs", Long.valueOf(versionOf(project))), TestOwners.OWNER);
        String changed = versionOf(project);

        String refused = owner.perform(owner.form(action, form(sent), csrf)).andExpect(status().isConflict()).andReturn()
                .getResponse().getContentAsString();
        assertThat(refused).contains("The content changed after you opened this page, so nothing was saved.", ">Load latest</a>");
        assertThat(rowForm(refused, action, project)).as("the page of the refusal keeps the first reading").isEqualTo(sent);
        owner.perform(owner.form(action, form(sent), csrf).accept(MediaType.APPLICATION_JSON)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONCURRENT_MODIFICATION"));
        Map<String, String> incomplete = new LinkedHashMap<>(sent);
        incomplete.remove("version");
        owner.perform(owner.form(action, form(incomplete), csrf)).andExpect(status().isBadRequest());
        assertThat(versionOf(project)).as("nothing was saved").isEqualTo(changed);

        owner.perform(owner.form(action, form(rowForm(html(owner, "/projects"), action, project)), csrf))
                .andExpect(status().is3xxRedirection());
        assertThat(versionOf(project)).isEqualTo(Long.toString(Long.parseLong(changed) + 1));
    }

    private static MultiValueMap<String, String> form(Map<String, String> values) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        values.forEach(form::add);
        return form;
    }

    private static String html(Browser owner, String page) throws Exception {
        return owner.perform(owner.get(page)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private static String shownOfClient(Browser owner, String id) throws Exception {
        String page = html(owner, "/oauth?limit=100");
        return attribute(page.substring(page.indexOf("data-edit-client-id=\"" + id + "\"")), "data-shown");
    }

    private static String versionOnThePage(Browser owner, String code) throws Exception {
        Matcher edit = Pattern.compile("data-version=\"(\\d+)\"[^>]* data-code=\"" + code + "\"").matcher(html(owner, "/codes"));
        assertThat(edit.find()).as("the edit button of " + code).isTrue();
        return edit.group(1);
    }

    /** The first value of the attribute in the text. */
    private static String attribute(String html, String name) {
        Matcher value = Pattern.compile(" " + name + "=\"([^\"]*)\"").matcher(html);
        assertThat(value.find()).as(name).isTrue();
        return value.group(1);
    }

    private static String inputTag(String html, String id) {
        Matcher tag = Pattern.compile("<input[^>]* id=\"" + id + "\"[^>]*>").matcher(html);
        assertThat(tag.find()).as(id).isTrue();
        return tag.group();
    }
}
