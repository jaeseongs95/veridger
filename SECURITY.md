# Security Policy

**English** | [한국어](SECURITY.ko.md)

## Supported Versions

Security updates are provided for the current release line listed below. Installations on unsupported versions should upgrade to a supported release.

| Version | Supported |
| --- | :---: |
| `12.4.x` | Yes |
| `< 12.4` | No |

## Reporting a Vulnerability

**Please do not report security vulnerabilities through public GitHub issues, pull requests, or discussions.**

Instead, please report them privately using GitHub **Private Vulnerability Reporting**:

1. Open the repository's **Security** tab -> **Advisories** -> **Report a vulnerability** (`https://github.com/jaeseongs95/veridger/security/advisories/new`).
2. Include relevant details to help reproduce and assess the report:
   - Affected version(s), deployment model, and host environment (OS, Java runtime, client host)
   - High-level vulnerability class and expected impact
   - Minimal reproduction steps and any suggested mitigation

## Coordinated Disclosure Process

1. **Acknowledgement**: Maintainers aim to acknowledge receipt within 5 business days.
2. **Private Triage & Fix**: We validate the report privately, implement and test the fix, and prepare a patched release.
3. **Release & Advisory**: Once the patched version and signed release assets are published, we publish release notes recommending upgrade and, when applicable, issue a GitHub Security Advisory (GHSA) crediting the reporter (unless anonymity is requested).

## Scope Notes

- Reports solely involving unsupported versions, locally modified builds, or third-party host platforms outside this repository's control may be triaged as out of scope, though notifications that help improve defensive guidance are still welcome.
