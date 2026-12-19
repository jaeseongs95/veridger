// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.hostkey;

import java.security.PublicKey;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import org.veridger.application.admin.HostKeyService;
import org.veridger.attestation.AttestationException;
import org.veridger.attestation.KeyBlock;
import org.veridger.attestation.PublicKeys;
import org.veridger.cli.CliCommand;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOutput;
import org.veridger.cli.Command;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.UsageException;
import org.veridger.cli.database.CliLedger;
import org.veridger.cli.database.DatabaseBeans;
import org.veridger.cli.database.LedgerRefusals;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Component;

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
public class HostKeyRegisterCommand implements Command {

    private final ObjectProvider<CliLedger> ledger;
    private final CliOutput output;
    private final CliMessages messages;

    HostKeyRegisterCommand(ObjectProvider<CliLedger> ledger, CliOutput output, CliMessages messages) {
        this.ledger = ledger;
        this.output = output;
        this.messages = messages;
    }

    @Override
    public CliCommand name() {
        return CliCommand.HOST_KEY_REGISTER;
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments) {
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
                throw new FailureException(ErrorCode.INVALID_PUBLIC_KEY, invalid);
            }
        }
        String fingerprint = PublicKeys.fingerprint(key);
        if (!Objects.equals(fingerprint, normalised(operands.get(2)))) {
            throw new FailureException(ErrorCode.FINGERPRINT_MISMATCH, fingerprint);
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
                    ? ErrorCode.INVALID_PUBLIC_KEY : ErrorCode.INVALID_KEY_BLOCK, invalid);
        }
    }

    /** A fingerprint as the owner typed it: without surrounding white space, in lower case. */
    private static String normalised(String fingerprint) {
        return fingerprint.strip().toLowerCase(Locale.ROOT);
    }
}
