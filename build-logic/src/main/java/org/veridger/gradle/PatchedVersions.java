// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import java.util.List;
import org.gradle.api.artifacts.Configuration;

/** The patched versions of the libraries whose version in the Boot BOM is older, for every configuration that resolves that BOM. */
final class PatchedVersions {

    private PatchedVersions() {
    }

    static void use(Configuration configuration) {
        configuration.getResolutionStrategy().eachDependency(details -> {
            String group = details.getRequested().getGroup();
            String name = details.getRequested().getName();
            if (group.equals("org.apache.tomcat.embed")
                    && List.of("tomcat-embed-core", "tomcat-embed-el", "tomcat-embed-websocket").contains(name)) {
                details.useVersion(Catalog.TOMCAT_VERSION);
            } else if (group.equals("ch.qos.logback") && List.of("logback-classic", "logback-core").contains(name)) {
                details.useVersion(Catalog.LOGBACK_VERSION);
            } else if (group.equals("org.objenesis") && name.equals("objenesis")) {
                details.useVersion(Catalog.OBJENESIS_VERSION);
            }
        });
    }
}
