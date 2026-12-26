# veridger plugin for Antigravity

[한국어](README.ko.md)

This directory is an Antigravity plugin. It signs the host session author, with the host key of the PC, on the ledger MCP calls that an Antigravity conversation makes. The three clients (Claude Code, Codex and Antigravity) use the same executable jar, `ledger-client-hook.jar`; the first argument selects the client. The plugin contains no MCP connection settings and no credentials.

## How it works

`plugin.json` and `hooks.json` are at the root of the plugin. The command of a plugin hook runs in the plugin root, so `hooks.json` runs `java -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:-UsePerfData -Xlog:disable -jar "./lib/ledger-client-hook.jar" antigravity` before a tool call. The matcher selects `call_mcp_tool` and the direct MCP names of the attested tools (`mcp:...ledger_<op>`); the hook checks the tool name again. The hook handles the twenty-three write and session tools (`issue_save`, `spec_save`, `task_save`, `criterion_save`, `transition`, `record_deliverable`, `record_case`, `record_verification`, `link`, `correct`, `batch`, `review`, `review_correct`, `whoami`, `adr_save`, `test_case_save`, `test_sync`, `test_results`, `rule_propose`, `rules_ack`, `rule_drafts`, `rule_decide` and `rules_publish`), the twenty-one read tools (`get`, `issue`, `spec`, `task`, `criterion`, `history`, `search`, `issues`, `specs`, `tasks`, `criteria`, `attention`, `stats`, `projects`, `codes`, `adr`, `adrs`, `verifications`, `verification`, `tests` and `rules`), the five attachment tools (`artifact_begin`, `artifact_chunk`, `artifact_finish`, `artifact_status` and `artifact_read`), and the two file tools of the resident program (`artifact_upload` and `artifact_download`) and signs only names that show the server:

- a direct call, `mcp:<server><:|/|_>[<prefix>_]ledger_<op>` or `mcp:<server><:|/|_>[<prefix>_]artifact_<op>`, where `<prefix>` (when present) is `<server>`, `ledger`, or `veridger`
- a `call_mcp_tool` call whose `ServerName` is a server name (1 to 100 characters of `A-Za-z0-9._-`) and whose `ToolName` is `ledger_<op>`, `artifact_<op>`, `<prefix>_ledger_<op>`, or `<prefix>_artifact_<op>` where `<prefix>` is `ServerName`, `ledger`, or `veridger`

A name without a server, such as `mcp:ledger_issue_save`, is not signed. `artifact_download_chunk` (authorized by its short-lived download ticket) and non-Veridger tools pass unchanged.

For an attested call the hook adds the reserved argument `_hostAttestation`, a token that the host key of this PC signs for the author `gemini:<conversationId>`, the tool, the `operationKey` and the arguments of the call. The calls of a subagent are signed for its root conversation (see [Subagents](#subagents)). For a direct call the hook answers with `overwrite`, which Antigravity merges into the arguments of the tool; for a `call_mcp_tool` call it returns the corrected `Arguments` only. `Arguments` is an object or a string that holds a JSON object, and its type is kept. The other arguments are kept.

The hook answers `allow` and never sets `auto_approve` or `permissionOverrides`, so the permission policy of Antigravity applies unchanged. The call is denied when the model supplies `_hostAttestation` itself or when the `conversationId` is not valid. Malformed JSON is also denied explicitly, with exit code 0.

## Subagents

A subagent of Antigravity has a `conversationId` of its own, a new one for every run. Antigravity also names the conversation that the user started, in the field `rootConversationId` of the hook input. The hook signs every call of a subagent, at any depth, for `gemini:<rootConversationId>`.

- A subagent inherits the grants of its root conversation. Once the root conversation has a grant, its subagents can read, write, review and upload with it. A grant to the subagent itself is not used.
- The ledger names the root conversation as the author. What the root conversation or one of its subagents did can therefore not be reviewed by another subagent of the same root. Do an independent review in a conversation that was started on its own.

The hook takes both ids only from the top level of the hook input and never from the arguments of the tool, which the model writes. If `rootConversationId` is missing or not valid, the hook signs the call for the `conversationId`, and the server refuses the call of a subagent without a grant with `SESSION_NOT_GRANTED`.

Antigravity 2.42.0 has the field, but the hook reference of Antigravity does not describe it, so another version may not send it. After an update of Antigravity, let a subagent call `ledger_whoami` to check that it gets the author and the grants of the root conversation.

## Requirements

The hook command looks up `java` on the `PATH`, so the host that runs Antigravity needs JDK 25 or later on its `PATH`. Without `java` the command fails, and with an older JDK the JVM refuses the jar with `UnsupportedClassVersionError`. In both cases no `_hostAttestation` is added, and the server refuses the call with `HOST_ATTESTATION_REQUIRED`. A failing hook therefore never lets an unattested read or write through. This refusal of the server is the only defense, because Antigravity ignores a hook process that exits with an error.

## Installation

The jar is not committed to the repository. `./gradlew :ledger-client-resident:assemble` creates `ledger-client-resident/build/client-plugins/antigravity/`, a plugin directory that holds the light client as `lib/ledger-client-hook.jar` and the resident program as `lib/ledger-hook-resident.jar`; both jars must stay next to each other. Copy this directory to the plugin location of Antigravity.

To use the hook as a project hook, merge it into the named hook group of `<workspace>/.agents/hooks.json` and replace the path of the jar with its absolute path. The global file is `~/.gemini/config/hooks.json`. Do not overwrite an existing configuration and do not install the hook twice.

## The host key and the access of a session

1. Configure Antigravity's MCP client to authenticate with the server's `ledger.mcp.token` Bearer token, or connect it [through the resident program](../../docs/client-hooks.md#connect-through-the-resident-program), which keeps that token out of its settings.
2. On this PC, run `java -jar lib/ledger-client-hook.jar host-key ledger`; the last word is the name that Antigravity uses for the MCP server (the `<server>` of `mcp:<server>...` or the `ServerName` of `call_mcp_tool`). The hook creates one Ed25519 host key for this PC account and that server name and prints the lines `server:`, `public-key:` and `fingerprint:`. The private key stays in `~/.veridger/host-keys` (`LEDGER_HOOK_KEY_DIR` selects another absolute path), owner-only; a server with another name gets its own key.
3. The owner registers the key on the server: `ledger-server-tool host-key-register work-pc "<the three lines>" <fingerprint>`. Until then every attested call and `ledger_whoami` of this PC returns `ATTESTATION_SIGNATURE_INVALID`, and a hook of an older version that sends the plain author gets `ATTESTATION_UNSIGNED`.
4. In the admin console (`/grants`) or with `ledger-server-tool grant`, grant project scopes to `gemini:<conversationId>`. The key belongs to the PC, not to the session: every conversation of this PC signs with it, no per-session key registration or per-session Bearer token is needed, and `grant` decides what each session may do.

## The resident program

The light client forwards the input of the host over the loopback to the resident program, `ledger-hook-resident.jar` in the same folder, and prints what that answers; the contract with the host is the one of the hook before: the host JSON on the standard input, only the answer on the standard output (no JVM and no log line), the exit codes, and what a failure means.

- The installers of `deploy/` start the program (`java -jar lib/ledger-client-hook.jar start`: it returns when the program is ready), and it keeps running like a server: nothing ends it because nobody calls it. It ends with `java -jar lib/ledger-client-hook.jar stop`, when a client of another build replaces it, or when its process ends (the PC restarts). A call that finds none running (after a restart of the PC) starts it and is answered, which takes about a second or more; a call to the running program takes about a tenth of a second. A plugin that was copied by hand has no installer: run `start` once after copying or updating it.
- It listens on `127.0.0.1` only. Every request must carry a secret that is new for every start and that lies only in the address file of its state folder, `~/.veridger/resident/<id>/`; the folder and its files are owner-only. Its output is in `resident.log` of that folder.
- It runs from a copy in `~/.veridger/resident-runtime/<build>/`, so an update or the removal of the plugin is never blocked by a running program. A client of another build (an updated plugin) replaces the running program.
- If the program cannot be reached or started, the call fails with exit code 2 and the line `ledger: the hook program is not available`, followed by the reason, on the standard error; the server then refuses the call with `HOST_ATTESTATION_REQUIRED`. Read `resident.log` and check that both jars are in `lib` and that `java` is JDK 25 or later.

## Limits

The hook prevents the model from spoofing `_hostAttestation` locally, while `ledger.mcp.token` protects the MCP endpoint on the network and the host key proves the PC. Another process of the same PC account can read the key file, so keep `ledger.mcp.token` and the key folder restricted to trusted owner hosts and accounts. The real shape of `Arguments` and the reception of the corrected arguments by the server need their own confirmation in the native client.

## References

- [PreToolUse input, output and configuration paths](https://antigravity.google/docs/hooks/#pretooluse)
- [Plugin layout, command directory and failure handling](https://antigravity.google/docs/build-plugins/#lifecycle-hooks)
- [Client hooks in the main README](../../README.md)
