// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline.testing;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * Runs the test only when the default file system can keep a secret owner-only: it supports POSIX permissions or ACLs
 * (the secret store protects with either, see {@code SecretProtection}). The condition is the capability of the file
 * system, not the name of the operating system. A test that asserts the POSIX mode itself uses
 * {@link RequiresPosixPermissions}.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
@ExtendWith(PosixCapabilityCondition.class)
public @interface RequiresOwnerOnlyStorage {
}
