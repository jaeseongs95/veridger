// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;

/**
 * What every write needs whatever it writes: the gate that lets it in, the receipts that keep it from being written twice, the
 * locks of the rows it touches, the history it leaves, and the time. {@link WriteOperation} works with it for all operations.
 */
@Component
@RequiredArgsConstructor
public class WriteTools {

    private final WriteGate gate;
    private final ReceiptService receipts;
    private final Rows rows;
    private final HistoryWriter history;
    private final Clock clock;

    WriteGate gate() {
        return gate;
    }

    ReceiptService receipts() {
        return receipts;
    }

    HistoryWriter history() {
        return history;
    }

    Rows rows() {
        return rows;
    }

    /** Adds a row to the history of the write; in a batch it waits for the rows of the other operations. */
    long append(WriteContext ctx, HistoryWriter.Entry entry) {
        return ctx.appendHistory(history, entry);
    }

    /** The time of the write, as exact as the ledger stores it. */
    Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
