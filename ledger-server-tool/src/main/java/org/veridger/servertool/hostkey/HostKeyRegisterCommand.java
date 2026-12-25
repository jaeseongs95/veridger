// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.hostkey;

import java.security.PublicKey;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;
import org.veridger.application.admin.HostKeyService;
import org.veridger.attestation.AttestationException;
import org.veridger.attestation.KeyBlock;
import org.veridger.attestation.PublicKeys;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.Command;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.UsageException;
import org.veridger.servertool.ServerCommand;
import org.veridger.servertool.ServerErrorCode;
import org.veridger.servertool.database.CliLedger;
import org.veridger.servertool.database.DatabaseBeans;
import org.veridger.servertool.database.LedgerRefusals;

/**
 * {@code host-key-register <label> <public-key-or-block> <fingerprint>}: the owner registers the public key that the hook
 * command {@code host-key <server>} printed on a client PC (the keys are kept per server, so this is the key printed for the
 * server name of this ledger, for example {@code ledger}) under a label that names the PC. The third operand is the
 * fingerprint the PC showed: the command refuses when the key does not have it, so the key is registered only after the
 * owner compared the two. The same key under the same label again changes nothing; the same key under another label, and
 * another key under a live label, are refused (a key is never replaced silently: revoke the old one first). This is a
 * command of the owner tool; no MCP tool registers keys.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class HostKeyRegisterCommand implements Command {

    private final ObjectProvider<CliLedger> ledger;
    private final CliOutput output;
    private final CliMessages messages;

    @Override
    public ServerCommand name() {
        return ServerCommand.HOST_KEY_REGISTER;
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments, CommandCall call) {
        if (operands.size() < 3) {
            throw new UsageException(ErrorCode.MISSING_ARGUMENT);
        }
        if (operands.size() > 3) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        String label = operands.getFirst();
        PublicKey key;
        Optional<String> server;
        if (KeyBlock.isBlock(operands.get(1))) {
            KeyBlock block = readBlock(operands.get(1));
            server = Optional.of(block.server());
            key = PublicKeys.decode(block.publicKey());
        } else {
            server = Optional.empty();
            try {
                key = PublicKeys.decode(operands.get(1));
            } catch (AttestationException invalid) {
                throw new FailureException(ServerErrorCode.INVALID_PUBLIC_KEY, invalid);
            }
        }
        String fingerprint = PublicKeys.fingerprint(key);
        if (!Objects.equals(fingerprint, normalised(operands.get(2)))) {
            throw new FailureException(ServerErrorCode.FINGERPRINT_MISMATCH, fingerprint);
        }
        CliLedger target = DatabaseBeans.require(ledger);
        HostKeyService.Registered registered = target.call(LedgerRefusals.Context.HOST_KEY_REGISTER,
                () -> target.hostKeys().register(
                        new HostKeyService.RegisterCommand(label, PublicKeys.encode(key), null), target.actor()));
        output.info(messages.get(registered.created() ? "host-key-register.registered" : "host-key-register.unchanged",
                registered.label(), registered.fingerprint()));
        // the owner compares the server next to the fingerprint: the key was made for this server name
        server.ifPresent(name -> output.info(messages.get("host-key-register.server", name, fingerprint)));
    }

    /** The block the hook command printed, or the failure that names what is wrong with it. */
    private static KeyBlock readBlock(String text) {
        try {
            return KeyBlock.parse(text);
        } catch (AttestationException invalid) {
            throw new FailureException(invalid.reason() == AttestationException.Reason.KEY_INVALID
                    ? ServerErrorCode.INVALID_PUBLIC_KEY : ServerErrorCode.INVALID_KEY_BLOCK, invalid);
        }
    }

    /** A fingerprint as the owner typed it: without surrounding white space, in lower case. */
    private static String normalised(String fingerprint) {
        return fingerprint.strip().toLowerCase(Locale.ROOT);
    }
}
