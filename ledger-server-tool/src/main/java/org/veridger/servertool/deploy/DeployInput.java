// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.nio.file.Path;
import org.jspecify.annotations.Nullable;

/**
 * What the options every deployment command shares ({@link DeployOptions#ALL}) come to once {@link DeployInputReader} has
 * read and validated them as one.
 *
 * @param parameters the validated parameters
 * @param root       the directory to put everything below, or null to use the real paths
 */
record DeployInput(DeployParameters parameters, @Nullable Path root) {
}
