// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import java.util.Map;

/**
 * Sets variables in the environment of a child process that a test starts on Windows. Windows treats the names of variables
 * without case, but the map of {@link ProcessBuilder#environment()} keeps every name as it is written, and the shell that started
 * the tests decides the case of the names it hands down (Git Bash hands down {@code PROGRAMFILES}, {@code SYSTEMROOT}, {@code TEMP}
 * and more in capitals, PowerShell hands down {@code ProgramFiles} and {@code Path}). A plain {@code put} with a name in another
 * case adds a second variable next to the inherited one, and the child gets both: Windows PowerShell 5.1 then stops at its
 * {@code Start-Process} with "Item has already been added". {@link #put(Map, String, String)} first removes every name that
 * equals the given one without case, so the child gets the one variable of the test, whatever the shell.
 */
public final class ChildEnvironment {

    private ChildEnvironment() {
    }

    /** Sets {@code name} to {@code value} and leaves no other name that differs from it in case only; other variables are kept. */
    public static void put(Map<String, String> environment, String name, String value) {
        environment.keySet().removeIf(name::equalsIgnoreCase);
        environment.put(name, value);
    }

    /** {@link #put(Map, String, String)} for each variable of {@code variables}. */
    public static void putAll(Map<String, String> environment, Map<String, String> variables) {
        variables.forEach((name, value) -> put(environment, name, value));
    }
}
