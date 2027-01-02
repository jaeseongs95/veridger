// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.page;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.web.servlet.resource.EncodedResourceResolver;
import org.springframework.web.servlet.resource.ResourceResolverChain;

/**
 * Sends the compressed file that the build wrote beside a file. {@link EncodedResourceResolver} reads only the first
 * {@code Accept-Encoding} line, takes the codings in the order the browser names them and ignores their weights, and Spring has
 * no other parser of this header, so it is given the codings that the browser takes (RFC 9110, sections 12.4.2 and 12.5.3):
 * the higher weight first, and of equal weights brotli before gzip.
 */
class AcceptedEncodingResolver extends EncodedResourceResolver {

    private static final Pattern WEIGHT = Pattern.compile("0(\\.\\d{0,3})?|1(\\.0{0,3})?");

    @Override
    protected @Nullable Resource resolveResourceInternal(@Nullable HttpServletRequest request, String requestPath,
            List<? extends Resource> locations, ResourceResolverChain chain) {
        return super.resolveResourceInternal(request == null ? null : accepting(request), requestPath, locations, chain);
    }

    private HttpServletRequest accepting(HttpServletRequest request) {
        Map<String, Double> weights = weights(Collections.list(request.getHeaders(HttpHeaders.ACCEPT_ENCODING)));
        double unnamed = weights.getOrDefault("*", 0.0);
        double identity = weights.getOrDefault("identity", unnamed);
        Comparator<String> byWeight = Comparator.comparingDouble(coding -> weights.getOrDefault(coding, unnamed));
        String taken = getContentCodings().stream().filter(coding -> {
            double weight = weights.getOrDefault(coding, unnamed);
            return weight > 0 && weight >= identity;
        }).sorted(byWeight.reversed()).collect(Collectors.joining(", "));
        return new HttpServletRequestWrapper(request) {
            @Override
            public @Nullable String getHeader(String name) {
                return HttpHeaders.ACCEPT_ENCODING.equalsIgnoreCase(name) ? taken : super.getHeader(name);
            }
        };
    }

    /** The weight of each coding that the lines name; a coding named twice gets the lower one, so that a refusal stays. */
    private static Map<String, Double> weights(List<String> lines) {
        return lines.stream().flatMap(line -> Arrays.stream(line.split(",")))
                .map(entry -> entry.split(";"))
                .filter(parts -> parts.length > 0)
                .collect(Collectors.toMap(parts -> parts[0].strip().toLowerCase(Locale.ROOT), AcceptedEncodingResolver::weight,
                        Math::min));
    }

    /** The {@code q} among the parameters, 1 without one; one that breaks its grammar counts as 0. */
    private static double weight(String[] parts) {
        return Arrays.stream(parts).skip(1).map(parameter -> parameter.split("=", 2))
                .filter(parameter -> parameter[0].strip().equalsIgnoreCase("q"))
                .mapToDouble(parameter -> parameter.length == 2 && WEIGHT.matcher(parameter[1].strip()).matches()
                        ? Double.parseDouble(parameter[1].strip()) : 0)
                .min().orElse(1);
    }
}
