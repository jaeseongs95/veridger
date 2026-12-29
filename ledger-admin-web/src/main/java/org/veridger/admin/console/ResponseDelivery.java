// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.veridger.application.attachment.AttachmentConsole;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

/**
 * The answer with the bytes of an attachment. A download is always a file to save ({@code application/octet-stream},
 * {@code Content-Disposition: attachment}, {@code nosniff}), never a page a browser renders; an image of the viewer has its image type.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
final class ResponseDelivery implements AttachmentConsole.Delivery {

    private final HttpServletResponse response;
    private final MediaType type;
    private final ContentDisposition.Builder disposition;

    static ResponseDelivery toSave(HttpServletResponse response) {
        return new ResponseDelivery(response, MediaType.APPLICATION_OCTET_STREAM, ContentDisposition.attachment());
    }

    static ResponseDelivery toShow(HttpServletResponse response, MediaType type) {
        return new ResponseDelivery(response, type, ContentDisposition.inline());
    }

    @Override
    public OutputStream open(String fileName, long sizeBytes) throws IOException {
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType(type.toString());
        response.setContentLengthLong(sizeBytes);
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                disposition.filename(fileName, StandardCharsets.UTF_8).build().toString());
        response.setHeader("X-Content-Type-Options", "nosniff");
        return response.getOutputStream();
    }
}
