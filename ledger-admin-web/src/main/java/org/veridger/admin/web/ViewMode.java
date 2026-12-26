// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** The shell presentation mode chosen for the browser (desktop vs mobile). */
@RequiredArgsConstructor
public enum ViewMode {
    DESKTOP("desktop"),
    MOBILE("mobile");

    @Getter
    private final String token;
}
