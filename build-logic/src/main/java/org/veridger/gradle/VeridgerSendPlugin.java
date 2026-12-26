// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.gradle;

import org.gradle.api.Plugin;
import org.gradle.api.Project;

/** Adds the task {@code veridgerSend}, which takes the files of build/veridger to the ledger ({@link VeridgerSend}). */
public class VeridgerSendPlugin implements Plugin<Project> {

    @Override
    public void apply(Project project) {
        project.getTasks().register("veridgerSend", VeridgerSend.class, task -> {
            task.setGroup("verification");
            task.setDescription("Checks the files of build/veridger for the ledger, or sends the one that -Pveridger.staging is the "
                    + "answer for.");
            task.getCli().set(project.getProviders().gradleProperty("veridger.cli"));
            task.getStaging().set(project.getProviders().gradleProperty("veridger.staging"));
            task.getFolder().set(project.getLayout().getBuildDirectory().dir("veridger"));
            task.getBaseDirectory().set(project.getLayout().getProjectDirectory());
        });
    }
}
