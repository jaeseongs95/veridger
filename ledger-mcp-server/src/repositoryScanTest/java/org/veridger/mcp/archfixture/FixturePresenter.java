// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.archfixture;

import org.jspecify.annotations.Nullable;

/**
 * A class of the MCP server module that the planted tool adapter {@link FatTool} calls. {@code show} is what a conversion at
 * the boundary may do (a choice of presentation, with a branch); {@code reaching} is what it may not: it calls the service,
 * where the rule cannot count the call of the tool. It exists only so that the architecture rule can be shown to fail.
 */
public final class FixturePresenter {

    public String show(@Nullable String value) {
        return value == null ? "" : value;
    }

    public String reaching(FixtureService service, String value) {
        return service.second(value);
    }

    public String deeper(FixtureService service, String value) {
        return reaching(service, value);
    }
}
