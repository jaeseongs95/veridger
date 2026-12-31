// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import org.springframework.context.annotation.Import;

/** The parts of the console that only this package can name, for {@code AdminTestBeans#open}. */
final class ConsoleTestBeans {

    /** The overview page: its controller, its service and what they show the rows with. */
    @Import({OverviewController.class, OverviewService.class, AttentionRows.class, Labels.class, Links.class, Pages.class})
    static class Overview {
    }

    /** The page models of the tests of the ledger. */
    @Import({TestPages.class, Links.class})
    static class Tests {
    }

    private ConsoleTestBeans() {
    }
}
