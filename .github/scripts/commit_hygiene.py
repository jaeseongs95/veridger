# SPDX-License-Identifier: AGPL-3.0-or-later
"""Validate public Git commit messages and branch names for repository security hygiene.

Public commit messages and branch names must never expose internal ledger or audit tracking identifiers, test-catalogue
row IDs, static-analysis suppression markers, internal hostnames, or developer workstation paths, and a trailer that a
message has must stand on its own line as ``Key: value``, or Git does not read it. Run this script on a
commit-msg hook file (``--message-file``), on a Git revision range (``--range``) or on a branch name (``--branch``).
"""

from __future__ import annotations

import argparse
import re
import subprocess
import sys
from collections.abc import Sequence
from pathlib import Path
from typing import NamedTuple


class Finding(NamedTuple):
    """One prohibited token or broken trailer in a commit message."""

    category: str
    token: str


# The folders of a workstation that a path in a public message must not name, on a drive or through a drive mount.
_WORKSTATION_FOLDERS = "(?:Users|gemini|home)"

# The first folders of a drive path that a public message may name: the documented product locations (the data and
# program folders of Windows, the Java folder of the installation guide) and the folders that another alternative or rule
# already reports with their own token (the workstation folders above, home, and the system root of "expanded host path").
_DRIVE_FOLDERS_NAMED_ELSEWHERE = r"(?:ProgramData|Program Files|Java|Windows|WINNT|Users|gemini|home)(?![\w.$~+-])"

# A drive path: a drive letter that does not end a word, a separator and the name of a first folder.
_DRIVE_PATH = r"(?<![A-Za-z0-9])[A-Za-z]:[/\\](?!" + _DRIVE_FOLDERS_NAMED_ELSEWHERE + r")[\w.$~+-]+"

# The same drive reached through the drive mount of Git Bash or MSYS (/d/...), WSL (/mnt/d/...) or Cygwin (/cygdrive/d/...).
_DRIVE_MOUNT_PATH = (
    r"(?<![A-Za-z0-9._:/-])(?:/mnt|/cygdrive)?/[A-Za-z]/(?!" + _DRIVE_FOLDERS_NAMED_ELSEWHERE + r")[\w.$~+-]+"
)

# Where an ID starts and ends: at any character that is no letter and no digit. An underscore joins an ID to the words of a
# branch name (fix_<ID>_again), so the word boundary of a pattern, which counts it as a letter, is not used for an ID.
_START = r"(?<![A-Za-z0-9])"
_END = r"(?![A-Za-z0-9])"

# The part of a ledger number after the project: an issue, spec, task, deliverable or criterion, a verification record, a
# decision record, a test case.
_LEDGER_NUMBER = r"(?:[ISTDC]-\d{4}|(?:VER|ADR|TC-[A-Z0-9_]+)-\d{4,})" + _END


# The trailers that commits of this repository carry.
_TRAILER_KEY = r"(?:Co-Authored-By|Claude-Session|Signed-off-by):"


def _internal_ids() -> list[tuple[str, re.Pattern[str]]]:
    """The rules of ``internal-ids.txt``, the list that the check of the public documents reads as well."""
    rules: list[tuple[str, re.Pattern[str]]] = []
    for line in Path(__file__).with_name("internal-ids.txt").read_text(encoding="utf-8").splitlines():
        if line and not line.startswith("#"):
            category, _, pattern = line.partition(": ")
            rules.append((category, re.compile(f"{_START}(?:{pattern}){_END}")))
    return rules


_RULES: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("internal ledger item ID", re.compile(_START + r"[A-Z][A-Z0-9_]{1,31}-" + _LEDGER_NUMBER, re.IGNORECASE)),
    ("internal ledger trailer", re.compile(r"\bLedger-(?:Issue|Task|Spec|Criterion)\s*:", re.IGNORECASE)),
    ("internal tracking ID", re.compile(_START + _LEDGER_NUMBER, re.IGNORECASE)),
    *_internal_ids(),
    (
        "static-analysis marker",
        re.compile(
            r"\b(?:java|python|kotlin|javascript|typescript|xml|web|css|docker|yaml|githubactions|plsql|secrets|shell):S\d+\b"
            r"|\b" + "NO" + r"SONAR\b|@Suppress\w*|\bno" + r"inspection\b"
            r"|\b(?:eslint|stylelint|markdownlint|yamllint|shellcheck)[ -]" + r"disable\b|@ts-" + r"(?:ignore|expect-error|nocheck)\b"
            r"|#\s*" + r"(?:noqa|nosec|type:\s*ignore|pyright:\s*ignore|pylint:\s*disable|pragma:\s*no cover)\b"
            r"|\b(?:istanbul|c8|v8|hadolint|zizmor:) " + r"ignore\b|\b(?:CHECKSTYLE|spotless):" + r"off\b"
            + r"|\bsonar\.(?:(?:global|coverage|cpd|test)\.)?exclusions\b"
            + r"|\bsonar\.issue\.(?:ignore|enforce)\b"
            + r"|\bsonar\.skip\b",
            re.IGNORECASE,
        ),
    ),
    (
        # A trailer that lost its line break, joined to the text before it, or the space after its key. Text that only
        # names a key, without an address or a link after it, is no trailer.
        "broken commit trailer",
        re.compile(
            r"(?<=.)" + _TRAILER_KEY + r"(?=[^\S\n]*(?:[^<\n]*<[^<>\s]+@[^<>\s]+>|https?://))"
            r"|^" + _TRAILER_KEY + r"(?=\S)",
            re.IGNORECASE | re.MULTILINE,
        ),
    ),
    ("internal hostname", re.compile(r"\bsonar\.jaeseong\.dev\b", re.IGNORECASE)),
    (
        # A workstation folder on a drive (C:\Users\..., D:/gemini/...). The same folder reached through the drive mount of
        # Git Bash or MSYS (/d/gemini/...), WSL (/mnt/c/Users/...) or Cygwin (/cygdrive/c/Users/...), and a POSIX home
        # folder (/Users/<name>, /home/<name>), are workstation folders as well. Any other drive path, on the drive or through its mount, is a folder of the
        # workstation too (D:\work\..., /mnt/e/build/...), unless it starts at a documented product location.
        "workstation path",
        re.compile(
            r"[A-Za-z]:[/\\]" + _WORKSTATION_FOLDERS + r"[/\\]"
            r"|(?<![A-Za-z0-9._-])(?:/mnt|/cygdrive)?/[A-Za-z]/" + _WORKSTATION_FOLDERS + r"/"
            r"|(?<![A-Za-z0-9._-])/(?:Users|home)/[A-Za-z0-9._-]+(?:/|\b)"
            r"|" + _DRIVE_PATH + r"|" + _DRIVE_MOUNT_PATH,
            re.IGNORECASE,
        ),
    ),
    (
        # What a shell leaves when it expands a variable of the host where the message meant the variable itself: the
        # system root (%SystemRoot%, %windir%), a drive path glued after a separator, the home folder of root and the
        # temporary folder of macOS. Documented product locations such as C:/ProgramData/<name> or /etc/<name> are not host
        # paths of this kind.
        "expanded host path",
        re.compile(
            r"(?<![A-Za-z0-9])[/\\]?[A-Za-z]:[/\\](?:Windows|WINNT)(?![A-Za-z0-9])"
            r"|[/\\][A-Za-z]:[/\\]"
            r"|(?<![A-Za-z0-9._-])/root/"
            r"|(?<![A-Za-z0-9._-])/(?:private/)?var/folders/",
            re.IGNORECASE,
        ),
    ),
)

# Findings of commit messages that were published before the rule that reports them existed. Published history is not
# rewritten, so a range check accepts exactly these findings of exactly these commits and still reports any other finding.
PUBLISHED_EXCEPTIONS: dict[str, frozenset[tuple[str, str]]] = {
    "7565c9ebb2ed9e4fa4eee6637974c1723b274f6f": frozenset({("expanded host path", "\\C:\\WINDOWS")}),
    "0c4b326d14843fcdb38b7c92f5bdb238a03f5e07": frozenset({("internal audit marker", "wave1")}),
    "6599028f88fa5b4da211d002c0b2553bb0bd686a": frozenset({("internal audit marker", "wave3")}),
    "327f8625eb2d20ba42d162a293061e7b3a800611": frozenset({("internal audit marker", "wave3")}),
    "01e41fe71c46334565f554bfd5acf2eb152cdfff": frozenset({("internal audit marker", "wave3")}),
    "176d0f1d932116b300393e433c8195ecead08a07": frozenset({("broken commit trailer", "Co-Authored-By:"), ("broken commit trailer", "Claude-Session:")}),
    "447b0590ae0b8ce5371a72808200508be4b6f384": frozenset({("broken commit trailer", "Co-Authored-By:"), ("broken commit trailer", "Claude-Session:")}),
}


def strip_commit_comments(text: str) -> str:
    """Strip Git commit-msg comment lines (starting with '#') and stop before scissors if present."""
    kept: list[str] = []
    for line in text.splitlines():
        if line.startswith("# ------------------------ >8 ------------------------"):
            break
        if line.lstrip().startswith("#"):
            continue
        kept.append(line)
    return "\n".join(kept)


def check_message(message: str, *, strip_comments: bool = False) -> list[Finding]:
    """Return unique hygiene findings present in ``message`` in rule order."""
    body = strip_commit_comments(message) if strip_comments else message
    findings: list[Finding] = []
    seen: set[tuple[str, str]] = set()
    for category, pattern in _RULES:
        for match in pattern.finditer(body):
            key = (category, match.group(0))
            if key not in seen:
                seen.add(key)
                findings.append(Finding(category=category, token=match.group(0)))
    return findings


def _git_output(args: Sequence[str], cwd: Path | None = None) -> str:
    completed = subprocess.run(
        ["git", *args],
        cwd=str(cwd) if cwd else None,
        check=True,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    return completed.stdout


def _commit_exists(rev: str, cwd: Path | None = None) -> bool:
    result = subprocess.run(
        ["git", "cat-file", "-e", f"{rev}^{{commit}}"],
        cwd=str(cwd) if cwd else None,
        capture_output=True,
        text=True,
    )
    return result.returncode == 0


def check_git_range(
    rev_range: str,
    exclude_ancestors: str | None = None,
    *,
    cwd: Path | None = None,
    published_exceptions: dict[str, frozenset[tuple[str, str]]] | None = None,
) -> list[tuple[str, list[Finding]]]:
    """Check all commit messages in ``rev_range`` (optionally excluding ancestors of ``exclude_ancestors``).

    The findings that ``published_exceptions`` (by default :data:`PUBLISHED_EXCEPTIONS`) lists for a commit are accepted;
    every other finding is reported.
    """
    accepted_by_commit = PUBLISHED_EXCEPTIONS if published_exceptions is None else published_exceptions
    log_args = ["log", "-z", "--format=%H%n%B", "--end-of-options", rev_range]
    if exclude_ancestors and _commit_exists(exclude_ancestors, cwd=cwd):
        log_args.append(f"^{exclude_ancestors}")
    log_args.append("--")
    raw = _git_output(log_args, cwd=cwd)
    violations: list[tuple[str, list[Finding]]] = []
    for record in raw.split("\0"):
        if not record:
            continue
        sha_raw, sep, msg = record.partition("\n")
        sha = sha_raw.strip()
        if not sep or not sha:
            continue
        accepted = accepted_by_commit.get(sha, frozenset())
        findings = [f for f in check_message(msg, strip_comments=False) if (f.category, f.token) not in accepted]
        if findings:
            violations.append((sha, findings))
    return violations


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description="Check public Git commit messages and branch names for hygiene.")
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--message-file", help="Path to a commit message file (comments ignored).")
    group.add_argument("--range", help="Git revision range to inspect with git log.")
    group.add_argument("--branch", help="Branch name to inspect.")
    parser.add_argument(
        "--exclude-ancestors",
        default=None,
        help="Optional commit SHA whose reachable ancestors are excluded when checking --range.",
    )
    return parser


def _report(findings: list[Finding], where: str) -> int:
    if not findings:
        return 0
    print(f"commit-hygiene: prohibited text or broken trailer in {where}:", file=sys.stderr)
    for item in findings:
        print(f"  - [{item.category}] {item.token}", file=sys.stderr)
    return 1


def main(argv: Sequence[str] | None = None) -> int:
    """CLI entry point returning 0 on clean input and 1 on hygiene violation or error."""
    args = _build_parser().parse_args(argv)
    if args.message_file is not None:
        path = Path(args.message_file)
        if not path.is_file():
            print(f"commit-hygiene: message file not found: {path}", file=sys.stderr)
            return 1
        message = path.read_text(encoding="utf-8", errors="replace")
        return _report(check_message(message, strip_comments=True), "commit message")
    if args.branch is not None:
        return _report(check_message(args.branch), "branch name")

    try:
        violations = check_git_range(args.range, args.exclude_ancestors)
    except subprocess.CalledProcessError as exc:
        detail = exc.stderr.strip() or exc.stdout.strip() or str(exc)
        print(f"commit-hygiene: git failed: {detail}", file=sys.stderr)
        return 1

    if not violations:
        return 0
    print(f"commit-hygiene: {len(violations)} commit(s) violate public commit message hygiene:", file=sys.stderr)
    for sha, findings in violations:
        summary = ", ".join(f"{f.token} ({f.category})" for f in findings)
        print(f"  - {sha[:8]}: {summary}", file=sys.stderr)
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
