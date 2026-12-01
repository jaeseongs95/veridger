// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.gate;

import java.util.function.Supplier;
import org.veridger.domain.context.ActorScope;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.value.AuthorId;

/**
 * The trusted caller of one write: who, through which channel. {@code console} is true only for the owner who is
 * signed in at the admin console and changes the state of a record there: that session records as the reviewer
 * channel and is not bound to the grants and the independent-session rule of an agent session (the console is the
 * exception the owner decided on). Nothing else sets it.
 */
public record GateSession(AuthorId author, Channel channel, boolean console) {

    public GateSession(AuthorId author, Channel channel) {
        this(author, channel, false);
    }

    /** The session of the signed-in owner at the admin console, writing a state change. */
    public static GateSession ownerConsole() {
        return new GateSession(AuthorId.OWNER, Channel.REVIEWER, true);
    }

    /** Runs the work with the author bound for auditing; the binding ends when the work returns. */
    public <T> T bind(Supplier<T> work) {
        return ScopedValue.where(ActorScope.CURRENT, author).call(work::get);
    }
}
