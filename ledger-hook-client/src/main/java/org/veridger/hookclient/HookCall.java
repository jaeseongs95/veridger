// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * What a host asked of the hook: the words of the command line and every byte of the standard input. This is the
 * request that travels from the light client to the resident program.
 *
 * @param arguments the command line words after {@code java -jar ledger-client-hook.jar}
 * @param stdin     the bytes the host wrote to the standard input, as they came
 */
public record HookCall(List<String> arguments, byte[] stdin) {

    /**
     * The command line words of the hosts, one per host ({@code claude}, {@code codex}, {@code antigravity}): the words that the
     * resident program takes as a call of a host, in their exact spelling.
     */
    public static final List<String> HOST_WORDS = List.of("claude", "codex", "antigravity");

    /** The first word of the command that saves the server of this PC; it comes with the token of the server as its input. */
    public static final String CONNECT = "connect";

    /** How the option of {@link #CONNECT} begins that names the port for the agents. */
    public static final String PORT_OPTION = "--port=";

    /**
     * Whether the answer of the hook to this call is known without the resident program: a call of a host whose input is empty
     * or holds nothing but spaces, tabs and line ends. The hook answers it with silence (exit 0, not one byte on either output
     * stream) whatever the state of the program and its keys. The hosts and the tests of the hook rely on that contract, so the
     * light client gives the answer itself and starts no program for it.
     */
    public boolean answeredBySilence() {
        return arguments.size() == 1 && HOST_WORDS.contains(arguments.getFirst()) && isBlank(stdin);
    }

    private static boolean isBlank(byte[] bytes) {
        for (byte b : bytes) {
            if (b != ' ' && b != '\t' && b != '\r' && b != '\n') {
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof HookCall(List<String> otherArguments, byte[] otherStdin)
                && Objects.equals(arguments, otherArguments)
                && Arrays.equals(stdin, otherStdin));
    }

    @Override
    public int hashCode() {
        return 31 * Objects.hashCode(arguments) + Arrays.hashCode(stdin);
    }

    @Override
    public String toString() {
        return "HookCall[arguments=" + arguments + ", stdin=" + Arrays.toString(stdin) + "]";
    }
}
