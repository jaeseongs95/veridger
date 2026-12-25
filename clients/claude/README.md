# veridger plugin for Claude Code

[한국어](README.ko.md)

This directory is a Claude Code plugin. It signs the host session author, with the host key of the PC, on the ledger MCP calls that a Claude Code session makes. The three clients (Claude Code, Codex and Antigravity) use the same executable jar, `ledger-client-hook.jar`; the first argument selects the client.

## How it works

The `PreToolUse` hook of `hooks/hooks.json` runs `java -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:-UsePerfData -Xlog:disable -jar "${CLAUDE_PLUGIN_ROOT}/lib/ledger-client-hook.jar" claude` before each attested ledger call. The hook handles the twenty-three write and session tools (`issue_save`, `spec_save`, `task_save`, `criterion_save`, `transition`, `record_deliverable`, `record_case`, `record_verification`, `link`, `correct`, `batch`, `review`, `review_correct`, `whoami`, `adr_save`, `test_case_save`, `test_sync`, `test_results`, `rule_propose`, `rules_ack`, `rule_drafts`, `rule_decide` and `rules_publish`), the twenty-one read tools (`get`, `issue`, `spec`, `task`, `criterion`, `history`, `search`, `issues`, `specs`, `tasks`, `criteria`, `attention`, `stats`, `projects`, `codes`, `adr`, `adrs`, `verifications`, `verification`, `tests` and `rules`), the five attachment tools (`artifact_begin`, `artifact_chunk`, `artifact_finish`, `artifact_status` and `artifact_read`), and the two file tools of the resident program (`artifact_upload` and `artifact_download`), named `mcp__<server>__<tool>` or `mcp__<server>__<prefix>_<tool>` with `<tool>` being `ledger_<op>` or `artifact_<op>`. The second form is used by a gateway that puts the name of the upstream server in front of the tool; `<prefix>` must be `<server>`, `ledger`, or `veridger`. Only `artifact_download_chunk` (authorized by its short-lived download ticket) and every non-Veridger tool pass unchanged.

For an attested call the hook adds the reserved argument `_hostAttestation`, a token that the host key of this PC signs for the author `claude:<session_id>`, the tool, the `operationKey` and the arguments of the call, and returns the changed input as `updatedInput`. The hook gives no permission decision, so the permission policy of Claude Code applies unchanged. The call is denied when the model supplies `_hostAttestation` itself or when the `session_id` of the host is not valid; malformed JSON blocks the call with exit code 2.

## Requirements

The hook command looks up `java` on the `PATH`, so the host that runs Claude Code needs JDK 25 or later on its `PATH`. Without `java` the command fails, and with an older JDK the JVM refuses the jar with `UnsupportedClassVersionError`. In both cases no `_hostAttestation` is added, and the server refuses the call with `HOST_ATTESTATION_REQUIRED`. A failing hook therefore never lets an unattested read or write through.

## Installation

The jar is not committed to the repository. `./gradlew :ledger-client-resident:assemble` creates `ledger-client-resident/build/client-plugins/claude/`, a plugin directory that holds the light client as `lib/ledger-client-hook.jar` and the resident program as `lib/ledger-hook-resident.jar`; both jars must stay next to each other. Copy this directory to the plugin location of Claude Code.

## The host key and the access of a session

1. Configure Claude Code's MCP client to authenticate with the server's `ledger.mcp.token` Bearer token, or connect it [through the resident program](../../docs/client-hooks.md#connect-through-the-resident-program), which keeps that token out of its settings.
2. On this PC, run `java -jar lib/ledger-client-hook.jar host-key ledger`; the last word is the name that Claude Code uses for the MCP server (`ledger` in `mcp__ledger__...`). The hook creates one Ed25519 host key for this PC account and that server name and prints the lines `server:`, `public-key:` and `fingerprint:`. The private key stays in `~/.veridger/host-keys` (`LEDGER_HOOK_KEY_DIR` selects another absolute path), owner-only; a server with another name gets its own key.
3. The owner registers the key on the server: `ledger-server-tool host-key-register work-pc "<the three lines>" <fingerprint>`. Until then every attested call and `ledger_whoami` of this PC returns `ATTESTATION_SIGNATURE_INVALID`, and a hook of an older version that sends the plain author gets `ATTESTATION_UNSIGNED`.
4. In the admin console (`/grants`) or with `ledger-server-tool grant`, grant project scopes to `claude:<session_id>`. The key belongs to the PC, not to the session: every session of this PC signs with it, no per-session key registration or per-session Bearer token is needed, and `grant` decides what each session may do.

## The resident program

The light client forwards the input of the host over the loopback to the resident program, `ledger-hook-resident.jar` in the same folder, and prints what that answers; the contract with the host is the one of the hook before: the host JSON on the standard input, only the answer on the standard output (no JVM and no log line), the exit codes, and what a failure means.

- The installers of `deploy/` start the program (`java -jar lib/ledger-client-hook.jar start`: it returns when the program is ready), and it keeps running like a server: nothing ends it because nobody calls it. It ends with `java -jar lib/ledger-client-hook.jar stop`, when a client of another build replaces it, or when its process ends (the PC restarts). A call that finds none running (after a restart of the PC) starts it and is answered, which takes about a second or more; a call to the running program takes about a tenth of a second. A plugin that was copied by hand has no installer: run `start` once after copying or updating it.
- It listens on `127.0.0.1` only. Every request must carry a secret that is new for every start and that lies only in the address file of its state folder, `~/.veridger/resident/<id>/`; the folder and its files are owner-only. Its output is in `resident.log` of that folder.
- It runs from a copy in `~/.veridger/resident-runtime/<build>/`, so an update or the removal of the plugin is never blocked by a running program. A client of another build (an updated plugin) replaces the running program.
- If the program cannot be reached or started, the call fails with exit code 2 and the line `ledger: the hook program is not available`, followed by the reason, on the standard error; the server then refuses the call with `HOST_ATTESTATION_REQUIRED`. Read `resident.log` and check that both jars are in `lib` and that `java` is JDK 25 or later.

## Limits

The hook prevents the model from spoofing `_hostAttestation` locally, while `ledger.mcp.token` protects the MCP endpoint on the network and the host key proves the PC. Another process of the same PC account can read the key file, so keep `ledger.mcp.token` and the key folder restricted to trusted owner hosts and accounts.

## References

- [PreToolUse contract of Claude Code](https://code.claude.com/docs/en/hooks#pretooluse)
- [Client hooks in the main README](../../README.md)
