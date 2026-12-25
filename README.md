# Veridger

![Quality Gate](docs/badges/quality-gate.svg)
![Security Rating](docs/badges/security.svg)
![Reliability Rating](docs/badges/reliability.svg)
![Maintainability Rating](docs/badges/maintainability.svg)
![Coverage](docs/badges/coverage.svg)
![Duplicated Lines](docs/badges/duplicated-lines.svg)
![Lines of Code](docs/badges/lines-of-code.svg)

[한국어](README.ko.md)

Veridger is a work ledger for AI agents and their operators. Agents record issues, specifications, tasks, release criteria, deliverables, architecture decisions, and how they verified their work over MCP. Operators use the admin console to manage projects, grant session permissions, and review the audit history.

## Admin console

- **Project overview**: track issues, specifications, tasks, and release readiness for each milestone. The action queue highlights records that need a decision.
- **Issue detail**: review the symptom, cause, verification result, deliverables, observed cases, milestones, and change history in one place.
- **Release criteria**: review the Go/No-Go criteria of each milestone: the progress of the milestone, the state of each criterion, and the work linked to it. An independent reviewer decides whether a criterion is met.
- **Phones and desktops**: the console adapts from a compact phone layout (390 px) to wide desktop displays (1440 px and above).

## Getting started

1. Download the [latest release](https://github.com/jaeseongs95/veridger/releases/latest). Prepare Java 25, PostgreSQL, and its JDBC driver. Windows also requires WinSW 2.12.0, and the installer runs a Java installed in a folder that only administrators can change (for example under `C:\Program Files`). PostgreSQL has to be version 18 or later; the product refuses an earlier version.
2. Run the installer for your host. See the [Linux instructions](docs/installation.md#linux-server) or [Windows instructions](docs/installation.md#windows-a-personal-pc-or-a-server).
3. Create a project in the admin console, connect your agent to the `/mcp` endpoint, install its hook, register the host key of the PC with `host-key-register`, and grant the session the permissions it needs. [Client setup](docs/client-hooks.md)
4. Upgrading from 17.x? 18.x upgrades directly from 17.0.2 (schema version `V56`); an older installation first steps through the releases that the [upgrade path](docs/compatibility.md#upgrade-path) lists. Back up the database before migrating. Clients (the hook and `ledger-cli`) must be of the same major version as the server. A 1.x installation cannot be upgraded. See [Compatibility and support](docs/compatibility.md).

## Documentation

- [User guide](docs/user-guide.md) · [Administrator guide](docs/administration.md) · [Agent integration](docs/client-hooks.md)
- [Practical workflows](docs/workflows.md) · [MCP reference](docs/mcp.md) · [Management API](docs/admin-api.md) · [Architecture](docs/architecture.md)
- [Operations and troubleshooting](docs/operations.md) · [Compatibility and support](docs/compatibility.md) · [Documentation index](docs/guide.md#contents) · [Release notes](docs/release-notes/)

## License

[AGPL-3.0-or-later](LICENSE) · [Additional terms](ADDITIONAL-TERMS.md) · [Third-party notices](THIRD_PARTY_NOTICES.md) · [Security policy](SECURITY.md) · [Contributing](CONTRIBUTING.md)

Separate commercial licensing is available from the copyright holder; see [Additional terms](ADDITIONAL-TERMS.md#commercial-licensing). External pull requests are not accepted; see [Contributing](CONTRIBUTING.md).
