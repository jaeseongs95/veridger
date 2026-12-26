// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import java.util.List;
import java.util.Map;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Sets variables in the environment of a child process that a test starts on Windows. Windows treats the names of variables
 * without case, but the map of {@link ProcessBuilder#environment()} keeps every name as it is written, and the shell that started
 * the tests decides the case of the names it hands down (Git Bash hands down {@code PROGRAMFILES}, {@code SYSTEMROOT}, {@code TEMP}
 * and more in capitals, PowerShell hands down {@code ProgramFiles} and {@code Path}). A plain {@code put} with a name in another
 * case adds a second variable next to the inherited one, and the child gets both: Windows PowerShell 5.1 then stops at its
 * {@code Start-Process} with "Item has already been added". {@link #put(Map, String, String)} first removes every name that
 * equals the given one without case, so the child gets the one variable of the test, whatever the shell. In the same way a plain
 * {@code remove} takes away only the name in the case written, and a variable that the shell handed down in another case
 * ({@code PSMODULEPATH}, {@code classpath}) still reaches the child: {@link #remove(Map, String...)} removes every name that
 * equals one of the given ones without case.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ChildEnvironment {

    /**
     * The variables through which the environment hands options or a class path to every JVM that starts: a test that starts a
     * JVM of its own removes them ({@link #remove(Map, String...)}), so the JVM runs with the options of the test only.
     */
    public static final List<String> JVM_OPTION_VARIABLES = List.of("CLASSPATH", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS",
            "JDK_JAVA_OPTIONS");

    /** Sets {@code name} to {@code value} and leaves no other name that differs from it in case only; other variables are kept. */
    public static void put(Map<String, String> environment, String name, String value) {
        environment.keySet().removeIf(name::equalsIgnoreCase);
        environment.put(name, value);
    }

    /** {@link #put(Map, String, String)} for each variable of {@code variables}. */
    public static void putAll(Map<String, String> environment, Map<String, String> variables) {
        variables.forEach((name, value) -> put(environment, name, value));
    }

    /** Removes every variable whose name equals one of {@code names} without case; other variables are kept. */
    public static void remove(Map<String, String> environment, String... names) {
        remove(environment, List.of(names));
    }

    /** {@link #remove(Map, String...)} for the names of a list. */
    public static void remove(Map<String, String> environment, List<String> names) {
        environment.keySet().removeIf(present -> names.stream().anyMatch(present::equalsIgnoreCase));
    }
}
