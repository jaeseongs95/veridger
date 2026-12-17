// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

/** The shell presentation mode chosen for the browser (desktop vs mobile). */
public enum ViewMode {
    DESKTOP("desktop"),
    MOBILE("mobile");

    private final String token;

    ViewMode(String token) {
        this.token = token;
    }

    public String token() {
        return token;
    }
}
