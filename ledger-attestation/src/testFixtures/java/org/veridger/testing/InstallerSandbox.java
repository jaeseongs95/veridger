// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The environment in which a test runs an installer of {@code deploy/} (the hook installer and the server installer for Windows)
 * so that the run touches nothing of the machine. The installers register Scheduled Tasks with {@code schtasks.exe} and, with
 * {@code --no-autostart}, ask for them and delete them: a run that reaches the real program makes, or removes, a task of the
 * user. The hook installer names only the {@code schtasks.exe} of the system folder (no variable and no PATH changes it), so a
 * test runs the copy that {@link #hookInstaller(Path)} makes of it, which names the {@code schtasks.cmd} of the sandbox instead.
 * Every run of an installer in a test takes its environment from {@link #apply(ProcessBuilder)}, which
 * <ul>
 * <li>puts a folder with a {@code schtasks.cmd} of the test in front of the PATH; the script logs every call, whatever its
 * arguments ({@code /Create}, {@code /Query}, {@code /Delete}, any other), keeps the task file of a {@code /Create}, answers
 * with the exit codes of {@link #createExitCode(int)} and {@link #queryExitCode(int)} and never starts the real program;</li>
 * <li>leaves one PATH variable. The environment of a process that Windows hands to Java holds the variable under the name
 * {@code Path}; a second name that differs in case ({@code PATH}) reaches the child as a second variable, and Windows PowerShell
 * 5.1 stops with "Key in dictionary: 'PATH' Key being added: 'Path'" (an installer cannot run at all);</li>
 * <li>sets the variables the script reads ({@code FAKE_SCHTASKS_*});</li>
 * <li>gives Windows PowerShell the file of its module analysis cache below the directory of the test
 * ({@code PSModuleAnalysisCachePath}). A run of a test has a home folder of the test ({@code USERPROFILE}) without
 * {@code AppData\Local}; without the variable Windows PowerShell finds no local application data folder and would write
 * the cache to {@code Microsoft\Windows\PowerShell\ModuleAnalysisCache} below its current directory, which is the folder of
 * the module when the test gives none, leaving a folder in the working tree.</li>
 * </ul>
 * The folder, the log, the task file and the cache are below the directory that {@link #in(Path)} is given (the temporary
 * directory of the test). The class is for the runs of Windows installers; the PATH is written with the separator of Windows.
 */
public final class InstallerSandbox {

    /** The one line of {@code deploy/install-hook.cmd} that names the program for the Scheduled Task: the schtasks.exe of the system folder. */
    public static final String SCHTASKS_LINE = "  $schtasksExe = Join-Path ([Environment]::SystemDirectory) 'schtasks.exe'";

    /** The name of the PATH variable; the name that the environment already has (in any case) is the one that is kept. */
    private static final String PATH_NAME = "PATH";
    private static final String LOG_VARIABLE = "FAKE_SCHTASKS_LOG";
    private static final String CREATE_VARIABLE = "FAKE_SCHTASKS_CREATE";
    private static final String QUERY_VARIABLE = "FAKE_SCHTASKS_QUERY";
    private static final String MODULE_CACHE_VARIABLE = "PSModuleAnalysisCachePath";

    private final Path folder;
    private final Path log;
    private final Path moduleCache;
    private int createExit;
    private int queryExit = 1;

    private InstallerSandbox(Path folder, Path log, Path moduleCache) {
        this.folder = folder;
        this.log = log;
        this.moduleCache = moduleCache;
    }

    /** The sandbox below a directory of the test: the folder {@code fake-schtasks} with the script, and the log {@code schtasks.log}. */
    public static InstallerSandbox in(Path directory) throws IOException {
        Path folder = Files.createDirectories(directory.resolve("fake-schtasks"));
        Files.writeString(folder.resolve("schtasks.cmd"), String.join("\r\n", "@echo off",
                "echo(%* >> \"%" + LOG_VARIABLE + "%\"",
                "if /I \"%~1\"==\"/Create\" copy /y \"%~5\" \"%" + LOG_VARIABLE + "%.xml\" >nul 2>nul",
                "if /I \"%~1\"==\"/Create\" exit /b %" + CREATE_VARIABLE + "%",
                "if /I \"%~1\"==\"/Query\" exit /b %" + QUERY_VARIABLE + "%",
                "exit /b 0", ""), StandardCharsets.US_ASCII);
        return new InstallerSandbox(folder, directory.resolve("schtasks.log"), directory.resolve("ModuleAnalysisCache"));
    }

    /** The exit code of {@code /Create} (default 0: the task is made); another value plays a registration that fails. */
    public InstallerSandbox createExitCode(int code) {
        createExit = code;
        return this;
    }

    /** The exit code of {@code /Query} (default 1: there is no task); 0 plays a task that exists. */
    public InstallerSandbox queryExitCode(int code) {
        queryExit = code;
        return this;
    }

    /** The folder that goes in front of the PATH of every run. */
    public Path folder() {
        return folder;
    }

    /** The file that Windows PowerShell of a run keeps its module analysis cache in. */
    public Path moduleCache() {
        return moduleCache;
    }

    /** The task file that the last {@code /Create} was given (the script keeps a copy of it). */
    public Path taskFile() {
        return log.resolveSibling(log.getFileName() + ".xml");
    }

    /**
     * Puts the PATH, the variables of the script and the module cache of PowerShell into the environment of a process that is
     * not started yet.
     */
    public void apply(ProcessBuilder builder) {
        Map<String, String> environment = builder.environment();
        List<String> names = new ArrayList<>();
        for (String name : environment.keySet()) {
            if (PATH_NAME.equalsIgnoreCase(name)) {
                names.add(name);
            }
        }
        Collections.sort(names);
        String kept = names.isEmpty() ? "Path" : names.getFirst();
        String inherited = names.isEmpty() ? "" : environment.get(kept);
        for (String name : names) {
            environment.remove(name);
        }
        variables(inherited).forEach((name, value) -> {
            if (PATH_NAME.equalsIgnoreCase(name)) {
                environment.put(kept, value);
            } else {
                ChildEnvironment.put(environment, name, value);
            }
        });
    }

    /**
     * The variables that {@link #apply(ProcessBuilder)} puts into an environment whose PATH is {@code inheritedPath}: for a shell
     * that is already running and takes them for one call ({@code ShellBatch}), where the PATH is the one variable of its
     * environment that Windows reads without case.
     */
    public Map<String, String> variables(String inheritedPath) {
        Map<String, String> variables = new LinkedHashMap<>();
        variables.put("Path", folder + ";" + inheritedPath);
        variables.put(LOG_VARIABLE, log.toString());
        variables.put(CREATE_VARIABLE, Integer.toString(createExit));
        variables.put(QUERY_VARIABLE, Integer.toString(queryExit));
        variables.put(MODULE_CACHE_VARIABLE, moduleCache.toString());
        return variables;
    }

    /**
     * The copy of a hook installer ({@code deploy/install-hook.cmd}, or a copy of it that a test made) in which the
     * {@code schtasks.cmd} of the sandbox takes the place of the {@code schtasks.exe} of Windows: its one line that names the
     * program ({@link #SCHTASKS_LINE}) names the script of the sandbox, and nothing else changes. The copy is the file of the same
     * name in the folder {@code installer} beside the folder of the sandbox. A script without exactly one such line is refused,
     * because a run of it could reach the program of Windows.
     */
    public Path hookInstaller(Path script) throws IOException {
        String text = Files.readString(script, StandardCharsets.UTF_8);
        int first = text.indexOf(SCHTASKS_LINE);
        if (first < 0 || text.indexOf(SCHTASKS_LINE, first + SCHTASKS_LINE.length()) >= 0) {
            throw new IllegalStateException(script + " does not name the schtasks of Windows in exactly one line: " + SCHTASKS_LINE);
        }
        String own = "  $schtasksExe = '" + folder.resolve("schtasks.cmd").toString().replace("'", "''") + "'";
        Path copy = Files.createDirectories(folder.resolveSibling("installer")).resolve(script.getFileName());
        Files.writeString(copy, text.replace(SCHTASKS_LINE, own), StandardCharsets.UTF_8);
        return copy;
    }

    /** The arguments of every call of schtasks so far, one line each (echo leaves a space at the end of the line); empty when none was made. */
    public List<String> calls() throws IOException {
        if (!Files.exists(log)) {
            return List.of();
        }
        return Files.readAllLines(log, StandardCharsets.ISO_8859_1).stream().map(String::strip).toList();
    }

    /** Forgets the calls so far. */
    public void reset() throws IOException {
        Files.deleteIfExists(log);
    }
}
