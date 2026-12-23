// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * The place of a listed session in one order of the grants list, which the page after it starts after: the alias key in the
 * alias order, the time of the order otherwise ({@code null} for a session without one), and the author.
 *
 * @param text   the alias key in the alias order, else {@code null}
 * @param time   the time of the order, or {@code null} in the alias order or for a session without one
 * @param author the author of the session
 */
public record SessionListKey(@Nullable String text, @Nullable Instant time, String author) {
}
