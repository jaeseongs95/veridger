// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.veridger.files.WindowsServiceAccount;

/**
 * The account that the services of a Windows installation run as ({@code ledger.service.account}), which every process that
 * makes a private file for them lets read it. The installer renders it into {@code application.yaml} when it is not the default;
 * on a file system with POSIX permissions the private files belong to the service user and this is not looked at.
 */
@ConfigurationProperties(prefix = "ledger.service")
public record ServiceAccountProperties(@DefaultValue("LOCAL_SERVICE") WindowsServiceAccount account) {
}
