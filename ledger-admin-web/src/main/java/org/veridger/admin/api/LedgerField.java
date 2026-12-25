// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.api;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The name that the ledger gives a field of a request when it refuses the value, for a field whose own name is another one:
 * {@code project_id} for the {@code id} of a new project. A field that has the same name in another spelling ({@code name_ko} and
 * {@code nameKo}) needs none ({@link RequestFields}).
 */
@Documented
@Target(ElementType.RECORD_COMPONENT)
@Retention(RetentionPolicy.RUNTIME)
public @interface LedgerField {

    String value();
}
