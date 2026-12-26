// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.database;

import java.io.IOException;
import java.nio.file.FileSystems;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.ProcessUser;
import org.veridger.domain.value.OwnerIdentity;

/**
 * Who an owner operation of the CLI is recorded as in the owner's audit trail: {@code cli:<name of the process user>}
 * (the admin web records the identity the owner signed in with instead). The one place that builds it.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class CliActor {

    /** The audit actor prefix of the CLI. */
    public static final String PREFIX = "cli:";

    private final ProcessUser processUser;

    /** @throws FailureException UNKNOWN_PROCESS_USER when the account of the process cannot be determined */
    public OwnerIdentity current() {
        try {
            return OwnerIdentity.of(PREFIX + processUser.current(FileSystems.getDefault()).getName());
        } catch (IOException failure) {
            throw new FailureException(ErrorCode.UNKNOWN_PROCESS_USER, failure);
        }
    }
}
