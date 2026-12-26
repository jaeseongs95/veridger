// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** The vendor part of the author that the attestation is signed for: {@code <vendor>:<host id>} (see {@link Author}). */
@RequiredArgsConstructor
public enum Vendor {
    CLAUDE("claude"),
    CODEX("codex"),
    GEMINI("gemini");

    /** The text before the colon of the author. */
    @Getter(AccessLevel.PACKAGE)
    private final String prefix;
}
