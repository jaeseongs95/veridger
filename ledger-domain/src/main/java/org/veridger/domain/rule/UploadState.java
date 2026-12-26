// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

/** The state of a row of {@code upload_staging}: still receiving bytes, or finished (the attachment exists; the row stays for its operation key). */
public enum UploadState {
    STAGING, COMPLETED
}
