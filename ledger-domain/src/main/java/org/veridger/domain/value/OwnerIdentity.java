// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import org.jspecify.annotations.Nullable;

/**
 * Who, among the people and tools that act as the owner, made an owner operation (grant, revoke, key registration, code
 * change): the identity the owner signed in with at the admin web, or the identity of the command line tool. It is
 * text for the owner's audit trail ({@code owner_audit.actor}) and is never an {@link AuthorId}: an author is a session
 * that writes the ledger, the owner identity is a person (or a tool) that administers it.
 *
 * @param value 1 to 300 characters with a visible glyph and no character that a one-line text field may not hold
 *        ({@link VisibleText#firstDisallowed}: control, format and bidirectional, unassigned, private-use)
 */
public record OwnerIdentity(String value) {

    /** The longest identity ({@code owner_audit.actor} is 300 characters). */
    public static final int MAX_LENGTH = 300;

    /**
     * @throws IllegalArgumentException when the value is null, has no visible glyph, is longer than {@value #MAX_LENGTH}
     *         characters (code points) or holds a character it may not hold (the caller builds it from a trusted sign-in, so
     *         this is a programming error)
     */
    public OwnerIdentity(@Nullable String value) {
        if (value == null || !VisibleText.hasVisibleGlyph(value) || value.codePointCount(0, value.length()) > MAX_LENGTH
                || VisibleText.firstDisallowed(value, false) >= 0) {
            throw new IllegalArgumentException("an owner identity is 1 to " + MAX_LENGTH
                    + " characters with a visible glyph and without control or format characters");
        }
        this.value = value;
    }

    public static OwnerIdentity of(@Nullable String value) {
        return new OwnerIdentity(value);
    }
}
