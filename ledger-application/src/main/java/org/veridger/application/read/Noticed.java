// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import org.jspecify.annotations.Nullable;

/** What a session read, and what a reviewer has to be told with it ({@link ReviewGuidelineNotices}), if anything. */
public record Noticed<T>(T read, @Nullable String reviewNotice) {
}
