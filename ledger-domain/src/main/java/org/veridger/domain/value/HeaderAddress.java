// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** An address as a response header can carry it. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class HeaderAddress {

    private static final Pattern OUTSIDE_ASCII = Pattern.compile("[^\\x00-\\x7F]+");

    /**
     * Each character outside ASCII as the percent-encoded octets of its UTF-8 form (RFC 3986 section 2.5); everything else,
     * an existing {@code %XX} included, stays. Not {@link java.net.URI#toASCIIString()}: that puts the text in NFC first,
     * and the address would then name another resource than the one registered.
     */
    public static String ascii(String address) {
        return OUTSIDE_ASCII.matcher(address)
                .replaceAll(found -> URLEncoder.encode(found.group(), StandardCharsets.UTF_8));
    }
}
