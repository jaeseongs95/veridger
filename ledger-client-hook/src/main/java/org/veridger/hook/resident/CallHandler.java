// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.veridger.hookclient.HookAnswer;
import org.veridger.hookclient.HookCall;
import org.veridger.hookclient.Wire;

/**
 * {@code POST /call}: a hook call in the body, its answer in the body of the response. Only the form of the request is checked
 * here (the method, a declared length within the limit, a body that is a call); the secret was checked before the request got
 * this far ({@link SecretAuthenticator}). The size is checked from the declared length before a byte of the body is read.
 */
final class CallHandler implements HttpHandler {

    private static final int OK = 200;
    private static final int BAD_REQUEST = 400;
    private static final int METHOD_NOT_ALLOWED = 405;
    private static final int LENGTH_REQUIRED = 411;
    private static final int TOO_LARGE = 413;
    /** The most digits of a length that is read as a number: every number of 18 digits fits a long. */
    private static final int MAX_LENGTH_DIGITS = 18;

    /** How long a call waits for its share of the memory while other calls hold it. */
    static final Duration MEMORY_WAIT = Duration.ofSeconds(10);
    private static final byte[] BUSY =
            "ledger: the resident hook program is busy with other large calls; try the call again\n".getBytes(StandardCharsets.UTF_8);
    private static final int EXIT_FAILED = 2;

    private final HookService service;
    private final Wire wire;
    private final CallMemory memory;
    private final Duration memoryWait;

    CallHandler(HookService service, Wire wire, CallMemory memory, Duration memoryWait) {
        this.service = service;
        this.wire = wire;
        this.memory = memory;
        this.memoryWait = memoryWait;
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!"POST".equals(exchange.getRequestMethod())) {
                reply(exchange, METHOD_NOT_ALLOWED, new byte[0]);
                return;
            }
            String declared = exchange.getRequestHeaders().getFirst("Content-Length");
            if (declared == null) {
                reply(exchange, LENGTH_REQUIRED, new byte[0]);
                return;
            }
            long length = declaredLength(declared);
            if (length < 0) {
                reply(exchange, BAD_REQUEST, new byte[0]);
                return;
            }
            if (length > Wire.MAX_REQUEST_BYTES) {
                reply(exchange, TOO_LARGE, new byte[0]);
                return;
            }
            int share = memory.shareOf(length);
            boolean entered;
            try {
                entered = memory.enter(share, memoryWait);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                reply(exchange, OK, wire.encode(new HookAnswer(EXIT_FAILED, new byte[0], BUSY)));
                return;
            }
            if (!entered) {
                reply(exchange, OK, wire.encode(new HookAnswer(EXIT_FAILED, new byte[0], BUSY)));
                return;
            }
            try {
                HookCall call;
                try (InputStream body = exchange.getRequestBody()) {
                    call = wire.decodeCall(body);
                } catch (IOException malformed) {
                    reply(exchange, BAD_REQUEST, new byte[0]);
                    return;
                }
                HookAnswer answer = service.answer(call);
                reply(exchange, OK, wire.encode(answer));
            } finally {
                memory.leave(share);
            }
        }
    }

    /**
     * The declared length of the body when it is a plain decimal number, the one form HTTP gives it (digits only: no sign, no
     * blank inside), or -1 when it is not. A number of more digits than a long holds is returned as {@link Long#MAX_VALUE}, a
     * length beyond every limit.
     */
    static long declaredLength(String declared) {
        String digits = declared.strip();
        if (digits.isEmpty()) {
            return -1;
        }
        for (int i = 0; i < digits.length(); i++) {
            char c = digits.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
        }
        return digits.length() > MAX_LENGTH_DIGITS ? Long.MAX_VALUE : Long.parseLong(digits);
    }

    private static void reply(HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        }
    }
}
