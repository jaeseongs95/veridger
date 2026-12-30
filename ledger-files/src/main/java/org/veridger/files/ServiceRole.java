// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

/** The two services of an installation. */
public enum ServiceRole {
    MCP,
    ADMIN;

    /** The name of this service in the installation {@code instance}: its systemd unit or WinSW id. */
    public String serviceName(String instance) {
        return this == MCP ? instance : instance + "-admin";
    }
}
