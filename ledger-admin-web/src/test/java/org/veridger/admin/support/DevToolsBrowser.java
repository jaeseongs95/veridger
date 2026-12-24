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
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import org.veridger.testing.Waits;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The headless Chrome or Edge of the script tests ({@link HeadlessBrowser}), driven over the Chrome DevTools Protocol with the
 * WebSocket client of the JDK: one page whose viewport, mobile/touch emulation, color scheme and reduced motion can be switched
 * deterministically without restarting the browser. Used by both the responsive viewport matrix tests and README screenshot
 * capture. The browser and its profile are removed by {@link HeadlessBrowser#run} when the browser ends, which {@link #close}
 * asks for.
 */
public final class DevToolsBrowser implements AutoCloseable {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration START = Duration.ofSeconds(30);
    private static final Duration CALL = Duration.ofSeconds(60);
    private static final Duration LIFETIME = Duration.ofMinutes(10);
    /** The event of the browser that a page has loaded. */
    private static final String LOADED = "Page.loadEventFired";
    /** The lowest HTTP status of a refused request, and of a fault of the server. */
    private static final int REFUSAL = 400;
    private static final int SERVER_FAULT = 500;
    private static final String CSP_CAPTURE_INIT_SCRIPT = """
            (() => {
              if (window.__veridgerCspInstalled) { return; }
              window.__veridgerCspInstalled = true;
              window.__veridgerCspViolations = [];
              window.addEventListener("securitypolicyviolation", (event) => {
                const directive = event.effectiveDirective || event.violatedDirective || "unknown";
                const blocked = event.blockedURI || "inline";
                const disposition = event.disposition || "enforce";
                window.__veridgerCspViolations.push(directive + " blocked=" + blocked + " (" + disposition + ")");
              }, true);
            })();
            """;

    private final CompletableFuture<Void> process;
    private final WebSocket socket;
    private final Map<Integer, CompletableFuture<JsonNode>> answers = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<JsonNode>> events = new ConcurrentHashMap<>();
    private final List<String> logErrors = new CopyOnWriteArrayList<>();
    private final List<String> runtimeExceptions = new CopyOnWriteArrayList<>();
    private final List<String> cspLogViolations = new CopyOnWriteArrayList<>();
    private final AtomicInteger ids = new AtomicInteger();
    private final HttpClient http;
    private final URI browserSocket;
    private int width;
    private boolean mobile;
    /** The HTTP status from which the document that is waited for fails; set before the page is asked for. */
    private volatile int failingStatus = SERVER_FAULT;
    /** The address of the last document the server answered. */
    private volatile String documentUrl = "";
    /** Whether the page that is waited for was answered: a load before that is the late one of the page before it. */
    private volatile boolean answered;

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
        return start(work, width, height, "en-US", "en-US,en;q=0.9");
    }

    /** The same for a page in files of the test, whose script is a tree of modules ({@link HeadlessBrowser#dumpDom}). */
    public static DevToolsBrowser startForFiles(Path work, int width, int height) throws IOException, InterruptedException,
            ExecutionException, TimeoutException {
        return start(work, width, height, "en-US", "en-US,en;q=0.9", List.of("--allow-file-access-from-files"));
    }

    /** Starts the browser with an explicit browser locale and {@code Accept-Language} header. */
    public static DevToolsBrowser start(Path work, int width, int height, String locale, String acceptLanguage)
            throws IOException, InterruptedException, ExecutionException, TimeoutException {
        return start(work, width, height, locale, acceptLanguage, List.of());
    }

    private static DevToolsBrowser start(Path work, int width, int height, String locale, String acceptLanguage,
            List<String> switches) throws IOException, InterruptedException, ExecutionException, TimeoutException {
        Path profile = work.resolve("profile");
        Files.createDirectories(profile);
        List<String> command = new ArrayList<>(List.of(HeadlessBrowser.executable(), "--headless=new", "--disable-gpu",
                "--hide-scrollbars", "--force-device-scale-factor=1", "--force-color-profile=srgb",
                "--lang=" + locale,
                "--no-first-run", "--no-default-browser-check", "--disable-extensions", "--disable-sync",
                "--window-size=" + width + "," + height, "--remote-debugging-address=127.0.0.1",
                "--remote-debugging-port=0", "--user-data-dir=" + profile));
        command.addAll(switches);
        command.add("about:blank");
        CompletableFuture<Void> process = CompletableFuture.runAsync(() -> {
            try {
                HeadlessBrowser.run(List.copyOf(command), work.resolve("browser.out"), work.resolve("browser.err"), profile, LIFETIME);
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
            browser.prepare(height, locale, acceptLanguage);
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
    private static List<String> activePort(Path file, CompletableFuture<Void> process) throws InterruptedException {
        AtomicReference<@Nullable List<String>> found = new AtomicReference<>();
        AtomicReference<@Nullable IOException> lastError = new AtomicReference<>();
        Waits.until(START, () -> {
            if (process.isDone()) {
                return true;
            }
            try {
                if (Files.isRegularFile(file)) {
                    List<String> lines = Files.readAllLines(file, StandardCharsets.US_ASCII);
                    if (lines.size() >= 2 && !lines.getFirst().isBlank() && lines.get(1).startsWith("/")) {
                        found.set(lines);
                        return true;
                    }
                }
            } catch (IOException e) {
                lastError.set(e);
            }
            return false;
        });
        List<String> lines = found.get();
        if (lines != null) {
            return lines;
        }
        process.join();
        throw new IllegalStateException("the browser wrote no DevTools port within " + START, lastError.get());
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

    private void prepare(int height, String locale, String acceptLanguage) {
        call("Page.enable", JSON.createObjectNode());
        call("Page.bringToFront", JSON.createObjectNode());
        call("Runtime.enable", JSON.createObjectNode());
        call("Log.enable", JSON.createObjectNode());
        call("Page.addScriptToEvaluateOnNewDocument", object().put("source", CSP_CAPTURE_INIT_SCRIPT));
        metrics(height);
        call("Emulation.setTimezoneOverride", object().put("timezoneId", "UTC"));
        call("Emulation.setLocaleOverride", object().put("locale", locale));
        setColorScheme("light");
        ObjectNode headers = object();
        headers.putObject("headers").put("Accept-Language", acceptLanguage);
        call("Network.enable", JSON.createObjectNode());
        call("Network.setExtraHTTPHeaders", headers);
    }

    private static final String DESKTOP_UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final String MOBILE_UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

    /** Switches the viewport size, mobile/coarse-pointer emulation, and matching User-Agent/Client-Hint headers. */
    public void setViewport(int newWidth, int newHeight, boolean newMobile) {
        this.width = newWidth;
        this.mobile = newMobile;
        ObjectNode uaParams = object().put("userAgent", mobile ? MOBILE_UA : DESKTOP_UA);
        ObjectNode meta = uaParams.putObject("userAgentMetadata");
        meta.put("platform", "Linux");
        meta.put("platformVersion", "6.0");
        meta.put("architecture", "x86");
        meta.put("model", mobile ? "Mobile" : "");
        meta.put("mobile", mobile);
        call("Emulation.setUserAgentOverride", uaParams);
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

    /**
     * Opens the address and waits until the page has loaded and its fonts are ready. An address that the server refuses (4xx)
     * shows its page; a fault of the server (5xx) or a page that breaks off fails at once.
     */
    public void open(String url) {
        CompletableFuture<JsonNode> loaded = nextLoad(SERVER_FAULT);
        call("Page.navigate", object().put("url", url));
        await(loaded);
        settle();
    }

    /** Reloads the current page and waits until load and layout settle. */
    public void reload() {
        CompletableFuture<JsonNode> loaded = nextLoad(SERVER_FAULT);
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

    /**
     * Runs a script that makes the page load another one (a form that is sent) and waits for that page. An answer with an
     * HTTP error (4xx or 5xx) or a page that breaks off fails at once.
     */
    public void submit(String script) {
        CompletableFuture<JsonNode> loaded = nextLoad(REFUSAL);
        evaluate(script);
        await(loaded);
        settle();
    }

    /** A key that a test presses, with the code the browser knows it by. */
    @RequiredArgsConstructor
    public enum Key {
        ARROW_DOWN("ArrowDown", 40, ""), ARROW_UP("ArrowUp", 38, ""), TAB("Tab", 9, ""), ESCAPE("Escape", 27, ""),
        ENTER("Enter", 13, "\r"), SPACE("Space", 32, " ");

        private final String text;
        private final int code;
        /** The character that the key writes; empty for a key that writes none. */
        private final String written;
    }

    /** Presses and releases a key as a person does: the focused element of the page gets it with its default action. */
    public void press(Key key) {
        for (String type : List.of(key.written.isEmpty() ? "rawKeyDown" : "keyDown", "keyUp")) {
            ObjectNode event = object().put("type", type).put("key", key == Key.SPACE ? key.written : key.text)
                    .put("code", key.text).put("windowsVirtualKeyCode", key.code).put("nativeVirtualKeyCode", key.code);
            if ("keyDown".equals(type)) {
                event.put("text", key.written);
            }
            call("Input.dispatchKeyEvent", event);
        }
        settle();
    }

    /** Writes text into the focused input as a person does with the keys. */
    public void type(String text) {
        call("Input.insertText", object().put("text", text));
        settle();
    }

    /** Clicks the point of the window as a person does: whatever lies on top there gets the click. */
    public void click(double x, double y) {
        for (String type : List.of("mousePressed", "mouseReleased")) {
            call("Input.dispatchMouseEvent", object().put("type", type).put("x", x).put("y", y).put("button", "left")
                    .put("clickCount", 1));
        }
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

    /** Writes a picture of the exact current fixed viewport (width x height) without stretching the height. */
    public void captureViewport(Path file) throws IOException {
        settle();
        ObjectNode parameters = object().put("format", "png").put("fromSurface", true).put("captureBeyondViewport", false);
        JsonNode picture = call("Page.captureScreenshot", parameters);
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.write(file, Base64.getDecoder().decode(picture.path("data").asString()));
    }

    private int contentHeight() {
        return (int) Math.ceil(call("Page.getLayoutMetrics", JSON.createObjectNode()).path("cssContentSize")
                .path("height").asDouble());
    }

    /** Waits for the fonts, any Tabulator grids, and two frames, so that the layout and the scripts of the page have run. */
    public void settle() {
        evaluate("Promise.all([document.fonts.ready, document.documentElement.dataset.vgGridsReady === \"false\""
                + " ? new Promise((done) => document.addEventListener(\"veridger:grids-ready\", done, { once: true }))"
                + " : Promise.resolve()])"
                + ".then(() => new Promise((done) => requestAnimationFrame(() => "
                + "requestAnimationFrame(() => done(true)))))");
    }

    /** Flushes pending microtasks, macrotasks (including CSP3 violation events), and DevTools log notifications. */
    public void flushEvents() {
        evaluate("new Promise((resolve) => setTimeout(() => requestAnimationFrame(() => setTimeout(() => resolve(true), 0)), 0))");
    }

    /** Returns all Content Security Policy violations recorded since startup or the last {@link #clearObservedErrors()}. */
    public List<String> cspViolations() {
        flushEvents();
        List<String> combined = new ArrayList<>();
        JsonNode pageEvents = evaluate("Array.isArray(window.__veridgerCspViolations) ? window.__veridgerCspViolations : []");
        if (pageEvents.isArray()) {
            for (JsonNode item : pageEvents) {
                combined.add("dom: " + item.asString());
            }
        }
        for (String entry : cspLogViolations) {
            combined.add("cdp: " + entry);
        }
        return List.copyOf(combined);
    }

    /** Returns all browser log/console errors recorded since startup or the last {@link #clearObservedErrors()}. */
    public List<String> consoleErrors() {
        flushEvents();
        return List.copyOf(logErrors);
    }

    /** Returns all uncaught JavaScript runtime exceptions recorded since startup or the last {@link #clearObservedErrors()}. */
    public List<String> runtimeExceptions() {
        flushEvents();
        return List.copyOf(runtimeExceptions);
    }

    /** Clears all collected CSP violations, console/log errors, and runtime exceptions. */
    public void clearObservedErrors() {
        flushEvents();
        logErrors.clear();
        runtimeExceptions.clear();
        cspLogViolations.clear();
        evaluate("(() => { if (Array.isArray(window.__veridgerCspViolations)) { window.__veridgerCspViolations.length = 0; } return true; })()");
    }

    private void recordObservedEvent(String method, JsonNode params) {
        if ("Log.entryAdded".equals(method)) {
            JsonNode entry = params.path("entry");
            String level = entry.path("level").asString("");
            String source = entry.path("source").asString("");
            String entryText = entry.path("text").asString("");
            if ("security".equalsIgnoreCase(source) || entryText.contains("Content Security Policy")) {
                cspLogViolations.add(source + ": " + entryText);
            }
            if ("error".equalsIgnoreCase(level)) {
                logErrors.add(source + ": " + entryText);
            }
        } else if ("Runtime.exceptionThrown".equals(method)) {
            JsonNode details = params.path("exceptionDetails");
            String desc = details.path("exception").path("description").asString("");
            String text = desc.isBlank() ? details.path("text").asString("uncaught exception") : desc;
            runtimeExceptions.add(text);
        } else if ("Runtime.consoleAPICalled".equals(method) && "error".equals(params.path("type").asString(""))) {
            List<String> parts = new ArrayList<>();
            JsonNode args = params.path("args");
            if (args.isArray()) {
                for (JsonNode arg : args) {
                    if (arg.has("value") && !arg.get("value").isNull()) {
                        parts.add(arg.get("value").asString());
                    } else if (arg.has("description")) {
                        parts.add(arg.get("description").asString());
                    }
                }
            }
            logErrors.add("console.error: " + String.join(" ", parts));
        }
    }

    private static ObjectNode object() {
        return JSON.createObjectNode();
    }

    /**
     * Completes with the next {@code Page.loadEventFired} event, or fails as soon as the document is answered with the status
     * {@code failsFrom} or a higher one, or cannot be read to its end (the browser may then never fire the event).
     */
    private CompletableFuture<JsonNode> nextLoad(int failsFrom) {
        CompletableFuture<JsonNode> future = new CompletableFuture<>();
        failingStatus = failsFrom;
        answered = false;
        events.put(LOADED, future);
        return future;
    }

    /** Fails the page that is waited for when its document is refused or breaks off; other requests are not looked at. */
    private void checkDocument(String method, JsonNode params) {
        if (!"Document".equals(params.path("type").asString(""))) {
            return;
        }
        if ("Network.responseReceived".equals(method)) {
            JsonNode response = params.path("response");
            documentUrl = response.path("url").asString("");
            answered = true;
            int status = response.path("status").asInt();
            if (status >= failingStatus) {
                failLoad("HTTP " + status + " for " + documentUrl);
            }
        } else if ("Network.loadingFailed".equals(method) && !params.path("canceled").asBoolean(false)) {
            failLoad(params.path("errorText").asString("") + " after the answer of " + documentUrl);
        }
    }

    private void failLoad(String reason) {
        CompletableFuture<JsonNode> waiting = events.remove(LOADED);
        if (waiting != null) {
            waiting.completeExceptionally(new IllegalStateException("the page did not load: " + reason));
        }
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
        } catch (ExecutionException e) {
            throw new IllegalStateException(e.getCause().getMessage(), e);
        } catch (TimeoutException e) {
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
                    // The browser has ended. close() would wait without a limit for a WebSocket that the JDK left open.
                    http.shutdownNow();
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
        public @Nullable CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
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
                    String method = message.path("method").asString("");
                    recordObservedEvent(method, message.path("params"));
                    checkDocument(method, message.path("params"));
                    CompletableFuture<JsonNode> waiting = LOADED.equals(method) && !answered ? null : events.remove(method);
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
