// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.Page;
import org.veridger.admin.support.Seeds;
import org.veridger.admin.support.Seeds.Seeded;
import org.veridger.application.admin.CommonCodeService;
import org.veridger.application.admin.GrantService;
import org.veridger.database.repository.ProjectRepository;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.ProjectId;
import org.veridger.testing.TestOwners;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.MultiValueMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.domain.value.CodeValue;

/** ADM-005, 019 to 024, 034, 043: the forms of the owner (projects, grants, common codes) and what they refuse. */
@VeridgerKind("INT")
@AdminTest
@RequiredArgsConstructor
class FormsTest {

    private final MockMvc mvc;

    private final Seeds seeds;

    private final ProjectRepository projects;

    private final GrantService grants;

    private final CommonCodeService codes;

    private final CommonCodeRepository storedCodes;

    private org.springframework.test.web.servlet.ResultActions post(Browser browser, String page, String uri,
            MultiValueMap<String, String> fields) throws Exception {
        return browser.perform(browser.form(uri, fields, browser.csrfOf(page)).accept(MediaType.APPLICATION_JSON));
    }

    private record Invalid(String name, MultiValueMap<String, String> fields) {

        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<Invalid> invalidProjects() {
        return Stream.of(
                new Invalid("id with a blank", Form.of("id", "bad id", "code", "ABC", "title", "t")),
                new Invalid("code in lower case", Form.of("id", "okid", "code", "abc", "title", "t")),
                new Invalid("empty title", Form.of("id", "okid", "code", "ABC", "title", "")),
                new Invalid("title of 201 characters", Form.of("id", "okid", "code", "ABC", "title", "x".repeat(201))));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7656")
    @ParameterizedTest
    @MethodSource("invalidProjects")
    @DisplayName("ADM-019: an invalid project form is 400 VALIDATION_FAILED")
    void adm019_invalidProject(Invalid input) throws Exception {
        Browser browser = Browser.signedIn(mvc);

        post(browser, "/projects", "/projects", input.fields()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED")).andExpect(jsonPath("$.errors[0].path").exists());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7657")
    @Test
    @DisplayName("ADM-019/043: a valid project is created (redirect) and stamped user:owner; a duplicate is 409 DUPLICATE_KEY")
    void adm019_validAndDuplicateProject() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        // a project of its own beside the one of the seeds, which makes the name unique
        Seeded seed = seeds.project();
        String id = seed.project() + "-form";
        String code = seed.code() + "_FORM";
        MultiValueMap<String, String> fields = Form.of("id", id, "code", code, "title", "A project");

        browser.perform(browser.form("/projects", fields, browser.csrfOf("/projects"))).andExpect(status().is3xxRedirection());

        assertThat(Objects.requireNonNull(projects.findById(ProjectId.of(id)).orElseThrow().createdBy(),
                "createdBy").value()).isEqualTo("user:owner");
        assertThat(browser.page("/projects").entry("/projects", "/id", id).path("code").asString()).isEqualTo(code);
        post(browser, "/projects", "/projects", fields).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_KEY"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7658")
    @Test
    @DisplayName("ADM-020/021/043: grants are issued per scope, listed, revoked by scope and then completely")
    void adm020_adm021_grantsLifecycle() throws Exception {
        Seeded project = seeds.project();
        String author = "gemini:admin-ui-test-" + project.project();
        Browser browser = Browser.signedIn(mvc);

        browser.perform(browser.form("/grants/author", Form.of("alias", "Test session", "shownAlias", Form.UNNAMED, "author", author, "project", project.project(), "scopes", "issue_create",
                "scopes", "task_create", "expiresAt", "2099-12-31T00:00:00Z", "note", "a note"), browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection());
        assertThat(grants.live(author)).extracting(g -> g.scope().token()).containsExactlyInAnyOrder("issue_create", "task_create");
        assertThat(grants.live(author)).allMatch(g -> "user:owner".equals(g.grantedBy().value()));
        Page shown = browser.page("/grants?q={author}&session={author}", author, author);
        assertThat(shown.text("/sessionDetail/session/author")).isEqualTo(author);
        assertThat(shown.entry("/sessionDetail/card/projects", "/project", project.project()).path("note").asString())
                .isEqualTo("a note");

        browser.perform(browser.form("/grants/revoke", Form.of("author", author, "project", project.project(), "scope",
                "task_create"), browser.csrfOf("/grants"))).andExpect(status().is3xxRedirection());
        assertThat(grants.live(author)).extracting(g -> g.scope().token()).containsExactly("issue_create");

        browser.perform(browser.form("/grants/revoke", Form.of("author", author), browser.csrfOf("/grants")))
                .andExpect(status().is3xxRedirection());
        assertThat(grants.live(author)).isEmpty();
    }

    static Stream<Invalid> invalidGrants() {
        return Stream.of(
                new Invalid("no author", Form.of("author", "", "project", "p", "scopes", "issue_create")),
                new Invalid("bad author", Form.of("author", "no-colon", "project", "p", "scopes", "issue_create")),
                new Invalid("no scope", Form.of("author", "claude:a", "project", "p")),
                new Invalid("unknown scope", Form.of("author", "claude:a", "project", "p", "scopes", "root")),
                new Invalid("retired scope", Form.of("author", "claude:a", "project", "p", "scopes", "issue")),
                new Invalid("bad expiry", Form.of("author", "claude:a", "project", "p", "scopes", "issue_create", "expiresAt",
                        "tomorrow")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7659")
    @ParameterizedTest
    @MethodSource("invalidGrants")
    @DisplayName("ADM-020: an invalid grant form is refused with a coded 4xx and issues nothing")
    void adm020_invalidGrant(Invalid input) throws Exception {
        Seeded project = seeds.project();
        MultiValueMap<String, String> fields = Form.of();
        input.fields().forEach((name, values) -> values.forEach(value -> fields.add(name,
                "p".equals(value) ? project.project() : value)));
        fields.add("alias", "Test session");
        fields.add("shownAlias", Form.UNNAMED);
        Browser browser = Browser.signedIn(mvc);

        post(browser, "/grants", "/grants/author", fields).andExpect(status().is4xxClientError())
                .andExpect(jsonPath("$.code").exists());

        assertThat(grants.liveAll()).noneMatch(g -> "claude:a".equals(g.authorId().value()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7660")
    @Test
    @DisplayName("ADM-021: revoking a scope without a project is 400 VALIDATION_FAILED; revoking without an author is too")
    void adm021_revokeNeedsWhatItNeeds() throws Exception {
        Browser browser = Browser.signedIn(mvc);

        post(browser, "/grants", "/grants/revoke", Form.of("author", "claude:admin-ui-test", "scope", "issue_create"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].path").value("project"));
        post(browser, "/grants", "/grants/revoke", Form.of("author", "")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7661")
    @Test
    @DisplayName("ADM-022: a common code is never deleted: DELETE and the delete form answer 405 COMMON_CODE_DELETE_FORBIDDEN")
    void adm022_noDelete() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/codes");

        browser.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/codes")
                .session(browser.session()).param("_csrf", csrf).accept(MediaType.APPLICATION_JSON)
                .with(r -> {
                    r.setRemoteAddr(browser.address());
                    return r;
                })).andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value("COMMON_CODE_DELETE_FORBIDDEN"));
        post(browser, "/codes", "/codes/delete", Form.of("group", "ISSUE_CATEGORY", "code", "ARC"))
                .andExpect(status().isMethodNotAllowed()).andExpect(jsonPath("$.code").value("COMMON_CODE_DELETE_FORBIDDEN"));
    }

    static Stream<Invalid> invalidCodes() {
        return Stream.of(
                new Invalid("unknown group", Form.of("group", "X", "code", "ABC", "nameKo", "n")),
                new Invalid("bad code", Form.of("group", "ISSUE_CATEGORY", "code", "bad code", "nameKo", "n")),
                new Invalid("empty names", Form.of("group", "ISSUE_CATEGORY", "code", "ABC", "nameKo", "")),
                new Invalid("description of 501 characters", Form.of("group", "ISSUE_CATEGORY", "code", "ABC", "nameKo",
                        "n", "descriptionKo", "x".repeat(501))),
                new Invalid("english description of 501 characters", Form.of("group", "ISSUE_CATEGORY", "code", "ABC",
                        "nameKo", "n", "descriptionEn", "x".repeat(501))));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7662")
    @ParameterizedTest
    @MethodSource("invalidCodes")
    @DisplayName("ADM-023: an invalid code form is 400 VALIDATION_FAILED")
    void adm023_invalidCode(Invalid input) throws Exception {
        Browser browser = Browser.signedIn(mvc);

        post(browser, "/codes", "/codes", input.fields()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7663")
    @Test
    @DisplayName("ADM-PRN-07: the code form is bound to CodeGroup and CodeState: a value that is none of them is 400 VALIDATION_FAILED on its path with the allowed values; a sort order that is no number is NOT_AN_INTEGER")
    void admPrn07_theCodeFormIsBoundToTheClosedSets() throws Exception {
        Browser browser = Browser.signedIn(mvc);

        post(browser, "/codes", "/codes", Form.of("group", "X", "code", "ABC", "nameKo", "n"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].path").value("group"))
                .andExpect(jsonPath("$.errors[0].allowed[0]").value("ISSUE_CATEGORY"));
        post(browser, "/codes", "/codes", Form.of("group", "ISSUE_CATEGORY", "code", "ABC", "nameKo", "n", "state",
                "BOGUS")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].path").value("state"))
                .andExpect(jsonPath("$.errors[0].allowed[0]").value("ACTIVE"));
        post(browser, "/codes", "/codes", Form.of("group", "ISSUE_CATEGORY", "code", "ABC", "nameKo", "n",
                "sortOrder", "many")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].path").value("sort_order"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7664")
    @Test
    @DisplayName("ADM-PRN-08: the errors of Spring MVC keep their codes: 405 is HTTP_405, an unknown path is NOT_FOUND")
    void admPrn08_theCodesOfSpringsErrorsAreKept() throws Exception {
        Browser browser = Browser.signedIn(mvc);

        browser.perform(browser.get("/codes/delete").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isMethodNotAllowed()).andExpect(jsonPath("$.code").value("HTTP_405"));
        browser.perform(browser.get("/no/such/page").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7665")
    @Test
    @DisplayName("ADM-024: a code is created, then set INACTIVE; the row stays listed as inactive; the revision moves")
    void adm024_createAndRetireCode() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        String unique = seeds.project().code();
        String other = "TMPCAT_" + unique;
        String name = "UI_UX_" + unique;
        long before = codes.set(CommonCodeService.CodeCommand.of("ISSUE_CATEGORY", other, "임시", "Temp", null, null,
                null, "ACTIVE"), TestOwners.OWNER).revision();

        browser.perform(browser.form("/codes", Form.of("group", "ISSUE_CATEGORY", "code", name, "nameKo", "화면",
                "nameEn", "UI", "state", "ACTIVE"), browser.csrfOf("/codes"))).andExpect(status().is3xxRedirection());
        browser.perform(browser.form("/codes", Form.of("group", "ISSUE_CATEGORY", "code", name, "nameKo", "화면",
                "nameEn", "UI", "state", "INACTIVE", "version", version(CodeGroup.ISSUE_CATEGORY, name)), browser.csrfOf("/codes"))).andExpect(status().is3xxRedirection());

        List<CommonCode> listed = codes.list(CodeGroup.ISSUE_CATEGORY);
        assertThat(listed).anyMatch(code -> name.equals(code.code().value()) && code.state() == CodeState.INACTIVE);
        assertThat(browser.page("/codes").entry("/codes", "/code", name).path("state").asString()).isEqualTo("INACTIVE");
        assertThat(codes.set(CommonCodeService.CodeCommand.of("ISSUE_CATEGORY", other, "임시", "Temp", null, null,
                null, "ACTIVE"), TestOwners.OWNER).revision()).as("the revision is bumped by the two changes").isGreaterThan(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7666")
    @Test
    @DisplayName("ADM-DIR-01: the direction of a relation kind is set in the code form and shown in the list; empty keeps it; a value that is no direction, or a direction on another group, is 400 VALIDATION_FAILED")
    void admDir01_theDirectionOfARelationKind() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        String name = "dir_form_" + seeds.project().project();

        browser.perform(browser.form("/codes", Form.of("group", "RELATION_KIND", "code", name, "nameKo", "방향",
                "nameEn", "Directed", "direction", "GIVEN"), browser.csrfOf("/codes")))
                .andExpect(status().is3xxRedirection());
        assertThat(codes.list(CodeGroup.RELATION_KIND)).anyMatch(code -> name.equals(code.code().value())
                && code.direction() == CodeDirection.GIVEN);
        browser.perform(browser.form("/codes", Form.of("group", "RELATION_KIND", "code", name, "nameKo", "방향 2",
                "nameEn", "Directed", "direction", "", "version", version(CodeGroup.RELATION_KIND, name)), browser.csrfOf("/codes")))
                .andExpect(status().is3xxRedirection());
        assertThat(codes.list(CodeGroup.RELATION_KIND)).anyMatch(code -> name.equals(code.code().value())
                && code.direction() == CodeDirection.GIVEN && "방향 2".equals(code.nameKo()));
        Page listed = browser.page("/codes");
        assertThat(listed.texts("/codes", "/code")).contains("caused_by");
        assertThat(listed.entry("/codes", "/code", name).path("direction").asString()).isEqualTo("GIVEN");
        assertThat(listed.texts("/codes", "/direction")).contains("CANONICAL");

        post(browser, "/codes", "/codes", Form.of("group", "RELATION_KIND", "code", name, "nameKo", "방향",
                "direction", "SIDEWAYS")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[0].path").value("direction"))
                .andExpect(jsonPath("$.errors[0].allowed[0]").value("GIVEN"));
        post(browser, "/codes", "/codes", Form.of("group", "ISSUE_CATEGORY", "code", "ABC", "nameKo", "n",
                "direction", "GIVEN")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].path").value("direction"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7667")
    @Test
    @DisplayName("ADM-005: a retired code becomes active again only with the explicit confirmation")
    void adm005_reactivationNeedsConfirmation() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        String name = "REACT_" + seeds.project().code();
        MultiValueMap<String, String> retire = Form.of("group", "ISSUE_CATEGORY", "code", name, "nameKo", "r", "state",
                "INACTIVE");
        browser.perform(browser.form("/codes", retire, browser.csrfOf("/codes"))).andExpect(status().is3xxRedirection());

        post(browser, "/codes", "/codes", Form.of("group", "ISSUE_CATEGORY", "code", name, "nameKo", "r", "state",
                "ACTIVE", "version", version(CodeGroup.ISSUE_CATEGORY, name))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].path").value("confirm_reactivation"));
        assertThat(codes.list(CodeGroup.ISSUE_CATEGORY)).anyMatch(code -> name.equals(code.code().value())
                && code.state() == CodeState.INACTIVE);

        browser.perform(browser.form("/codes", Form.of("group", "ISSUE_CATEGORY", "code", name, "nameKo", "r", "state",
                "ACTIVE", "confirmReactivation", "yes", "version", version(CodeGroup.ISSUE_CATEGORY, name)), browser.csrfOf("/codes"))).andExpect(status().is3xxRedirection());
        assertThat(codes.list(CodeGroup.ISSUE_CATEGORY)).anyMatch(code -> name.equals(code.code().value())
                && code.state() == CodeState.ACTIVE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7668")
    @Test
    @DisplayName("ADM-034: a body above the limit is 413 PAYLOAD_TOO_LARGE")
    void adm034_oversizeBody() throws Exception {
        Browser browser = Browser.signedIn(mvc);
        String csrf = browser.csrfOf("/projects");

        browser.perform(browser.form("/projects", Form.of(), csrf).content("id=big&code=BIG&title=" + "x".repeat(100_000))
                .accept(MediaType.APPLICATION_JSON)).andExpect(status().isContentTooLarge())
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7669")
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"/login/webauthn", "/webauthn/register", "/webauthn/authenticate/options"})
    @DisplayName("ADM-080: a JSON body above the limit is 413 PAYLOAD_TOO_LARGE also at the endpoints that Spring Security answers itself (the passkey sign-in and the registration), for a client that is not signed in")
    void adm034_oversizeBodyAtTheSecurityEndpoints(String path) throws Exception {
        Browser anonymous = new Browser(mvc);
        String csrf = anonymous.csrfOf("/login");

        anonymous.perform(anonymous.json(path, csrf, "{\"x\":\"" + "x".repeat(100_000) + "\"}"))
                .andExpect(status().isContentTooLarge()).andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7670")
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"/login", "/login/ott"})
    @DisplayName("ADM-080: a form body above the limit is 413 PAYLOAD_TOO_LARGE also at the sign-in forms, before they read it")
    void adm034_oversizeFormAtTheSignIn(String path) throws Exception {
        Browser anonymous = new Browser(mvc);
        String csrf = anonymous.csrfOf("/login");

        anonymous.perform(anonymous.form(path, Form.of(), csrf).content("token=" + "x".repeat(100_000))
                .accept(MediaType.APPLICATION_JSON)).andExpect(status().isContentTooLarge())
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9524")
    @Test
    @DisplayName("a browser refused by a filter before the dispatcher gets an HTML page with the status and the code and a "
            + "back button, never the raw problem; text/html with q=0 is not a browser and keeps the problem")
    void aBrowserRefusedByAFilterGetsAPage() throws Exception {
        Browser anonymous = new Browser(mvc);
        String csrf = anonymous.csrfOf("/login");

        Page refused = Page.of(anonymous.perform(anonymous.form("/login", Form.of(), csrf)
                        .content("token=" + "x".repeat(100_000)).accept(MediaType.TEXT_HTML))
                .andExpect(status().isContentTooLarge())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store"))));
        assertThat(refused.component()).isEqualTo("error");
        assertThat(refused.text("/code")).isEqualTo("PAYLOAD_TOO_LARGE");
        assertThat(refused.at("/status").asInt()).isEqualTo(413);
        // accept() replaces the text/html that the browser of the test names; header() would add to it
        anonymous.perform(anonymous.form("/login", Form.of(), csrf).content("token=" + "x".repeat(100_000))
                .accept("text/html;q=0", "application/json")).andExpect(status().isContentTooLarge())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
    }

    /** The version that the codes page carries for the code. */
    private String version(CodeGroup group, String code) {
        return Long.toString(storedCodes.findVersioned(group, CodeValue.of(code)).orElseThrow().version());
    }
}
