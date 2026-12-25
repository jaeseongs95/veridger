// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import java.util.List;
import java.util.Optional;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The systemd unit of a service (the Linux way to run it). The units follow "Installing Spring Boot Applications"
 * (<a href="https://docs.spring.io/spring-boot/how-to/deployment/installing.html">Spring Boot installing</a>): a unit in {@code /etc/systemd/system}, a user that
 * is not root, {@code SuccessExitStatus=143} (the exit status of a Java process that ends on SIGTERM), enabled with
 * {@code systemctl enable}. The sandbox is systemd.exec(5)
 * (<a href="https://www.freedesktop.org/software/systemd/man/latest/systemd.exec.html">systemd.exec(5)</a>): {@code ProtectSystem=strict} makes the whole
 * file system read-only for the service except the paths of {@code ReadWritePaths=}; {@code CapabilityBoundingSet=} with no
 * value drops every capability; {@code UMask=0077} makes what the service creates owner-only. {@code MemoryDenyWriteExecute}
 * is not set because the JIT compiler of the JVM needs memory that is writable and executable. Both units run as the one
 * service user.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class SystemdUnits {

    private static final String USER = "User=";

    /** The account that a unit of this class names, by its lines. */
    static Optional<String> serviceAccountOf(List<String> unit) {
        return unit.stream().filter(line -> line.startsWith(USER)).map(line -> line.substring(USER.length())).findFirst();
    }

    /**
     * @param after         the units this one starts after
     * @param readWritePath the one path the service may write, or null (the whole file system is read-only for it)
     */
    static String unit(DeployParameters p, Service service, String after, @Nullable String readWritePath) {
        StringBuilder unit = new StringBuilder();
        Text.line(unit, Text.GENERATED);
        Text.line(unit, "# Follows \"Installing Spring Boot Applications\" (systemd service) and systemd.exec(5) (sandboxing).");
        Text.line(unit, "[Unit]");
        Text.line(unit, "Description=" + service.name() + ": " + service.description());
        Text.line(unit, "After=" + after);
        Text.line(unit, "Wants=network-online.target");
        Text.line(unit, "");
        Text.line(unit, "[Service]");
        Text.line(unit, "Type=simple");
        Text.line(unit, USER + p.layout().serviceAccount());
        Text.line(unit, "Group=" + p.layout().serviceAccount());
        Text.line(unit, "ExecStart=" + p.java() + " " + service.arguments(p.layout()));
        Text.line(unit, "SuccessExitStatus=143");
        Text.line(unit, "Restart=on-failure");
        Text.line(unit, "RestartSec=5");
        Text.line(unit, "NoNewPrivileges=true");
        Text.line(unit, "ProtectSystem=strict");
        if (readWritePath != null) {
            // the admin web writes the driver registration next to its settings; the MCP server writes the attachment files
            Text.line(unit, "ReadWritePaths=" + readWritePath);
        }
        Text.line(unit, "ProtectHome=true");
        Text.line(unit, "PrivateTmp=true");
        Text.line(unit, "PrivateDevices=true");
        Text.line(unit, "ProtectKernelTunables=true");
        Text.line(unit, "ProtectKernelModules=true");
        Text.line(unit, "ProtectControlGroups=true");
        Text.line(unit, "RestrictSUIDSGID=true");
        Text.line(unit, "LockPersonality=true");
        Text.line(unit, "RestrictAddressFamilies=AF_INET AF_INET6 AF_UNIX");
        Text.line(unit, "CapabilityBoundingSet=");
        Text.line(unit, "UMask=0077");
        Text.line(unit, "");
        Text.line(unit, "[Install]");
        Text.line(unit, "WantedBy=multi-user.target");
        return unit.toString();
    }
}
