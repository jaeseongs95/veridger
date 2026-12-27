// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import javax.net.ssl.SSLSession;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class HostUpdateHealthProbeTest {

    private static HttpResponse<InputStream> response(int status, String body) {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        return new HttpResponse<>() {
            @Override
            public int statusCode() {
                return status;
            }

            @Override
            public HttpRequest request() {
                return HttpRequest.newBuilder(URI.create("http://127.0.0.1:8765/healthz")).GET().build();
            }

            @Override
            public Optional<HttpResponse<InputStream>> previousResponse() {
                return Optional.empty();
            }

            @Override
            public java.net.http.HttpHeaders headers() {
                return java.net.http.HttpHeaders.of(java.util.Map.of(), (_, _) -> true);
            }

            @Override
            public InputStream body() {
                return new ByteArrayInputStream(bytes);
            }

            @Override
            public Optional<SSLSession> sslSession() {
                return Optional.empty();
            }

            @Override
            public URI uri() {
                return URI.create("http://127.0.0.1:8765/healthz");
            }

            @Override
            public HttpClient.Version version() {
                return HttpClient.Version.HTTP_1_1;
            }
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7401")
    @Test
    @DisplayName("probe returns healthy on HTTP 200 containing status UP and targets loopback only")
    void healthyOnLoopbackUp() throws Exception {
        HttpClient client = mock(HttpClient.class);
        when(client.followRedirects()).thenReturn(HttpClient.Redirect.NEVER);
        HttpResponse<InputStream> up = response(200, "{\"status\" : \"UP\"}");
        when(client.send(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any()))
                .thenReturn(up);

        try (SystemHostUpdateHealthProbe probe = new SystemHostUpdateHealthProbe(client, Duration.ofSeconds(2))) {
            HostUpdateHealthProbe.ProbeResult result = probe.probe(8765);
            assertThat(result.up()).isTrue();
        }

        ArgumentCaptor<HttpRequest> requestCaptor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(client).send(requestCaptor.capture(), any());
        assertThat(requestCaptor.getValue().uri()).isEqualTo(URI.create("http://127.0.0.1:8765/healthz"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7402")
    @Test
    @DisplayName("probe rejects non-200 status, DOWN body, and network errors")
    void rejectsNonUpResponsesAndErrors() throws Exception {
        HttpClient client = mock(HttpClient.class);
        when(client.followRedirects()).thenReturn(HttpClient.Redirect.NEVER);
        when(client.send(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any()))
                .thenReturn(response(503, "{\"status\":\"UP\"}"))
                .thenReturn(response(200, "{\"status\":\"DOWN\"}"))
                .thenReturn(response(200, "{\"components\":{\"ping\":{\"status\":\"UP\"}},\"status\":\"DOWN\"}"))
                .thenThrow(new IOException("refused"))
                .thenThrow(new IllegalArgumentException("For input string: \"99999999999999999999\""));

        try (SystemHostUpdateHealthProbe probe = new SystemHostUpdateHealthProbe(client, Duration.ofSeconds(2))) {
            for (String reason : List.of("HTTP 503", "the answer was not UP", "the answer was not UP", "no answer (IOException)",
                    "invalid answer (IllegalArgumentException)")) {
                assertThat(probe.probe(8765)).isEqualTo(new HostUpdateHealthProbe.ProbeResult(false, reason));
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7403")
    @Test
    @DisplayName("probe truncates oversized bodies safely and rejects redirecting clients or invalid ports")
    void enforcesSafetyLimits() throws Exception {
        HttpClient client = mock(HttpClient.class);
        when(client.followRedirects()).thenReturn(HttpClient.Redirect.NEVER);
        String largeDown = "x".repeat(SystemHostUpdateHealthProbe.MAX_BODY_BYTES + 1024) + "{\"status\":\"UP\"}";
        when(client.send(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any()))
                .thenReturn(response(200, largeDown));

        try (SystemHostUpdateHealthProbe probe = new SystemHostUpdateHealthProbe(client, Duration.ofSeconds(2))) {
            assertThat(probe.probe(8765).up()).isFalse();
            assertThatThrownBy(() -> probe.probe(0)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageStartingWith("port must be between ");
            assertThatThrownBy(() -> probe.probe(70_000)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageStartingWith("port must be between ");
        }

        try (HttpClient redirecting = mock(HttpClient.class)) {
            when(redirecting.followRedirects()).thenReturn(HttpClient.Redirect.ALWAYS);
            assertThatThrownBy(() -> new SystemHostUpdateHealthProbe(redirecting, Duration.ofSeconds(2)))
                    .isInstanceOf(IllegalArgumentException.class).hasMessage("httpClient must use Redirect.NEVER");
        }
    }
}
