// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

/**
 * The reason of a refusal, whose text is {@link #messageKey()} in the message bundles. {@link ErrorCode} has the reasons that the
 * machinery and the commands of both sides share; each side has an enum of its own for the others.
 */
public interface ErrorKey extends java.io.Serializable {

    /** The name of the reason (an enum constant name). */
    String name();

    /** The key of its message. */
    String messageKey();
}
