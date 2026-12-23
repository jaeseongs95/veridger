// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Names the purpose that a test class shows on the installed product. */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@interface ShowsPurpose {
    Purpose value();
}
