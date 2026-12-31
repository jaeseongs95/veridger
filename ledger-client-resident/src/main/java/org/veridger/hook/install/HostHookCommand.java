// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.veridger.hook.Client;

/**
 * The hook command of one host as its configuration stores it. A host that takes a program with an argument list starts it
 * without a shell and gets {@code arguments}; a host that takes only one line for its shell gets the whole call in {@code command},
 * with the two paths quoted as literals of that shell, and no {@code arguments}.
 */
public record HostHookCommand(String command, List<String> arguments) {

    private static final Pattern POSIX_SAFE_WORD = Pattern.compile("^[A-Za-z0-9_@%+=:,./-]+$");
    /** PowerShell ends a single-quoted literal at each of these characters; a doubled one stands for itself. */
    private static final Pattern POWERSHELL_QUOTE = Pattern.compile("['‘’‚‛]");
    private static final String FLAGS_TEXT = String.join(" ", HookInstallWorkflow.JVM_FLAGS);

    public HostHookCommand {
        PinnedDirs.rejectControlBreaks(command, "command");
        Objects.requireNonNull(arguments, "arguments");
        arguments = List.copyOf(arguments);
    }

    /** The program and arguments of the hook of {@code client}, which every form below stands for. */
    public static List<String> call(String javaExecutable, String jarPath, Client client) {
        PinnedDirs.rejectControlBreaks(javaExecutable, "javaExecutable");
        PinnedDirs.rejectControlBreaks(jarPath, "jarPath");
        Objects.requireNonNull(client, "client");
        List<String> call = new ArrayList<>();
        call.add(javaExecutable);
        call.addAll(HookInstallWorkflow.JVM_FLAGS);
        call.add("-jar");
        call.add(jarPath);
        call.add(client.argument());
        return List.copyOf(call);
    }

    /** The command in the form that {@code client} takes on a host with shells of the given {@code style}. */
    static HostHookCommand forHost(
            HookInstallEnvironment.CommandStyle style, String javaExecutable, String jarPath, Client client) {
        if (client == Client.CLAUDE) {
            return withoutShell(javaExecutable, jarPath, client);
        }
        return switch (style) {
            case POSIX_SHELL -> posixLine(javaExecutable, jarPath, client);
            case WINDOWS_SHELLS -> client == Client.CODEX
                    ? powerShellLine(javaExecutable, jarPath, client)
                    : cmdLine(javaExecutable, jarPath, client);
        };
    }

    /** A program with an argument list, which the host starts without a shell. */
    static HostHookCommand withoutShell(String javaExecutable, String jarPath, Client client) {
        List<String> call = call(javaExecutable, jarPath, client);
        return new HostHookCommand(call.getFirst(), call.subList(1, call.size()));
    }

    /** A line for {@code sh -c}. */
    static HostHookCommand posixLine(String javaExecutable, String jarPath, Client client) {
        return line("", posixWord(javaExecutable), posixWord(jarPath), client, "");
    }

    /** A line for PowerShell, which passes the exit code of the hook on. */
    static HostHookCommand powerShellLine(String javaExecutable, String jarPath, Client client) {
        return line("& ", powerShellLiteral(javaExecutable), powerShellLiteral(jarPath), client, "; exit $LASTEXITCODE");
    }

    /**
     * A line for {@code cmd.exe}, which expands {@code %NAME%} inside quotes too, and {@code !NAME!} on a host that has delayed
     * expansion on, and has no way to write a percent or exclamation sign that stays in both.
     *
     * @throws HookInstallException when a path has a percent sign, an exclamation mark or a quote
     */
    static HostHookCommand cmdLine(String javaExecutable, String jarPath, Client client) {
        return line("", cmdWord(javaExecutable, client), cmdWord(jarPath, client), client, "");
    }

    /** Quotes one POSIX shell word, leaving safe bare paths unchanged and single-quoting everything else. */
    static String posixWord(String value) {
        PinnedDirs.rejectControlBreaks(value, "shell argument");
        if (POSIX_SAFE_WORD.matcher(value).matches()) {
            return value;
        }
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private static HostHookCommand line(String prefix, String java, String jar, Client client, String suffix) {
        return new HostHookCommand(
                prefix + java + " " + FLAGS_TEXT + " -jar " + jar + " " + client.argument() + suffix, List.of());
    }

    private static String powerShellLiteral(String path) {
        return "'" + POWERSHELL_QUOTE.matcher(forwardSlashes(path)).replaceAll("$0$0") + "'";
    }

    private static String cmdWord(String path, Client client) {
        if (path.indexOf('%') >= 0 || path.indexOf('!') >= 0 || path.indexOf('"') >= 0) {
            throw new HookInstallException(client.argument() + " runs its hook in cmd.exe, which cannot take the path " + path
                    + ": choose a folder without a percent sign, an exclamation mark or a quote (--data-dir, --java)", null);
        }
        return "\"" + forwardSlashes(path) + "\"";
    }

    private static String forwardSlashes(String path) {
        return path.replace('\\', '/');
    }
}
