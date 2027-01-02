// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.support.StandardServletMultipartResolver;

/**
 * Reads parts only from a {@code POST}, the one method that the server takes multipart requests with: the body of a plain upload
 * is stored as sent, also when it names a multipart type. The name is the one that the dispatcher servlet looks for.
 */
@Component("multipartResolver")
public class PostMultipartResolver extends StandardServletMultipartResolver {

    @Override
    public boolean isMultipart(HttpServletRequest request) {
        return HttpMethod.POST.matches(request.getMethod()) && super.isMultipart(request);
    }
}
