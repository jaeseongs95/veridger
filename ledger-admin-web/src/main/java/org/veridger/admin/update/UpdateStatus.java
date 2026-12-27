// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import org.veridger.release.UpdateState;

/** Recorded status of the last or currently queued OS-updater run ({@code request.properties} / {@code status.properties}). */
public record UpdateStatus(UpdateState state, String targetVersion, String updatedAt, String detail) {

    public static UpdateStatus idle() {
        return new UpdateStatus(UpdateState.IDLE, "", "", "");
    }

    public static UpdateStatus unknown() {
        return new UpdateStatus(UpdateState.UNKNOWN, "", "", "");
    }
}
