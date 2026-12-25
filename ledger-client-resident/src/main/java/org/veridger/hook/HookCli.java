// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Function;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.veridger.hook.keys.HostKeyException;
import org.veridger.hook.keys.HostKeyStore;
import org.veridger.hook.keys.KeyInfo;
import org.veridger.hookclient.HookCall;
import org.veridger.hookclient.Wire;
import org.springframework.stereotype.Component;

/**
 * One hook invocation. Two forms:
 * <ul>
 *   <li>{@code <client>} on the command line, host JSON on {@code in}, host JSON on {@code out}: the attestation of a
 *       ledger write call (the host key of this PC signs it);</li>
 *   <li>{@code host-key <server>}: loads or creates the host key of this PC account for the MCP server (as the host names
 *       it in the tool name, for example {@code ledger} for {@code mcp__ledger__ledger_save}) and prints the server, the
 *       public key and the fingerprint (three lines on {@code out}) for the owner, who registers the key on that server. A
 *       key is kept per server: the owner registers each server key separately.</li>
 * </ul>
 * The usage also names the command that is about this program and not about a call of a host, {@code connect}; the resident
 * program answers that one itself.
 *
 * <p>The streams are passed in and the codec, the attestation rule ({@link LedgerHook}) and the key store are injected, so no
 * class of the hook touches the standard streams: the resident program gives it the bytes of a call and takes the bytes of
 * the answer. Every outcome, a failed read of stdin included, is a {@link Response}; the one complete {@code switch} in
 * {@link #render} turns it into the output and the exit code.
 */
@Component
@Slf4j
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public final class HookCli {

    /** The first argument of the key command. */
    static final String HOST_KEY_COMMAND = "host-key";
    private static final int EXIT_OK = 0;
    private static final int EXIT_BLOCK_OR_USAGE = 2;
    private static final String USAGE = "usage: java -jar ledger-client-hook.jar <" + Client.choices() + "> | "
            + HOST_KEY_COMMAND + " <server> | " + HookCall.CONNECT + " <server-url> [--port=<port>]";
    private static final String SERVER_INVALID = "ledger: the server must be the MCP server name of the host "
            + "(1 to 100 characters of A-Z a-z 0-9 . _ -)";

    private final JsonCodec codec;
    private final LedgerHook hook;
    private final HostKeyStore keys;
    private final int maxStdinBytes;

    @org.springframework.beans.factory.annotation.Autowired
    HookCli(JsonCodec codec, LedgerHook hook, HostKeyStore keys) {
        this(codec, hook, keys, Wire.MAX_STDIN_BYTES);
    }

    /**
     * Runs the hook and returns the process exit code: 0 after a JSON answer or silence (or the three lines of
     * {@code host-key}), 2 for a usage error, an I/O failure, an unusable key, or when the host contract asks for a
     * blocking failure (Claude Code with malformed input).
     */
    public int run(String[] args, InputStream in, OutputStream out, OutputStream err) {
        return run(answer(args, client -> handle(client, in)), out, err);
    }

    /**
     * Runs the hook on stdin bytes that are already in memory, enforcing the same size cap without copying them again.
     */
    public int run(String[] args, byte[] stdin, OutputStream out, OutputStream err) {
        return run(answer(args, client -> handle(client, stdin)), out, err);
    }

    private int run(Response response, OutputStream out, OutputStream err) {
        try {
            return render(response, out, err);
        } catch (IOException e) {
            reportIoFailure(e);
            return EXIT_BLOCK_OR_USAGE;
        }
    }

    private Response answer(String[] args, Function<Client, Response> onClient) {
        if (args.length == 2 && HOST_KEY_COMMAND.equals(args[0])) {
            return hostKey(args[1]);
        }
        return Client.fromArgument(args.length == 1 ? args[0] : null)
                .map(onClient)
                .orElseGet(() -> new Response.Failure(USAGE));
    }

    private Response handle(Client client, InputStream in) {
        try {
            byte[] bytes = in.readNBytes(maxStdinBytes + 1);
            return handle(client, bytes);
        } catch (IOException e) {
            return new Response.InputFailure(e);
        }
    }

    private Response handle(Client client, byte[] bytes) {
        if (bytes.length > maxStdinBytes) {
            return new Response.InputFailure(
                    new IOException("stdin exceeds maximum allowed size of " + maxStdinBytes + " bytes"));
        }
        return hook.handle(client, bytes);
    }

    /** The public half of the key of this PC for the server: three lines, nothing of the private key. */
    private Response hostKey(String server) {
        if (McpToolName.notServerName(server)) {
            return new Response.Failure(SERVER_INVALID);
        }
        try {
            KeyInfo info = keys.load(server).info();
            return new Response.Lines(List.of("server: " + info.server(), "public-key: " + info.publicKey(),
                    "fingerprint: " + info.fingerprint()));
        } catch (HostKeyException unusable) {
            LOG.debug("the host key of this PC cannot be used", unusable);
            return new Response.Failure(Refusal.HOST_KEY_UNAVAILABLE.message() + " [" + unusable.reason() + "]");
        }
    }

    private int render(Response response, OutputStream out, OutputStream err) throws IOException {
        return switch (response) {
            case Response.Silent _ -> EXIT_OK;
            case Response.Document document -> {
                out.write(codec.write(document.body()));
                out.write('\n');
                out.flush();
                yield EXIT_OK;
            }
            case Response.Lines lines -> {
                for (String line : lines.lines()) {
                    writeLine(out, line);
                }
                yield EXIT_OK;
            }
            case Response.Failure failure -> {
                writeLine(err, failure.message());
                yield EXIT_BLOCK_OR_USAGE;
            }
            case Response.InputFailure failure -> {
                reportIoFailure(failure.cause());
                yield EXIT_BLOCK_OR_USAGE;
            }
        };
    }

    private static void reportIoFailure(IOException cause) {
        LOG.error("ledger: hook I/O failure", cause);
    }

    private static void writeLine(OutputStream stream, String text) throws IOException {
        stream.write((text + "\n").getBytes(StandardCharsets.UTF_8));
        stream.flush();
    }
}
