// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.apptest;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The configuration properties of the test contexts that are not about the database: the quiet start of Spring Boot.
 * The database is the PostgreSQL of the test PC: a copy of the migrated template ({@code ClonedDatabaseConfiguration}), the time
 * zone of its sessions from the property {@code ClonedDataSourceConfiguration.ZONE_PROPERTY}.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class LedgerTestSettings {

    public static final String QUIET_BANNER = "spring.main.banner-mode=off";
    public static final String QUIET_LOG = "logging.level.root=WARN";
    public static final String NO_JMX = "spring.jmx.enabled=false";
}
