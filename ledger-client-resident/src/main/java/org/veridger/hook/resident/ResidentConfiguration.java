// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import java.lang.management.ManagementFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.veridger.hookclient.CallMemory;
import org.veridger.hookclient.ResidentProcess;
import org.veridger.hookclient.Wire;

/** What each start of the resident program makes anew. */
@Configuration(proxyBeanMethods = false)
class ResidentConfiguration {

    @Bean
    ResidentSecret residentSecret() {
        return ResidentSecret.random();
    }

    /** The wire form of the calls and answers; a {@code @Bean} method because the class is the light client's, without Spring. */
    @Bean
    Wire wire() {
        return new Wire();
    }

    /** What tells one process from another; of the light client too, like {@link #wire()}. */
    @Bean
    ResidentProcess residentProcess() {
        return new ResidentProcess();
    }

    /**
     * The budget of the calls, made from the largest heap of the program ({@link java.lang.management.MemoryUsage#getMax}, which is
     * -1 when the JVM sets no largest heap).
     */
    @Bean
    CallMemory callMemory() {
        long largest = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getMax();
        if (largest < 0) {
            throw new IllegalStateException("the JVM sets no largest heap, which the budget of the calls is made from");
        }
        return CallMemory.ofHeap(largest, CallMemory.DEFAULT_WAIT);
    }

    /**
     * What asks the desktop for the icon: each request on a thread of its own, because the desktop takes long to open and may hang,
     * and on a daemon thread, which the end of the program does not wait for. No default candidate, so that the task executor of
     * Boot stays the one of everything else.
     */
    @Bean(defaultCandidate = false)
    @Qualifier("trayExecutor")
    SimpleAsyncTaskExecutor trayExecutor() {
        SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("tray-notice-");
        executor.setDaemon(true);
        return executor;
    }
}
