# Agent integration guide

[한국어](client-hooks.ko.md) · [Guide index](guide.md)

## Connect the MCP client

In the host's MCP settings, register a Streamable HTTP server with the instance's `/mcp` URL. On the same host, the default is `http://127.0.0.1:8765/mcp`. Use the instance's `ledger.mcp.token` as the Bearer credential. For a remote instance, use the HTTPS URL configured by the operator. A client that cannot run the hook connects through OAuth instead; see [remote MCP clients](remote-mcp-clients.md).

### Connect through the resident program

An agent on a PC with the hook can also reach the server through the resident program of the hook. The settings of the agent then hold a command and no secret, and the token of the server is stored in one place. Install the hook first (see below), then run `connect` once with the MCP address of the server. It reads the token from the standard input to its end; give it from a file or a pipe, never as an argument.

```text
java -jar <plugin>/lib/ledger-client-hook.jar connect https://ledger.example.com/mcp < token.txt
```

PowerShell has no `<`; there, use `Get-Content token.txt | java -jar <plugin>\lib\ledger-client-hook.jar connect https://ledger.example.com/mcp`. Delete the file afterwards. `connect` prints the command that the agents run as their MCP server:

```text
command: java -jar "<home>/.veridger/agent/ledger-client-hook.jar" mcp
```

| Agent | Setting |
|---|---|
| Claude Code | `claude mcp add ledger -- java -jar "<home>/.veridger/agent/ledger-client-hook.jar" mcp` |
| Codex | In `~/.codex/config.toml`, under `[mcp_servers.ledger]`: `command = "java"` and `args = ["-jar", "<home>/.veridger/agent/ledger-client-hook.jar", "mcp"]`. In a TOML text in double quotes, write a Windows path with `/`. |
| Antigravity | In the MCP configuration file of the host, a server with `"command": "java"` and the same `"args"`. |

Then start the agent anew. If the agent already has the server in its settings, keep its name and put the command in the place of the address: the host key of the PC belongs to that name.

The agent starts the command and speaks with it over the standard streams (the stdio transport of MCP). The command hands each message to the resident program of your account and starts that program where none runs. It connects first, then checks again that the process which the address file names still runs, and only then sends anything, so another program that has taken the port gets neither a request nor a secret.

- The address of the server must be `https`; `http` is accepted for a server on the same PC only. An address with a user name, a query or a fragment is refused.
- Run `connect` again when the token or the address of the server changes. It takes effect at once, and the settings of the agents stay as they are.
- The command runs a copy of the client and of the resident program in `~/.veridger/agent/`, so a running agent never locks the jars of the plugin folder. The installer and the start at login bring the copy to the installed release. A copy that an agent runs stays until a later start, and works with a newer resident program.
- When the server has forgotten the session of an agent, for example after a restart, the command begins it again by itself. The connection is kept across restarts and updates of the PC.
- If the certificate of the server is a private one or the PC reaches the server through a proxy, the program needs the system properties of Java for them, because it makes this connection itself. Put them in the environment variable `JAVA_TOOL_OPTIONS` of your account, for example `-Djavax.net.ssl.trustStore=NONE -Djavax.net.ssl.trustStoreType=Windows-ROOT` for the certificates that Windows trusts, or `-Djavax.net.ssl.trustStore=<absolute path>`. Then sign in again and run `java -jar ledger-client-hook.jar stop` and `start`. A program that starts at login takes the variable on Linux from `~/.config/environment.d/` and on macOS from `launchctl setenv`. Every Java program of the account uses the variable, and Java writes its value to `resident.log`, so put no password in it.
- With `LEDGER_HOOK_KEY_DIR` set for the hook, set the same value when you run `connect` and in the settings of the MCP server of the agent (`env`): each key folder has a program and a connection of its own.
- The program passes requests and answers on unchanged, except for the headers that belong to one connection, cookies and the `Authorization` header, and it adds two tools of its own for the files of the PC (see below). It takes a request of up to about 32 MiB, as for a hook call, and answers a larger one with an error. The hook still signs the calls, and the grants of the session still decide what it may do. When there is no answer from the server, the agent gets an error that begins with one of these words:

| Error | Meaning and next step |
|---|---|
| `SERVER_UNREACHABLE` | Nothing was sent. Check that the server runs and that the PC reaches it, then send the call again. |
| `SERVER_ANSWER_LOST` | The call was sent and no answer came. Send the same call again with the same `operationKey`; a write that was done is not done twice. |
| `SERVER_TOKEN_REFUSED` | The server refuses the saved token. Run `connect` with the current one. |
| `NOT_CONNECTED` | No server is saved for this PC, or for this key folder. Run `connect`. |
| `RESIDENT_PROGRAM_UNAVAILABLE` | The resident program could not be started or ended during the call. The message gives the reason; send the same call again with the same `operationKey`. |

#### Upload and download files with one call

An agent that is connected through the resident program has two more tools. The program carries them out: it reads and writes the files on the PC and talks to the server for the agent, so the agent needs neither `ledger-cli` nor the steps `artifact_begin`, `artifact_finish`, `artifact_status` and `artifact_read`.

| File tool | Arguments | Answer |
|---|---|---|
| `artifact_upload` | `operationKey`; `files`, a list of absolute paths; optional `purpose` = `evidence` | the `attachmentId` of the sealed attachment, and the name, the size and the SHA-256 of each file |
| `artifact_download` | `attachmentId`; `folder`, the absolute path of a folder that exists | the path, the size and the SHA-256 of each file |

- The hook signs the call like every other. The program checks that signature and signs its calls to the server for the same session, so the grants of the session decide, and a refusal of the server reaches the agent as it is. Its calls are as old as the signature of the hook was when the call came, so the time window of the server (`ledger.attestation.window`) holds for them too; the time that a transfer takes does not count.
- When a call fails or gets no answer, make the same call again. An upload with the same `operationKey` and the same files goes on where the server stands; a file that changed since is refused with `ARTIFACT_OPERATION_CONFLICT`. A download skips the files that are in the folder already.
- After an upload is sealed, the same call still answers the same attachment. Take a new `operationKey` for the next upload.
- The rules for files are those of `ledger-cli attachments-upload` and `attachments-download`: plain files, no links, and nothing that exists is replaced. If another file has the name of a file to download, the call is refused and nothing is written.
- Files in the folder `.veridger` of the home folder, in the key folder and in the state folder of the program are neither uploaded nor written.
- The hook has to select the two tools. If a call is refused with `HOST_ATTESTATION_REQUIRED`, run the installer of this version again and start a new session.

## Install or update the hook

Run the installer on the host where the agent runs, with Java 25 available on its `PATH`. Use `sh deploy/install-hook.sh --hosts=codex,claude,antigravity` on Linux or `deploy\install-hook.cmd --hosts=codex,claude,antigravity` on Windows. Keep only the host names you use. The installer takes the release it belongs to; `--version=vX.Y.Z` (or `latest`) selects another release, which is verified in the same way.

| Host | Hook configuration and session identity |
|---|---|
| [Codex](../clients/codex/README.md) | Review and trust the installed hook in `/hooks`. Grants use `codex:<session_id>`. |
| [Claude Code](../clients/claude/README.md) | Load the hook in Claude Code's `PreToolUse` configuration. Grants use `claude:<session_id>`. |
| [Antigravity](../clients/antigravity/README.md) | Load the Antigravity hook. The installer uses `antigravity` and grants use `gemini:<conversationId>`. A subagent inherits all grants of its root conversation (see [Subagents](../clients/antigravity/README.md#subagents)). This relies on `rootConversationId`, a field that Antigravity 2.42.0 has and that its hook reference does not describe. |

The vendor pages describe plugin and manual installation. Keep `ledger-client-hook.jar` and `ledger-hook-resident.jar` together when installing manually.

Both installers (`deploy/install-hook.sh`, `deploy/install-hook.cmd`) are thin pre-jar bootstraps using native system tools only (`curl`/`curl.exe`, `ssh-keygen`/`ssh-keygen.exe`, `sha256sum`/`shasum`/`certutil.exe`, `umask 077`/`icacls.exe`). They verify the release signature, release line, and SHA-256 digests in a private staging directory and hand off directly to `ledger-hook-resident.jar install-hook`, which merges host configurations with backups and does four more things:

- **Start at login.** The resident program is gone after a restart of the PC. The installer registers it so that it starts again: on Windows a Scheduled Task named `Veridger Hook Resident` of the current user (a logon trigger, the run level `LeastPrivilege`, hidden, no time limit, one instance; it runs `javaw.exe -jar ledger-client-hook.jar start`), on Linux the systemd user service `veridger-hook-resident` (`~/.config/systemd/user/`, enabled with `systemctl --user enable`; `KillMode=process`, so that a `start` that fails does not take the program that is still starting with it; a user service starts at the first login of the user, and `loginctl enable-linger <user>` makes it start at boot), on macOS the launchd agent `org.veridger.hook-resident` (`~/Library/LaunchAgents/`, `RunAtLoad`). The registration names the jar of this installation, so every installation or update writes it again. A registration that fails is a warning and the installation goes on; the first call of a host after a restart starts the program, as it did before. `--no-autostart` registers nothing and removes the registration of an earlier installation.
- **Install the `ledger-cli` command.** The files of an attachment travel with `ledger-cli attachments-upload` and `attachments-download`, so the installer also puts `ledger-cli.jar` of the release (verified like the hook jars) in `~/.local/share/veridger-cli/<version>` (Windows: `%LOCALAPPDATA%\Programs\veridger-cli\<version>`) and writes the command `ledger-cli` that runs it with the Java of the installation: a script in `~/.local/bin`, or `ledger-cli.cmd` in `%LOCALAPPDATA%\Microsoft\WindowsApps`, a folder that the `PATH` of every user has (no `PATH` is edited). `--cli-bin=<dir>` writes the command into another folder, and the installer warns when that folder is not on the `PATH`. A file of that name that the installer did not write is kept as `ledger-cli.backup` (`ledger-cli.cmd.backup`). A directory of your own jars (`--jars`) without `ledger-cli.jar` installs no command. The server address of a transfer comes with the data of `artifact_begin` and `artifact_read` (`transferUrl`), so the command needs no `--url` on a server whose owner has set it.
- **Check what it stored.** Each host gets the hook command in a fixed form. Claude Code gets the program in `command` and its arguments in `args`, and starts it without a shell on every system. Codex gets one line: for PowerShell on Windows, with both paths as single-quoted literals, and for the shell of the user elsewhere. Antigravity gets one line for `cmd.exe` on Windows and for `sh` elsewhere. `cmd.exe` cannot take a path with a percent sign, an exclamation mark or a double quote as plain text, so the installer refuses such a path for Antigravity on Windows before it changes anything; choose another folder with `--data-dir` or `--java`. After it has written the configurations, the installer reads the command of each host back and compares it with the one it wrote. Then it starts the same program with the same arguments directly, without a shell, and checks that the answer carries a host attestation. A difference or a failed answer fails the installation and not the first write of the user. The check does not start the host itself, so confirm the first call as described below. `--no-smoke` leaves the check out.
- **Report.** It prints the key command for the owner, as before.

## Verify the connection

1. Start a new agent session and confirm the MCP tool list loads. Check the endpoint and Bearer credential if it cannot connect.
2. Register the host key of the PC, once for each PC account and MCP server. On the host, run `java -jar <plugin>/lib/ledger-client-hook.jar host-key ledger`. The last word is the name the host uses for the MCP server (`ledger` in `mcp__ledger__...`). The command creates the key on its first run and prints three lines: `server:`, `public-key:` and `fingerprint:`. Give them to the owner, who registers them on the server with `java -jar ledger-server-tool.jar host-key-register work-pc "<the three lines>" <fingerprint>`, where `work-pc` names the PC and `<fingerprint>` is the value the PC showed. The registration covers every session of that PC.
3. Call `ledger_whoami` from the host. Confirm the returned author identifies the intended session. `HOST_ATTESTATION_REQUIRED` means the call arrived without the required host attestation. Check hook loading, trust, Java, and the two JARs. `ATTESTATION_SIGNATURE_INVALID` means this server has no live host key that matches the one this PC signed with: the key is not registered, was revoked, or was made for another server name. Repeat step 2. `ATTESTATION_UNSIGNED` means an older hook sent the plain `<vendor>:<session-id>`. Update the hook.
4. In **Session grants**, give that author the permissions it needs for the project (including `read` to inspect the project). Call `ledger_whoami` again to confirm its live grants. If a read or write returns `SESSION_NOT_GRANTED`, check the project, permission, and expiry. See the [MCP reference](mcp.md) for the input and permission contracts.

## Client hooks

The hook consists of two programs placed side by side in the plugin folder. Hosts run the **light client**,
`ledger-client-hook.jar`, which serves all clients; the first argument selects the client:
`java -jar ledger-client-hook.jar claude`, `codex` or `antigravity`. It uses no JDK module beyond `java.base` and no Spring,
Jackson, or logging library. The jar also bundles the file protection code from `ledger-files` and JNA. A call to a running
resident program loads no JNA class: JNA loads on Windows only when the client starts the resident program. For every call,
the client forwards the host input over loopback to the **resident program**, `ledger-hook-resident.jar` (a Spring Boot
application), and prints the response. What the host sees stays unchanged: the host JSON on standard input, only the answer
on standard output (no JVM line or log line), the exit codes, and the failure meanings. The plugin directories live in
`clients/claude`, `clients/codex`, and `clients/antigravity` (see each README). For guided installation or upgrades, run
`deploy/install-hook.sh` (Linux) or `deploy\install-hook.cmd` (Windows). These installers download the hook JARs for their
release into a private staging directory. They verify the `SHA256SUMS` signature (see Verifying a release in the installation
guide) and then verify each digest. Finally, they delegate to `ledger-hook-resident.jar install-hook` to back up and merge
Codex, Claude, and Antigravity hook configurations, start the resident program, and run a live smoke test. The hook needs a
Java 25 runtime on the client host's `PATH`. Without a hook or when a hook fails, every read, write, and attachment call is
refused with `HOST_ATTESTATION_REQUIRED`.

The hook signs 49 tools. 47 are the attested tools of the server: the 22 write and session tools (including `ledger_whoami`, `ledger_rule_drafts`, and `ledger_test_case_save`), all 20 read tools (`ledger_review_guidelines` since `18.2.0`), and the five attachment tools (`artifact_begin`, `artifact_chunk`, `artifact_finish`, `artifact_status`, `artifact_read`). Two are the file tools of the resident program, `artifact_upload` and `artifact_download`. The tools are named `mcp__<server>__ledger_<op>` or `mcp__<server>__<server>_ledger_<op>` (Codex Apps: `mcp__codex_apps__app_<app>_ledger_<op>`). Only `artifact_download_chunk` (authorized by its `downloadTicket`) and non-Veridger tools pass unchanged.
The value of `_hostAttestation` is a signed token, `ala5.<clientVersion>.<author>.<tool>.<operationKey>.<argumentsDigest>.<issuedAt>.<keyId>.<signature>`. The client version is the release of the hook (`MAJOR.MINOR.PATCH`). The author is `<vendor>:<session-id>` (for example
`claude:1f2e3d4c` or `codex:9a8b7c6d`). The signature covers the client version, the author, the tool, the `operationKey`, the digest of the arguments (SHA-256 of their RFC 8785 canonical form), the issue time and the `keyId`, which is the fingerprint of the host key. If the model supplies `_hostAttestation` itself, the hook refuses the call (`RESERVED_FIELD`). A token signed for one call cannot be used for another tool, another `operationKey` or other arguments.

- The host key is one Ed25519 key pair for each PC account and each MCP server name. The hook creates it on first use and keeps it in `~/.veridger/host-keys` (set the absolute path in `LEDGER_HOOK_KEY_DIR` to use another folder), in a file named after the SHA-256 of the server name plus `.key`. The hook creates the folder and the file for the owner only (POSIX `rwx------` and `rw-------`, or an ACL for the one account). A folder or a file that is already there is used as it is: the hook follows a link and does not check who owns it or who may read it, so protect a folder of your own yourself. A session has no key of its own: every session on that PC signs with the same host key, and the `grant` of its author still decides what the session may do. `java -jar ledger-client-hook.jar host-key <server>` prints the server, the public key (X.509 DER in base64) and the fingerprint (SHA-256, 64 hex characters) for the owner, and never the private key.
- Only the owner registers keys: `host-key-register <label> <public-key-or-block> <fingerprint>`, `host-key-revoke <fingerprint-or-label>` and `host-key-list` of `ledger-server-tool` (see the [administrator guide](administration.md)). No MCP tool and no admin web page registers a key. A revoked key is closed, not deleted, and the owner audit trail records the registration and the revocation.
- The server checks a call in this order: the form of the value, the major version of the hook, the parse, the author format, the signature under a live registered host key, the binding to the tool, the `operationKey` and the arguments, the time window (`ledger.attestation.window`, default 5 minutes), and only then the live grants of the session (`session_grant`). A missing value is `HOST_ATTESTATION_REQUIRED`, a plain `<vendor>:<session-id>` is `ATTESTATION_UNSIGNED`, a hook of another major version than the server, or one that sends an older token format, is `CLIENT_VERSION_UNSUPPORTED` (see [compatibility](compatibility.md#client-and-server)), and any other malformed value is `ATTESTATION_MALFORMED`. A key that is not registered, was revoked or made a wrong signature is always `ATTESTATION_SIGNATURE_INVALID`, so a caller cannot find out which keys exist. A binding mismatch is `ATTESTATION_BINDING_MISMATCH` (`details.field` names `tool`, `operationKey` or `arguments`), a token outside the window is `ATTESTATION_TIME_WINDOW`, and a valid signature without the needed grant is refused with `SESSION_NOT_GRANTED`, or with `NOT_FOUND` for a record of a project in which the session has no grant. Sending the same call again returns the stored response and adds no history row.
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
- On Windows the program has an icon in the notification area of the taskbar while it runs; pointing at the icon shows the name and
  the version. The icon goes away when the program ends. Windows 11 puts a new icon among the hidden ones (`^`); drag it from there
  to the taskbar to see it all the time. The icon has no menu; it shows
  that the program runs, and a message when the agents have lost their connection at the start. Where no icon can be shown, for
  example with a Java that has no screen, the program works the same. On Linux and macOS there is no icon.
- A call that finds no program (after a `stop`, or after a restart of a PC on which no registration was made) starts one itself and
  is answered: this is the recovery, not the normal case. When the address file is missing, names a process that is gone (the process id and the start time
  must both match, so a reused id is not taken for it, and the process must not be one of another account) or does not answer, the client starts `java -jar` of a copy of the program,
  and only one starts even when several calls arrive together (a lock on the state folder; the program holds a second lock of its
  own). That start takes about a second, more on a loaded PC; a plugin that was copied by hand has no installer, so run `start`
  once after copying or updating it.
- Its state folder, `~/.veridger/resident/<id>/`, holds the address file, the two lock files, `resident.log` and, after `connect`, the file `connection`. The address file
  holds the port, the process id and start time, the build, and a secret that is new for every start; `resident.log` has the output
  of the program and never a secret. The program listens on `127.0.0.1` only, at a port that the system chooses. Every
  request must carry the secret of the address file; it is compared in constant time and a request without it is refused with 401, so
  another account of the same PC cannot call the program. The one exception is the address that the browser comes back to from
  `mcp-check --oauth`: it answers while a sign-in waits only, and takes the `state` of that sign-in only. A request of a page in a
  browser (with an `Origin` header) is refused with 403. The folder and its files are owner-only (POSIX permissions, or an ACL for
  the owner, chosen by what the file system can do).
- What is already in `~/.veridger` is used only when it belongs to the account that runs the client and no other account can change
  it. This holds for the folders, the address file, the file `connection` and the copy of the program. Links and junctions are
  refused. On Windows, the system and the group of the administrators may have rights to them. If something is refused, the call
  fails with its path and the reason: give the folder back to the account and take the rights of the others away, or remove
  `resident` and `resident-runtime` as described below. The home folder itself may be a link and is not checked.
- The file `connection` holds the address and the token of the server. Only `connect` sets it: no environment variable and no setting
  changes the server that gets the token. The messages of the agents come to `/mcp` at the port of the hook calls, with the secret of
  the address file, which the command of the agent reads. The program does not follow a redirect of the server. If the file is damaged,
  the program goes on answering the hook and says why in `resident.log` and, on Windows, in a message of its icon; run `connect` again.
- The program logs to `resident.log` from the level `WARN` on, so a program that works writes nothing there. To see more while
  looking for a fault, set `LOGGING_LEVEL_<LOGGER>` in the environment of the process that starts the program, for example
  `LOGGING_LEVEL_ORG_VERIDGER_HOOK=DEBUG` for the hook's own loggers or `LOGGING_LEVEL_ROOT=DEBUG` for all of them, then run
  `java -jar ledger-client-hook.jar stop` and `java -jar ledger-client-hook.jar start` in that environment. The value is one of
  `TRACE`, `DEBUG`, `INFO`, `WARN`, `ERROR`, `OFF` or `ALL`, in any case. Any other value stops the start: `start` fails, and
  `resident.log` names the variable, its value and the accepted levels. The program reads no logging configuration file of yours; its own is part of the jar.
- The program runs from a copy in `~/.veridger/resident-runtime/<build>/`, which must be byte for byte the program file of the client, so a running program never locks the jars of the
  plugin folder: the plugin can be updated or removed at any time. A client whose program file is another build (an updated plugin)
  asks the running program to end and ends it if it does not. It then removes the copy of the old build once the old process has let
  go of it (Windows keeps the files of a process held a moment after it has ended), and starts the new one.
- If the program cannot be reached or started, the call fails the way an unanswerable call always failed: exit code 2 and, on the
  standard error, `ledger: the hook program is not available` with the reason; the server then refuses the call with
  `HOST_ATTESTATION_REQUIRED`. When the program was still starting at the end of the wait, the message says that it goes on
  starting, to try the call again in a few seconds, and the path of its `resident.log`. Read `resident.log` in the state folder; check that `ledger-client-hook.jar` and
  `ledger-hook-resident.jar` are in the same folder and that `java` is JDK 25 or later. `java -jar ledger-client-hook.jar stop` ends a
  program that behaves oddly; the next call starts a new one. The folders `resident` and `resident-runtime` can be deleted while no
  program runs. With `resident` the saved connection goes too: run `connect` again. `connect` also makes the folder `agent` anew, which
  can be deleted while no agent runs.
- Limits: network-level authentication relies on `ledger.mcp.token` (plus `Host` and `Origin` allow lists). A holder of that token without a registered host key cannot read or write as an author, because the signature is checked before the grants. The host key protects against forgery from another machine, not against another process of the same PC account, which can read the key file: the same holds for the saved connection. Keep `ledger.mcp.token`, the host key folder and the state folder restricted to trusted owner hosts and accounts.

### Commands of `ledger-cli` that this program runs

The resident program also runs the commands of `ledger-cli` that work on the PC: `attachments-prepare`, `attachments-send`, `attachments-upload`, `attachments-download`, `tests-convert`, `tests-scan`, `tests-coverage`, `tests-join`, `tests-upload`, `tests-status`, `tests-sync`, `tests-migrate plan` and `apply`, and `mcp-check`. `ledger-cli` sends the command line, prints what the command says as it says it, and ends with its exit code. The other commands, which work on the installation of the server, run in `ledger-cli` itself.

The names, options, exit codes, messages and standard output of these commands are the same as in `18.0.0`, where they ran in `ledger-cli` itself, apart from these differences:

- **Messages.** When a command fails, the standard error has its message and usage only, without the log lines of Spring Boot and its frame `APPLICATION FAILED TO START` around them. `--debug`, `--trace` and `--logging.*` have no effect, and the command says so.
- **Encoding.** The output and the messages are in the encoding of the terminal, and in UTF-8 where a command runs without one, for example when another program reads its output. On a Korean Windows, output that went to another program was in the code page of the system before. A connection that `mcp-check` cannot make also names the kind of the failure.
- **JVM options.** Options given to `ledger-cli`, such as `-Xmx`, do not reach the command. The trust store, the key store and the proxy that Java takes from its system properties still hold for it; `java.net.useSystemProxies` does not, and the command says so.
- **Settings.** They come from the same places: the command line, `-D` options, environment variables, `application.properties` or `application.yaml` in the folder of the call or its folder `config`, the files that `spring.config.*` names, and the secrets of the server. A file that cannot be read refuses the command. The settings of the server commands, such as those of the JDBC driver, are not asked for, so a file that `spring.config.location` names need not hold them. The `node` and `python` that `tests-scan` starts get only the environment variables that they need to start, or all of them when the call has a settings file.
- **Home folder and interruption.** The commands need a home folder that they can write to. Interrupting `ledger-cli` ends it at once, and the command in the resident program ends when it next has something to print.

The details:

- **What a command gets from its caller.** Relative paths start in the folder where `ledger-cli` was started, and the messages are in the language of its Java. Of the environment the command gets the variables that it uses only: the tokens of a CI job, `LEDGER_MCP_TOKEN`, `LEDGER_SECRETS_DIRECTORY`, `LEDGER_SECRETS_HOME`, `LEDGER_SECRETS_INSTANCE`, and those that `node` and `python` need to start, such as `PATH`. A setting given as `-Dledger.…` reaches it too. When the folder of the call or its folder `config` has a settings file, or the call names one with `spring.config.*` (`SPRING_CONFIG_…` as a variable), the command gets all variables and system properties, so that the placeholders of the file find them.
- **Private certificates and a proxy.** The system properties of Java for them, given to `ledger-cli` with `-D` or in `JAVA_TOOL_OPTIONS`, hold for that command only: `javax.net.ssl.trustStore` and `javax.net.ssl.keyStore` with their `Type`, `Provider` and `Password`, `https.proxyHost`, `https.proxyPort`, `http.proxyHost`, `http.proxyPort` and `http.nonProxyHosts`. A relative path starts in the folder where `ledger-cli` was started. The program makes the connections of such a command for it alone and keeps nothing of them, so the command takes a moment longer. `java.net.useSystemProxies` has no effect on one command, which the command says, because Java reads it only when a program starts. Other options of the JVM, such as `-Xmx`, have no effect either: the command runs in the JVM of the resident program.
- **Where no program runs.** `ledger-cli.jar` carries the resident program and starts it, also on a CI runner without the hook. It waits up to 60 seconds for the start and has no time limit for the command. The program needs a home folder that it can write to and goes on running after the command; `java -jar ledger-client-hook.jar stop` ends it. A command uses the program that runs, whatever its build; only the hook replaces a program. Set `LEDGER_HOOK_KEY_DIR` for `ledger-cli` too if you set it for the hook, or the PC runs two programs.
- **Next to a hook of version 18.0.** The resident program of that version takes no commands. `ledger-cli` then starts its own one beside it, with the state folder `~/.veridger/resident/<id>-commands/`. The first command after the update of the hook goes to the program of the hook and ends the other one.
- **When the connection breaks.** If the program ends before the command does, for example because an update of the hook replaces it, `ledger-cli` says so and ends with exit code 1. How the command ended is then not known. The program does not wait for a transfer in progress when it is stopped. Run it again: an upload goes on where the server stands. When you interrupt `ledger-cli`, it ends at once, and the command in the program ends when it next has something to print.
- **Log.** A command does not write its options, its output or a token to `resident.log`. `--debug`, `--trace` and `--logging.…` have no effect on these commands, and the command says so on the standard error; set the level of the resident program instead (see above).
- **Sign-in.** `mcp-check --oauth` prints the address of the sign-in and opens it in the browser on Windows. On Linux and macOS open the printed address yourself.
- **Token of `mcp-check`.** Without `--oauth` the command uses the setting `ledger.mcp.token` of the caller. Without that setting it uses the token of the connection that `connect` saved, for the server of that connection only.
