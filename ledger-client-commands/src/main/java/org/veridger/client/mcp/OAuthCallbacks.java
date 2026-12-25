// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.mcp;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.IntSupplier;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.commandline.CliMessages;

/**
 * The sign-ins that wait for the redirect of an authorization server, and what the browser is told that brings it. The program that
 * runs the commands serves {@link #PATH} on the loopback address and hands every request to {@link #receive}.
 */
@RequiredArgsConstructor
public final class OAuthCallbacks {

    /** The path of the redirect address. */
    public static final String PATH = "/oauth/callback";

    /** The port of the loopback address that {@link #PATH} is served on. */
    private final IntSupplier port;
    private final List<SignIn> waiting = new CopyOnWriteArrayList<>();

    /** What the browser is told: a status of HTTP and a text for the person. */
    public record Answer(int status, String text) {
    }

    /** What the redirect carried. */
    record Callback(@Nullable String code, @Nullable String state, @Nullable String error) {
    }

    /** One sign-in from the moment its address is opened until it is closed. */
    @RequiredArgsConstructor
    final class SignIn implements AutoCloseable {

        private final String state;
        private final CliMessages messages;
        private final CompletableFuture<Callback> redirected = new CompletableFuture<>();

        /** The redirect, waited for at most {@code time}. */
        Callback await(Duration time) throws InterruptedException, ExecutionException, TimeoutException {
            return redirected.get(time.toNanos(), TimeUnit.NANOSECONDS);
        }

        @Override
        public void close() {
            waiting.remove(this);
        }

        private Answer answer(int status, String key) {
            return new Answer(status, messages.get(key));
        }
    }

    /** The redirect address: the IPv4 loopback address by its number, which no other computer reaches and no name leads away from. */
    String redirectUri() {
        return "http://127.0.0.1:" + port.getAsInt() + PATH;
    }

    /** Waits from now on for the redirect with this {@code state}, which nobody can guess. */
    SignIn open(String state, CliMessages messages) {
        SignIn opened = new SignIn(state, messages);
        waiting.add(opened);
        return opened;
    }

    /** Whether a sign-in waits: at any other time the address answers nobody. */
    public boolean expected() {
        return !waiting.isEmpty();
    }

    /**
     * Takes one request to the redirect address. Only the redirect of the authorization server counts: a {@code GET} that carries
     * the {@code state} of a sign-in. Any other request (another method, no {@code state} or another one) is answered and ignored,
     * so that a page, a program of this machine or a guess cannot end the sign-in that the user is in. A request with the right
     * {@code state} decides the sign-in once (an {@code error}, or no {@code code}, is a failure; a {@code code} is the success);
     * later requests are answered with that result and change nothing.
     *
     * @param query the query of the address as it came, or null
     * @return the answer, or nothing when no sign-in waits
     */
    public Optional<Answer> receive(String method, @Nullable String query) {
        return waiting.stream().findFirst().map(any -> {
            if (!Objects.equals("GET", method)) {
                return any.answer(405, "mcp.oauth.ignored");
            }
            Callback callback;
            try {
                callback = parse(query);
            } catch (IllegalArgumentException malformed) {
                return any.answer(400, "mcp.oauth.ignored");
            }
            return waiting.stream().filter(signIn -> isSame(signIn.state, callback.state())).findFirst()
                    .map(signIn -> decide(signIn, callback)).orElseGet(() -> any.answer(400, "mcp.oauth.ignored"));
        });
    }

    private static Answer decide(SignIn signIn, Callback callback) {
        boolean success = callback.code() != null && callback.error() == null;
        signIn.redirected.complete(success ? callback : new Callback(null, callback.state(), "invalid_callback"));
        Callback decided = signIn.redirected.getNow(callback);
        boolean accepted = decided.code() != null && decided.error() == null;
        return accepted ? signIn.answer(200, "mcp.oauth.done") : signIn.answer(400, "mcp.oauth.failed");
    }

    /** Compares in a time that does not tell how much of the state was right. */
    private static boolean isSame(String expected, @Nullable String given) {
        return given != null
                && MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), given.getBytes(StandardCharsets.UTF_8));
    }

    private static Callback parse(@Nullable String query) {
        Map<String, String> values = new LinkedHashMap<>();
        if (query != null) {
            for (String pair : query.split("&")) {
                int split = pair.indexOf('=');
                if (split > 0) {
                    values.put(decode(pair.substring(0, split)), decode(pair.substring(split + 1)));
                }
            }
        }
        return new Callback(values.get("code"), values.get("state"), values.get("error"));
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }
}
