// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.page;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.resource.HttpResource;
import org.springframework.web.servlet.resource.PathResourceResolver;
import org.springframework.web.servlet.resource.ResourceResolverChain;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** Which form of a file a browser gets for its {@code Accept-Encoding} (RFC 9110, sections 12.4.2 and 12.5.3). */
@VeridgerKind("UNIT")
class AcceptedEncodingResolverTest {

    @TempDir
    private Path folder;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8969")
    @ParameterizedTest(name = "[{0}] -> {1}")
    @CsvSource(delimiter = '|', nullValues = "-", value = {
            "br;q=0;                   | -",
            "br;foo=1;q=0              | -",
            "br;q=0;foo=1              | -",
            "br;Q=0                    | -",
            "br, br;q=0                | -",
            "br;q=0, br                | -",
            "br;q=.0                   | -",
            "br;q=invalid              | -",
            "br;q=                     | -",
            "br;q=1.5                  | -",
            "br;q=0.0001               | -",
            "*;q=0                     | -",
            "identity;q=1, br;q=0.5    | -",
            "br;q=0.5, *;q=1, gzip;q=0 | -",
            "identity                  | -",
            "br                        | br",
            "BR;q=1.000                | br",
            "br;q=0.001                | br",
            "gzip, br                  | br",
            "*                         | br",
            "br;q=0, *                 | gzip",
            "br;q=0.1, gzip;q=1.0      | gzip",
            "br, br;q=0.2, gzip;q=0.5  | gzip",
            "identity;q=0.5, br;q=0.5  | br"})
    @DisplayName("a coding is sent by its weight, one refused or with a broken weight is not, and of equal weights brotli first")
    void aCodingIsTakenByItsWeight(String accepted, @Nullable String coding) throws IOException {
        assertThat(sent(accepted)).isEqualTo(coding);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8970")
    @ParameterizedTest(name = "[{0}] [{1}] -> {2}")
    @CsvSource(delimiter = '|', nullValues = "-", value = {
            "deflate | br     | br",
            "br      | br;q=0 | -",
            "-       | -      | -"})
    @DisplayName("all the Accept-Encoding lines are read together, and without one the file is sent as it is")
    void everyLineIsRead(@Nullable String first, @Nullable String second, @Nullable String coding) throws IOException {
        assertThat(sent(first, second)).isEqualTo(coding);
    }

    /** The coding of what is sent for a script that has both compressed forms, null for the file as it is. */
    private @Nullable String sent(@Nullable String... lines) throws IOException {
        for (String name : List.of("a.js", "a.js.br", "a.js.gz")) {
            Files.writeString(folder.resolve(name), name);
        }
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/a.js");
        for (String line : lines) {
            if (line != null) {
                request.addHeader(HttpHeaders.ACCEPT_ENCODING, line);
            }
        }
        Resource resource = Objects.requireNonNull(
                new AcceptedEncodingResolver().resolveResource(request, "a.js",
                        List.of(new FileSystemResource(folder + "/")), new FileAsItIs()));
        return resource instanceof HttpResource encoded
                ? encoded.getResponseHeaders().getFirst(HttpHeaders.CONTENT_ENCODING) : null;
    }

    /** The rest of the chain: the file itself. */
    private static final class FileAsItIs implements ResourceResolverChain {

        private final PathResourceResolver files = new PathResourceResolver();

        @Override
        public @Nullable Resource resolveResource(@Nullable HttpServletRequest request, String requestPath,
                List<? extends Resource> locations) {
            return files.resolveResource(request, requestPath, locations, this);
        }

        @Override
        public @Nullable String resolveUrlPath(String resourcePath, List<? extends Resource> locations) {
            return files.resolveUrlPath(resourcePath, locations, this);
        }
    }
}
