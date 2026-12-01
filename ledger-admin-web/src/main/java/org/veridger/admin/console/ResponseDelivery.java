// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import org.veridger.application.attachment.AttachmentConsole;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

/**
 * The answer of an attachment download: it is always a file to save ({@code application/octet-stream}, {@code Content-Disposition:
 * attachment}, {@code nosniff}), never a page a browser renders.
 */
final class ResponseDelivery implements AttachmentConsole.Delivery {

    private final HttpServletResponse response;

    ResponseDelivery(HttpServletResponse response) {
        this.response = response;
    }

    @Override
    public OutputStream open(String fileName, long sizeBytes) throws IOException {
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
        response.setContentLengthLong(sizeBytes);
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(fileName, StandardCharsets.UTF_8).build().toString());
        response.setHeader("X-Content-Type-Options", "nosniff");
        return response.getOutputStream();
    }
}
