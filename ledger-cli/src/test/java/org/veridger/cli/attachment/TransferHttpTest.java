// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.attestation.ProductVersion;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.UsageException;
import tools.jackson.databind.json.JsonMapper;

/**
 * CMP-11: the answers of a transfer that no server of the tests gives: an interrupted send and an error body that cannot be
 * read. Both end as a failure of the transfer or a refusal without a code, never as a missing answer.
 */
class TransferHttpTest {

    private static final URI BASE = URI.create("http://127.0.0.1:1");
    private static final TransferHttp TRANSFER = new TransferHttp(JsonMapper.builder().build());

    private static HttpResponse<InputStream> answer(int status, InputStream body) {
        HttpResponse<InputStream> response = mock();
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        return response;
    }

    @Test
    @DisplayName("CMP-11 an interrupted send is a failed transfer named interrupted, and the thread keeps its interrupt")
    void anInterruptedSendFails() throws Exception {
        HttpClient client = mock(HttpClient.class);
        when(client.send(any(HttpRequest.class), any())).thenThrow(new InterruptedException("stop"));
        HttpRequest request = TransferHttp.request(TransferHttp.at(BASE, TransferHttp.DOWNLOAD_PATH)).build();
        try {
            FailureException failed = catchThrowableOfType(FailureException.class,
                    () -> TRANSFER.send(client, request, BASE));

            assertThat(failed.code()).isEqualTo(ErrorCode.ATTACHMENTS_TRANSFER_FAILED);
            assertThat(failed.arguments()).containsExactly(BASE.toString(), "interrupted");
            assertThat(failed.getCause()).isInstanceOf(InterruptedException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        assertThat(request.headers().firstValue(TransferHttp.CLIENT_VERSION_HEADER))
                .contains(ProductVersion.current().text());
    }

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
        HttpClient client = mock(HttpClient.class);
        when(client.send(any(HttpRequest.class), any())).thenAnswer(invocation -> response);
        HttpRequest request = TransferHttp.request(TransferHttp.at(BASE, TransferHttp.DOWNLOAD_PATH)).build();

        FailureException refused = catchThrowableOfType(FailureException.class, () -> TRANSFER.send(client, request, BASE));

        assertThat(refused.code()).isEqualTo(ErrorCode.ATTACHMENTS_TRANSFER_REFUSED);
        assertThat(refused.arguments()).containsExactly(BASE.toString(), "400", "-");
    }

    @Test
    @DisplayName("transport IOException is wrapped as ATTACHMENTS_TRANSFER_FAILED preserving the original IOException cause")
    void anIoFailurePreservesCause() throws Exception {
        HttpClient client = mock(HttpClient.class);
        IOException root = new IOException("connection reset");
        when(client.send(any(HttpRequest.class), any())).thenThrow(root);
        HttpRequest request = TransferHttp.request(TransferHttp.at(BASE, TransferHttp.DOWNLOAD_PATH)).build();

        FailureException failed = catchThrowableOfType(FailureException.class,
                () -> TRANSFER.send(client, request, BASE));

        assertThat(failed.code()).isEqualTo(ErrorCode.ATTACHMENTS_TRANSFER_FAILED);
        assertThat(failed.arguments()).containsExactly(BASE.toString(), "IOException");
        assertThat(failed.getCause()).isSameAs(root);
    }

    @Test
    @DisplayName("AttachmentsPrepareCommand.parsePath preserves InvalidPathException cause on UsageException")
    void parsePathPreservesInvalidPathCause() {
        assertThatThrownBy(() -> AttachmentsPrepareCommand.parsePath("bad\u0000path"))
                .isInstanceOfSatisfying(UsageException.class, e -> {
                    assertThat(e.code()).isEqualTo(ErrorCode.ATTACHMENTS_FILE_INVALID);
                    assertThat(e.getCause()).isInstanceOf(InvalidPathException.class);
                });
    }

    private static FailureException refusalOf(int status, String body) throws Exception {
        HttpResponse<InputStream> response = answer(status, new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
        HttpClient client = mock(HttpClient.class);
        when(client.send(any(HttpRequest.class), any())).thenAnswer(invocation -> response);
        HttpRequest request = TransferHttp.request(TransferHttp.at(BASE, TransferHttp.UPLOAD_PATH)).build();
        return catchThrowableOfType(FailureException.class, () -> TRANSFER.send(client, request, BASE));
    }

    @Test
    @DisplayName("the code of a refusal is the top-level code of its JSON body, whatever the layout: an escaped key, a nested code before it, white space and line breaks")
    void theCodeIsReadAsJson() throws Exception {
        FailureException refused = refusalOf(409,
                "{ \"errors\" : [ { \"code\" : \"NESTED\" } ],\n  \"\\u0063ode\"\n:\n\"ARTIFACT_BUSY\" }");

        assertThat(refused.code()).isEqualTo(ErrorCode.ATTACHMENTS_TRANSFER_REFUSED);
        assertThat(refused.arguments()).containsExactly(BASE.toString(), "409", "ARTIFACT_BUSY");
    }

    @Test
    @DisplayName("the refusal of another major version names the server major of its problem document, also under an escaped key")
    void theServerMajorIsReadAsJson() throws Exception {
        FailureException refused = refusalOf(400, "{\"type\":\"about:blank\",\"code\":\"CLIENT_VERSION_UNSUPPORTED\","
                + "\"detail\":\"use \\\"serverMajor\\\": 99\",\"\\u0073erverMajor\" : 18}");

        assertThat(refused.code()).isEqualTo(ErrorCode.CLIENT_VERSION_UNSUPPORTED);
        assertThat(refused.arguments()).containsExactly(BASE.toString(), ProductVersion.current().text(), "18");
    }

    @Test
    @DisplayName("a refusal whose body is no JSON object, or whose code is no token of the server, is a refusal without a code")
    void aBodyWithoutAUsableCodeIsARefusalWithoutCode() throws Exception {
        for (String body : new String[] {"<html>busy</html>", "[\"ARTIFACT_BUSY\"]", "{\"code\":\"artifact busy\"}",
                "{\"code\":7}", "{\"code\":\"" + "A".repeat(TransferHttp.MAX_ANSWER_BYTES) + "\"}"}) {
            assertThat(refusalOf(409, body).arguments()).as(body.length() > 80 ? "an oversized body" : body)
                    .containsExactly(BASE.toString(), "409", "-");
        }
    }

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
}
