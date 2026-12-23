// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.UntrackedTask;

/**
 * Prints and writes the times of the last test run of every module ({@link TestTimes}): {@code ./gradlew check testTimeSummary}
 * runs the tests and then sums them up (it runs after every test task that the same build runs).
 */
@UntrackedTask(because = "it reads the results that the last test run left, whichever build ran it")
public abstract class TestTimeSummary extends DefaultTask {

    /** The folder of the repository, whose module folders hold the results. */
    @Internal
    public abstract DirectoryProperty getRepositoryDirectory();

    /** How many of the slowest classes are named. */
    @Input
    public abstract Property<Integer> getSlowest();

    /** The file the summary is written to, besides the output of the build. */
    @OutputFile
    public abstract RegularFileProperty getReport();

    @TaskAction
    void summarise() {
        String text = TestTimes.render(TestTimes.read(getRepositoryDirectory().get().getAsFile().toPath()), getSlowest().get());
        Path report = getReport().get().getAsFile().toPath();
        try {
            Files.createDirectories(report.getParent());
            Files.writeString(report, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        getLogger().lifecycle(text);
    }
}
