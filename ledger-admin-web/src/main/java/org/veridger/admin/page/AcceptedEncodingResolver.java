// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.page;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.web.servlet.resource.EncodedResourceResolver;
import org.springframework.web.servlet.resource.ResourceResolverChain;

/**
 * Sends the compressed file that the build wrote beside a file. {@link EncodedResourceResolver} takes the codings in the
 * order the browser names them and also one refused with {@code q=0}, so it is given the codings that the browser takes, in
 * its own order: brotli before gzip.
 */
class AcceptedEncodingResolver extends EncodedResourceResolver {

    @Override
    protected @Nullable Resource resolveResourceInternal(@Nullable HttpServletRequest request, String requestPath,
            List<? extends Resource> locations, ResourceResolverChain chain) {
        return super.resolveResourceInternal(request == null ? null : accepting(request), requestPath, locations, chain);
    }

    private HttpServletRequest accepting(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.ACCEPT_ENCODING);
        String taken = header == null ? "" : getContentCodings().stream().filter(coding -> takes(header, coding))
                .collect(Collectors.joining(", "));
        return new HttpServletRequestWrapper(request) {
            @Override
            public @Nullable String getHeader(String name) {
                return HttpHeaders.ACCEPT_ENCODING.equalsIgnoreCase(name) ? taken : super.getHeader(name);
            }
        };
    }

    private static boolean takes(String header, String coding) {
        return Arrays.stream(header.split(",")).map(entry -> entry.split(";", 2))
                .anyMatch(parts -> parts[0].strip().equalsIgnoreCase(coding)
                        && (parts.length == 1 || !parts[1].strip().matches("(?i)q\\s*=\\s*0(\\.0*)?")));
    }
}
