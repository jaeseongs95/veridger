// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.gradle.api.GradleException;
import org.gradle.api.services.BuildService;
import org.gradle.api.services.BuildServiceParameters;
import org.gradle.tooling.events.FinishEvent;
import org.gradle.tooling.events.OperationCompletionListener;
import org.gradle.tooling.events.task.TaskFinishEvent;
import org.gradle.tooling.events.task.TaskSuccessResult;

/**
 * What a job of the CI that is given the compiled modules took from the build cache, as Gradle tells it: the build fails at its end
 * when a test was not run but taken from the cache, and when every compilation ran again, so that a job that reads the cache of
 * another folder does not pass unnoticed.
 */
public abstract class CompiledModulesCheck
        implements BuildService<BuildServiceParameters.None>, OperationCompletionListener, AutoCloseable {

    private final AtomicInteger compiled = new AtomicInteger();
    private final AtomicInteger taken = new AtomicInteger();
    private final List<String> testsTaken = new CopyOnWriteArrayList<>();

    @Override
    public void onFinish(FinishEvent event) {
        if (event instanceof TaskFinishEvent finished && finished.getResult() instanceof TaskSuccessResult result
                && !result.isUpToDate()) {
            String path = finished.getDescriptor().getTaskPath();
            String name = path.substring(path.lastIndexOf(':') + 1);
            if (name.startsWith("compile") && name.endsWith("Java")) {
                (result.isFromCache() ? taken : compiled).incrementAndGet();
            } else if (result.isFromCache() && (name.equals("test") || name.endsWith("Test"))) {
                testsTaken.add(path);
            }
        }
    }

    @Override
    public void close() {
        if (!testsTaken.isEmpty()) {
            throw new GradleException("test results were taken from the build cache: " + String.join(", ", testsTaken));
        }
        if (compiled.get() > 0 && taken.get() == 0) {
            throw new GradleException("none of the compiled modules was found in the build cache: " + compiled.get()
                    + " compilations ran again");
        }
    }
}
