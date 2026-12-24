// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * On a parameterized test that asks for a {@link HookJar}: its invocations share one {@link TestWorkspace} whose resident program
 * was started once, with {@link HookJar#prepareResident()}, before the first of them. For calls that leave nothing behind which
 * another invocation looks at: the subject is the answer of a running program, not its start. Every invocation still gets a
 * {@link HookJar} and a {@link HookFixture} of its own; the workspace ends with the last invocation.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@interface OneResident {
}
