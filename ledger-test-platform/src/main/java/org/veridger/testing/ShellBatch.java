// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * One Windows PowerShell 5.1 that runs many scripts of a test, one after the other, instead of a new {@code powershell.exe} for
 * each. Starting Windows PowerShell costs about a second; a test that checks a function of a script with ten inputs paid that ten
 * times to learn ten answers of the same function. A batch starts PowerShell once and runs each script with {@code &}: the
 * script gets a scope of its own, its {@code exit} ends the script only and gives its code, and its output (every stream) is
 * the answer.
 *
 * <p>What a script changes in the session does not reach the next one: the environment variables and the console encodings are
 * put back after each script, and each script starts in the folder of its call (the location of PowerShell and the current
 * folder of the process). Variables that a script writes to {@code $global:} are not put back; the scripts of the tests do not
 * write them.
 *
 * <p>A script ends with {@code exit <code>}; one that ends without it reports the code of the last native command it ran, or
 * 0. An error that the script does not catch ends it with code 1 and its text, as {@code powershell.exe -File} does. A script
 * that runs longer than the time limit of the call ends the session: the call fails, and the next call starts a new session.
 *
 * <p>A batch belongs to one test class: the class registers it as a static field with {@code @RegisterExtension}, and the batch
 * ends with the class. Windows PowerShell starts with the first call, so a class whose tests are skipped on a host without it
 * never starts one. The calls of a batch run one after the other.
 */
public final class ShellBatch implements AfterAllCallback {

    /** The time a script may run before the session is ended. */
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(120);

    private static final String END = "@@shellbatch-end ";

    // The loop of the session. Each request is one line: Base64 of the UTF-8 of a JSON object {script, args, env, dir, out}. The
    // output of the script goes, as UTF-8 without a byte order mark, to the file that out names, and the answer is one line that
    // starts with END and gives the exit code. Lines that a script writes to the console itself, outside its output streams,
    // come before the end line and belong to the same call.
    private static final String LOOP = """
            $ErrorActionPreference = 'Stop'
            $utf8 = New-Object System.Text.UTF8Encoding $false
            [Console]::InputEncoding = $utf8
            [Console]::OutputEncoding = $utf8
            $in = [Console]::In
            $out = [Console]::Out
            while ($null -ne ($line = $in.ReadLine())) {
              $request = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($line)) | ConvertFrom-Json
              $savedEnv = @{}
              Get-ChildItem env: | ForEach-Object { $savedEnv[$_.Name] = $_.Value }
              if ($null -ne $request.env) {
                foreach ($p in $request.env.PSObject.Properties) {
                  if ($null -eq $p.Value) { Remove-Item -LiteralPath ('env:' + $p.Name) -ErrorAction SilentlyContinue }
                  else { Set-Item -LiteralPath ('env:' + $p.Name) -Value $p.Value }
                }
              }
              $argv = @()
              if ($null -ne $request.args) { $argv = @($request.args) }
              $lines = New-Object System.Collections.Generic.List[string]
              $global:LASTEXITCODE = 0
              $code = 0
              Set-Location -LiteralPath $request.dir
              [Environment]::CurrentDirectory = $request.dir
              try {
                $ErrorActionPreference = 'Continue'
                & $request.script @argv *>&1 | ForEach-Object { $lines.Add(($_ | Out-String -Width 4096).TrimEnd("`r", "`n")) }
                $code = $global:LASTEXITCODE
                if ($null -eq $code) { $code = 0 }
              } catch {
                $lines.Add(($_ | Out-String -Width 4096).TrimEnd("`r", "`n"))
                $code = 1
              } finally {
                $ErrorActionPreference = 'Stop'
                foreach ($name in @(Get-ChildItem env: | ForEach-Object { $_.Name })) {
                  if (-not $savedEnv.ContainsKey($name)) { Remove-Item -LiteralPath ('env:' + $name) -ErrorAction SilentlyContinue }
                }
                foreach ($name in $savedEnv.Keys) { Set-Item -LiteralPath ('env:' + $name) -Value $savedEnv[$name] }
                [Console]::InputEncoding = $utf8
                [Console]::OutputEncoding = $utf8
              }
              [IO.File]::WriteAllText($request.out, ($lines -join "`n"), $utf8)
              $out.WriteLine('@@shellbatch-end ' + $code)
              $out.Flush()
            }
            """;

    private @Nullable Path folder;
    private @Nullable Session session;
    private long calls;

    private ShellBatch() {
    }

    /**
     * A batch of the Windows PowerShell of this host for one test class. Its first call fails when the host has no Windows
     * PowerShell: a test checks {@link HostShells#hasCmdAndPowerShell()} first.
     */
    public static ShellBatch powerShell() {
        return new ShellBatch();
    }

    /** The exit code and the output of one script; the output has its lines joined with {@code \n} and no trailing line break. */
    public record Result(int exitCode, String output) {

        /** {@code "<code> <output>"}, the form in which the tests compared the answer of a {@code powershell.exe -File}. */
        public String codeAndOutput() {
            return exitCode + " " + output;
        }
    }

    /** Runs {@code script} with {@code args} in a folder of the batch. */
    public Result run(Path script, String... args) {
        return run(script, Map.of(), List.of(args));
    }

    /**
     * Runs {@code script} with {@code args}; {@code environment} is set for this script only (a {@code null} value removes the
     * variable). The script starts in a folder of the batch.
     */
    public Result run(Path script, Map<String, @Nullable String> environment, List<String> args) {
        return run(script, environment, args, null, DEFAULT_TIMEOUT);
    }

    /** {@link #run(Path, Map, List)} in {@code directory} (the folder of the batch when {@code null}), with a time limit of its own. */
    public synchronized Result run(Path script, Map<String, @Nullable String> environment, List<String> args, @Nullable Path directory,
            Duration timeout) {
        Session active = session;
        Path workDir = folder;
        if (active == null) {
            Path exe = HostShells.findPowerShellExe()
                    .orElseThrow(() -> new IllegalStateException("no Windows PowerShell on this host"));
            if (workDir == null) {
                try {
                    workDir = Files.createTempDirectory("shell-batch-");
                } catch (IOException e) {
                    throw new UncheckedIOException("cannot make the folder of the batch", e);
                }
                folder = workDir;
            }
            active = Session.start(exe, workDir);
            session = active;
        }
        Path batchFolder = Objects.requireNonNull(workDir, "folder");
        boolean answered = false;
        try {
            Path output = batchFolder.resolve("output-" + ++calls + ".txt");
            Result result = active.call(script, environment, args, directory == null ? batchFolder : directory, output, timeout);
            answered = true;
            return result;
        } finally {
            if (!answered) {
                // a script that hangs or a session that broke is not asked to end: the next call starts a new session
                active.kill();
                session = null;
            }
        }
    }

    /** Ends the session, when there is one, and removes the folder of the batch. */
    @Override
    public synchronized void afterAll(ExtensionContext context) throws IOException {
        if (session != null) {
            session.end();
            session = null;
        }
        if (folder != null) {
            try (Stream<Path> files = Files.walk(folder)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(file);
                }
            }
            folder = null;
        }
    }

    /** A running {@code powershell.exe} with the loop, and the thread that reads its lines. */
    private record Session(Process process, BufferedWriter requests, BlockingQueue<String> lines) {

        private static final String CLOSED = "\u0000closed";

        static Session start(Path powerShell, Path folder) {
            try {
                Files.createDirectories(folder);
                Path loop = Files.writeString(Files.createTempFile(folder, "shell-batch-", ".ps1"),
                        "\uFEFF" + LOOP.replace("\n", "\r\n"), StandardCharsets.UTF_8);
                ProcessBuilder builder = new ProcessBuilder(powerShell.toString(), "-NoLogo", "-NoProfile", "-NonInteractive",
                        "-ExecutionPolicy", "Bypass", "-File", loop.toString()).directory(folder.toFile()).redirectErrorStream(true);
                // the modules of the PowerShell 7 that may have started the tests are not for Windows PowerShell 5.1; Windows
                // treats the name without case, and the shell that started the tests decides its case
                builder.environment().keySet().removeIf("PSModulePath"::equalsIgnoreCase);
                Process process = builder.start();
                BlockingQueue<String> lines = new LinkedBlockingQueue<>();
                Thread.ofVirtual().name("shell-batch-reader").start(() -> {
                    try (BufferedReader reader = process.inputReader(StandardCharsets.UTF_8)) {
                        for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                            lines.add(line);
                        }
                    } catch (IOException e) {
                        // the output cannot be read any more: the caller sees why, before CLOSED tells it the session is over
                        lines.add("shell-batch: the output of Windows PowerShell cannot be read: " + e.getMessage());
                    } finally {
                        lines.add(CLOSED);
                    }
                });
                return new Session(process, process.outputWriter(StandardCharsets.UTF_8), lines);
            } catch (IOException e) {
                throw new UncheckedIOException("cannot start Windows PowerShell", e);
            }
        }

        Result call(Path script, Map<String, @Nullable String> environment, List<String> args, Path directory, Path output,
                Duration timeout) {
            Map<String, @Nullable String> env = new LinkedHashMap<>(environment);
            String request = "{\"script\":" + json(script.toString()) + ",\"dir\":" + json(directory.toString()) + ",\"args\":["
                    + String.join(",", args.stream().map(Session::json).toList()) + "],\"env\":{"
                    + String.join(",", env.entrySet().stream().map(e -> json(e.getKey()) + ":" + json(e.getValue())).toList())
                    + "},\"out\":" + json(output.toString()) + "}";
            try {
                requests.write(Base64.getEncoder().encodeToString(request.getBytes(StandardCharsets.UTF_8)));
                requests.newLine();
                requests.flush();
            } catch (IOException e) {
                throw new UncheckedIOException("Windows PowerShell does not take the request for " + script, e);
            }
            List<String> loose = new ArrayList<>();
            long deadline = System.nanoTime() + timeout.toNanos();
            while (true) {
                String line;
                try {
                    line = lines.poll(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("interrupted while " + script + " ran", e);
                }
                if (line == null) {
                    throw new AssertionError(script + " did not end within " + timeout + "; it wrote: " + String.join("\n", loose));
                }
                if (CLOSED.equals(line)) {
                    throw new IllegalStateException("Windows PowerShell ended while " + script + " ran; it wrote: "
                            + String.join("\n", loose));
                }
                if (line.startsWith(END)) {
                    int code = Integer.parseInt(line.substring(END.length()).strip());
                    String captured;
                    try {
                        captured = Files.readString(output, StandardCharsets.UTF_8);
                        Files.delete(output);
                    } catch (IOException e) {
                        throw new UncheckedIOException("cannot read what " + script + " wrote", e);
                    }
                    List<String> all = new ArrayList<>(loose);
                    if (!captured.isEmpty()) {
                        all.add(captured);
                    }
                    return new Result(code, String.join("\n", all).strip());
                }
                loose.add(line);
            }
        }

        void end() {
            try {
                requests.close();
            } catch (IOException e) {
                // the loop never sees the end of its input, so it is not waited for
                kill();
                return;
            }
            try {
                if (!process.waitFor(10, TimeUnit.SECONDS)) {
                    kill();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                kill();
            }
        }

        void kill() {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
        }

        private static String json(@Nullable String value) {
            if (value == null) {
                return "null";
            }
            StringBuilder text = new StringBuilder("\"");
            for (char c : value.toCharArray()) {
                switch (c) {
                    case '"' -> text.append("\\\"");
                    case '\\' -> text.append("\\\\");
                    case '\n' -> text.append("\\n");
                    case '\r' -> text.append("\\r");
                    case '\t' -> text.append("\\t");
                    default -> {
                        if (c < 0x20) {
                            text.append(String.format("\\u%04x", (int) c));
                        } else {
                            text.append(c);
                        }
                    }
                }
            }
            return text.append('"').toString();
        }
    }
}
