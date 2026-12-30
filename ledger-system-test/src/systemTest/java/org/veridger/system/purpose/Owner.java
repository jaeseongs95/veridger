// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.veridger.system.InstalledProduct;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The owner in a browser: signed in to the admin web, reading its pages and sending its forms. */
public final class Owner implements AutoCloseable {

    /** One input of a form; an input with several values is sent once for each. */
    record Input(String name, String value) {
    }

    /** What the server gives a page to show, in the document that starts it. */
    private static final Pattern DATA =
            Pattern.compile("<script data-page=\"app\" type=\"application/json\">(.*?)</script>", Pattern.DOTALL);

    private final URI address;
    private final HttpClient browser = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();

    Owner(InstalledProduct product) {
        address = product.adminAddress();
    }

    void signIn(String token) {
        String entered = send("/login", "/login", List.of(new Input("username", "owner"), new Input("token", token)));
        assertThat(entered).as("the page after the sign-in").doesNotContain("/login");
    }

    /** What the page at the path shows to the owner. */
    JsonNode page(String path) {
        HttpResponse<String> response = exchange(HttpRequest.newBuilder(address.resolve(path)).header("Accept", "text/html").GET());
        assertThat(response.statusCode()).as("the page %s", path).isEqualTo(200);
        return shown(response.body());
    }

    /** What the page of the admin web in this document shows; {@code app} is what every page is told. */
    public static JsonNode shown(String document) {
        Matcher data = DATA.matcher(document);
        assertThat(data.find()).as("a page of the admin web:\n%s", document).isTrue();
        return JsonMapper.builder().build().readTree(data.group(1)).path("props");
    }

    /** Opens the page at {@code from} and sends one of its forms, like {@link #sendFrom}. */
    String send(String from, String path, List<Input> inputs) {
        return sendFrom(page(from), path, inputs);
    }

    /**
     * Sends a form of the page that is open and answers where the browser is sent to; a refused form shows its page again and
     * sends nowhere, which fails the test.
     */
    String sendFrom(JsonNode page, String path, List<Input> inputs) {
        HttpResponse<String> response = post(page, path, inputs);
        assertThat(response.statusCode()).as("the form %s answered:\n%s", path, response.body()).isIn(302, 303);
        return response.headers().firstValue("Location").orElseThrow();
    }

    /** The status of the answer to a form that is sent to the history, which takes none. */
    int answerOfTheHistoryTo(List<Input> inputs) {
        return post(page("/history"), "/history", inputs).statusCode();
    }

    private HttpResponse<String> post(JsonNode page, String path, List<Input> inputs) {
        List<Input> all = new ArrayList<>(inputs);
        all.add(new Input("_csrf", page.path("app").path("csrf").asString()));
        String body = String.join("&", all.stream().map(input -> encoded(input.name()) + "=" + encoded(input.value())).toList());
        return exchange(HttpRequest.newBuilder(address.resolve(path)).header("Accept", "text/html")
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(body)));
    }

    /** Completes a task in its form, with the reasons for what stands against the completion. */
    void completes(String task, long version, List<Input> reasons) {
        List<Input> inputs = new ArrayList<>(List.of(new Input("id", task), new Input("version", Long.toString(version)),
                new Input("to", "COMPLETED"), new Input("reason", "The owner takes the work as it is"),
                new Input("operationKey", UUID.randomUUID().toString())));
        inputs.addAll(reasons);
        send("/tasks/detail?id=" + encoded(task), "/tasks/status", inputs);
    }

    /** Opens an address that sends the browser on and answers where to. */
    String follow(String path) {
        HttpResponse<String> response = exchange(HttpRequest.newBuilder(address.resolve(path)).header("Accept", "text/html").GET());
        return response.headers().firstValue("Location")
                .orElseThrow(() -> new AssertionError("the address %s answered %d".formatted(path, response.statusCode())));
    }

    private HttpResponse<String> exchange(HttpRequest.Builder request) {
        try {
            return browser.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException failure) {
            throw new IllegalStateException("the admin web did not answer", failure);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while the admin web answered", interrupted);
        }
    }

    private static String encoded(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8);
    }

    @Override
    public void close() {
        browser.close();
    }
}
