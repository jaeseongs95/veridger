# Security Policy

**English** | [한국어](SECURITY.ko.md)

## Supported Versions

Security updates are provided for the current release line listed below, as patch releases of its latest minor release only. Installations on unsupported versions should upgrade to a supported release; see the [compatibility policy](docs/compatibility.md#support) for the support rule and the [upgrade path](docs/compatibility.md#upgrade-path) (a new major version upgrades only from the last release of the previous one).

| Version | Supported |
| --- | :---: |
| `18.3.x` | Yes |
| `< 18.3` | No |

## Reporting a Vulnerability

**Please do not report security vulnerabilities through public GitHub issues, pull requests, or discussions.**

Instead, please report them privately using GitHub **Private Vulnerability Reporting**:

1. Open the repository's **Security** tab → **Advisories** → **Report a vulnerability** (`https://github.com/jaeseongs95/veridger/security/advisories/new`).
2. Include relevant details to help reproduce and assess the report:
   - Affected version(s), deployment model, and host environment (OS, Java runtime, client host)
   - High-level vulnerability class and expected impact
   - Minimal reproduction steps and any suggested mitigation

## Coordinated Disclosure Process

1. **Acknowledgement**: Maintainers aim to acknowledge receipt within 5 business days.
2. **Private Triage & Fix**: We validate the report privately, implement and test the fix, and prepare a patched release.
3. **Release & Advisory**: Once the patched version and signed release assets are published, we publish release notes recommending upgrade and, when applicable, issue a GitHub Security Advisory (GHSA) crediting the reporter (unless anonymity is requested).

## Threat Model

Attachment files are encrypted at rest with AES-256-GCM. The keys are files in the attachment key directory (`ledger.attachments.key-directory`), outside the attachment directory, and are never stored in the database. This protects the attachments from someone who obtains the database or the attachment files, or a backup of them, without the keys. It does not protect them from someone who obtains both the files and the keys. The operator therefore has to keep the two apart:

- Back up the attachment key directory separately from the database and the attachment files, on a separate medium with its own access control, and never in the same backup.
- Encrypt every backup medium.
- A restore needs both backups. The steps are in [Back up and restore](docs/operations.md#back-up-and-restore).

The key files are deliberately stored unwrapped: the services must start unattended, and a key backup must restore onto any host. Wrapping them with a secret that the running host can reach would not keep out anyone who can already read the key directory. Anyone who can read files as, or run as, the service account can decrypt the attachments. On Windows this includes the installing user and, on an installation whose services share a built-in account (such as LocalService), other services that run as that account. So can an administrator of the host, anyone who holds the key backup, and anyone who can read the memory of a running service. A copy of an unencrypted host disk holds the keys beside the data, and only disk encryption protects it, so encrypt the disks of the host. Protecting the host is outside what this encryption provides.

## Scope Notes

- Reports solely involving unsupported versions, locally modified builds, or third-party host platforms outside this repository's control may be triaged as out of scope, though notifications that help improve defensive guidance are still welcome.
