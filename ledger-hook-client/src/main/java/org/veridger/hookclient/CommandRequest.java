// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A command of {@code ledger-cli} on its way to the resident program, which runs it: the command line, and what the command would
 * have taken from the process of {@code ledger-cli}. Its body is a sequence of length-prefixed UTF-8 texts. The two programs can be
 * of different releases, so a later release only adds to the end of the body, and a reader leaves what it does not know.
 *
 * @param arguments  the words after {@code java -jar ledger-cli.jar}
 * @param folder     the folder that the program was started in, absolute
 * @param language   the language tag of the program
 * @param variables  the environment variables that a command uses ({@link CommandClient#VARIABLES})
 * @param properties the system properties of the program that a command uses: the settings of the product and
 *                   {@link CommandClient#PROPERTIES}
 * @param input      the first line of the standard input, or an empty text for a command that reads none
 */
public record CommandRequest(List<String> arguments, String folder, String language, Map<String, String> variables,
        Map<String, String> properties, String input) {

    /** The most bytes of the first line of the standard input: it is a signed ticket, and a longer line is none. */
    public static final int MAX_LINE_BYTES = 4096;

    public CommandRequest {
        arguments = List.copyOf(arguments);
        variables = Map.copyOf(variables);
        properties = Map.copyOf(properties);
    }

    /** The body of the request. */
    byte[] encode() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(arguments.size());
        for (String argument : arguments) {
            write(out, argument);
        }
        write(out, folder);
        write(out, language);
        write(out, variables);
        write(out, properties);
        write(out, input);
        return bytes.toByteArray();
    }

    /**
     * The request in this body. A text is allocated as its bytes arrive ({@link InputStream#readNBytes(int)}), so a length that is
     * larger than what follows takes no memory; how much may follow is the matter of who hands the body over.
     *
     * @throws IOException when the body ends too early, or a count or a length in it is negative
     */
    public static CommandRequest decode(InputStream body) throws IOException {
        DataInputStream in = new DataInputStream(body);
        List<String> arguments = new ArrayList<>();
        for (int left = count(in); left > 0; left--) {
            arguments.add(text(in));
        }
        return new CommandRequest(arguments, text(in), text(in), texts(in), texts(in), text(in));
    }

    private static void write(DataOutputStream out, Map<String, String> texts) throws IOException {
        out.writeInt(texts.size());
        for (Map.Entry<String, String> entry : texts.entrySet()) {
            write(out, entry.getKey());
            write(out, entry.getValue());
        }
    }

    static void write(DataOutputStream out, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static Map<String, String> texts(DataInputStream in) throws IOException {
        Map<String, String> texts = new LinkedHashMap<>();
        for (int left = count(in); left > 0; left--) {
            texts.put(text(in), text(in));
        }
        return texts;
    }

    private static int count(DataInputStream in) throws IOException {
        int count = in.readInt();
        if (count < 0) {
            throw new IOException("a count or a length in the message is negative");
        }
        return count;
    }

    static String text(DataInputStream in) throws IOException {
        int length = count(in);
        byte[] bytes = in.readNBytes(length);
        if (bytes.length != length) {
            throw new EOFException("the message ends before its content");
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /** The command line, the variables, the properties and the input can hold secrets. */
    @Override
    public String toString() {
        return "CommandRequest[folder=" + folder + "]";
    }
}
