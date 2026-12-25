// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminServerTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.Browser;

/**
 * The common codes of the administration API: the list, the addition and the change of a code. What every route of the API has in
 * common is in {@link ApiWithTheAdminTokenTest} and {@link EveryRouteTest}.
 */
@VeridgerKind("INT")
@AdminServerTest
class CodesApiTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    /** A code of a name of its own. */
    private static String code() {
        return "api" + Long.toString(System.nanoTime(), 36);
    }

    private ResultActions read(String address) throws Exception {
        return mvc.perform(authorized(HttpMethod.GET, address));
    }

    private ResultActions send(HttpMethod method, String address, String body) throws Exception {
        return mvc.perform(authorized(method, address).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static MockHttpServletRequestBuilder authorized(HttpMethod method, String address) {
        return request(method, address).header(HttpHeaders.AUTHORIZATION, "Bearer " + AdminTestSettings.TOKEN)
                .accept(MediaType.APPLICATION_JSON);
    }

    /** The version in the answer to a request that added or changed a code. */
    private static long version(ResultActions answer) throws Exception {
        return ((Number) JsonPath.read(answer.andReturn().getResponse().getContentAsString(), "$.version")).longValue();
    }

    private List<@Nullable String> audit(String subject) {
        return jdbc.sql("SELECT actor || ' ' || operation FROM owner_audit WHERE subject = :subject ORDER BY id")
                .param("subject", subject).query(String.class).list();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10231")
    @Test
    @DisplayName("a code is added with 201 and the values that were left out filled in, the list of its group shows it with its version, and a change that names this version replaces its values; both are in the audit trail as token:owner")
    void aCodeIsAddedListedAndChanged() throws Exception {
        String code = code();
        long added = version(send(HttpMethod.POST, "/api/codes", """
                {"group": "PROJECT_KIND", "code": "%s", "nameKo": "종류", "descriptionKo": "설명",
                 "attributes": {"atrb01": "Y", "atrb02": "note"}}""".formatted(code)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.nameEn").value("종류")).andExpect(jsonPath("$.sortOrder").value(100))
                .andExpect(jsonPath("$.state").value("ACTIVE")));

        read("/api/codes?group=PROJECT_KIND").andExpect(status().isOk())
                .andExpect(jsonPath("$.codes[*].group", everyItem(is("PROJECT_KIND"))))
                .andExpect(jsonPath("$.codes[?(@.code == '" + code + "')].version").value((int) added))
                .andExpect(jsonPath("$.codes[?(@.code == '" + code + "')].attributes.atrb02").value("note"));

        send(HttpMethod.PUT, "/api/codes/PROJECT_KIND/" + code, """
                {"version": %d, "nameKo": "새 종류", "nameEn": "New kind", "sortOrder": 7, "attributes": {"atrb02": ""}}"""
                .formatted(added)).andExpect(status().isOk())
                .andExpect(jsonPath("$.nameEn").value("New kind")).andExpect(jsonPath("$.sortOrder").value(7))
                .andExpect(jsonPath("$.descriptionKo").isEmpty())
                .andExpect(jsonPath("$.attributes.atrb01").value("Y"))
                .andExpect(jsonPath("$.attributes.atrb02").doesNotExist());
        assertThat(audit("PROJECT_KIND/" + code)).containsExactly("token:owner CODE_SET", "token:owner CODE_SET");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10232")
    @Test
    @DisplayName("the version in the answer to a change is the one that the next change names; a change with an older version is 409 VERSION_CONFLICT, one without a version is 400 on version, and an addition of a code that exists is 409 DUPLICATE_KEY: none of them changes the code")
    void aChangeNeverOverwritesAnotherOne() throws Exception {
        String code = code();
        String address = "/api/codes/ISSUE_CATEGORY/" + code;
        long first = version(send(HttpMethod.POST, "/api/codes",
                "{\"group\": \"ISSUE_CATEGORY\", \"code\": \"%s\", \"nameKo\": \"하나\"}".formatted(code)));
        long second = version(send(HttpMethod.PUT, address, "{\"version\": %d, \"nameKo\": \"둘\"}".formatted(first))
                .andExpect(status().isOk()));
        send(HttpMethod.PUT, address, "{\"version\": %d, \"nameKo\": \"셋\"}".formatted(second)).andExpect(status().isOk());

        send(HttpMethod.PUT, address, "{\"version\": %d, \"nameKo\": \"옛것\"}".formatted(second))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        send(HttpMethod.PUT, address, "{\"nameKo\": \"판 없음\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].path").value("version"));
        send(HttpMethod.POST, "/api/codes",
                "{\"group\": \"ISSUE_CATEGORY\", \"code\": \"%s\", \"nameKo\": \"다시\"}".formatted(code))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DUPLICATE_KEY"));

        assertThat(jdbc.sql("SELECT name_ko FROM common_code WHERE code_group = 'ISSUE_CATEGORY' AND code = :code")
                .param("code", code).query(String.class).single()).isEqualTo("셋");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10233")
    @Test
    @DisplayName("what the form of the console asks to confirm, the API asks too: a retired code becomes active only with confirmReactivation, and a declared attribute column changes only with confirmImpact")
    void theConfirmationsAreAsked() throws Exception {
        String code = code();
        String address = "/api/codes/PROJECT_KIND/" + code;
        long retired = version(send(HttpMethod.POST, "/api/codes", """
                {"group": "PROJECT_KIND", "code": "%s", "nameKo": "종류", "state": "INACTIVE"}""".formatted(code))
                .andExpect(status().isCreated()));

        send(HttpMethod.PUT, address, """
                {"version": %d, "nameKo": "종류", "state": "ACTIVE", "confirmImpact": true}""".formatted(retired))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].path").value("confirmReactivation"));
        long active = version(send(HttpMethod.PUT, address, """
                {"version": %d, "nameKo": "종류", "state": "ACTIVE", "confirmReactivation": true}""".formatted(retired))
                .andExpect(status().isOk()));

        send(HttpMethod.PUT, address, """
                {"version": %d, "nameKo": "종류", "attributes": {"atrb01": "Y"}, "confirmReactivation": true}"""
                .formatted(active))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].path").value("confirmImpact"));
        send(HttpMethod.PUT, address, """
                {"version": %d, "nameKo": "종류", "attributes": {"atrb01": "Y"}, "confirmImpact": true}""".formatted(active))
                .andExpect(status().isOk()).andExpect(jsonPath("$.attributes.atrb01").value("Y"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10234")
    @Test
    @DisplayName("without a group the list has the codes of every group; a group that does not exist is 400 on group")
    void theListOfEveryGroup() throws Exception {
        String all = read("/api/codes").andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat(JsonPath.<List<String>>read(all, "$.codes[*].group")).hasSize(
                jdbc.sql("SELECT COUNT(*) FROM common_code").query(Integer.class).single());
        read("/api/codes?group=NO_SUCH_GROUP").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].path").value("group"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10235")
    @Test
    @DisplayName("the session of the signed-in owner writes through the API with the form token of its page")
    void theSessionWritesWithItsFormToken() throws Exception {
        String code = code();
        Browser owner = Browser.signedIn(mvc);

        owner.perform(owner.json("/api/codes", owner.csrfOf("/codes"),
                "{\"group\": \"ISSUE_CATEGORY\", \"code\": \"%s\", \"nameKo\": \"화면\"}".formatted(code)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.code").value(code));
    }
}
