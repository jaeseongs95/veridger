// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.attachment.TransferConfiguration;

/** The executors that the resident program brings for one purpose leave it the task executor of Spring Boot. */
@VeridgerKind("INT")
class TaskExecutorOfTheProgramTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10780")
    @Test
    @DisplayName("the resident program has the task executor of Spring Boot beside the threads of the downloads")
    void transfersLeaveTheTaskExecutorOfBoot() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(TaskExecutionAutoConfiguration.class))
                .withUserConfiguration(TransferConfiguration.class)
                .run(context -> assertThat(context).hasNotFailed()
                        .hasBean("idleReadExecutor").hasBean("applicationTaskExecutor"));
    }
}
