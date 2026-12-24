// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.context;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.domain.value.AuthorId;

/**
 * Carries an authenticated MCP session caller ({@link AuthorId}) proven at the transport layer (such as OAuth 2.1
 * access-token verification) across a single tool execution via {@link ScopedValue}, without using {@code ThreadLocal}.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class CallerScope {

    public static final ScopedValue<AuthorId> AUTHENTICATED_AUTHOR = ScopedValue.newInstance();

    /** Returns the transport-authenticated {@link AuthorId} bound to the current execution scope, if any. */
    public static Optional<AuthorId> currentAuthor() {
        return AUTHENTICATED_AUTHOR.isBound() ? Optional.of(AUTHENTICATED_AUTHOR.get()) : Optional.empty();
    }

    /** Runs {@code action} (without checked exceptions) with {@code author} bound as the authenticated caller. */
    public static <T> T supplyAs(AuthorId author, Supplier<? extends T> action) {
        Objects.requireNonNull(author, "author");
        Objects.requireNonNull(action, "action");
        return ScopedValue.where(AUTHENTICATED_AUTHOR, author).call(action::get);
    }

    /** Runs {@code action} with {@code author} bound as the transport-authenticated caller. */
    public static <T> T callAs(AuthorId author, Callable<? extends T> action) throws Exception {
        Objects.requireNonNull(author, "author");
        return ScopedValue.where(AUTHENTICATED_AUTHOR, author).call(action::call);
    }

    /** Runs {@code action} with {@code author} bound as the transport-authenticated caller. */
    public static void runAs(AuthorId author, Runnable action) {
        Objects.requireNonNull(author, "author");
        ScopedValue.where(AUTHENTICATED_AUTHOR, author).run(action);
    }
}
