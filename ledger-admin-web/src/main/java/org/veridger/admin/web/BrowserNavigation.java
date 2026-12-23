// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.http.server.ServletServerHttpRequest;

/**
 * The one answer to whether a request is a browser that navigates, and so gets a page or a redirect, or a client that gets a
 * problem. The security chain and the error pages both ask here.
 */
public final class BrowserNavigation {

    private static final Logger LOG = LoggerFactory.getLogger(BrowserNavigation.class);

    private BrowserNavigation() {
    }

    /**
     * Whether {@code request} names {@code text/html} in its Accept header with a quality above zero. A wildcard does not
     * count, and {@code text/html;q=0} says that HTML is not acceptable (RFC 9110 section 12.4.2).
     */
    public static boolean navigates(HttpServletRequest request) {
        try {
            return new ServletServerHttpRequest(request).getHeaders().getAccept().stream()
                    .anyMatch(type -> MediaType.TEXT_HTML.equalsTypeAndSubtype(type) && type.getQualityValue() > 0);
        } catch (InvalidMediaTypeException invalid) {
            LOG.debug("a malformed Accept header names no page", invalid);
            return false;
        }
    }
}
