// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminServerTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.testplatform.database.TestSql;

/**
 * The projects of the administration API: the addition of a project and the change of its attributes. What every route of the API
 * has in common is in {@link ApiWithTheAdminTokenTest} and {@link EveryRouteTest}.
 */
@VeridgerKind("INT")
@AdminServerTest
@RequiredArgsConstructor
class ProjectsApiTest {

    private final MockMvc mvc;

    private final TestSql jdbc;

    private ResultActions send(HttpMethod method, String address, String body) throws Exception {
        return mvc.perform(authorized(method, address).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static MockHttpServletRequestBuilder authorized(HttpMethod method, String address) {
        return request(method, address).header(HttpHeaders.AUTHORIZATION, "Bearer " + AdminTestSettings.TOKEN)
                .accept(MediaType.APPLICATION_JSON);
    }

    /** Adds a project of a name of its own with two kinds and test cases on, and gives its id. */
    private String project() throws Exception {
        String id = "api" + Long.toString(System.nanoTime(), 36);
        send(HttpMethod.POST, "/api/projects", """
                {"id": "%s", "code": "%s", "title": "A project of the API", "displayName": "Shown name",
                 "attributes": [{"name": "kind", "values": ["software", "data"], "main": "data"},
                                {"name": "test_cases", "values": ["Y"]}]}"""
                .formatted(id, id.toUpperCase(Locale.ROOT))).andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(id)).andExpect(jsonPath("$.displayName").value("Shown name"))
                .andExpect(jsonPath("$.active").value(true));
        return id;
    }

    private String attributes(String project) throws Exception {
        return mvc.perform(authorized(HttpMethod.GET, "/api/projects/" + project + "/attributes"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private static long version(String attributes) {
        return ((Number) JsonPath.read(attributes, "$.version")).longValue();
    }

    private static List<List<String>> values(String attributes, String name) {
        return JsonPath.read(attributes, "$.attributes[?(@.name == '" + name + "')].values");
    }

    private List<@Nullable String> audit(String project) {
        return jdbc.sql("SELECT actor || ' ' || operation FROM owner_audit WHERE subject = :subject ORDER BY id")
                .param("subject", project).query(String.class).list();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10236")
    @Test
    @DisplayName("a project is added with 201 and its attributes, and the attributes are read with the main kind, the defaults marked and the version of the project; the audit trail names token:owner")
    void aProjectIsAddedWithItsAttributes() throws Exception {
        String id = project();

        String read = attributes(id);

        assertThat(values(read, "kind")).singleElement(InstanceOfAssertFactories.list(String.class))
                .containsExactlyInAnyOrder("software", "data");
        assertThat(JsonPath.<List<String>>read(read, "$.attributes[?(@.name == 'kind')].main")).containsExactly("data");
        assertThat(JsonPath.<List<Boolean>>read(read, "$.attributes[?(@.name == 'test_cases')].byDefault"))
                .containsExactly(false);
        assertThat(JsonPath.<List<Boolean>>read(read, "$.attributes[?(@.name == 'test_gate')].byDefault"))
                .containsExactly(true);
        assertThat(audit(id)).containsExactly("token:owner PROJECT_ADDED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10237")
    @Test
    @DisplayName("a change replaces the attributes that it names, clears one with an empty list and keeps the others; its answer has the version that the next change names")
    void aChangeReplacesWhatItNames() throws Exception {
        String id = project();
        String address = "/api/projects/" + id + "/attributes";

        String changed = send(HttpMethod.PATCH, address, """
                {"version": %d, "attributes": [{"name": "kind", "values": ["research"]}]}"""
                .formatted(version(attributes(id)))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(values(changed, "kind")).containsExactly(List.of("research"));
        assertThat(values(changed, "test_cases")).containsExactly(List.of("Y"));

        String cleared = send(HttpMethod.PATCH, address, """
                {"version": %d, "attributes": [{"name": "test_cases", "values": []}]}""".formatted(version(changed)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(values(cleared, "test_cases")).as("the default is in effect again").containsExactly(List.of("N"));
        assertThat(audit(id)).containsExactly("token:owner PROJECT_ADDED", "token:owner PROJECT_EDITED",
                "token:owner PROJECT_EDITED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10238")
    @Test
    @DisplayName("a change with an older version is 409 CONCURRENT_MODIFICATION, and one without the version, the attributes, or the name or the values of an attribute is 400 on that field: none of them changes the project")
    void aChangeIsRefusedWhole() throws Exception {
        String id = project();
        String address = "/api/projects/" + id + "/attributes";
        long old = version(attributes(id));
        send(HttpMethod.PATCH, address, """
                {"version": %d, "attributes": [{"name": "kind", "values": ["research"]}]}""".formatted(old))
                .andExpect(status().isOk());
        String before = attributes(id);

        send(HttpMethod.PATCH, address, """
                {"version": %d, "attributes": [{"name": "kind", "values": ["data"]}]}""".formatted(old))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONCURRENT_MODIFICATION"));
        // the stored values again: nothing would be written, but the caller has not read what is there
        send(HttpMethod.PATCH, address, """
                {"version": %d, "attributes": [{"name": "kind", "values": ["research"]}]}""".formatted(old))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONCURRENT_MODIFICATION"));
        refused(address, "{\"attributes\": [{\"name\": \"kind\", \"values\": [\"data\"]}]}", "version");
        refused(address, "{\"version\": %d}".formatted(version(before)), "attributes");
        refused(address, "{\"version\": %d, \"attributes\": [{\"values\": [\"data\"]}]}".formatted(version(before)),
                "attributes[0].name");
        refused(address, "{\"version\": %d, \"attributes\": [{\"name\": \"kind\"}]}".formatted(version(before)),
                "attributes[0].values");

        assertThat(attributes(id)).isEqualTo(before);
    }

    private void refused(String address, String body, String field) throws Exception {
        send(HttpMethod.PATCH, address, body).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].path").value(field));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10239")
    @Test
    @DisplayName("the attributes of a project that does not exist are 404 NOT_FOUND")
    void anUnknownProjectIsNotFound() throws Exception {
        mvc.perform(authorized(HttpMethod.GET, "/api/projects/no-such-project/attributes"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }
}
