// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.ProductVersion;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.StagedUpload;
import org.veridger.mcp.support.TransferHttp;
import org.veridger.mcp.support.TransferHttp.Chunk;
import org.veridger.mcp.upload.TransferHeaders;
import tools.jackson.databind.JsonNode;

/**
 * CMP-10: the two transfer paths of the running server serve a client of its own major version only: a request without the
 * version header (a client before 15.0.0) or with another major version is answered 400 with the code
 * {@code CLIENT_VERSION_UNSUPPORTED} and the major version of the server, after the ticket was proven and before anything
 * of the transfer was stored; a client of the same major version and another minor or patch version is served.
 */
@VeridgerKind("INT")
@McpServerTest
class TransferClientVersionHttpTest {

    private static final ProductVersion SERVER = ProductVersion.current();

    /** A request with the ticket from a client of the version, or from one that names no version for null. */
    private static HttpRequest.Builder from(TransferHttp http, String path, String ticket, @Nullable String version) {
        HttpRequest.Builder request = http.requestWithoutVersion(path).header(TransferHeaders.UPLOAD, ticket);
        return version == null ? request : request.header(TransferHeaders.CLIENT_VERSION, version);
    }

    private static void requireRefused(McpSession session, HttpResponse<String> response, String client) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
        assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("application/problem+json"));
        JsonNode problem = session.mapper().readTree(response.body());
        assertThat(problem.path("code").asString()).isEqualTo("CLIENT_VERSION_UNSUPPORTED");
        assertThat(problem.path("serverMajor").asInt()).isEqualTo(SERVER.major());
        assertThat(problem.path("detail").asString()).contains(client, SERVER.major() + ".x");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9934")
    @Test
    @DisplayName("CMP-10 an upload progress or chunk without the version header or of another major version is 400 CLIENT_VERSION_UNSUPPORTED with the server major, and nothing is stored; the same major with another minor or patch is served")
    void onlyTheSameMajorIsServed(McpSession session, Scenario scenario, TransferHttp http) throws Exception {
        String author = scenario.actorWith("transfer-version", "issue");
        byte[] file = {1, 2, 3};
        StagedUpload.File staged = StagedUpload.begin(session, author, file).first();
        String ticket = staged.ticket();
        String status = TransferHttp.progressOf(staged.uploadId());
        String upload = TransferHttp.UPLOAD_PATH;
        Chunk chunk = Chunk.ofUpload(staged.uploadId(), 0, file);
        String older = new ProductVersion(Math.max(0, SERVER.major() - 1), 99, 0).text();
        String newer = new ProductVersion(SERVER.major() + 1, 0, 0).text();

        requireRefused(session, http.send(from(http, status, ticket, null)), "<15.0.0");
        requireRefused(session, http.send(from(http, status, ticket, newer)), newer);
        requireRefused(session, http.send(chunk.on(from(http, upload, ticket, null))), "<15.0.0");
        requireRefused(session, http.send(chunk.on(from(http, upload, ticket, older))), older);

        String sameMajor = new ProductVersion(SERVER.major(), SERVER.minor() + 1, SERVER.patch() + 1).text();
        HttpResponse<String> served = http.send(from(http, status, ticket, sameMajor));
        assertThat(served.statusCode()).as(served.body()).isEqualTo(200);
        assertThat(session.mapper().readTree(served.body()).path("received").asLong()).as("the refused chunks stored nothing")
                .isZero();
        HttpResponse<String> stored = http.send(chunk.on(from(http, upload, ticket,
                new ProductVersion(SERVER.major(), 0, 0).text())));
        assertThat(stored.statusCode()).as(stored.body()).isEqualTo(200);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9935")
    @Test
    @DisplayName("CMP-10 a request without a valid ticket is 403 whatever its version header, and names nothing of the server")
    void theTicketComesFirst(TransferHttp http) throws Exception {
        HttpResponse<String> refused = http.send(from(http, TransferHttp.progressOf("x"), "garbage.ticket", null));
        assertThat(refused.statusCode()).isEqualTo(403);
        assertThat(refused.body()).doesNotContain("serverMajor").doesNotContain("CLIENT_VERSION_UNSUPPORTED");
    }
}
