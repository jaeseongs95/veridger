// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.upload;

/** The request headers that carry the signed ticket of a file transfer. */
public final class TransferHeaders {

    /** The download ticket of {@code GET /attachments/download}. */
    public static final String DOWNLOAD = "X-Veridger-Download";

    /** The upload ticket of {@code /attachments/upload-chunk}. */
    public static final String UPLOAD = "X-Veridger-Upload";

    private TransferHeaders() {
    }
}
