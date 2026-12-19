// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import java.io.File;
import java.util.List;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Input;
import org.gradle.process.CommandLineArgumentProvider;

/**
 * A system property that holds the absolute path of one jar of a file collection. The path is found when the test JVM is started, not
 * while the build is configured and not by a task action that holds a configuration (the configuration cache refuses that); the jars
 * themselves are the input (by content, not by location).
 */
public abstract class JarPathProperty implements CommandLineArgumentProvider {

    @Classpath
    public abstract ConfigurableFileCollection getJars();

    @Input
    public abstract Property<String> getPropertyName();

    @Input
    public abstract Property<String> getFilePrefix();

    @Override
    public Iterable<String> asArguments() {
        String prefix = getFilePrefix().get();
        List<File> matching = getJars().getFiles().stream().filter(file -> file.getName().startsWith(prefix)).toList();
        if (matching.size() != 1) {
            throw new IllegalStateException("expected exactly one jar named " + prefix + "*, found " + matching);
        }
        return List.of("-D" + getPropertyName().get() + "=" + matching.getFirst().getAbsolutePath());
    }
}
