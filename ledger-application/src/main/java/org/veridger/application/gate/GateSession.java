// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.gate;

import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.veridger.application.ci.CiCaller;
import org.veridger.domain.context.ActorScope;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.value.AuthorId;

/**
 * The trusted caller of one write: who, through which channel. {@code console} is true only for the owner who is
 * signed in at the admin console and changes the state of a record there: that session records as the reviewer
 * channel and is not bound to the grants and the independent-session rule of an agent session (the console is the
 * exception the owner decided on). {@code ci} is non-null only for an authenticated CI credential ({@code vdu_} or
 * {@code vdc_}), which is authorized against CI tables rather than {@code session_grant}.
 */
public record GateSession(AuthorId author, Channel channel, boolean console, @Nullable CiCaller ci) {

    public static GateSession of(AuthorId author, Channel channel) {
        return new GateSession(author, channel, false, null);
    }

    public static GateSession of(AuthorId author, Channel channel, boolean console) {
        return new GateSession(author, channel, console, null);
    }

    /** The session of the signed-in owner at the admin console, writing a state change. */
    public static GateSession ownerConsole() {
        return new GateSession(AuthorId.OWNER, Channel.REVIEWER, true, null);
    }

    /** The session of an authenticated CI credential writing test results or syncing a test manifest. */
    public static GateSession ci(CiCaller caller) {
        return new GateSession(caller.authorId(), Channel.AUTHOR, false, caller);
    }

    /** Runs the work with the author bound for auditing; the binding ends when the work returns. */
    public <T> T bind(Supplier<T> work) {
        return ScopedValue.where(ActorScope.CURRENT, author).call(work::get);
    }
}
