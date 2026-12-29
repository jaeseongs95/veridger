// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.veridger.domain.value.Token;

/** The shell presentation mode chosen for the browser (desktop vs mobile). */
@RequiredArgsConstructor
public enum ViewMode implements Token {
    PHONE("phone"),
    TABLET("tablet"),
    DESKTOP("desktop");

    /** The value of the preference cookie and of the switch in the account menu. */
    @Getter
    private final String token;
}
