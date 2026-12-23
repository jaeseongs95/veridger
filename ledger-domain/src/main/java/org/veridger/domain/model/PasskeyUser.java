// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import org.jspecify.annotations.Nullable;

/**
 * The one owner as the user entity of WebAuthn: the user handle (base64url, random, made once) and the names. Every sign-in
 * identity of the admin web is this one person, so there is one row.
 *
 * @param userId      the user handle (base64url)
 * @param name        the username
 * @param displayName what a passkey list shows, or null when there is none
 */
public record PasskeyUser(String userId, String name, @Nullable String displayName) {
}
