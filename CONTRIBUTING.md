# Contributing

**English** | [한국어](CONTRIBUTING.ko.md)

## External Code Contributions Not Accepted

`veridger` is developed and maintained under sole copyright ownership (`Copyright (C) 2026 Jaeseong Song`). This ownership structure allows the public repository to remain available under `AGPL-3.0-or-later` while preserving the copyright holder's ability to offer separate commercial licenses (see [ADDITIONAL-TERMS.md](ADDITIONAL-TERMS.md#commercial-licensing)).

For this reason, **we do not accept external pull requests or third-party code contributions, and this repository does not use a Contributor License Agreement (CLA).** Unsolicited pull requests will be closed without merging.

## How You Can Help

- **Bug reports and documentation feedback:** Open a GitHub issue (`https://github.com/jaeseongs95/veridger/issues`) with reproduction steps, host environment details (OS, Java runtime, PostgreSQL version, client host), and expected versus actual behavior. Fixes are made for the latest minor release only, so please check that release first; the supported platforms and versions are listed in the [compatibility policy](docs/compatibility.md).
- **Usage feedback and feature suggestions:** Share concrete workflow needs through GitHub issues. Note that this public repository focuses on the personal edition and the core ledger domain; multi-tenant, organizational, or managed enterprise features are outside its scope.
- **Security vulnerabilities:** **Do not report security vulnerabilities through public GitHub issues, pull requests, or discussions.** Follow [SECURITY.md](SECURITY.md) to report them privately through GitHub Private Vulnerability Reporting.

## Forks and Downstream Modifications

You are welcome to fork, inspect, modify, and run `veridger` under the terms of [LICENSE](LICENSE) (`AGPL-3.0-or-later`) and [ADDITIONAL-TERMS.md](ADDITIONAL-TERMS.md). If you modify `veridger` and operate it as a network service for users, you must comply with `AGPL-3.0-or-later` Section 13 and make the complete Corresponding Source of your modified version available under `AGPL-3.0-or-later`.
