// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import java.lang.management.ManagementFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** What each start of the resident program makes anew. */
@Configuration(proxyBeanMethods = false)
class ResidentConfiguration {

    @Bean
    ResidentSecret residentSecret() {
        return ResidentSecret.random();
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
        return new CallMemory(largest);
    }
}
