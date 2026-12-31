// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.jspecify.annotations.Nullable;
import org.veridger.testing.Waits;
import org.veridger.testing.browser.DevToolsBrowser;
import org.veridger.testing.browser.HeadlessBrowser;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * One page of a headless Firefox, driven with WebDriver BiDi, which Firefox serves itself: the few commands that a check of
 * the layout needs. {@link HeadlessBrowser#run} keeps the process, so nothing of it stays behind.
 */
public final class FirefoxBrowser implements AutoCloseable {

    private static final List<String> CANDIDATES = List.of("C:\\Program Files\\Mozilla Firefox\\firefox.exe", "/usr/bin/firefox");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final HttpClient http = HttpClient.newHttpClient();
    private final LinkedBlockingQueue<JsonNode> answers = new LinkedBlockingQueue<>();
    private final FutureTask<@Nullable Void> process;
    private final Thread keeper;
    private @Nullable WebSocket socket;
    private String context = "";
    private int sent;

    private FirefoxBrowser(FutureTask<@Nullable Void> process) {
        this.process = process;
        keeper = Thread.ofPlatform().daemon().name("firefox-keeper").start(process);
    }

    /** Starts Firefox with a new profile under {@code work}; fails (the test is not skipped) when the machine has none. */
    public static FirefoxBrowser start(Path work) throws IOException, InterruptedException, ExecutionException, TimeoutException {
        String executable = CANDIDATES.stream().filter(candidate -> Files.isExecutable(Path.of(candidate))).findFirst()
                .orElseThrow(() -> new AssertionError("no Firefox at " + CANDIDATES + ": the test of the layout needs it"));
        Path profile = Files.createDirectories(work.resolve("profile"));
        // on Windows the program that is started hands over to another process and ends, unless it is told to wait for it
        List<String> command = List.of(executable, "--headless", "--no-remote", "--wait-for-browser",
                "--remote-debugging-port=0", "--profile", profile.toString(), "about:blank");
        FirefoxBrowser browser = new FirefoxBrowser(new FutureTask<>(() -> {
            HeadlessBrowser.run(command, work.resolve("firefox.out"), work.resolve("firefox.err"), profile,
                    DevToolsBrowser.LIFETIME);
            return null;
        }));
        boolean started = false;
        try {
            browser.connect(profile.resolve("WebDriverBiDiServer.json"));
            started = true;
            return browser;
        } finally {
            if (!started) {
                browser.close();
            }
        }
    }

    private void connect(Path server) throws IOException, InterruptedException, ExecutionException, TimeoutException {
        List<JsonNode> found = new ArrayList<>(1);
        boolean written = Waits.until(Waits.STUCK, () -> {
            // the file is written after the start, and may be read while it is written
            if (Files.isRegularFile(server) && Files.readString(server).strip().endsWith("}")) {
                found.add(JSON.readTree(Files.readString(server)));
                return true;
            }
            return process.isDone();
        });
        if (!written || found.isEmpty()) {
            throw new IllegalStateException("Firefox did not offer a connection");
        }
        JsonNode address = found.getFirst();
        socket = http.newWebSocketBuilder().buildAsync(URI.create("ws://" + address.path("ws_host").asString() + ":"
                + address.path("ws_port").asInt() + "/session"), new Listener()).get(Waits.STUCK.toSeconds(), TimeUnit.SECONDS);
        ObjectNode session = JSON.createObjectNode();
        session.putObject("capabilities");
        call("session.new", session);
        context = call("browsingContext.getTree", JSON.createObjectNode()).path("contexts").path(0).path("context").asString();
    }

    public void viewport(int width, int height) throws InterruptedException, ExecutionException, TimeoutException {
        ObjectNode params = JSON.createObjectNode().put("context", context);
        params.putObject("viewport").put("width", width).put("height", height);
        call("browsingContext.setViewport", params);
    }

    public void open(String url) throws InterruptedException, ExecutionException, TimeoutException {
        call("browsingContext.navigate", JSON.createObjectNode().put("context", context).put("url", url).put("wait", "complete"));
    }

    /** The text that the expression gives. */
    public String evaluate(String expression) throws InterruptedException, ExecutionException, TimeoutException {
        ObjectNode params = JSON.createObjectNode().put("expression", "String(" + expression + ")").put("awaitPromise", true);
        params.putObject("target").put("context", context);
        JsonNode result = call("script.evaluate", params);
        if (!"success".equals(result.path("type").asString())) {
            throw new IllegalStateException("the script failed: " + result);
        }
        return result.path("result").path("value").asString();
    }

    /** Waits until the condition holds in the page. */
    public void until(String condition) throws InterruptedException, ExecutionException, TimeoutException {
        Waits.untilOrFail("in Firefox: " + condition, Waits.STUCK, () -> "true".equals(evaluate("Boolean(" + condition + ")")));
    }

    private JsonNode call(String method, ObjectNode params) throws InterruptedException, ExecutionException, TimeoutException {
        int id = ++sent;
        ObjectNode command = JSON.createObjectNode().put("id", id).put("method", method);
        command.set("params", params);
        Objects.requireNonNull(socket).sendText(command.toString(), true).get(Waits.STUCK.toSeconds(), TimeUnit.SECONDS);
        while (true) {
            JsonNode answer = answers.poll(Waits.STUCK.toSeconds(), TimeUnit.SECONDS);
            if (answer == null) {
                throw new TimeoutException("Firefox did not answer " + method);
            }
            if (answer.path("id").asInt(0) == id) {
                if (!"success".equals(answer.path("type").asString())) {
                    throw new IllegalStateException(method + " failed: " + answer);
                }
                return answer.path("result");
            }
        }
    }

    @Override
    public void close() throws ExecutionException, TimeoutException {
        try {
            try {
                if (socket != null && !process.isDone()) {
                    call("browser.close", JSON.createObjectNode());
                    process.get(Waits.STUCK.toSeconds(), TimeUnit.SECONDS);
                }
            } finally {
                // a keeper that is interrupted stops the processes and removes the profile
                process.cancel(true);
                keeper.join(Waits.STUCK);
                http.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while Firefox ended", e);
        }
    }

    private final class Listener implements WebSocket.Listener {
        private final StringBuilder text = new StringBuilder();

        @Override
        public @Nullable CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            text.append(data);
            if (last) {
                answers.add(JSON.readTree(text.toString()));
                text.setLength(0);
            }
            webSocket.request(1);
            return CompletableFuture.completedStage(null);
        }
    }
}
