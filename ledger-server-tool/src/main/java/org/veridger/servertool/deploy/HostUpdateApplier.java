// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.time.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.commandline.CliOutput;
import org.veridger.release.ChecksumVerifier;
import org.veridger.release.ReleaseDownloader;

/**
 * Makes the {@link HostUpdateApplyService} of one {@code host-update apply}: its service control works on the folder that the
 * command line names, and its downloader and health probe live as long as the run.
 */
@Component
@RequiredArgsConstructor
class HostUpdateApplier {

    private final HostUpdateDatabaseOperations database;
    private final AttachmentKeyRelocation keys;
    private final HostCommands commands;
    private final HostUpdateHealthProbes probes;
    private final Clock clock;

    HostUpdateApplyResult apply(HostUpdateApplyOptions options, CliOutput output) {
        try (ReleaseDownloader downloader = ReleaseDownloader.defaultDownloader();
                SystemHostUpdateHealthProbe healthProbe = probes.open()) {
            HostUpdateServiceControl serviceControl = new SystemHostUpdateServiceControl(
                    commands, options.lib(), SystemHostUpdateServiceControl.DEFAULT_SYSTEMCTL_PATHS);
            return new HostUpdateApplyService(
                    downloader,
                    new ChecksumVerifier(),
                    database,
                    serviceControl,
                    healthProbe,
                    clock,
                    HealthPolling::waits,
                    HostUpdateApplyService::createPrivateDirectory,
                    keys::relocateOnUpdate,
                    output).apply(options);
        }
    }
}
