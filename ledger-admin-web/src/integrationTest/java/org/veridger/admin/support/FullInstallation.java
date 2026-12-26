// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.ContextClosedEvent;

/**
 * What {@link FullAdminTest} has beside the settings that are fixed: the attachment folders ({@link AttachmentFolders}), the
 * folder of the JDBC drivers ({@link DriverFolders}) and a stand-in of the MCP server ({@link StandInMcpServer}, a bean of the
 * context, which stops it).
 */
public final class FullInstallation implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        StandInMcpServer mcp = StandInMcpServer.start();
        context.getBeanFactory().registerSingleton("standInMcpServer", mcp);
        context.addApplicationListener(event -> {
            if (event instanceof ContextClosedEvent) {
                mcp.close();
            }
        });
        TestPropertyValues.of("ledger.attachments.directory=" + AttachmentFolders.DIRECTORY,
                "ledger.attachments.allowed-directories[0]=" + AttachmentFolders.ALTERNATE,
                "ledger.attachments.key-directory=" + AttachmentFolders.KEY_DIRECTORY,
                "ledger.attachments.active-key-id=" + AttachmentFolders.KEY_ID,
                "ledger.admin.driver-file=" + DriverFolders.REGISTRATION,
                "ledger.admin.driver-directory=" + DriverFolders.DRIVERS,
                "ledger.admin.mcp.health-url=" + mcp.healthUrl(), "ledger.admin.mcp.timeout=700ms").applyTo(context);
    }
}
