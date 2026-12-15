// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The headless Chrome or Edge of the script tests ({@link HeadlessBrowser}), driven over the Chrome DevTools Protocol with the
 * WebSocket client of the JDK: one page whose viewport, mobile/touch emulation, colour scheme and reduced motion can be switched
 * deterministically without restarting the browser. Used by both the responsive viewport matrix tests and README screenshot
 * capture. The browser and its profile are removed by {@link HeadlessBrowser#run} when the browser ends, which {@link #close}
 * asks for.
 */
public final class DevToolsBrowser implements AutoCloseable {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration START = Duration.ofSeconds(30);
    private static final Duration CALL = Duration.ofSeconds(60);
    private static final Duration LIFETIME = Duration.ofMinutes(10);

    private final CompletableFuture<Void> process;
    private final WebSocket socket;
    private final Map<Integer, CompletableFuture<JsonNode>> answers = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<JsonNode>> events = new ConcurrentHashMap<>();
    private final AtomicInteger ids = new AtomicInteger();
    private final HttpClient http;
    private final URI browserSocket;
    private int width;
    private boolean mobile;

    private DevToolsBrowser(CompletableFuture<Void> process, HttpClient http, URI browserSocket, URI page, int width)
            throws InterruptedException, ExecutionException, TimeoutException {
        this.process = process;
        this.http = http;
        this.browserSocket = browserSocket;
        this.width = width;
        this.socket = http.newWebSocketBuilder().buildAsync(page, new Listener()).get(START.toSeconds(), TimeUnit.SECONDS);
    }

    /** Starts the browser with its profile in {@code work} and opens its one page at the given width and height. */
    public static DevToolsBrowser start(Path work, int width, int height) throws IOException, InterruptedException,
            ExecutionException, TimeoutException {
        Path profile = work.resolve("profile");
        Files.createDirectories(profile);
        List<String> command = List.of(HeadlessBrowser.executable(), "--headless=new", "--disable-gpu",
                "--hide-scrollbars", "--force-device-scale-factor=1", "--force-color-profile=srgb", "--lang=en-US",
                "--no-first-run", "--no-default-browser-check", "--disable-extensions", "--disable-sync",
                "--window-size=" + width + "," + height, "--remote-debugging-address=127.0.0.1",
                "--remote-debugging-port=0", "--user-data-dir=" + profile, "about:blank");
        CompletableFuture<Void> process = CompletableFuture.runAsync(() -> {
            try {
                HeadlessBrowser.run(command, work.resolve("browser.out"), work.resolve("browser.err"), profile, LIFETIME);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        });
        List<String> active = activePort(profile.resolve("DevToolsActivePort"), process);
        int port = Integer.parseInt(active.getFirst().strip());
        HttpClient http = HttpClient.newHttpClient();
        boolean handedOff = false;
        try {
            URI page = pageSocket(http, port);
            URI browserSocket = URI.create("ws://127.0.0.1:" + port + active.get(1).strip());
            DevToolsBrowser browser = new DevToolsBrowser(process, http, browserSocket, page, width);
            browser.prepare(height);
            handedOff = true;
            return browser;
        } finally {
            if (!handedOff) {
                http.close();
            }
        }
    }

    /**
     * The port the browser listens on and the path of its own socket, from the file it writes into its profile once it listens.
     * The browser writes the file after it has started, so it is read again until it holds both or the browser has ended.
     */
    private static List<String> activePort(Path file, CompletableFuture<Void> process) {
        Instant end = Instant.now().plus(START);
        IOException lastError = null;
        while (Instant.now().isBefore(end) && !process.isDone()) {
            try {
                if (Files.isRegularFile(file)) {
                    List<String> lines = Files.readAllLines(file, StandardCharsets.US_ASCII);
                    if (lines.size() >= 2 && !lines.getFirst().isBlank() && lines.get(1).startsWith("/")) {
                        return lines;
                    }
                }
            } catch (IOException e) {
                lastError = e;
            }
            LockSupport.parkNanos(Duration.ofMillis(100).toNanos());
        }
        process.join();
        throw new IllegalStateException("the browser wrote no DevTools port within " + START, lastError);
    }

    private static URI pageSocket(HttpClient http, int port) throws IOException, InterruptedException {
        HttpResponse<String> list = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/json/list"))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        for (JsonNode target : JSON.readTree(list.body())) {
            if ("page".equals(target.path("type").asString())) {
                return URI.create(target.path("webSocketDebuggerUrl").asString());
            }
        }
        throw new IllegalStateException("the browser has no page: " + list.body());
    }

    private void prepare(int height) {
        call("Page.enable", JSON.createObjectNode());
        call("Page.bringToFront", JSON.createObjectNode());
        call("Runtime.enable", JSON.createObjectNode());
        metrics(height);
        call("Emulation.setTimezoneOverride", object().put("timezoneId", "UTC"));
        call("Emulation.setLocaleOverride", object().put("locale", "en-US"));
        setColorScheme("light");
        ObjectNode headers = object();
        headers.putObject("headers").put("Accept-Language", "en-US,en;q=0.9");
        call("Network.enable", JSON.createObjectNode());
        call("Network.setExtraHTTPHeaders", headers);
    }

    /** Switches the viewport size and mobile/coarse-pointer emulation and waits until layout and media queries settle. */
    public void setViewport(int newWidth, int newHeight, boolean newMobile) {
        this.width = newWidth;
        this.mobile = newMobile;
        ObjectNode touch = object().put("enabled", mobile);
        if (mobile) {
            touch.put("maxTouchPoints", 5);
        }
        call("Emulation.setTouchEmulationEnabled", touch);
        call("Emulation.setDeviceMetricsOverride", object().put("width", width).put("height", newHeight)
                .put("deviceScaleFactor", 1).put("mobile", mobile));
        evaluate("""
                new Promise((resolve) => {
                  let frames = 0;
                  function check() {
                    void document.documentElement.offsetWidth;
                    const pointerOk = window.matchMedia("(pointer: coarse)").matches === %s;
                    const widthOk = Math.abs(window.innerWidth - %d) <= 1;
                    frames++;
                    if ((pointerOk && widthOk && frames >= 2) || frames >= 30) {
                      resolve(true);
                    } else {
                      requestAnimationFrame(check);
                    }
                  }
                  requestAnimationFrame(check);
                })""".formatted(newMobile, newWidth));
        settle();
    }

    /** Switches the emulated {@code prefers-color-scheme} ({@code "light"} or {@code "dark"}). */
    public void setColorScheme(String scheme) {
        ObjectNode media = object();
        media.putArray("features").add(object().put("name", "prefers-color-scheme").put("value", scheme))
                .add(object().put("name", "prefers-reduced-motion").put("value", "reduce"));
        call("Emulation.setEmulatedMedia", media);
    }

    /** Switches the emulated browser locale and {@code Accept-Language} header. */
    public void setLanguage(String locale, String acceptLanguage) {
        call("Emulation.setLocaleOverride", object().put("locale", locale));
        ObjectNode headers = object();
        headers.putObject("headers").put("Accept-Language", acceptLanguage);
        call("Network.setExtraHTTPHeaders", headers);
    }

    private void metrics(int height) {
        call("Emulation.setDeviceMetricsOverride", object().put("width", width).put("height", height)
                .put("deviceScaleFactor", 1).put("mobile", mobile));
    }

    /** Opens the address and waits until the page has loaded and its fonts are ready. */
    public void open(String url) {
        CompletableFuture<JsonNode> loaded = next("Page.loadEventFired");
        call("Page.navigate", object().put("url", url));
        await(loaded);
        settle();
    }

    /** Reloads the current page and waits until load and layout settle. */
    public void reload() {
        CompletableFuture<JsonNode> loaded = next("Page.loadEventFired");
        call("Page.reload", JSON.createObjectNode());
        await(loaded);
        settle();
    }

    /** Runs the script in the page and returns its value; a script that throws fails the test or capture. */
    public JsonNode evaluate(String script) {
        JsonNode answer = call("Runtime.evaluate", object().put("expression", script).put("awaitPromise", true)
                .put("returnByValue", true));
        if (answer.has("exceptionDetails")) {
            throw new IllegalStateException("the script failed: " + answer.get("exceptionDetails"));
        }
        return answer.path("result").path("value");
    }

    /** Runs a script that makes the page load another one (a form that is sent) and waits for that page. */
    public void submit(String script) {
        CompletableFuture<JsonNode> loaded = next("Page.loadEventFired");
        evaluate(script);
        await(loaded);
        settle();
    }

    /** Writes a picture of the whole page (as high as its content, at least the window) as PNG. */
    public void capture(Path file, int minimumHeight) throws IOException {
        int height = Math.max(minimumHeight, contentHeight());
        metrics(height);
        settle();
        height = Math.max(minimumHeight, contentHeight());
        metrics(height);
        settle();
        ObjectNode clip = object().put("x", 0).put("y", 0).put("width", width).put("height", height).put("scale", 1);
        ObjectNode parameters = object().put("format", "png").put("fromSurface", true).put("captureBeyondViewport", false);
        parameters.set("clip", clip);
        JsonNode picture = call("Page.captureScreenshot", parameters);
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.write(file, Base64.getDecoder().decode(picture.path("data").asString()));
        metrics(minimumHeight);
    }

    private int contentHeight() {
        return (int) Math.ceil(call("Page.getLayoutMetrics", JSON.createObjectNode()).path("cssContentSize")
                .path("height").asDouble());
    }

    /** Waits for the fonts, any Tabulator grids, and two frames, so that the layout and the scripts of the page have run. */
    public void settle() {
        evaluate("Promise.all([document.fonts.ready, window.VeridgerGrid ? window.VeridgerGrid.ready() : Promise.resolve()])"
                + ".then(() => new Promise((done) => requestAnimationFrame(() => "
                + "requestAnimationFrame(() => done(true)))))");
    }

    private static ObjectNode object() {
        return JSON.createObjectNode();
    }

    private CompletableFuture<JsonNode> next(String event) {
        CompletableFuture<JsonNode> future = new CompletableFuture<>();
        events.put(event, future);
        return future;
    }

    private JsonNode call(String method, ObjectNode parameters) {
        int id = ids.incrementAndGet();
        CompletableFuture<JsonNode> answer = new CompletableFuture<>();
        answers.put(id, answer);
        ObjectNode message = object().put("id", id).put("method", method);
        message.set("params", parameters);
        socket.sendText(JSON.writeValueAsString(message), true).join();
        JsonNode reply = await(answer);
        if (reply.has("error")) {
            throw new IllegalStateException(method + " failed: " + reply.get("error"));
        }
        return reply.path("result");
    }

    private static JsonNode await(CompletableFuture<JsonNode> future) {
        try {
            return future.get(CALL.toSeconds(), TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("no answer of the browser within " + CALL, e);
        }
    }

    /** Asks the browser to end and waits until {@link HeadlessBrowser#run} has stopped its processes and removed its profile. */
    @Override
    public void close() throws ExecutionException, TimeoutException {
        try {
            try {
                socket.sendClose(WebSocket.NORMAL_CLOSURE, "").get(CALL.toSeconds(), TimeUnit.SECONDS);
                WebSocket browser = http.newWebSocketBuilder().buildAsync(browserSocket, new WebSocket.Listener() { })
                        .get(START.toSeconds(), TimeUnit.SECONDS);
                browser.sendText(JSON.writeValueAsString(object().put("id", 1).put("method", "Browser.close")), true)
                        .get(CALL.toSeconds(), TimeUnit.SECONDS);
            } finally {
                try {
                    process.get(LIFETIME.toSeconds(), TimeUnit.SECONDS);
                } finally {
                    http.close();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while the browser ended", e);
        }
    }

    /** Collects the parts of each message and hands a whole one to the call or the event that waits for it. */
    private final class Listener implements WebSocket.Listener {

        private final StringBuilder text = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            text.append(data);
            if (last) {
                JsonNode message = JSON.readTree(text.toString());
                text.setLength(0);
                if (message.has("id")) {
                    CompletableFuture<JsonNode> answer = answers.remove(message.get("id").asInt());
                    if (answer != null) {
                        answer.complete(message);
                    }
                } else {
                    CompletableFuture<JsonNode> waiting = events.remove(message.path("method").asString());
                    if (waiting != null) {
                        waiting.complete(message);
                    }
                }
            }
            webSocket.request(1);
            return null;
        }
    }
}
