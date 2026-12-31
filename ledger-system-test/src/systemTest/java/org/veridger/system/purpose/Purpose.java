// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

/** What Veridger is for. Each purpose is shown on the installed product by the test class that names it. */
enum Purpose {
    /** Work is approved by somebody who had no part in it. */
    INDEPENDENT_REVIEW,
    /** Work is reported as done with the evidence that shows it. */
    COMPLETION,
    /** A session reads and does what the owner granted, and nothing else. */
    PERMISSION,
    /** The numbered test cases of the work are met by real results before the work is done. */
    TEST_CASES,
    /** The rules of the project are read in their current revision before the work goes on. */
    WORK_RULES,
    /** The history keeps who changed what, and nobody can change it afterwards. */
    HISTORY,
    /** The owner reads and handles the ledger on the device at hand. */
    OWNER_CONSOLE,
    /** Secrets, keys and files stay where they are put. */
    CONFINEMENT,
    /** A call sent again is carried out once, and one bad answer does not stop the program that every agent shares. */
    DELIVERY
}
