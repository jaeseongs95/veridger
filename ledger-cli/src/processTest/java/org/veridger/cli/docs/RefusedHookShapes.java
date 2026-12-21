// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Host configurations whose {@code "hooks"} is no object or whose {@code "hooks.PreToolUse"} is no array, the shapes that both
 * hook installers refuse (never replace), each with the message that names the field.
 */
final class RefusedHookShapes {

    /** The text of a configuration file and the message that refuses it. */
    static final Map<String, String> SHAPES = Map.of(
            "{\"hooks\": [1, 2]}\n", "expected \"hooks\" to be a JSON object",
            "{\"hooks\": \"none\"}\n", "expected \"hooks\" to be a JSON object",
            "{\"hooks\": {\"PreToolUse\": {\"matcher\": \"x\"}}}\n", "expected \"hooks.PreToolUse\" to be a JSON array",
            "{\"hooks\": {\"PreToolUse\": \"none\"}}\n", "expected \"hooks.PreToolUse\" to be a JSON array");

    /** What a run of an installer ended with. */
    record Outcome(int exit, String output) {
    }

    /** A run of an installer over the configuration file of the test. */
    @FunctionalInterface
    interface Installation {
        Outcome run() throws Exception;
    }

    private RefusedHookShapes() {
    }

    /**
     * Writes each shape into {@code config}, runs the installer, and checks that the run fails with the message of the shape, the
     * file stays as it was and no backup of it is written.
     */
    static void assertEachIsRefused(Path config, Installation installation) throws Exception {
        for (Map.Entry<String, String> shape : SHAPES.entrySet()) {
            Files.writeString(config, shape.getKey(), StandardCharsets.UTF_8);

            Outcome outcome = installation.run();

            assertThat(outcome.exit()).as(outcome.output()).isNotZero();
            assertThat(outcome.output()).as(shape.getKey()).contains(shape.getValue());
            assertThat(Files.readString(config, StandardCharsets.UTF_8)).isEqualTo(shape.getKey());
            assertThat(config.resolveSibling(config.getFileName() + ".bak")).doesNotExist();
        }
    }
}
