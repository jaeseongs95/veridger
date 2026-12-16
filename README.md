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

The screens show a demo project with fictional records.

### Project overview

Track issues, specifications, tasks, and release readiness for each milestone. The action queue highlights records that need a decision.

![Project overview with milestone progress and an action queue](docs/screenshots/project-overview.png)

### Issue detail

Review the symptom, cause, verification result, deliverables, observed cases, milestones, and change history in one place.

![Issue detail with its verification result, deliverables, observed cases, and change history](docs/screenshots/issue-detail.png)

### Release criteria

Review the Go/No-Go criteria of each milestone: the progress of the milestone, the state of each criterion, and the work linked to it. An independent reviewer decides whether a criterion is met.

![Release criteria with milestone progress and verification states](docs/screenshots/release-criteria.png)

### Mobile layout

The console adapts from a compact phone layout (390 px) with a bottom navigation bar, slide-out drawer, stacked record cards, and full-screen sheets up to wide desktop displays (1440 px and above).

| Project overview (mobile, 390 px) | Issue detail (mobile, 390 px) |
| --- | --- |
| ![Project overview in the compact 390 px mobile layout](docs/screenshots/project-overview-mobile.png) | ![Issue detail in the compact 390 px mobile layout](docs/screenshots/issue-detail-mobile.png) |

## Getting started

1. Download the [latest release](https://github.com/jaeseongs95/veridger/releases/latest). Prepare Java 25, PostgreSQL, and its JDBC driver. Windows also requires WinSW 2.12.0, and the installer runs a Java installed in a folder that only administrators can change (for example under `C:\Program Files`). The CI of this repository verifies PostgreSQL 18; the product checks no minimum version at run time, and an earlier version has not been tested.
2. Run the installer for your host. See the [Linux instructions](docs/installation.md#linux-server) or [Windows instructions](docs/installation.md#windows-a-personal-pc-or-a-server).
3. Create a project in the admin console, connect your agent to the `/mcp` endpoint, install its hook, register the host key of the PC with `host-key-register`, and grant the session the permissions it needs. [Client setup](docs/client-hooks.md)
4. Coming from 1.x? Follow the [migration guide](docs/migration.md). `import-1x` leaves the old 1.x schema in place; once you have accepted 2.0, `retire-1x` removes it. That cannot be undone, so make a `pg_dump` backup of the 1.x database and test its restore first. `import-1x` runs once: to import again, start from a schema that only `migrate` and `setup` have prepared (the migration guide, "Importing again").
5. Upgrading from 16.x? 17.x upgrades directly from 16.1.0 (schema version `V55`); installations on 16.0.x or earlier must install 16.1.0 and run its `migrate` once first. `V56` performs an irreversible test-case primary-key renumbering, so back up the database before migrating. Clients (the hook and `ledger-cli`) must be of the same major version as the server. See [Compatibility and support](docs/compatibility.md).

## Documentation

- [User guide](docs/user-guide.md) · [Administrator guide](docs/administration.md) · [Agent integration](docs/client-hooks.md)
- [Practical workflows](docs/workflows.md) · [MCP reference](docs/mcp.md) · [Architecture](docs/architecture.md)
- [Operations and troubleshooting](docs/operations.md) · [Compatibility and support](docs/compatibility.md) · [Documentation index](docs/guide.md#contents) · [Release notes](docs/release-notes/)

## License

[AGPL-3.0-or-later](LICENSE) · [Additional terms](ADDITIONAL-TERMS.md) · [Third-party notices](THIRD_PARTY_NOTICES.md) · [Security policy](SECURITY.md) · [Contributing](CONTRIBUTING.md)

Separate commercial licensing is available from the copyright holder; see [Additional terms](ADDITIONAL-TERMS.md#commercial-licensing). External pull requests are not accepted; see [Contributing](CONTRIBUTING.md).
