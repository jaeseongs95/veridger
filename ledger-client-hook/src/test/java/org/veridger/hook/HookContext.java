// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import java.util.Map;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/**
 * The one application context of the tests that need the beans of the hook (principle 3.9, tests): the stateless ones, such
 * as the {@link JsonCodec} with the JsonMapper that Boot configures from {@code application.properties}. It is made once
 * for the whole test run and closed with it. A test that needs another configuration makes its own small context with the
 * {@code ApplicationContextRunner}. The runner of the application ({@code ResidentRunner}) is a bean of it but is not started:
 * only {@code SpringApplication.run} starts runners, and the tests of the real jar do that in a process of their own.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class HookContext {

    private static final AnnotationConfigApplicationContext CONTEXT = start();

    /** The bean of this type from the shared context. */
    static <T> T bean(Class<T> type) {
        return CONTEXT.getBean(type);
    }

    /** Every bean of this type from the shared context, by its name. */
    static <T> Map<String, T> beans(Class<T> type) {
        return CONTEXT.getBeansOfType(type);
    }

    private static AnnotationConfigApplicationContext start() {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        new ConfigDataApplicationContextInitializer().initialize(context);
        context.register(HookApplication.class);
        context.refresh();
        context.registerShutdownHook();
        return context;
    }
}
