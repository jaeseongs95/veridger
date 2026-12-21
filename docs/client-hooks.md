# Agent integration guide

[한국어](client-hooks.ko.md) · [Guide index](guide.md)

## Connect the MCP client

In the host's MCP settings, register a Streamable HTTP server with the instance's `/mcp` URL. On the same host, the default is `http://127.0.0.1:8765/mcp`. Use the instance's `ledger.mcp.token` as the Bearer credential. For a remote instance, use the HTTPS URL configured by the operator. A client that cannot run the hook connects through OAuth instead; see [remote MCP clients](remote-mcp-clients.md).

## Install or update the hook

Run the installer on the host where the agent runs, with Java 25 available on its `PATH`. Use `sh deploy/install-hook.sh --hosts=codex,claude,antigravity` on Linux or `deploy\install-hook.cmd --hosts=codex,claude,antigravity` on Windows. Keep only the host names you use. The installer takes the release it belongs to; `--version=vX.Y.Z` (or `latest`) selects another release, which is verified in the same way.

| Host | Hook configuration and session identity |
|---|---|
| [Codex](../clients/codex/README.md) | Review and trust the installed hook in `/hooks`. Grants use `codex:<session_id>`. |
| [Claude Code](../clients/claude/README.md) | Load the hook in Claude Code's `PreToolUse` configuration. Grants use `claude:<session_id>`. |
| [Antigravity](../clients/antigravity/README.md) | Load the Antigravity hook. The installer uses `antigravity` and grants use `gemini:<conversationId>`. |

The vendor pages describe plugin and manual installation. Keep `ledger-client-hook.jar` and `ledger-hook-resident.jar` together when installing manually.

Both installers (`deploy/install-hook.sh`, `deploy/install-hook.cmd`) are thin pre-jar bootstraps using native system tools only (`curl`/`curl.exe`, `ssh-keygen`/`ssh-keygen.exe`, `sha256sum`/`shasum`/`certutil.exe`, `umask 077`/`icacls.exe`). They verify the release signature, release line, and SHA-256 digests in a private staging directory and hand off directly to `ledger-hook-resident.jar install-hook`, which merges host configurations with backups and does four more things:

- **Start at login.** The resident program is gone after a restart of the PC. The installer registers it so that it starts again: on Windows a Scheduled Task named `Veridger Hook Resident` of the current user (a logon trigger, the run level `LeastPrivilege`, hidden, no time limit, one instance; it runs `javaw.exe -jar ledger-client-hook.jar start`), on Linux the systemd user service `veridger-hook-resident` (`~/.config/systemd/user/`, enabled with `systemctl --user enable`; `KillMode=process`, so that a `start` that fails does not take the program that is still starting with it; a user service starts at the first login of the user, and `loginctl enable-linger <user>` makes it start at boot), on macOS the launchd agent `org.veridger.hook-resident` (`~/Library/LaunchAgents/`, `RunAtLoad`). The registration names the jar of this installation, so every installation or update writes it again. A registration that fails is a warning and the installation goes on; the first call of a host after a restart starts the program, as it did before. `--no-autostart` registers nothing and removes the registration of an earlier installation.
- **Install the `ledger-cli` command.** The files of an attachment travel with `ledger-cli attachments-upload` and `attachments-download`, so the installer also puts `ledger-cli.jar` of the release (verified like the hook jars) in `~/.local/share/veridger-cli/<version>` (Windows: `%LOCALAPPDATA%\Programs\veridger-cli\<version>`) and writes the command `ledger-cli` that runs it with the Java of the installation: a script in `~/.local/bin`, or `ledger-cli.cmd` in `%LOCALAPPDATA%\Microsoft\WindowsApps`, a folder that the `PATH` of every user has (no `PATH` is edited). `--cli-bin=<dir>` writes the command into another folder, and the installer warns when that folder is not on the `PATH`. A file of that name that the installer did not write is kept as `ledger-cli.backup` (`ledger-cli.cmd.backup`). A directory of your own jars (`--jars`) without `ledger-cli.jar` installs no command. The server address of a transfer comes with the data of `artifact_begin` and `artifact_read` (`transferUrl`), so the command needs no `--url` on a server whose owner has set it.
- **Run what it stored.** The smoke test does not call Java directly. It runs the command that is stored in the configuration of each host, in the shell in which that host runs it. A command that its host cannot run therefore fails the installation and not the first write of the user. Codex runs the command in the shell of the session: PowerShell on Windows (`pwsh`, else `powershell`, started as `-NoProfile -Command`; `cmd.exe` only when Codex finds no PowerShell) and the shell of the user elsewhere, so the installer runs it on Windows in PowerShell the way Codex starts it and in `cmd.exe`. Claude Code runs it in Git Bash on Windows, or in PowerShell when Git Bash is not installed (`CLAUDE_CODE_GIT_BASH_PATH` names the Git Bash it uses, when it is an existing file named `bash.exe`, `sh.exe`, `bash` or `sh`; any other value is ignored and Git Bash is searched for as if the variable were not set, and so does the installer, with a warning; before Claude Code v2.1.219 such a variable stops Claude Code at its start), and in `sh` elsewhere; the installer stores a quoted command for Git Bash and an explicit `powershell.exe -EncodedCommand` command when there is no Git Bash, and runs it in that shell. The Antigravity documentation does not say which shell runs a hook command; the installer runs the stored command in `cmd.exe` on Windows and `sh -c` elsewhere. A path that a host's shell would read as syntax (for example a folder named `%PATH%` for `cmd.exe`) fails the installation with the name of the shell.
- **Report.** It prints the key command for the owner, as before.

## Verify the connection

1. Start a new agent session and confirm the MCP tool list loads. Check the endpoint and Bearer credential if it cannot connect.
2. Register the host key of the PC, once for each PC account and MCP server. On the host, run `java -jar <plugin>/lib/ledger-client-hook.jar host-key ledger`. The last word is the name the host uses for the MCP server (`ledger` in `mcp__ledger__...`). The command creates the key on its first run and prints three lines: `server:`, `public-key:` and `fingerprint:`. Give them to the owner, who registers them on the server with `java -jar ledger-cli.jar host-key-register work-pc "<the three lines>" <fingerprint>`, where `work-pc` names the PC and `<fingerprint>` is the value the PC showed. The registration covers every session of that PC.
3. Call `ledger_whoami` from the host. Confirm the returned author identifies the intended session. `HOST_ATTESTATION_REQUIRED` means the call arrived without the required host attestation. Check hook loading, trust, Java, and the two JARs. `ATTESTATION_SIGNATURE_INVALID` means this server has no live host key that matches the one this PC signed with: the key is not registered, was revoked, or was made for another server name. Repeat step 2. `ATTESTATION_UNSIGNED` means an older hook sent the plain `<vendor>:<session-id>`. Update the hook.
4. In **Session grants**, give that author the permissions it needs for the project (including `read` to inspect the project). Call `ledger_whoami` again to confirm its live grants. If a read or write returns `SESSION_NOT_GRANTED`, check the project, permission, and expiry. See the [MCP reference](mcp.md) for the input and permission contracts.

## Client hooks

The hook is two programs that lie next to each other in the plugin folder. The hosts run the **light client**,
`ledger-client-hook.jar`, which serves all clients; the first argument selects the client:
`java -jar ledger-client-hook.jar claude`, `codex` or `antigravity`. Its code uses no JDK module beyond `java.base` and no Spring,
Jackson or logging library; the jar also holds the file protection of `ledger-files` and JNA. A call to a running resident program
loads no JNA class: JNA is loaded on Windows only, when the client starts the resident program. For every call the client
carries the input of the host over the loopback to the **resident program**,
`ledger-hook-resident.jar` (a Spring Boot application), and prints what that answers. What the host sees did not change: the host
JSON on the standard input, only the answer on the standard output (no JVM line, no log line), the exit codes and what a failure
means. The plugin directories are in `clients/claude`, `clients/codex` and `clients/antigravity` (see the README of each). For guided installation or upgrades, run `deploy/install-hook.sh` (Linux) or `deploy\install-hook.cmd` (Windows). They download the hook JARs of their own release and verify the signature of `SHA256SUMS` (see Verifying a release in the installation guide) and then the digests in a private staging directory, before delegating to `ledger-hook-resident.jar install-hook` to merge Codex, Claude and Antigravity hook configurations with backups, start the resident program, and run a live smoke test. The hook
needs a Java 25 runtime on the `PATH` of the client host; with no hook, or a failing hook, every read, write and attachment call is refused with
`HOST_ATTESTATION_REQUIRED`.

The hook signs all 49 attested Veridger tools: the 23 write and session tools (including `ledger_whoami`, `ledger_rule_drafts`, and `ledger_test_case_save`), all 21 read tools, and the five attachment tools (`artifact_begin`, `artifact_chunk`, `artifact_finish`, `artifact_status`, `artifact_read`), named `mcp__<server>__ledger_<op>` or `mcp__<server>__<server>_ledger_<op>` (Codex Apps: `mcp__codex_apps__app_<app>_ledger_<op>`). Only `artifact_download_chunk` (authorized by its `downloadTicket`) and non-Veridger tools pass unchanged.
The value of `_hostAttestation` is a signed token, `ala5.<clientVersion>.<author>.<tool>.<operationKey>.<argumentsDigest>.<issuedAt>.<keyId>.<signature>`. The client version is the release of the hook (`MAJOR.MINOR.PATCH`). The author is `<vendor>:<session-id>` (for example
`claude:1f2e3d4c` or `codex:9a8b7c6d`). The signature covers the client version, the author, the tool, the `operationKey`, the digest of the arguments (SHA-256 of their RFC 8785 canonical form), the issue time and the `keyId`, which is the fingerprint of the host key. If the model supplies `_hostAttestation` itself, the hook refuses the call (`RESERVED_FIELD`). A token signed for one call cannot be used for another tool, another `operationKey` or other arguments.

- The host key is one Ed25519 key pair for each PC account and each MCP server name. The hook creates it on first use and keeps it in `~/.veridger/host-keys` (set the absolute path in `LEDGER_HOOK_KEY_DIR` to use another folder), in a file named after the SHA-256 of the server name plus `.key`. The folder and the file are owner-only (POSIX `rwx------` and `rw-------`, or an ACL for the one account). A session has no key of its own: every session on that PC signs with the same host key, and the `grant` of its author still decides what the session may do. `java -jar ledger-client-hook.jar host-key <server>` prints the server, the public key (X.509 DER in base64) and the fingerprint (SHA-256, 64 hex characters) for the owner, and never the private key.
- Only the owner registers keys: `host-key-register <label> <public-key-or-block> <fingerprint>`, `host-key-revoke <fingerprint-or-label>` and `host-key-list` of `ledger-cli` (see the [administrator guide](administration.md)). No MCP tool and no admin web page registers a key. A revoked key is closed, not deleted, and the owner audit trail records the registration and the revocation.
- The server checks a call in this order: the form of the value, the major version of the hook, the parse, the author format, the signature under a live registered host key, the binding to the tool, the `operationKey` and the arguments, the time window (`ledger.attestation.window`, default 5 minutes), and only then the live grants of the session (`session_grant`). A missing value is `HOST_ATTESTATION_REQUIRED`, a plain `<vendor>:<session-id>` is `ATTESTATION_UNSIGNED`, a hook of another major version than the server, or one that sends an older token format, is `CLIENT_VERSION_UNSUPPORTED` (see [compatibility](compatibility.md#client-and-server)), and any other malformed value is `ATTESTATION_MALFORMED`. A key that is not registered, was revoked or made a wrong signature is always `ATTESTATION_SIGNATURE_INVALID`, so a caller cannot find out which keys exist. A binding mismatch is `ATTESTATION_BINDING_MISMATCH` (`details.field` names `tool`, `operationKey` or `arguments`), a token outside the window is `ATTESTATION_TIME_WINDOW`, and a valid signature without a grant is `SESSION_NOT_GRANTED`. Sending the same call again returns the stored response and adds no history row.
- Upgrading: a hook that sends the plain `<vendor>:<session-id>` is refused with `ATTESTATION_UNSIGNED`. After the server (with the schema applied) and the hook JAR are updated, run `host-key <server>` on each PC and let the owner register the output with `host-key-register`. Until then the reads, writes and `ledger_whoami` of that PC return `ATTESTATION_SIGNATURE_INVALID`. Existing history and grants are unchanged.
- The hook refuses the call, and writes nothing, when the key folder cannot be used (`ledger: the host key of this PC cannot be used ...`) or when the arguments have no canonical form (for example the number `1e999`).

- The resident program is a server. The installers start it, and it keeps running: nothing ends it because nobody calls it. It ends
  only with `java -jar ledger-client-hook.jar stop`, when a client of another build replaces it (an updated plugin), or when its
  process ends (it is killed, the PC shuts down). The word `start` is the pair of `stop`: `java -jar ledger-client-hook.jar start`
  returns (exit code 0, no output) when the program is ready; it does nothing when a program of this build runs, replaces one of
  another build and starts one when none runs. It waits for the start up to 60 seconds: no host runs it, so the 10 seconds of a
  hook do not bind it, and a cold start on a loaded PC can take longer than a host call may wait. `install-hook.sh` and `install-hook.cmd` run it at the end of an installation and of
  an update, so the program is up before the first call of a host. A failed start stops the installer, which then names what it did, what it did not and that it is to be run again with the same options. After a restart of the PC
  the registration of the installer starts it again at the next login (see above). A call to the running program takes about a
  tenth of a second. A host call has 9 seconds in all, below the 10 seconds that the hosts allow a hook: the wait for a start (at
  most 8 of them), the wait for the answer and the waits of a retry share that time, so the client says what failed before the
  host ends it without a word. The 9 seconds count from the start of the process of the client, so the start of its JVM is part
  of them (up to 5 seconds of it, read off the wall clock); the shell in which the host runs the command and the end of the JVM
  after the answer are not, and they have the last second.
- On Linux and macOS the program is started in a session of its own (`setsid`; where the host has no such command, the `setsid`
  of Perl; where it has neither, with SIGHUP ignored), so that closing the terminal in which an installer or a hook ran does not
  take it along. Windows starts it without a window and its own console.
- A call that finds no program (after a `stop`, or after a restart of a PC on which no registration was made) starts one itself and
  is answered: this is the recovery, not the normal case. When the address file is missing, names a process that is gone (the process id and the start time
  must both match, so a reused id is not taken for it) or does not answer, the client starts `java -jar` of a copy of the program,
  and only one starts even when several calls arrive together (a lock on the state folder; the program holds a second lock of its
  own). That start takes about a second, more on a loaded PC; a plugin that was copied by hand has no installer, so run `start`
  once after copying or updating it.
- Its state folder, `~/.veridger/resident/<id>/`, holds the address file, the two lock files and `resident.log`. The address file
  holds the port, the process id and start time, the build, and a secret that is new for every start; `resident.log` has the output
  of the program and never a secret. The program listens on `127.0.0.1` only, at a port that the system chooses. Every
  request must carry the secret of the address file; it is compared in constant time and a request without it is refused with 401, so
  another account of the same PC cannot call the program. The folder and its files are owner-only (POSIX permissions, or an ACL for
  the owner, chosen by what the file system can do).
- The program logs to `resident.log` from the level `WARN` on, so a program that works writes nothing there. To see more while
  looking for a fault, set `LOGGING_LEVEL_<LOGGER>` in the environment of the process that starts the program, for example
  `LOGGING_LEVEL_ORG_VERIDGER_HOOK=DEBUG` for the hook's own loggers or `LOGGING_LEVEL_ROOT=DEBUG` for all of them, then run
  `java -jar ledger-client-hook.jar stop` and `java -jar ledger-client-hook.jar start` in that environment. The value is one of
  `TRACE`, `DEBUG`, `INFO`, `WARN`, `ERROR`, `OFF` or `ALL`, in any case. Any other value stops the start: `start` fails, and
  `resident.log` names the variable, its value and the accepted levels. The program reads no logging configuration file.
- The program runs from a copy in `~/.veridger/resident-runtime/<build>/`, so a running program never locks the jars of the
  plugin folder: the plugin can be updated or removed at any time. A client whose program file is another build (an updated plugin)
  asks the running program to end and ends it if it does not. It then removes the copy of the old build once the old process has let
  go of it (Windows keeps the files of a process held a moment after it has ended), and starts the new one.
- If the program cannot be reached or started, the call fails the way an unanswerable call always failed: exit code 2 and, on the
  standard error, `ledger: the hook program is not available` with the reason; the server then refuses the call with
  `HOST_ATTESTATION_REQUIRED`. When the program was still starting at the end of the wait, the message says that it goes on
  starting, to try the call again in a few seconds, and the path of its `resident.log`. Read `resident.log` in the state folder; check that `ledger-client-hook.jar` and
  `ledger-hook-resident.jar` are in the same folder and that `java` is JDK 25 or later. `java -jar ledger-client-hook.jar stop` ends a
  program that behaves oddly; the next call starts a new one. The folders `resident` and `resident-runtime` can be deleted while no
  program runs.
- Limits: network-level authentication relies on `ledger.mcp.token` (plus `Host` and `Origin` allow lists). A holder of that token without a registered host key cannot read or write as an author, because the signature is checked before the grants. The host key protects against forgery from another machine, not against another process of the same PC account, which can read the key file: keep `ledger.mcp.token` and the host key folder restricted to trusted owner hosts and accounts.
