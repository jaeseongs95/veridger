// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.app;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Optional;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.util.StringUtils;
import org.springframework.web.util.UriComponents;
import org.springframework.web.util.UriComponentsBuilder;
import org.veridger.domain.value.VisibleText;

/**
 * The one rule for an http or https address of another program, in a setting, in a text that becomes a link, or in the
 * answer of another server: it has a host, no user information (a password in an address would be shown and logged), no
 * backslash (a browser reads it as a slash) and no control character. Neither method throws or logs the address, so a
 * caller can say what is wrong without printing it.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class WebAddress {

    /**
     * True for an address that may be the target of a link. Spaces around it do not count, and characters that a browser
     * escapes by itself are fine.
     */
    public static boolean isUsable(@Nullable String address) {
        if (!StringUtils.hasText(address)) {
            return false;
        }
        String text = address.strip();
        if (text.indexOf('\\') >= 0 || VisibleText.firstDisallowed(text, false) >= 0) {
            return false;
        }
        try {
            UriComponents parts = UriComponentsBuilder.fromUriString(text).build();
            String scheme = parts.getScheme();
            return ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    && StringUtils.hasText(parts.getHost()) && parts.getUserInfo() == null;
        } catch (IllegalArgumentException malformed) {
            return false;
        }
    }

    /**
     * The address as the {@link URI} a request goes to, or none when no request can go there: such an address keeps the
     * syntax of a URI to the letter (a {@code %} always starts an escape).
     */
    public static Optional<URI> requestTarget(@Nullable String address) {
        if (address == null || !isUsable(address)) {
            return Optional.empty();
        }
        try {
            URI target = new URI(address);
            return target.getHost() == null ? Optional.empty() : Optional.of(target);
        } catch (URISyntaxException malformed) {
            return Optional.empty();
        }
    }
}
