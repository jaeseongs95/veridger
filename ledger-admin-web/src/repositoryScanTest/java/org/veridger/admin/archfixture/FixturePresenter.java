// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.archfixture;

/**
 * A class of the web module of the planted controller {@link FatController}. {@code show} is what a presenter may do (a choice
 * of presentation, with a branch); {@code reaching} is what it may not: it calls the service, where the rule cannot count the call
 * of the handler. It exists only so that the architecture rule can be shown to fail.
 */
public final class FixturePresenter {

    public String show(String value) {
        return value.isBlank() ? "-" : value;
    }

    public String reaching(FixtureService service, String value) {
        return service.second(value);
    }

    public String deeper(FixtureService service, String value) {
        return reaching(service, value);
    }
}
