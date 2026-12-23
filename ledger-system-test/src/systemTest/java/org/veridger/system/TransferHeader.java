// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import java.net.http.HttpRequest;

/** The headers of the transfer of attachments, written out here as a client of the product sends them. */
enum TransferHeader {
    /** The ticket of the file that is uploaded. */
    UPLOAD("X-Veridger-Upload"),
    /** The version of the client that sends the bytes. */
    CLIENT_VERSION("X-Veridger-Client-Version");

    private final String wireName;

    TransferHeader(String wireName) {
        this.wireName = wireName;
    }

    /** The request with this header added. */
    HttpRequest.Builder on(HttpRequest.Builder request, String value) {
        return request.header(wireName, value);
    }
}
