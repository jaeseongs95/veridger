// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminServerTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.RealHttp;
import org.veridger.testing.TestHttp;

/**
 * What goes over the wire for the pages and their files: their compressed forms, and what a cache or a proxy may do with them.
 * In a real servlet container, because Tomcat compresses and MockMvc does not.
 */
@VeridgerKind("INT")
@AdminServerTest
class AssetEncodingTest {

    @LocalServerPort
    private int port;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10808")
    @Test
    @DisplayName("a script is sent with brotli to a browser that takes it, with gzip to one that takes only gzip and as it is "
            + "to one that takes neither, each as JavaScript that varies with Accept-Encoding and without a cookie")
    void aScriptIsSentAsTheBrowserTakesIt() throws Exception {
        String script = script();
        byte[] plain = built(script);
        try (TestHttp http = new TestHttp(Duration.ofMinutes(5))) {
            // as a browser names them: gzip first
            assertThat(sent(http, script, "gzip, deflate, br, zstd", "br")).isEqualTo(built(script + ".br"));
            assertThat(gunzipped(sent(http, script, "gzip, deflate", "gzip"))).isEqualTo(plain);
            assertThat(gunzipped(sent(http, script, "br;q=0, gzip", "gzip"))).isEqualTo(plain);
            assertThat(sent(http, script, "identity", null)).isEqualTo(plain);
            assertThat(sent(http, script, "br;q=0, gzip;q=0", null)).isEqualTo(plain);
            assertThat(sent(http, script, null, null)).isEqualTo(plain);

            // a compressed file asked for by its own name is only its bytes, which no browser runs
            TestHttp.Reply sibling = get(http, script + ".br", "br");
            assertThat(sibling.status()).isEqualTo(200);
            assertThat(sibling.headers().firstValue("Content-Encoding")).isEmpty();
            assertThat(sibling.headers().firstValue("Content-Type").orElse("")).doesNotContain("javascript");
            assertThat(sibling.bytes()).isEqualTo(built(script + ".br"));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10809")
    @Test
    @DisplayName("a page with the data of a person is not for a shared cache to keep")
    void aPageOfAPersonIsNotKeptByASharedCache() {
        RealHttp http = new RealHttp(port);
        RealHttp.Reply form = http.get("/login");
        RealHttp.Reply login = http.postForm("/login", "username=owner&token=" + AdminTestSettings.TOKEN + "&_csrf=" + form.csrf(),
                "Cookie", RealHttp.cookie(form.sessionId().orElseThrow()));
        String session = RealHttp.cookie(login.sessionId().orElseThrow());

        RealHttp.Reply page = http.get("/", "Cookie", session);

        assertThat(page.status()).isEqualTo(200);
        assertThat(page.header("Cache-Control").orElseThrow()).contains("no-store").doesNotContain("public");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10846")
    @Test
    @DisplayName("every answer of the admin web that is an HTML page tells a proxy not to change it (Cache-Control: no-transform), "
            + "still is not stored, and is compressed by the server")
    void anHtmlPageIsNotForAProxyToChange() throws Exception {
        RealHttp http = new RealHttp(port);
        RealHttp.Reply form = http.get("/login");
        RealHttp.Reply login = http.postForm("/login", "username=owner&token=" + AdminTestSettings.TOKEN + "&_csrf=" + form.csrf(),
                "Cookie", RealHttp.cookie(form.sessionId().orElseThrow()));
        String session = RealHttp.cookie(login.sessionId().orElseThrow());

        try (TestHttp client = new TestHttp(Duration.ofMinutes(5))) {
            assertUnchangeable(client, page("GET", "/login"), 200);
            assertUnchangeable(client, page("GET", "/").header("Cookie", session), 200);
            assertUnchangeable(client, page("GET", "/no-such-page").header("Cookie", session), 404);
            // refused by the security chain in front of the dispatcher: a form without its CSRF token
            assertUnchangeable(client, page("POST", "/logout").header("Cookie", session)
                    .header("Content-Type", "application/x-www-form-urlencoded").body(""), 403);
        }
    }

    /** A request as a browser that navigates sends it. */
    private TestHttp.Request page(String method, String address) {
        return TestHttp.Request.of(method, URI.create("http://127.0.0.1:" + port + address))
                .header("Accept", "text/html").header("Accept-Encoding", "gzip");
    }

    private static void assertUnchangeable(TestHttp client, TestHttp.Request request, int status) throws Exception {
        TestHttp.Reply reply = client.send(request);
        assertThat(reply.status()).isEqualTo(status);
        assertThat(reply.headers().firstValue("Content-Type").orElseThrow()).startsWith("text/html");
        assertThat(reply.headers().allValues("Cache-Control")).containsExactly("no-store, no-transform");
        assertThat(reply.headers().firstValue("Content-Encoding")).contains("gzip");
        assertThat(new String(gunzipped(reply.bytes()), StandardCharsets.UTF_8)).startsWith("<!DOCTYPE html>");
    }

    /** The script that the sign-in page names. */
    private String script() {
        Matcher script = Pattern.compile("<script type=\"module\" src=\"(/app/assets/[^\"]+)\"")
                .matcher(new RealHttp(port).get("/login").body());
        assertThat(script.find()).as("the page names its script").isTrue();
        return script.group(1);
    }

    private byte[] sent(TestHttp http, String address, @Nullable String accepted, @Nullable String coding) throws Exception {
        TestHttp.Reply reply = get(http, address, accepted);
        assertThat(reply.status()).isEqualTo(200);
        assertThat(reply.headers().firstValue("Content-Encoding").orElse(null)).as(accepted).isEqualTo(coding);
        assertThat(reply.headers().firstValue("Content-Type").orElseThrow()).startsWith("text/javascript");
        assertThat(String.join(",", reply.headers().allValues("Vary"))).as(accepted).containsIgnoringCase("accept-encoding");
        assertThat(reply.headers().firstValue("Cache-Control").orElseThrow()).contains("public", "immutable");
        assertThat(reply.headers().allValues("Set-Cookie")).isEmpty();
        return reply.bytes();
    }

    private TestHttp.Reply get(TestHttp http, String address, @Nullable String accepted) throws Exception {
        TestHttp.Request request = TestHttp.Request.of("GET", URI.create("http://127.0.0.1:" + port + address));
        return http.send(accepted == null ? request : request.header("Accept-Encoding", accepted));
    }

    private static byte[] built(String address) throws IOException {
        try (InputStream file = new ClassPathResource("static" + address).getInputStream()) {
            return file.readAllBytes();
        }
    }

    private static byte[] gunzipped(byte[] bytes) throws IOException {
        try (InputStream file = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
            return file.readAllBytes();
        }
    }
}
