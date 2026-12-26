// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** The request headers that the transfer paths of the server define of their own, by the name each has on the wire. */
@RequiredArgsConstructor
enum TransferHeader {
    /** The signed ticket of a download. */
    DOWNLOAD("X-Veridger-Download"),
    /** The signed ticket of an upload, of an attachment and of a file of test results alike. */
    UPLOAD("X-Veridger-Upload"),
    /** The version of this program, which the server compares with its own major version. */
    CLIENT_VERSION("X-Veridger-Client-Version");

    @Getter(AccessLevel.PACKAGE)
    private final String wireName;
}
