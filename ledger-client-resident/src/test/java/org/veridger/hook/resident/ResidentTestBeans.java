// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.mock.env.MockEnvironment;
import org.veridger.hook.HookExitCode;
import org.veridger.hook.resident.mcp.ServerConnections;
import org.veridger.hookclient.ResidentProcess;

/** The life and the runner of the resident program as a container assembles them, on the desktop of a test. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ResidentTestBeans {

    /** A new container; the caller closes it. */
    static AnnotationConfigApplicationContext context(NotificationArea desktop) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.setEnvironment(new MockEnvironment().withProperty("local.server.port", "1"));
        context.registerBean(NotificationArea.class, () -> desktop);
        context.registerBean(ResidentSecret.class, ResidentSecret::random);
        context.registerBean(ResidentAccountProperties.class, () -> new ResidentAccountProperties(""));
        context.registerBean("trayExecutor", SimpleAsyncTaskExecutor.class,
                () -> new ResidentConfiguration().trayExecutor());
        context.registerBean(ResidentProcess.class, () -> new ResidentConfiguration().residentProcess());
        context.register(ServerConnections.class, TrayNotice.class, ResidentLife.class,
                ResidentRunner.class, HookExitCode.class);
        context.refresh();
        return context;
    }
}
