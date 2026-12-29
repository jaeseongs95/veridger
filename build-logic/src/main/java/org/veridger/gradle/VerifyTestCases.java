// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import groovy.json.JsonSlurper;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

/**
 * Fails when a test names no test case of the ledger, because the ledger never hears of the result of such a test. It reads the lists
 * that the test adapter leaves of the tests that ran.
 */
public abstract class VerifyTestCases extends DefaultTask {

    /** The manifests of the test tasks. */
    @InputFiles
    @PathSensitive(PathSensitivity.NONE)
    public abstract ConfigurableFileCollection getManifests();

    @TaskAction
    void verify() throws IOException {
        List<String> unnumbered = new ArrayList<>();
        for (File manifest : getManifests().getFiles()) {
            if (manifest.isFile()) {
                unnumbered.addAll(testsWithoutCase(Files.readAllLines(manifest.toPath())));
            }
        }
        if (!unnumbered.isEmpty()) {
            throw new GradleException("tests without the number of a test case (@VeridgerCase): " + String.join(", ", unnumbered));
        }
    }

    /** The names of the tests of a manifest that name no test case. */
    static List<String> testsWithoutCase(List<String> manifest) {
        List<String> names = new ArrayList<>();
        for (String line : manifest) {
            if (new JsonSlurper().parseText(line) instanceof Map<?, ?> entry && Objects.equals(entry.get("kind"), "test")
                    && entry.get("case_ids") instanceof List<?> cases && cases.isEmpty()) {
                names.add(String.valueOf(entry.get("name")));
            }
        }
        return names;
    }
}
