// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.function.Supplier;

/**
 * Where a screen service tells the console which page to show again if the operation it is about to do fails with a refusal of
 * the ledger (a 4xx failure): the page of the form with what the person typed and the reason of the refusal. The console hands
 * the service this one object with its single call, so the page the failure falls back to is the service's decision (it knows
 * what the screen shows) and not a second call of the handler to a service.
 *
 * <p>The page is read only if the operation fails, after the failure, so what it shows is the state after the refusal. The
 * console reads it in a transaction that can only read ({@link RefusedPages}).
 *
 * @param <T> what the service answers for the screen the page is made from
 */
public interface FailurePage<T> {

    /**
     * Registers the page to show if the operation fails. Call it before the operation; a failure of the input that the console
     * found already (a form that did not bind) is raised by this call, after the registration, so that the page shows that
     * failure too.
     *
     * @param page reads what the page is made from; called at most once, only on a failure
     */
    void show(Supplier<T> page);
}
