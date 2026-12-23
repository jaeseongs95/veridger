// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.system.InstalledProduct.OAUTH;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.veridger.system.purpose.Owner.Input;
import tools.jackson.databind.json.JsonMapper;

/** A program without a hook: the owner registers it and lets each of its sessions in on the consent page of the admin web. */
record OAuthProgram(Ledger ledger, String client) {

    private static final String CALLBACK = "http://127.0.0.1:58901/callback";
    private static final Pattern CLIENT = Pattern.compile("\\boc_[\\w-]+");
    private static final Pattern CONSENT = Pattern.compile("name=\"consentId\"\\s+value=\"([^\"]+)\"");

    static OAuthProgram register(Ledger ledger) {
        String printed = ledger.product().cli("oauth-client-add", "Cloud agent", CALLBACK, "--auth-method=none");
        return new OAuthProgram(ledger, first(CLIENT, printed));
    }

    /** The session {@code id} after the owner consented to the permissions on the project and the program fetched its token. */
    Session consentedTo(String id, String project, List<String> scopes) throws IOException, InterruptedException {
        String verifier = "verifier-" + UUID.randomUUID() + UUID.randomUUID();
        String resource = ledger.product().mcpAddress().toString();
        String query = form(List.of(new Input("client_id", client), new Input("redirect_uri", CALLBACK),
                new Input("response_type", "code"), new Input("state", "cart"), new Input("code_challenge", challenge(verifier)),
                new Input("code_challenge_method", "S256"), new Input("resource", resource), new Input("scope", "mcp:tools")));
        String page = "/oauth/authorize/consent?" + query;
        List<Input> consent = new ArrayList<>(List.of(new Input("clientId", client), new Input("redirectUri", CALLBACK),
                new Input("responseType", "code"), new Input("state", "cart"), new Input("codeChallenge", challenge(verifier)),
                new Input("codeChallengeMethod", "S256"), new Input("resource", resource), new Input("scope", "mcp:tools"),
                new Input("consentId", first(CONSENT, ledger.owner().page(page))), new Input("author", OAUTH + ":" + id),
                new Input("decision", "approve")));
        scopes.forEach(scope -> consent.add(new Input("projectScopes", project + ":" + scope)));
        String callback = ledger.owner().follow(ledger.owner().send(page, "/oauth/authorize/consent", consent));
        assertThat(callback).startsWith(CALLBACK + "?");

        String token = form(List.of(new Input("grant_type", "authorization_code"), new Input("code", code(callback)),
                new Input("redirect_uri", CALLBACK), new Input("client_id", client), new Input("code_verifier", verifier),
                new Input("resource", resource)));
        try (HttpClient http = HttpClient.newHttpClient()) {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(ledger.product().mcpAddress().resolve("/oauth/token"))
                    .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(token))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
            ledger.product().connect(id, JsonMapper.builder().build().readTree(response.body()).path("access_token").asString());
        }
        return new Session(ledger.product(), OAUTH, id, project);
    }

    /** The code that the address the browser was sent back to gives the program. */
    private static String code(String callback) {
        String name = "code=";
        return Stream.of(URI.create(callback).getQuery().split("&")).filter(pair -> pair.startsWith(name))
                .findFirst().orElseThrow().substring(name.length());
    }

    private static String form(List<Input> inputs) {
        return String.join("&", inputs.stream()
                .map(input -> input.name() + "=" + URLEncoder.encode(input.value(), StandardCharsets.UTF_8)).toList());
    }

    private static String first(Pattern pattern, String text) {
        Matcher found = pattern.matcher(text);
        assertThat(found.find()).as("%s in:\n%s", pattern, text).isTrue();
        return found.group(found.groupCount());
    }

    private static String challenge(String verifier) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("every Java has SHA-256", impossible);
        }
    }
}
