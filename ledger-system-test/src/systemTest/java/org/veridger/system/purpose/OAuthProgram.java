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
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.veridger.system.InstalledProduct;
import org.veridger.system.purpose.Owner.Input;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A program without a hook: it registers itself, and the owner lets each of its sessions in on the consent page of the admin web. */
public record OAuthProgram(InstalledProduct product, Owner owner, String client) {

    private static final String CALLBACK = "http://127.0.0.1:58901/callback";
    private static final Pattern CONSENT = Pattern.compile("name=\"consentId\"\\s+value=\"([^\"]+)\"");

    static OAuthProgram register(InstalledProduct product, Owner owner) {
        JsonNode registered = post(product, "/oauth/register", "application/json", JsonMapper.builder().build().writeValueAsString(
                Map.of("client_name", "Cloud agent", "redirect_uris", List.of(CALLBACK), "grant_types",
                        List.of("authorization_code", "refresh_token"), "response_types", List.of("code"),
                        "token_endpoint_auth_method", "none")));
        return new OAuthProgram(product, owner, registered.path("client_id").asString());
    }

    /** The session {@code id} after the owner consented to the permissions on the project and the program fetched its token. */
    Session consentedTo(String id, String project, List<String> scopes) {
        String verifier = "verifier-" + UUID.randomUUID() + UUID.randomUUID();
        String resource = product.mcpAddress().toString();
        String query = form(List.of(new Input("client_id", client), new Input("redirect_uri", CALLBACK),
                new Input("response_type", "code"), new Input("state", "cart"), new Input("code_challenge", challenge(verifier)),
                new Input("code_challenge_method", "S256"), new Input("resource", resource), new Input("scope", "mcp:tools")));
        String page = owner.page("/oauth/authorize/consent?" + query);
        List<Input> consent = new ArrayList<>(List.of(new Input("clientId", client), new Input("redirectUri", CALLBACK),
                new Input("responseType", "code"), new Input("state", "cart"), new Input("codeChallenge", challenge(verifier)),
                new Input("codeChallengeMethod", "S256"), new Input("resource", resource), new Input("scope", "mcp:tools"),
                new Input("consentId", consentId(page)), new Input("author", OAUTH + ":" + id), new Input("decision", "approve")));
        scopes.forEach(scope -> consent.add(new Input("projectScopes", project + ":" + scope)));
        String callback = owner.follow(owner.sendFrom(page, "/oauth/authorize/consent", consent));
        assertThat(callback).startsWith(CALLBACK + "?");

        JsonNode tokens = post(product, "/oauth/token", "application/x-www-form-urlencoded",
                form(List.of(new Input("grant_type", "authorization_code"), new Input("code", code(callback)),
                        new Input("redirect_uri", CALLBACK), new Input("client_id", client), new Input("code_verifier", verifier),
                        new Input("resource", resource))));
        product.connect(id, tokens.path("access_token").asString());
        return new Session(product, OAUTH, id, project);
    }

    private static JsonNode post(InstalledProduct product, String path, String mediaType, String body) {
        try (HttpClient http = HttpClient.newHttpClient()) {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(product.mcpAddress().resolve(path))
                    .header("Content-Type", mediaType).POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as("%s answered %s", path, response.body()).isIn(200, 201);
            return JsonMapper.builder().build().readTree(response.body());
        } catch (IOException failure) {
            throw new IllegalStateException("the server did not answer " + path, failure);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while the server answered " + path, interrupted);
        }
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

    private static String consentId(String page) {
        Matcher found = CONSENT.matcher(page);
        assertThat(found.find()).as("the consent page has its form:\n%s", page).isTrue();
        return found.group(1);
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
