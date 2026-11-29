// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

/** The database schema version of the installed product, as shown on {@code /updates} and compared with a release. */
@FunctionalInterface
public interface SchemaVersionSource {

    /** The schema version (the {@code n} of {@code V{n}__*.sql}) the installed product carries. */
    int current();
}
