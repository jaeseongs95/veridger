# Architecture

[한국어](architecture.ko.md) · [Guide index](guide.md)

Veridger runs the MCP interface and the owner console as separate services that share the application and database layers.
The MCP interface uses session permissions for agent reads and writes. The console uses owner authentication for administration.
The application records changes alongside actor identity and evidence, and independent review governs the final outcomes.
PostgreSQL stores the ledger and its append-only history. Schema and grants are applied by the CLI.

## Modules

The build is a Gradle multi-module project.

| Module | What |
|---|---|
| `ledger-domain` | aggregates, value types, state rules, error codes and `ToolContract`, the list of tool names |
| `ledger-attestation` | the signed `_hostAttestation` token (`ala5`) and the release version (`ProductVersion`) that the hook, `ledger-cli` and the server compare, the host key block and the RFC 8785 canonical JSON digest of the arguments, shared by the hook and the server, and the `Ed25519` JWS signing and verification of the OAuth access tokens (JDK only) |
| `ledger-files` | owner-only POSIX/ACL file and directory protection, `NOFOLLOW_LINKS` inspection, and handle-pinned directory access (`PinnedDirectory`: `SecureDirectoryStream` where supported, or an isolated package-private JNA Win32 handle boundary that omits `FILE_SHARE_DELETE` and checks reparse flags on every handle), shared by the server, the admin web, the CLI and the hook (JDK core plus isolated JNA boundaries for Windows well-known account SID lookups, and handle pinning) |
| `ledger-release` | shared release signature and checksum verification (SSHSIG and SHA-256) and the bounded download of release files, used without Spring by the CLI and the admin console; of the other modules it needs `ledger-files` only |
| `ledger-web` | the request body size servlet filter that the MCP server and the admin web share: it refuses a body over the limit (also one sent in chunks without a declared length), hands a body within it on to be read again from memory, with the parameters of a form body, and holds the allowed range of the limit setting (`RequestBodyLimit`); also the loopback listener of both servers (`LoopbackListener`) (Spring Web MVC, the Boot web server API and the servlet API) |
| `ledger-test-format` | the files of tests: the reader and the writer of a test manifest, the reader of JUnit XML and the limits of both. The server and the command line read a file with it, so both read it the same way. It needs no Spring and no database |
| `ledger-database` | Spring Data JDBC repositories, the schema files `V{n}__*.sql` and their runner, the loader of the registered JDBC driver |
| `ledger-application` | the application services: write gate, receipts, history, the write and read operations, and session grants |
| `ledger-mcp-server` | the Spring Boot MCP server (`ledger-mcp-server.jar`) |
| `ledger-admin-web` | the Spring Boot admin web for the owner (`ledger-admin-web.jar`) |
| `ledger-command-line` | what the command lines of both sides share: the runner of a command, its options, exit codes, messages and output |
| `ledger-client-commands` | the commands of the client side, which run on the computer of the agents and the sources: attachment transfers, test files and `mcp-check`. They reach the server over HTTP only; an architecture test keeps the module free of the server modules and of any database |
| `ledger-server-tool` | the program `ledger-server-tool.jar` with the commands of the server side: the work of the owner on the ledger database, the installation, the host updates and the care of the attachments, including the injectable host-command boundary (`HostCommands` / `SystemHostCommands`) |
| `ledger-cli` | the program `ledger-cli.jar`: it hands a command line of the client side to the resident program without starting Spring, and until 19.0.0 runs the commands of `ledger-server-tool` too, with a notice that names the other jar. The jar carries `ledger-hook-resident.jar`, the same file that the hook ships, and starts it where none runs |
| `ledger-seed` | the reader of the seed bundle of a new installation: it reads the default issue categories and the install defaults from their two text files, which it holds as class path resources, and checks every line; only the command line modules use it |
| `ledger-test-adapter` | file-only JUnit 5 / JUnit Platform test client adapter (`ledger-test-adapter.jar`, Java 25, zero runtime dependencies) writing Veridger test manifest v3 and result NDJSON files |
| `ledger-hook-client` | the light client of the hook (`ledger-client-hook.jar`), the MCP command that the agents of the PC run (`mcp`, over the standard streams), the wire format, the state folder and its files, and the rule for the addresses that a program of the client side connects to. Of the JDK its code uses `java.base` only; the jar also holds the classes of `ledger-files` and of JNA. A call to a running resident program loads only the classes of the client and of `ledger-files`, no JNA class. In the code of the client, JNA is confined to an isolated boundary that starts the resident program on Windows with an explicit list of inherited handles (the JNA boundary of `ledger-files` is described in its row); only a host without `kernel32` counts as one where that boundary is not supported, and any other failure of the native link is an error |
| `ledger-client-resident` | the resident program of the hook (`ledger-hook-resident.jar`, a Spring Boot application), including the MCP address for the agents of the PC, which passes their requests on to the server, the two file tools of that address, which use the transfers of `ledger-client-commands`, the commands of `ledger-client-commands` for `ledger-cli` (`POST /command`) and the address that the browser of their OAuth sign-in comes back to, and the capability-probed user autostart scheduler boundary (`HookAutostart` / `SystemHookAutostart`) |
| `ledger-system-test` | test code only: the system test of the packaged product, which starts the built jars against the local PostgreSQL |
| `ledger-arch-checks` | test code only: cross-module architecture, build-script, SQL/transaction boundary, and module dependency checks |

The command line of both programs uses the command model of [Spring Shell](https://docs.spring.io/spring-shell/reference/) (`spring-shell-core`: the
commands, their registry and the context of a call). The options are read by the `ApplicationArguments` of Spring Boot and the exit
codes by its mappers. Its parsers, runners, interactive shell, built-in commands and auto-configuration are not used.

## Domain model

- Projects own milestones and the records associated with them. A record can be linked to multiple milestones of its project.
- Specifications define expected outcomes. Tasks track work. Issues capture observations and related evidence. Milestones group the work of a release and show what is left before it.
- Deliverables and attachments support completion and review decisions. Session grants, operation receipts, and immutable history capture who was authorized to act, what was recorded, and why.

## Transactions and trust boundaries

State changes check the expected row version. The application commits a write operation, its history, and its operation receipt in one transaction. A batch commits its author operations together. A retry with the same operation key and payload returns the stored result if the session still holds the required grants.

Agent reads and writes require a proof of the author and a live project grant (`read` for read tools and resources/prompts; write or review scopes for mutations). A hook session proves it with a host attestation signed with a host key that the owner registered, which proves the PC; a remote client connected through OAuth proves it with an access token that the server issued after the owner's approval, which names its `oauth:` author and carries no host attestation. The proof is checked first; the grant decides what the session may do. Only `ledger_whoami` is callable without a project grant. Independent review checks the reviewer's session against the parties who contributed to the record. The admin console uses owner authentication. PostgreSQL schema changes run as the schema owner, and application services connect through an application account. See the [administrator guide](administration.md) and [operating procedures](operations.md).

With OAuth on, the filters of [Spring Security](https://docs.spring.io/spring-security/reference/servlet/oauth2/authorization-server/index.html) (`spring-security-oauth2-authorization-server`, used as a library without its Boot starter) answer the token, revocation and registration endpoints of the MCP server, both metadata documents and the key set (JWKS). The rules of the ledger stay behind them: clients, grants and tokens are those of its own tables. Authorization and the owner's approval, `/oauth/complete` included, are the product's own code in the admin web.
