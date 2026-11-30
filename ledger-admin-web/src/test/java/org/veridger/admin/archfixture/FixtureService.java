// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.archfixture;

/**
 * The application service of the planted controller {@link FatController}: the architecture rule of ARC-021 is shown to find
 * what it must with this type named as the service type. It exists only for that.
 */
public final class FixtureService {

    public String first(String value) {
        return value;
    }

    public String second(String value) {
        return value;
    }
}
