// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SimpleAsyncTaskExecutor;

/** The threads of {@link SystemHostCommands}. */
@Configuration(proxyBeanMethods = false)
public class HostCommandThreads {

    /** A {@code @Bean} method because the executor is a class of Spring: one daemon thread for each stream that is read. */
    @Bean(defaultCandidate = false)
    @Qualifier("hostCommandExecutor")
    public SimpleAsyncTaskExecutor hostCommandExecutor() {
        SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("host-cmd-");
        executor.setDaemon(true);
        return executor;
    }
}
