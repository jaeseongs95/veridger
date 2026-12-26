// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.upload;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** The request headers of a file transfer: the signed ticket, and the version of the client that sends it. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class TransferHeaders {

    /** The download ticket of {@code GET /attachments/download}. */
    public static final String DOWNLOAD = "X-Veridger-Download";

    /** The upload ticket of {@code /attachments/upload-chunk} and of {@code /tests/ingest-chunk}. */
    public static final String UPLOAD = "X-Veridger-Upload";

    /**
     * The release version of the client ({@code MAJOR.MINOR.PATCH}): {@code ledger-cli} sends it on every transfer, and the
     * server serves a client of its own major version only ({@link TransferClientVersion}).
     */
    public static final String CLIENT_VERSION = "X-Veridger-Client-Version";
}
