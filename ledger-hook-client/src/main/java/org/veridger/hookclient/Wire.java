// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.Serial;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The bytes that travel between the light client and the resident program: the body of the request ({@link HookCall}) and
 * the body of the answer ({@link HookAnswer}), each a plain sequence of length-prefixed values. Text is UTF-8, whatever the
 * default character set of either JVM is. Every length is checked before the bytes are read, so a body that lies about its
 * size is refused and not allocated. The limits of the hook's input and output are defined here and nowhere else: the light
 * client, the resident program and the hook itself all refer to them, and a value beyond one is refused with a
 * {@link LimitExceededException}, never cut short.
 */
public final class Wire {

    /**
     * The most requests that the resident program answers at once ({@code server.tomcat.threads.max} of its settings). A program
     * that sends to it needs no more threads for its calls: a further request would only wait there.
     */
    public static final int REQUESTS_AT_ONCE = 200;

    /** The most words of a command line the resident program accepts (the hook takes one to three). */
    static final int MAX_ARGUMENTS = 16;

    /** The longest word of a command line, in bytes. */
    static final int MAX_ARGUMENT_BYTES = 4096;

    /**
     * The most bytes of a standard input of the hook: far above the largest attachment chunk of the tool (349528 base64
     * characters), and a bound for what the light client and the resident program keep in memory for one call.
     */
    public static final int MAX_STDIN_BYTES = 32 * 1024 * 1024;

    /** The most bytes of the request body: the count of words, each word with its length, and the standard input with its length. */
    public static final int MAX_REQUEST_BYTES = Integer.BYTES + MAX_ARGUMENTS * (Integer.BYTES + MAX_ARGUMENT_BYTES)
            + Integer.BYTES + MAX_STDIN_BYTES;

    /**
     * The most bytes of the standard output, and separately of the standard error, of one answer: the answer of the hook wraps
     * its input, so it may be larger than {@link #MAX_STDIN_BYTES}.
     */
    public static final int MAX_ANSWER_STREAM_BYTES = 2 * MAX_STDIN_BYTES;

    /** The most bytes of the answer body: the exit code, and the standard output and the standard error, each with its length. */
    public static final int MAX_ANSWER_BODY_BYTES = Integer.BYTES + 2 * (Integer.BYTES + MAX_ANSWER_STREAM_BYTES);

    /** A message, or a part of one, that is larger than its limit: refused as a whole, never cut short. */
    public static final class LimitExceededException extends IOException {

        @Serial
        private static final long serialVersionUID = 1L;

        LimitExceededException(String what, long size, long limit) {
            super(what + " has " + size + " bytes, more than the limit of " + limit + " bytes");
        }
    }

    /**
     * The request body of this call. A call beyond a limit of the request is refused here, before a byte is sent, as the
     * receiver would refuse it.
     *
     * @throws LimitExceededException when a word or the standard input is larger than its limit
     * @throws IOException            when the call has more words than the receiver accepts
     */
    public byte[] encode(HookCall call) throws IOException {
        if (call.arguments().size() > MAX_ARGUMENTS) {
            throw new IOException("the call has " + call.arguments().size() + " words, more than the limit of "
                    + MAX_ARGUMENTS);
        }
        checkLimit("the standard input of the call", call.stdin().length, MAX_STDIN_BYTES);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(call.stdin().length + 128);
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(call.arguments().size());
        for (String argument : call.arguments()) {
            byte[] word = argument.getBytes(StandardCharsets.UTF_8);
            checkLimit("a word of the call", word.length, MAX_ARGUMENT_BYTES);
            writeBytes(out, word);
        }
        writeBytes(out, call.stdin());
        out.flush();
        return bytes.toByteArray();
    }

    /** The call in a request body; the sizes are checked against the limits first. */
    public HookCall decodeCall(InputStream body) throws IOException {
        DataInputStream in = new DataInputStream(body);
        int count = in.readInt();
        if (count < 0 || count > MAX_ARGUMENTS) {
            throw new IOException("the call has an unusable number of words");
        }
        List<String> arguments = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            arguments.add(StandardCharsets.UTF_8.newDecoder()
                    .decode(ByteBuffer.wrap(readBytes(in, "a word of the call", MAX_ARGUMENT_BYTES))).toString());
        }
        byte[] stdin = readBytes(in, "the standard input of the call", MAX_STDIN_BYTES);
        if (in.read() != -1) {
            throw new IOException("the call has bytes after its end");
        }
        return new HookCall(List.copyOf(arguments), stdin);
    }

    /**
     * The answer body of this answer. An answer beyond a limit is refused here, before a byte is sent, as the receiver would
     * refuse it.
     *
     * @throws LimitExceededException when the standard output or the standard error is larger than its limit
     */
    public byte[] encode(HookAnswer answer) throws IOException {
        checkLimit("the standard output of the answer", answer.stdout().length, MAX_ANSWER_STREAM_BYTES);
        checkLimit("the standard error of the answer", answer.stderr().length, MAX_ANSWER_STREAM_BYTES);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(answer.stdout().length + answer.stderr().length + 16);
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(answer.exit());
        writeBytes(out, answer.stdout());
        writeBytes(out, answer.stderr());
        out.flush();
        return bytes.toByteArray();
    }

    /**
     * The answer in an answer body, read straight from the stream: a declared length beyond {@link #MAX_ANSWER_BODY_BYTES} is
     * refused before a byte is read, and each output is allocated once, after its length has been checked against
     * {@link #MAX_ANSWER_STREAM_BYTES} and against what the declared length leaves for it.
     *
     * @param declaredLength the length of the body as its sender declared it ({@code Content-Length}), or {@code -1} when none
     *                       was declared
     * @throws LimitExceededException when the body, or an output of the answer, is larger than its limit
     * @throws IOException            when the body is not an answer (an output longer than the rest of the declared body is one)
     */
    public HookAnswer decodeAnswer(InputStream body, long declaredLength) throws IOException {
        if (declaredLength > MAX_ANSWER_BODY_BYTES) {
            throw new LimitExceededException("the answer", declaredLength, MAX_ANSWER_BODY_BYTES);
        }
        long left = declaredLength < 0 ? Long.MAX_VALUE : declaredLength;
        DataInputStream in = new DataInputStream(body);
        int exit = in.readInt();
        left -= Integer.BYTES;
        byte[] stdout = readBytes(in, "the standard output of the answer", MAX_ANSWER_STREAM_BYTES, left);
        left -= Integer.BYTES + stdout.length;
        byte[] stderr = readBytes(in, "the standard error of the answer", MAX_ANSWER_STREAM_BYTES, left);
        if (in.read() != -1) {
            throw new IOException("the answer has bytes after its end");
        }
        return new HookAnswer(exit, stdout, stderr);
    }

    private static void writeBytes(DataOutputStream out, byte[] bytes) throws IOException {
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static void checkLimit(String what, int size, int limit) throws LimitExceededException {
        if (size > limit) {
            throw new LimitExceededException(what, size, limit);
        }
    }

    private static byte[] readBytes(DataInputStream in, String what, int limit) throws IOException {
        return readBytes(in, what, limit, Long.MAX_VALUE);
    }

    /**
     * One length-prefixed value; {@code left} is what the declared length of the message leaves from the length prefix of this
     * value on ({@link Long#MAX_VALUE} when no length was declared): a value that cannot fit there is a malformed message, not
     * a large one.
     */
    private static byte[] readBytes(DataInputStream in, String what, int limit, long left) throws IOException {
        int length = in.readInt();
        if (length < 0) {
            throw new IOException("a length in the message is negative");
        }
        if (length > left - Integer.BYTES) {
            throw new EOFException("the message ends before its content");
        }
        if (length > limit) {
            throw new LimitExceededException(what, length, limit);
        }
        byte[] bytes = in.readNBytes(length);
        if (bytes.length != length) {
            throw new EOFException("the message ends before its content");
        }
        return bytes;
    }
}
