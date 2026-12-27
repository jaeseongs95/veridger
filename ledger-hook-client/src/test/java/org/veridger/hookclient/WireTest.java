// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** (wire): what travels between the light client and the resident program. */
@VeridgerKind("UNIT")
class WireTest {

    private final Wire wire = new Wire();

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2444")
    @Test
    @DisplayName("a call and an answer survive the wire byte for byte: Korean words, an empty input, every byte value, three output streams")
    void roundTrip() throws IOException {
        byte[] everyByte = new byte[256];
        for (int i = 0; i < everyByte.length; i++) {
            everyByte[i] = (byte) i;
        }
        HookCall call = new HookCall(List.of("codex", "한글 서버", "codex:é"), everyByte);

        HookCall decoded = wire.decodeCall(new ByteArrayInputStream(wire.encode(call)));
        assertThat(decoded.arguments()).containsExactlyElementsOf(call.arguments());
        assertThat(decoded.stdin()).isEqualTo(everyByte);
        assertThat(wire.decodeCall(new ByteArrayInputStream(wire.encode(new HookCall(List.of(), new byte[0])))).stdin())
                .isEmpty();

        HookAnswer answer = new HookAnswer(2, "{\"a\":\"한글\"}\n".getBytes(StandardCharsets.UTF_8), everyByte);
        byte[] encoded = wire.encode(answer);
        HookAnswer back = wire.decodeAnswer(new ByteArrayInputStream(encoded), encoded.length);
        assertThat(back.exit()).isEqualTo(2);
        assertThat(back.stdout()).isEqualTo(answer.stdout());
        assertThat(back.stderr()).isEqualTo(everyByte);
    }

    private static byte[] call(int arguments, int firstArgumentLength, int stdinLength, int actualStdin) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(arguments);
        for (int i = 0; i < Math.min(arguments, 1); i++) {
            out.writeInt(firstArgumentLength);
            out.write(new byte[Math.clamp(firstArgumentLength, 0, 100)]);
        }
        out.writeInt(stdinLength);
        out.write(new byte[actualStdin]);
        return bytes.toByteArray();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2445")
    @Test
    @DisplayName("a request that lies about its sizes is refused before anything is allocated: too many words, a negative or huge length, a body that ends early, bytes after the end, a word that is no UTF-8")
    void refusesWhatIsOutsideTheLimits() throws IOException {
        byte[] tooManyArgs = call(Wire.MAX_ARGUMENTS + 1, 0, 0, 0);
        assertThatThrownBy(() -> wire.decodeCall(new ByteArrayInputStream(tooManyArgs))).isInstanceOf(IOException.class)
                .hasMessage("the call has an unusable number of words");
        byte[] negativeArgs = call(-1, 0, 0, 0);
        assertThatThrownBy(() -> wire.decodeCall(new ByteArrayInputStream(negativeArgs))).isInstanceOf(IOException.class)
                .hasMessage("the call has an unusable number of words");
        byte[] hugeArg = call(1, Wire.MAX_ARGUMENT_BYTES + 1, 0, 0);
        assertThatThrownBy(() -> wire.decodeCall(new ByteArrayInputStream(hugeArg)))
                .isInstanceOf(Wire.LimitExceededException.class).hasMessageContaining("a word of the call");
        byte[] maxIntStdin = call(0, 0, Integer.MAX_VALUE, 0);
        assertThatThrownBy(() -> wire.decodeCall(new ByteArrayInputStream(maxIntStdin)))
                .isInstanceOf(Wire.LimitExceededException.class).hasMessageContaining("the standard input of the call");
        byte[] overLimitStdin = call(0, 0, Wire.MAX_STDIN_BYTES + 1, 0);
        assertThatThrownBy(() -> wire.decodeCall(new ByteArrayInputStream(overLimitStdin)))
                .isInstanceOf(Wire.LimitExceededException.class).hasMessageContaining("the standard input of the call");
        byte[] negativeStdin = call(0, 0, -5, 0);
        assertThatThrownBy(() -> wire.decodeCall(new ByteArrayInputStream(negativeStdin))).isInstanceOf(IOException.class)
                .hasMessage("a length in the message is negative");
        byte[] truncatedStdin = call(0, 0, 10, 4);
        assertThatThrownBy(() -> wire.decodeCall(new ByteArrayInputStream(truncatedStdin))).isInstanceOf(IOException.class)
                .hasMessage("the message ends before its content");
        byte[] withTail = wire.encode(new HookCall(List.of("codex"), new byte[3]));
        byte[] longer = java.util.Arrays.copyOf(withTail, withTail.length + 1);
        assertThatThrownBy(() -> wire.decodeCall(new ByteArrayInputStream(longer))).isInstanceOf(IOException.class)
                .hasMessage("the call has bytes after its end");
        assertThatThrownBy(() -> wire.decodeCall(new ByteArrayInputStream(new byte[2]))).isInstanceOf(EOFException.class);
        byte[] noUtf8 = wire.encode(new HookCall(List.of("codex"), new byte[0]));
        noUtf8[2 * Integer.BYTES] = (byte) 0xFF;
        assertThatThrownBy(() -> wire.decodeCall(new ByteArrayInputStream(noUtf8))).isInstanceOf(CharacterCodingException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2446")
    @Test
    @DisplayName("the limit of the standard input is far above the largest attachment chunk (349528 characters) and the limit of the request holds the words and the lengths")
    void limitsAreSane() {
        assertThat(Wire.MAX_STDIN_BYTES).isGreaterThan(50 * 349_528);
        assertThat(Wire.MAX_REQUEST_BYTES).isGreaterThan(Wire.MAX_STDIN_BYTES);
        assertThat(Wire.MAX_ANSWER_STREAM_BYTES).isGreaterThanOrEqualTo(Wire.MAX_STDIN_BYTES);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7292")
    @Test
    @DisplayName("the limit of the answer body is what an answer whose standard output and standard error are both at their limit encodes to: the size of an encoded answer is the exit code, two lengths and the two outputs")
    void answerBodyLimitIsTheLargestAnswer() throws IOException {
        for (int[] sizes : new int[][] {{0, 0}, {5, 0}, {0, 7}, {300, 40}}) {
            byte[] body = wire.encode(new HookAnswer(1, new byte[sizes[0]], new byte[sizes[1]]));
            assertThat(body).hasSize(Integer.BYTES + Integer.BYTES + sizes[0] + Integer.BYTES + sizes[1]);
        }
        assertThat((long) Wire.MAX_ANSWER_BODY_BYTES)
                .isEqualTo(Integer.BYTES + Integer.BYTES + (long) Wire.MAX_ANSWER_STREAM_BYTES + Integer.BYTES
                        + Wire.MAX_ANSWER_STREAM_BYTES);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7293")
    @Test
    @DisplayName("a call or an answer beyond a limit is refused when it is encoded, before a byte is sent: too many words, a word, the standard input, the standard output or the standard error over its limit")
    void refusesToSendWhatIsOutsideTheLimits() throws IOException {
        assertThatThrownBy(() -> wire.encode(new HookCall(java.util.Collections.nCopies(Wire.MAX_ARGUMENTS + 1, "w"),
                new byte[0]))).isInstanceOf(IOException.class).hasMessageContaining("words");
        assertThatThrownBy(() -> wire.encode(new HookCall(List.of("w".repeat(Wire.MAX_ARGUMENT_BYTES + 1)), new byte[0])))
                .isInstanceOf(Wire.LimitExceededException.class).hasMessageContaining("a word of the call");
        assertThatThrownBy(() -> wire.encode(new HookCall(List.of("codex"), new byte[Wire.MAX_STDIN_BYTES + 1])))
                .isInstanceOf(Wire.LimitExceededException.class).hasMessageContaining("the standard input of the call");
        assertThatThrownBy(() -> wire.encode(new HookAnswer(0, new byte[Wire.MAX_ANSWER_STREAM_BYTES + 1], new byte[0])))
                .isInstanceOf(Wire.LimitExceededException.class).hasMessageContaining("the standard output of the answer");
        assertThatThrownBy(() -> wire.encode(new HookAnswer(0, new byte[0], new byte[Wire.MAX_ANSWER_STREAM_BYTES + 1])))
                .isInstanceOf(Wire.LimitExceededException.class).hasMessageContaining("the standard error of the answer");
        // at the limits the call is sent
        assertThat(wire.encode(new HookCall(java.util.Collections.nCopies(Wire.MAX_ARGUMENTS, "w".repeat(Wire.MAX_ARGUMENT_BYTES)),
                new byte[0]))).isNotEmpty();
    }

    /** The start of an answer body: the exit code and the length of the standard output, with no content after them. */
    private static byte[] answerHead(int stdoutLength) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(0);
        out.writeInt(stdoutLength);
        return bytes.toByteArray();
    }

    /** A body that fails the test when it is read: a refusal by the declared length reads nothing. */
    private static InputStream unreadable() {
        return new InputStream() {
            @Override
            public int read() {
                throw new AssertionError("the body was read");
            }
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7294")
    @Test
    @DisplayName("an answer body declared at the limit is read, one byte over it is refused as too large before a byte is read; a body of unknown length is read")
    void answerBodyAtAndOverTheLimit() throws IOException {
        byte[] small = wire.encode(new HookAnswer(0, new byte[] {1}, new byte[] {2}));
        assertThat(wire.decodeAnswer(new ByteArrayInputStream(small), Wire.MAX_ANSWER_BODY_BYTES).stdout()).containsExactly(1);
        assertThat(wire.decodeAnswer(new ByteArrayInputStream(small), -1).stderr()).containsExactly(2);

        assertThatThrownBy(() -> wire.decodeAnswer(unreadable(), Wire.MAX_ANSWER_BODY_BYTES + 1L))
                .isInstanceOf(Wire.LimitExceededException.class)
                .hasMessageContaining(String.valueOf(Wire.MAX_ANSWER_BODY_BYTES + 1L))
                .hasMessageContaining(String.valueOf(Wire.MAX_ANSWER_BODY_BYTES));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7295")
    @Test
    @DisplayName("a standard output one byte over its limit, in a body whose declared length holds it, is refused as too large before its content is read; an output longer than the rest of the declared body is a malformed answer, not a large one")
    void answerOutputOverTheLimit() {
        int over = Wire.MAX_ANSWER_STREAM_BYTES + 1;
        long holdsIt = Integer.BYTES + Integer.BYTES + (long) over + Integer.BYTES;
        assertThatThrownBy(() -> wire.decodeAnswer(new ByteArrayInputStream(answerHead(over)), holdsIt))
                .isInstanceOf(Wire.LimitExceededException.class)
                .hasMessageContaining("standard output")
                .hasMessageContaining(String.valueOf(Wire.MAX_ANSWER_STREAM_BYTES));
        assertThatThrownBy(() -> wire.decodeAnswer(new ByteArrayInputStream(answerHead(over)), -1))
                .isInstanceOf(Wire.LimitExceededException.class);

        assertThatThrownBy(() -> wire.decodeAnswer(new ByteArrayInputStream(answerHead(100)), 20))
                .isInstanceOf(EOFException.class)
                .isNotInstanceOf(Wire.LimitExceededException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2443")
    @Test
    @DisplayName("two answers with the same exit code and the same bytes are equal and have one hash code, others are not; the text names the bytes")
    void anAnswerIsAValue() {
        HookAnswer a1 = new HookAnswer(0, new byte[] {4, 5}, new byte[] {6});
        HookAnswer a2 = new HookAnswer(0, new byte[] {4, 5}, new byte[] {6});
        HookAnswer a3 = new HookAnswer(2, new byte[] {4, 5}, new byte[] {7});
        assertThat(a1).isEqualTo(a2).hasSameHashCodeAs(a2).isNotEqualTo(a3);
        assertThat(a1.toString()).contains("[4, 5]", "[6]");
    }
}
