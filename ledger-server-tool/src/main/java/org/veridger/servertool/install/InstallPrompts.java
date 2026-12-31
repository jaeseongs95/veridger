// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.install;

import java.io.Console;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.servertool.ServerErrorCode;

/**
 * Unbuffered, bounded UTF-8 prompt reader for non-secret interactive installation parameters.
 *
 * <p>Never touches {@code System.in} directly: callers supply the input stream (production passes
 * {@code StandardInput::ofProcess}) and a terminal capability check so prompts only run on real interactive consoles.
 */
public final class InstallPrompts {

    private static final int MAX_PROMPT_BYTES = 1024;

    private final CliOutput output;
    private final Supplier<InputStream> inputSupplier;
    private final BooleanSupplier terminalCheck;

    public InstallPrompts(CliOutput output, Supplier<InputStream> inputSupplier, BooleanSupplier terminalCheck) {
        this.output = Objects.requireNonNull(output, "output");
        this.inputSupplier = Objects.requireNonNull(inputSupplier, "inputSupplier");
        this.terminalCheck = Objects.requireNonNull(terminalCheck, "terminalCheck");
    }

    /** Production prompt reader bound to {@code System.console().isTerminal()}. */
    public static InstallPrompts interactive(CliOutput output, Supplier<InputStream> inputSupplier) {
        return new InstallPrompts(output, inputSupplier, InstallPrompts::hasInteractiveTerminal);
    }

    public boolean canPrompt() {
        return terminalCheck.getAsBoolean();
    }

    /**
     * Prompts the operator for one non-secret value, returning {@code defaultValue} on an empty line or {@code null}
     * on EOF when no default was provided.
     */
    public @Nullable String read(String label, @Nullable String defaultValue) {
        if (defaultValue != null && !defaultValue.isEmpty()) {
            output.info(label + " [" + defaultValue + "]:");
        } else {
            output.info(label + ":");
        }
        String answer = readLine(inputSupplier.get());
        if (answer == null || answer.isEmpty()) {
            return defaultValue;
        }
        return answer;
    }

    private static @Nullable String readLine(InputStream stream) {
        byte[] buffer = new byte[MAX_PROMPT_BYTES];
        try {
            int length = 0;
            int next = stream.read();
            if (next < 0) {
                return null;
            }
            while (next >= 0 && next != '\n') {
                if (length == MAX_PROMPT_BYTES) {
                    throw new FailureException(ServerErrorCode.HOST_UPDATE_FAILED,
                            "interactive prompt answer exceeded maximum length");
                }
                buffer[length++] = (byte) next;
                next = stream.read();
            }
            if (length > 0 && buffer[length - 1] == '\r') {
                length--;
            }
            return decodeUtf8(buffer, length).strip();
        } catch (IOException readFailure) {
            throw new FailureException(ServerErrorCode.STDIN_FAILED, readFailure.getClass().getSimpleName());
        } finally {
            Arrays.fill(buffer, (byte) 0);
        }
    }

    private static String decodeUtf8(byte[] bytes, int length) {
        try {
            CharBuffer decoded = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, 0, length));
            return decoded.toString();
        } catch (CharacterCodingException invalid) {
            throw new FailureException(ErrorCode.INVALID_ENCODING, invalid);
        }
    }

    private static boolean hasInteractiveTerminal() {
        Console console = System.console();
        return console != null && console.isTerminal();
    }
}
