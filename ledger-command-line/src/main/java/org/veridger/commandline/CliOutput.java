// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

/** The single target for what a successful command prints; refusals are not printed here, Boot reports them ({@link CliFailureAnalyzer}). */
public interface CliOutput {

    void info(String text);

    /**
     * A notice about something the command did not do but went on without (it is not a refusal). It goes to the standard error,
     * so that what a successful command prints stays what a script reads.
     */
    void warn(String text);
}
