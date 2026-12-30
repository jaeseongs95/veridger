// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** What a {@link ResidentConnection} makes of the bytes of an answer that the clients of the JDK would not let through. */
@VeridgerKind("INT")
class ResidentConnectionTest {

    private static final String CHUNKED = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n";
    private static final String TOO_LONG = "x".repeat(ResidentConnection.MAX_HEAD_BYTES);

    /** What is done with the connection once the head of the answer is read. */
    @FunctionalInterface
    private interface Reading {
        void of(InputStream body) throws IOException;
    }

    /** Has a program of the loopback answer with these bytes, and reads the answer. */
    private static void answered(String answer, Reading reading) throws IOException {
        try (ServerSocket program = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            CompletableFuture<Void> written;
            try (ResidentConnection connection = ResidentConnection.to(program.getLocalPort(), 0, 0)) {
                written = CompletableFuture.runAsync(() -> write(program, answer));
                connection.send("GET", "/", Map.of(), new byte[0]);
                reading.of(connection.body());
            }
            written.join();
        }
    }

    /** Reads the request before it answers: a connection that is closed with bytes unread is reset, and its answer is lost with it. */
    private static void write(ServerSocket program, String answer) {
        try (Socket taken = program.accept();
                BufferedReader request = new BufferedReader(new InputStreamReader(taken.getInputStream(), StandardCharsets.US_ASCII))) {
            String line = request.readLine();
            while (line != null && !line.isEmpty()) {
                line = request.readLine();
            }
            taken.getOutputStream().write(answer.getBytes(StandardCharsets.ISO_8859_1));
            taken.shutdownOutput();
        } catch (IOException ended) {
            // the reader refuses the answer and ends the connection while the rest of it is still being sent
            assertThat(answer).contains(TOO_LONG);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10316")
    @ParameterizedTest
    @ValueSource(strings = {"HTTP/1.1 200 OK\r\nName: %s\r\n\r\n", CHUNKED + "1;%s\r\na\r\n0\r\n\r\n",
        CHUNKED + "1\r\na\r\n0\r\n%s\r\n\r\n"})
    @DisplayName("an answer whose headers, chunk extension or trailers go on beyond the bound is refused and not kept in memory")
    void aHeadWithoutEndIsRefused(String answer) {
        assertThatThrownBy(() -> answered(answer.formatted(TOO_LONG), InputStream::readAllBytes)).isInstanceOf(IOException.class)
                .hasMessageContaining("larger than " + ResidentConnection.MAX_HEAD_BYTES);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10317")
    @Test
    @DisplayName("chunks are read up to the last one, each with a bound of its own, and a range outside the array is refused even when no "
            + "byte is asked for or left")
    void chunksAreReadIntoTheRangeThatIsGiven() throws IOException {
        String extension = ";" + "x".repeat(ResidentConnection.MAX_HEAD_BYTES / 2);
        String chunk = "1" + extension + "\r\na\r\n";
        answered(CHUNKED + chunk.repeat(3) + "0\r\nTrailer: value\r\n\r\n", body -> {
            byte[] bytes = new byte[2];
            assertThatExceptionOfType(IndexOutOfBoundsException.class)
                    .isThrownBy(() -> assertThat(body.read(bytes, 3, 0)).isZero());
            assertThat(body.readAllBytes()).asString(StandardCharsets.ISO_8859_1).isEqualTo("aaa");
            assertThatExceptionOfType(IndexOutOfBoundsException.class)
                    .isThrownBy(() -> assertThat(body.read(bytes, 1, 2)).isZero());
            assertThat(body.read(bytes, 0, 2)).isEqualTo(-1);
        });
    }
}
