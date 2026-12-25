// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;

/**
 * The answer of the resident program to a command of {@code ledger-cli}: the lines of the command as it says them, and at the end
 * its exit code. An answer that ends without an exit code is one of a command that did not end.
 */
public final class CommandAnswer {

    private static final int OUT = 1;
    private static final int ERR = 2;
    private static final int EXIT = 3;

    private final DataOutputStream body;

    /** The answer that is written to this body. */
    public CommandAnswer(OutputStream body) {
        this.body = new DataOutputStream(body);
    }

    /** Sends a line for the standard output now. */
    public synchronized void out(String line) throws IOException {
        line(OUT, line);
    }

    /** Sends a line for the standard error now. */
    public synchronized void err(String line) throws IOException {
        line(ERR, line);
    }

    /** Ends the answer. */
    public synchronized void exit(int code) throws IOException {
        body.writeByte(EXIT);
        body.writeInt(code);
        body.flush();
    }

    private void line(int stream, String line) throws IOException {
        body.writeByte(stream);
        CommandRequest.write(body, line);
        body.flush();
    }

    /**
     * Prints an answer as it comes.
     *
     * @return the exit code of the command
     * @throws EOFException when the answer ends without one
     */
    static int print(InputStream answer, PrintStream out, PrintStream err) throws IOException {
        DataInputStream in = new DataInputStream(answer);
        while (true) {
            int part = in.readUnsignedByte();
            switch (part) {
                case OUT -> out.println(CommandRequest.text(in));
                case ERR -> err.println(CommandRequest.text(in));
                case EXIT -> {
                    return in.readInt();
                }
                default -> throw new IOException("the answer has a part of an unknown kind: " + part);
            }
        }
    }
}
