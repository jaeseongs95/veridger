// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.BackOffExecution;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.ProductVersion;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.UsageException;
import org.veridger.commandline.testing.Calls;
import tools.jackson.databind.json.JsonMapper;

/**
 * CMP-11: the answers of a transfer that no server of the tests gives: an interrupted send and an error body that cannot be
 * read. Both end as a failure of the transfer or a refusal without a code, never as a missing answer.
 */
@VeridgerKind("UNIT")
class TransferHttpTest {

    private static final URI BASE = URI.create("http://127.0.0.1:1");

    /** The transfer over {@code client}, which waits for nothing before it sends a chunk again. */
    private static TransferHttp over(HttpClient client) {
        return over(client, new ArrayList<>());
    }

    /** As {@link #over(HttpClient)}; how long it would wait is added to {@code waits}. */
    private static TransferHttp over(HttpClient client, List<Duration> waits) {
        return new TransferHttp(JsonMapper.builder().build(), client, RecordingBackOff.of(waits, 0));
    }

    private static HttpResponse<InputStream> answer(int status, InputStream body) {
        HttpResponse<InputStream> response = mock();
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        return response;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWRD04")
    @Test
    @DisplayName("the transfers of the product send a chunk that was not taken three more times, 1, 2 and 4 seconds apart")
    void theProductWiresTheWaitsOfABusyChunk() {
        try (HttpClient client = mock(HttpClient.class)) {
            TransferHttp product = new TransferConfiguration().transferHttp(JsonMapper.builder().build(), client);
            BackOff configured = Objects.requireNonNull((BackOff) ReflectionTestUtils.getField(product, "busyWaits"));
            BackOffExecution waits = configured.start();

            assertThat(Stream.generate(waits::nextBackOff).limit(4)).containsExactly(1_000L, 2_000L, 4_000L, BackOffExecution.STOP);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6258")
    @Test
    @DisplayName("CMP-11 an interrupted send is a failed transfer named interrupted, and the thread keeps its interrupt")
    void anInterruptedSendFails() throws Exception {
        try (HttpClient client = mock(HttpClient.class)) {
            when(client.send(any(HttpRequest.class), any())).thenThrow(new InterruptedException("stop"));
            HttpRequest request = TransferHttp.request(TransferHttp.at(BASE, TransferHttp.DOWNLOAD_PATH)).build();
            boolean interrupted;
            try {
                FailureException failed = catchThrowableOfType(FailureException.class,
                        () -> over(client).send(request, BASE).close());

                assertThat(failed.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_FAILED);
                assertThat(failed.arguments()).containsExactly(BASE.toString(), "interrupted");
                assertThat(failed.getCause()).isInstanceOf(InterruptedException.class);
            } finally {
                // read and cleared here, so that the interrupt of this test never reaches another one
                interrupted = Thread.interrupted();
            }
            assertThat(interrupted).isTrue();
            assertThat(request.headers().firstValue(TransferHeader.CLIENT_VERSION.wireName()))
                    .contains(ProductVersion.current().text());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6259")
    @Test
    @DisplayName("CMP-11 a refusal whose body cannot be read is a refusal without a code, not a version refusal")
    void anUnreadableErrorBodyIsARefusalWithoutCode() throws Exception {
        InputStream unreadable = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("reset");
            }
        };
        HttpResponse<InputStream> response = answer(400, unreadable);
        try (HttpClient client = mock(HttpClient.class)) {
            when(client.send(any(HttpRequest.class), any())).thenAnswer(_ -> response);
            HttpRequest request = TransferHttp.request(TransferHttp.at(BASE, TransferHttp.DOWNLOAD_PATH)).build();

            FailureException refused = catchThrowableOfType(FailureException.class, () -> over(client).send(request, BASE).close());

            assertThat(refused.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_REFUSED);
            assertThat(refused.arguments()).containsExactly(BASE.toString(), "400", "-");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6260")
    @Test
    @DisplayName("transport IOException is wrapped as ATTACHMENTS_TRANSFER_FAILED preserving the original IOException cause")
    void anIoFailurePreservesCause() throws Exception {
        try (HttpClient client = mock(HttpClient.class)) {
            IOException root = new IOException("connection reset");
            when(client.send(any(HttpRequest.class), any())).thenThrow(root);
            HttpRequest request = TransferHttp.request(TransferHttp.at(BASE, TransferHttp.DOWNLOAD_PATH)).build();

            FailureException failed = catchThrowableOfType(FailureException.class,
                    () -> over(client).send(request, BASE).close());

            assertThat(failed.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_FAILED);
            assertThat(failed.arguments()).containsExactly(BASE.toString(), "IOException");
            assertThat(failed.getCause()).isSameAs(root);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6261")
    @Test
    @DisplayName("AttachmentsPrepareCommand.parsePath preserves InvalidPathException cause on UsageException")
    void parsePathPreservesInvalidPathCause() {
        assertThatThrownBy(() -> AttachmentsPrepareCommand.parsePath(Calls.silent(), "bad\u0000path"))
                .isInstanceOfSatisfying(UsageException.class, e -> {
                    assertThat(e.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_FILE_INVALID);
                    assertThat(e.getCause()).isInstanceOf(InvalidPathException.class);
                });
    }

    private static FailureException refusalOf(int status, String body) throws Exception {
        HttpResponse<InputStream> response = answer(status, new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
        try (HttpClient client = mock(HttpClient.class)) {
            when(client.send(any(HttpRequest.class), any())).thenAnswer(_ -> response);
            HttpRequest request = TransferHttp.request(TransferHttp.at(BASE, TransferHttp.UPLOAD_PATH)).build();
            return catchThrowableOfType(FailureException.class, () -> over(client).send(request, BASE).close());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7170")
    @Test
    @DisplayName("the code of a refusal is the top-level code of its JSON body, whatever the layout: an escaped key, a nested code before it, white space and line breaks")
    void theCodeIsReadAsJson() throws Exception {
        FailureException refused = refusalOf(409,
                "{ \"errors\" : [ { \"code\" : \"NESTED\" } ],\n  \"\\u0063ode\"\n:\n\"ARTIFACT_BUSY\" }");

        assertThat(refused.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_REFUSED);
        assertThat(refused.arguments()).containsExactly(BASE.toString(), "409", "ARTIFACT_BUSY");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7171")
    @Test
    @DisplayName("the refusal of another major version names the server major of its problem document, also under an escaped key")
    void theServerMajorIsReadAsJson() throws Exception {
        FailureException refused = refusalOf(400, "{\"type\":\"about:blank\",\"code\":\"CLIENT_VERSION_UNSUPPORTED\","
                + "\"detail\":\"use \\\"serverMajor\\\": 99\",\"\\u0073erverMajor\" : 18}");

        assertThat(refused.code()).isEqualTo(ClientErrorCode.CLIENT_VERSION_UNSUPPORTED);
        assertThat(refused.arguments()).containsExactly(BASE.toString(), ProductVersion.current().text(), "18");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7172")
    @Test
    @DisplayName("a refusal whose body is no JSON object, or whose code is no token of the server, is a refusal without a code")
    void aBodyWithoutAUsableCodeIsARefusalWithoutCode() throws Exception {
        for (String body : new String[] {"<html>busy</html>", "[\"ARTIFACT_BUSY\"]", "{\"code\":\"artifact busy\"}",
                "{\"code\":7}", "{\"code\":\"" + "A".repeat(TransferHttp.MAX_ANSWER_BYTES) + "\"}"}) {
            assertThat(refusalOf(409, body).arguments()).as(body.length() > 80 ? "an oversized body" : body)
                    .containsExactly(BASE.toString(), "409", "-");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7173")
    @Test
    @DisplayName("two chunks are equal when their bytes are, any other difference tells them apart, and the text of a chunk"
            + " gives the number of its bytes, never the bytes")
    void aChunkIsComparedByItsBytesAndItsTextHidesThem() {
        TransferHttp.Chunk chunk = new TransferHttp.Chunk("uploadId", "u1", 3, "secret".getBytes(StandardCharsets.UTF_8));
        TransferHttp.Chunk sameBytes = new TransferHttp.Chunk("uploadId", "u1", 3,
                "secret".getBytes(StandardCharsets.UTF_8));

        assertThat(sameBytes).isEqualTo(chunk).hasSameHashCodeAs(chunk);
        for (TransferHttp.Chunk other : new TransferHttp.Chunk[] {
                new TransferHttp.Chunk("uploadId", "u1", 3, "secreT".getBytes(StandardCharsets.UTF_8)),
                new TransferHttp.Chunk("uploadId", "u1", 4, chunk.data()),
                new TransferHttp.Chunk("uploadId", "u2", 3, chunk.data()),
                new TransferHttp.Chunk("ingestId", "u1", 3, chunk.data())}) {
            assertThat(other).as(other.toString()).isNotEqualTo(chunk);
        }
        Object theBytesAlone = chunk.data();
        assertThat(chunk).isNotEqualTo(theBytesAlone);
        assertThat(chunk).hasToString("Chunk[uploadId=u1, sequence=3, bytes=6]");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7174")
    @Test
    @DisplayName("an answer that is not UTF-8 is a failed transfer with the decoding failure as its cause, never text with replacement characters")
    void anAnswerThatIsNotUtf8Fails() {
        InputStream broken = new ByteArrayInputStream(new byte[] { '{', (byte) 0xC3, '(', '}' });

        FailureException failed;
        try (HttpClient client = mock(HttpClient.class)) {
            failed = catchThrowableOfType(FailureException.class, () -> over(client).text(BASE, broken));
        }

        assertThat(failed.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_FAILED);
        assertThat(failed.arguments()).containsExactly(BASE.toString(), "AnswerNotUtf8");
        assertThat(failed.getCause()).isInstanceOf(CharacterCodingException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7175")
    @Test
    @DisplayName("a field of the multipart body of a chunk takes only a plain name and a value without quote or line break")
    void aFieldOfAChunkIsWrittenOnlyWhenItCannotEndItsPart() {
        ByteArrayOutputStream form = new ByteArrayOutputStream();
        TransferHttp.field(form, "b", "sequence", "12");
        assertThat(form.toString(StandardCharsets.UTF_8))
                .isEqualTo("--b\r\nContent-Disposition: form-data; name=\"sequence\"\r\n\r\n12\r\n");

        for (String[] field : new String[][] { { "name\"x", "1" }, { "seq\r\nX-Injected: 1", "1" }, { "sequence", "1\r\n--b" },
                { "sequence", "" } }) {
            assertThatThrownBy(() -> TransferHttp.field(new ByteArrayOutputStream(), "b", field[0], field[1]))
                    .as(field[0]).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7176")
    @Test
    @DisplayName("a chunk whose staged file id could end a part of the body is refused before anything is sent")
    void aChunkWithAnUnsendableIdIsNeverSent() throws Exception {
        try (HttpClient client = mock(HttpClient.class)) {
            TransferHttp.Chunk chunk = new TransferHttp.Chunk("ingestId", "id\r\n--x", 0, new byte[] { 1 });

            FailureException failed = catchThrowableOfType(FailureException.class,
                    () -> over(client).sendChunk(BASE, TransferHttp.TEST_INGEST_PATH, "t.s", chunk, Object.class));

            assertThat(failed.arguments()).containsExactly(BASE.toString(), "InvalidStagedFileId");
            verify(client, never()).send(any(HttpRequest.class), any());
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7177")
    @Test
    @DisplayName("a chunk is sent again after a server failure and after a busy refusal, 1, 2 and 4 seconds apart, from the status and code of the answer; a failure or a busy server that lasts ends after four tries, and any other refusal at once")
    void aChunkIsSentAgainByTheKindOfTheAnswer() throws Exception {
        TransferHttp.Chunk chunk = new TransferHttp.Chunk("uploadId", "u1", 0, new byte[] { 1 });
        List<Duration> waits = new ArrayList<>();
        try (HttpClient client = mock(HttpClient.class);
                HttpClient refusing = mock(HttpClient.class);
                HttpClient failing = mock(HttpClient.class);
                HttpClient busy = mock(HttpClient.class)) {
            when(client.send(any(HttpRequest.class), any())).thenAnswer(_ -> answer(503, empty()))
                    .thenAnswer(_ -> answer(409, body("{\"code\":\"ARTIFACT_BUSY\"}")))
                    .thenAnswer(_ -> answer(200, body("{\"sequence\":0}")));

            assertThat(over(client, waits).sendChunk(BASE, TransferHttp.UPLOAD_PATH, "t.s", chunk, Acknowledgement.class).sequence())
                    .isZero();
            verify(client, times(3)).send(any(HttpRequest.class), any());
            assertThat(waits).containsExactly(Duration.ofSeconds(1), Duration.ofSeconds(2));

            when(refusing.send(any(HttpRequest.class), any())).thenAnswer(_ -> answer(409, body("{\"code\":\"OTHER\"}")));
            FailureException refused = failureOfAChunk(over(refusing, waits), chunk);
            assertThat(refused.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_REFUSED);
            assertThat(refused.arguments()).containsExactly(BASE.toString(), "409", "OTHER");
            verify(refusing, times(1)).send(any(HttpRequest.class), any());
            assertThat(waits).as("a refusal is not waited for").hasSize(2);

            waits.clear();
            when(failing.send(any(HttpRequest.class), any())).thenAnswer(_ -> answer(502, empty()));
            FailureException failed = failureOfAChunk(over(failing, waits), chunk);
            assertThat(failed.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_FAILED);
            assertThat(failed.arguments()).containsExactly(BASE.toString(), "HTTP 502");
            verify(failing, times(4)).send(any(HttpRequest.class), any());
            assertThat(waits).containsExactly(Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(4));

            waits.clear();
            when(busy.send(any(HttpRequest.class), any())).thenAnswer(_ -> answer(409, body("{\"code\":\"ARTIFACT_BUSY\"}")));
            FailureException stillBusy = failureOfAChunk(over(busy, waits), chunk);
            assertThat(stillBusy.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_BUSY);
            assertThat(stillBusy.arguments()).containsExactly(BASE.toString(), "4");
            assertThat(stillBusy.getCause()).isInstanceOfSatisfying(FailureException.class,
                    cause -> assertThat(cause.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_REFUSED));
            verify(busy, times(4)).send(any(HttpRequest.class), any());
            assertThat(waits).containsExactly(Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(4));
        }
    }

    private static FailureException failureOfAChunk(TransferHttp transfer, TransferHttp.Chunk chunk) {
        return catchThrowableOfType(FailureException.class,
                () -> transfer.sendChunk(BASE, TransferHttp.UPLOAD_PATH, "t.s", chunk, Acknowledgement.class));
    }

    /** The acknowledgement of a chunk, as the tests read it. */
    record Acknowledgement(Long sequence) {
    }

    private static InputStream body(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    private static InputStream empty() {
        return new ByteArrayInputStream(new byte[0]);
    }
}
