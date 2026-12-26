// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.SetProperty;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

/** Fails when THIRD_PARTY_NOTICES.md misses the project license or a group of an external runtime dependency of the module. */
public abstract class VerifyThirdPartyNotices extends DefaultTask {

    @InputFile
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract RegularFileProperty getNoticesFile();

    @Input
    public abstract SetProperty<String> getRuntimeGroups();

    @TaskAction
    public void verify() {
        String content;
        try {
            content = Files.readString(getNoticesFile().get().getAsFile().toPath(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (!content.contains("AGPL-3.0-or-later")) {
            throw new GradleException("THIRD_PARTY_NOTICES.md must state the project license AGPL-3.0-or-later");
        }
        List<String> missing = getRuntimeGroups().get().stream().sorted()
                .filter(group -> !Objects.equals(group, "org.veridger") && !names(content, group)).toList();
        if (!missing.isEmpty()) {
            throw new GradleException("THIRD_PARTY_NOTICES.md is missing runtime dependency groups: " + missing);
        }
    }

    /** Whether the text holds the group as a name of its own, and not only as a part of a longer group ({@code org.a} in {@code org.a.b}). */
    static boolean names(String content, String group) {
        return Pattern.compile("(?<![\\w.-])" + Pattern.quote(group) + "(?![\\w-]|\\.\\w)").matcher(content).find();
    }
}
