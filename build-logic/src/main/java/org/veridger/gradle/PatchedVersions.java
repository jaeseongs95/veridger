// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import java.util.List;
import java.util.Objects;
import org.gradle.api.artifacts.Configuration;

/** The patched versions of the libraries whose version in the Boot BOM is older, for every configuration that resolves that BOM. */
final class PatchedVersions {

    private PatchedVersions() {
    }

    static void use(Configuration configuration) {
        configuration.getResolutionStrategy().eachDependency(details -> {
            String group = details.getRequested().getGroup();
            String name = details.getRequested().getName();
            if (Objects.equals(group, "org.apache.tomcat.embed")
                    && List.of("tomcat-embed-core", "tomcat-embed-el", "tomcat-embed-websocket").contains(name)) {
                details.useVersion(Catalog.TOMCAT_VERSION);
            } else if (Objects.equals(group, "ch.qos.logback") && List.of("logback-classic", "logback-core").contains(name)) {
                details.useVersion(Catalog.LOGBACK_VERSION);
            } else if (Objects.equals(group, "org.objenesis") && Objects.equals(name, "objenesis")) {
                details.useVersion(Catalog.OBJENESIS_VERSION);
            }
        });
    }
}
