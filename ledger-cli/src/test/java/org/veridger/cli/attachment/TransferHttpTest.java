// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.attestation.ProductVersion;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;

/**
 * CMP-11: the answers of a transfer that no server of the tests gives: an interrupted send and an error body that cannot be
 * read. Both end as a failure of the transfer or a refusal without a code, never as a missing answer.
 */
class TransferHttpTest {

    private static final URI BASE = URI.create("http://127.0.0.1:1");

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
                    () -> TransferHttp.send(client, request, BASE));

            assertThat(failed.code()).isEqualTo(ErrorCode.ATTACHMENTS_TRANSFER_FAILED);
            assertThat(failed.arguments()).containsExactly(BASE.toString(), "interrupted");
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

        FailureException refused = catchThrowableOfType(FailureException.class, () -> TransferHttp.send(client, request, BASE));

        assertThat(refused.code()).isEqualTo(ErrorCode.ATTACHMENTS_TRANSFER_REFUSED);
        assertThat(refused.arguments()).containsExactly(BASE.toString(), "400", "-");
    }
}
