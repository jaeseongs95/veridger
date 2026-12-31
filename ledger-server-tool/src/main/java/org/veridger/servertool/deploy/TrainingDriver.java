// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.nio.file.Path;

/**
 * The JDBC driver that a training start loads: a JAR that only an administrator can change, with the digest that was taken of it
 * by one. The training runs with the rights of the installer or the updater, so it never takes the driver from the registration
 * that the admin web writes.
 *
 * @param jar       the driver JAR
 * @param sha256    its SHA-256, in hex
 * @param className the class of the driver
 */
public record TrainingDriver(Path jar, String sha256, String className) {
}
