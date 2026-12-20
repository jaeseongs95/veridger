# SPDX-License-Identifier: AGPL-3.0-or-later
"""File-only pytest plugin that writes Veridger test manifest v2 (NDJSON) and result files.

Zero network calls. Dormant unless --veridger-manifest / VERIDGER_MANIFEST_OUT or
--veridger-results / VERIDGER_RESULTS_OUT is configured. Compatible with --collect-only
for manifest discovery without executing tests, and with pytest-rerunfailures (outcome='rerun')
for flaky retry reporting.
"""

from __future__ import annotations

import inspect
import json
import os
import re
import stat
import sys
import tempfile
import unicodedata
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Iterable, Sequence

import veridger_sdk
from veridger_sdk import LEDGER_ID_PATTERN, check_identifier, is_controlling

FORMAT_VERSION = 2
DEFAULT_TOOL_NAME = "veridger-pytest-plugin"
DEFAULT_TOOL_VERSION = "17.0.2"
DEFAULT_FRAMEWORK = "pytest"

MAX_KEY_BYTES = 512
MAX_TOOL_CHARS = 100
MAX_FRAMEWORK_CHARS = 32
MAX_TITLE_CHARS = 300
MAX_PURPOSE_CHARS = 2000
MAX_PRECONDITIONS_CHARS = 2000
MAX_STEPS_CHARS = 4000
MAX_EXPECTED_RESULT_CHARS = 2000
MAX_PATH_CHARS = 1000
# The tag limits are enforced by veridger_sdk.normalize_tags; they are named here for the producers that read them.
MAX_TAG_COUNT = veridger_sdk.MAX_TAG_COUNT
MAX_TAGS_JOINED_CHARS = veridger_sdk.MAX_TAGS_JOINED_CHARS
MAX_MESSAGE_CHARS = 2000
MAX_ATTEMPTS = 100
MAX_CASES = 100_000

_CASE_KIND_RE = re.compile(r"^[A-Z][A-Z0-9_]{0,31}$")
_PRIORITIES = frozenset({"P1", "P2", "P3"})
_ANSI_ESCAPE_RE = re.compile(r"\x1b\[[0-?]{0,32}[ -/]{0,8}[@-~]")
_FRAMEWORK_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,31}$")

_RESERVED_WINDOWS_NAMES = frozenset(
    {
        "CON",
        "PRN",
        "AUX",
        "NUL",
        "CONIN$",
        "CONOUT$",
        *(f"COM{i}" for i in range(10)),
        *(f"LPT{i}" for i in range(10)),
        *(f"COM{d}" for d in "\u00b9\u00b2\u00b3"),
        *(f"LPT{d}" for d in "\u00b9\u00b2\u00b3"),
    }
)

BUILTIN_MARKERS = frozenset(
    {
        "parametrize",
        "skip",
        "skipif",
        "xfail",
        "usefixtures",
        "filterwarnings",
        "tryfirst",
        "trylast",
        "flaky",
        "rerun",
    }
)

_OUTCOME_RANK = {
    "PASS": 0,
    "SKIP": 1,
    "FAIL": 2,
    "ERROR": 3,
}

_FILE_ATTRIBUTE_REPARSE_POINT = getattr(stat, "FILE_ATTRIBUTE_REPARSE_POINT", 0x0400)


def normalize_test_ref(raw: str) -> str:
    checked = check_identifier(raw, "test_ref")
    if len(checked.encode("utf-8")) > MAX_KEY_BYTES:
        raise ValueError(f"test_ref exceeds {MAX_KEY_BYTES} UTF-8 bytes")
    return checked


def normalize_case_kind(raw: str | None) -> str:
    """A case always has a kind (declared, or from the test kind map), so a missing one is refused."""
    trimmed = "" if raw is None else str(raw).strip()
    if not trimmed:
        raise ValueError("case_kind is required")
    if not _CASE_KIND_RE.match(trimmed):
        raise ValueError(f"invalid case_kind: {trimmed}")
    return trimmed


def normalize_priority(raw: str | None) -> str | None:
    if raw is None:
        return None
    trimmed = str(raw).strip()
    if not trimmed:
        return None
    if trimmed not in _PRIORITIES:
        raise ValueError(f"invalid priority: {trimmed}")
    return trimmed


def mask_ledger_ids(text: str | None) -> str | None:
    if text is None:
        return None
    return LEDGER_ID_PATTERN.sub("[id]", text)


def _strip_controlling(text: str, *, allow_lf_tab: bool = False) -> str:
    if allow_lf_tab:
        return "".join(ch for ch in text if ch in ("\n", "\t") or not is_controlling(ch)).strip()
    return "".join(ch for ch in text if not is_controlling(ch)).strip()


def sanitize_qa_single_line(raw: str | None, max_chars: int) -> str | None:
    """Sanitizes single-line QA prose (preserves ledger IDs; strips control/Bidi characters)."""
    if raw is None:
        return None
    collapsed = unicodedata.normalize(
        "NFC",
        str(raw).replace("\r\n", " ").replace("\r", " ").replace("\n", " ").replace("\t", " "),
    ).strip()
    if not collapsed:
        return None
    cleaned = _strip_controlling(collapsed, allow_lf_tab=False)
    if not cleaned:
        return None
    clipped = cleaned[:max_chars].strip()
    return clipped or None


def sanitize_qa_multi_line(raw: str | None, max_chars: int) -> str | None:
    """Sanitizes multi-line QA prose (preserves ledger IDs and LF/TAB; strips other control/Bidi chars)."""
    if raw is None:
        return None
    normalized = unicodedata.normalize("NFC", str(raw).replace("\r\n", "\n").replace("\r", "\n")).strip()
    if not normalized:
        return None
    cleaned = _strip_controlling(normalized, allow_lf_tab=True)
    if not cleaned:
        return None
    clipped = cleaned[:max_chars].strip()
    return clipped or None


def sanitize_framework(raw: str | None) -> str | None:
    if raw is None:
        return None
    stripped = raw.strip()
    if not stripped:
        return None
    masked = mask_ledger_ids(stripped) or ""
    if len(masked) > MAX_FRAMEWORK_CHARS or not _FRAMEWORK_RE.match(masked):
        raise ValueError("invalid framework name")
    return masked


def sanitize_free_text(raw: str | None, max_chars: int) -> str | None:
    if raw is None:
        return None
    stripped = raw.strip()
    if not stripped:
        return None
    cleaned = _strip_controlling(mask_ledger_ids(stripped) or "")
    if not cleaned:
        return None
    return cleaned[:max_chars]


def sanitize_path(
    file_path: str | Path | None,
    project_root: Path | None = None,
    *,
    root_resolved: bool = False,
) -> str | None:
    if file_path is None:
        return None
    candidate = str(file_path).strip()
    if not candidate:
        return None
    if project_root is not None:
        p = Path(candidate)
        if p.is_absolute():
            resolved_root = project_root if root_resolved else project_root.resolve()
            try:
                candidate = str(p.resolve().relative_to(resolved_root))
            except ValueError:
                candidate = p.name
    normalized = candidate.replace("\\", "/")
    while normalized.startswith("./"):
        normalized = normalized[2:]
    cleaned = _strip_controlling(mask_ledger_ids(normalized) or "")
    if not cleaned or len(cleaned) > MAX_PATH_CHARS:
        return None
    return cleaned


def sanitize_message(raw: str | None) -> str | None:
    if raw is None:
        return None
    no_ansi = _ANSI_ESCAPE_RE.sub("", str(raw))
    lines = no_ansi.splitlines()
    first: str | None = None
    for line in lines[:64]:
        trimmed = line.strip()
        if trimmed:
            first = trimmed
            break
    if first is None:
        return None
    cleaned = _strip_controlling(mask_ledger_ids(first) or "")
    if not cleaned:
        return None
    return cleaned[:MAX_MESSAGE_CHARS]


def normalize_tags(raw_tags: Iterable[str | None] | None) -> list[str]:
    return list(veridger_sdk.normalize_tags(raw_tags))


def nodeid_to_key(nodeid: str) -> str:
    """Converts a pytest nodeid into a stable Veridger test reference: the test function, with every parametrized
    invocation folded into it (the parameters are part of the run, not of the case)."""
    if not isinstance(nodeid, str) or not nodeid.strip():
        raise ValueError("nodeid must not be blank")
    stripped = nodeid.strip()
    bracket = stripped.find("[")
    head = stripped[:bracket] if bracket >= 0 and stripped.endswith("]") else stripped
    parts = head.split("::")
    file_part = parts[0].replace("\\", "/")
    while file_part.startswith("./"):
        file_part = file_part[2:]
    if file_part.endswith(".py") and len(parts) > 1:
        module_part = file_part[:-3].replace("/", ".")
        key_parts = [module_part, *parts[1:]] if module_part else parts[1:]
        return normalize_test_ref(".".join(key_parts))
    return normalize_test_ref("::".join([file_part, *parts[1:]]))


@dataclass
class CaseEntry:
    test_ref: str
    case_kind: str
    title: str | None = None
    purpose: str | None = None
    preconditions: str | None = None
    steps: str | None = None
    expected_result: str | None = None
    priority: str | None = None
    framework: str | None = None
    path: str | None = None
    tags: list[str] = field(default_factory=list)
    disabled: bool = False


@dataclass
class ResultEntry:
    test_ref: str
    outcome: str
    flaky: bool = False
    attempts: int = 1
    duration_ms: int | None = None
    message: str | None = None


def combine_invocations(test_ref: str, invocations: list[ResultEntry]) -> ResultEntry:
    """One result for a test_ref that several distinct tests share (parametrized invocations, or tests that declare the
    same test_ref): a failing one is never hidden as a flaky PASS. The worst FAIL/ERROR wins; else PASS, flaky when one
    invocation passed only on a retry; else SKIP. Attempts and durations add up (as the JUnit adapter folds them)."""
    if len(invocations) == 1:
        return invocations[0]
    attempts = 0
    duration: int | None = None
    worst: ResultEntry | None = None
    passed: list[ResultEntry] = []
    skipped: list[ResultEntry] = []
    for entry in invocations:
        attempts = min(MAX_ATTEMPTS, attempts + entry.attempts)
        if entry.duration_ms is not None:
            duration = entry.duration_ms if duration is None else min((1 << 63) - 1, duration + entry.duration_ms)
        if entry.outcome == "PASS":
            passed.append(entry)
        elif entry.outcome == "SKIP":
            skipped.append(entry)
        elif worst is None or _OUTCOME_RANK[entry.outcome] > _OUTCOME_RANK[worst.outcome]:
            worst = entry
    tries = max(1, attempts)
    if worst is not None:
        return ResultEntry(test_ref=test_ref, outcome=worst.outcome, flaky=False, attempts=tries,
                           duration_ms=duration, message=worst.message)
    if passed:
        flaky = next((p for p in passed if p.flaky), None)
        return ResultEntry(test_ref=test_ref, outcome="PASS", flaky=flaky is not None,
                           attempts=max(2, tries) if flaky is not None else tries, duration_ms=duration,
                           message=flaky.message if flaky is not None else None)
    return ResultEntry(test_ref=test_ref, outcome="SKIP", flaky=False, attempts=tries, duration_ms=duration,
                       message=next((k.message for k in skipped if k.message), None))


class ResultFold:
    """Folds multiple attempts of one test reference matching Veridger XmlCaseMerger rules."""

    def __init__(self, test_ref: str) -> None:
        self.test_ref = normalize_test_ref(test_ref)
        self.attempts = 0
        self.passed = False
        self.failed = False
        self.worst: str | None = None
        self.worst_message: str | None = None
        self.fail_message: str | None = None
        self.duration_ms: int | None = None

    def add_attempt(
        self,
        outcome: str,
        duration_ms: int | None = None,
        message: str | None = None,
    ) -> None:
        if outcome not in _OUTCOME_RANK:
            raise ValueError(f"invalid outcome: {outcome}")
        self.attempts = min(MAX_ATTEMPTS, self.attempts + 1)
        msg = sanitize_message(message)
        if outcome == "PASS":
            self.passed = True
        else:
            if outcome != "SKIP":
                self.failed = True
                if self.fail_message is None and msg is not None:
                    self.fail_message = msg
            if self.worst is None or _OUTCOME_RANK[outcome] > _OUTCOME_RANK[self.worst]:
                self.worst = outcome
                self.worst_message = msg
            elif self.worst_message is None and msg is not None:
                self.worst_message = msg
        if duration_ms is not None and duration_ms >= 0:
            if self.duration_ms is None:
                self.duration_ms = int(duration_ms)
            else:
                self.duration_ms = min((1 << 63) - 1, self.duration_ms + int(duration_ms))

    def to_result(self) -> ResultEntry:
        tries = max(1, min(self.attempts, MAX_ATTEMPTS))
        if self.passed:
            flaky = self.failed
            final_tries = max(2, tries) if flaky else tries
            return ResultEntry(
                test_ref=self.test_ref,
                outcome="PASS",
                flaky=flaky,
                attempts=final_tries,
                duration_ms=self.duration_ms,
                message=self.fail_message if flaky else None,
            )
        return ResultEntry(
            test_ref=self.test_ref,
            outcome=self.worst or "SKIP",
            flaky=False,
            attempts=tries,
            duration_ms=self.duration_ms,
            message=self.worst_message,
        )


# Test kind map: veridger-test-kinds.txt at the project root ('<glob> = <KIND>' per line, first match wins). The same rules as
# TestKindMap of the JUnit adapter and parseTestKindMap of the JavaScript adapter; all three are tested against
# adapters/contract/manifest-vectors.json.
TEST_KIND_MAP_FILE = "veridger-test-kinds.txt"
TEST_KIND_FALLBACK = "UNIT"
_TEST_KIND_MAP_MAX_BYTES = 65536
_TEST_KIND_MAP_MAX_RULES = 1000
_ANY_SEGMENTS = object()


def _compile_kind_glob(glob: str, line_no: int) -> list[Any]:
    segments: list[Any] = []
    for segment in glob.split("/"):
        if segment == "**":
            segments.append(_ANY_SEGMENTS)
            continue
        if "**" in segment:
            raise ValueError(f"line {line_no} uses '**' inside a segment; it stands for whole segments only")
        regex = ""
        literal = ""
        for ch in segment:
            if ch in "*?":
                regex += re.escape(literal)
                literal = ""
                regex += "[^/]*" if ch == "*" else "[^/]"
            else:
                literal += ch
        regex += re.escape(literal)
        segments.append(re.compile(regex))
    return segments


def _match_kind_segments(pattern: list[Any], p: int, path_segments: list[str], s: int) -> bool:
    if p == len(pattern):
        return s == len(path_segments)
    segment = pattern[p]
    if segment is _ANY_SEGMENTS:
        return any(_match_kind_segments(pattern, p + 1, path_segments, nxt) for nxt in range(s, len(path_segments) + 1))
    return (
        s < len(path_segments)
        and segment.fullmatch(path_segments[s]) is not None
        and _match_kind_segments(pattern, p + 1, path_segments, s + 1)
    )


class TestKindMap:
    """The rules of veridger-test-kinds.txt; build it with parse_test_kind_map or load_test_kind_map."""

    __test__ = False

    def __init__(self, rules: list[tuple[str, list[Any], str]]) -> None:
        self._rules = tuple(rules)

    def kind_of(self, relative_path: str | None) -> str:
        if relative_path is None:
            return TEST_KIND_FALLBACK
        normalized = str(relative_path).replace("\\", "/")
        while normalized.startswith("./"):
            normalized = normalized[2:]
        segments = normalized.split("/") if normalized else []
        for _glob, pattern, kind in self._rules:
            if _match_kind_segments(pattern, 0, segments, 0):
                return kind
        return TEST_KIND_FALLBACK

    def resolve(self, declared_kind: str | None, relative_path: str | None) -> str:
        if declared_kind is not None and str(declared_kind).strip():
            return normalize_case_kind(declared_kind)
        return self.kind_of(relative_path)


def parse_test_kind_map(text: str) -> TestKindMap:
    """Parses the text of a kind map; raises ValueError naming the first line that is not a rule."""
    content = text[1:] if text.startswith("\ufeff") else text
    rules: list[tuple[str, list[Any], str]] = []
    for index, raw_line in enumerate(re.split(r"\r\n|\r|\n", content), start=1):
        line = raw_line.strip()
        if not line or line.startswith("#"):
            continue
        equals = line.rfind("=")
        if equals < 0:
            raise ValueError(f"line {index} is not '<glob> = <KIND>'")
        glob = line[:equals].strip()
        kind = line[equals + 1 :].strip()
        if not glob:
            raise ValueError(f"line {index} has no glob")
        if not _CASE_KIND_RE.fullmatch(kind):
            raise ValueError(
                f"line {index} names the kind '{kind}', which is not upper case letters, digits and '_' "
                "starting with a letter (at most 32)"
            )
        if glob.startswith("/") or glob.endswith("/") or "//" in glob or "\\" in glob:
            raise ValueError(f"line {index} has the glob '{glob}', which is not a relative path with '/' between segments")
        if len(rules) == _TEST_KIND_MAP_MAX_RULES:
            raise ValueError(f"more than {_TEST_KIND_MAP_MAX_RULES} rules")
        rules.append((glob, _compile_kind_glob(glob, index), kind))
    return TestKindMap(rules)


def load_test_kind_map(project_root: str | os.PathLike[str]) -> TestKindMap:
    """Reads veridger-test-kinds.txt at project_root without following a link; raises ValueError when missing or invalid."""
    file = Path(os.path.abspath(Path(project_root))) / TEST_KIND_MAP_FILE
    st = lstat_or_none(file)
    if st is None:
        raise ValueError(
            f"the test kind map {file} is missing: create it with one '<glob> = <KIND>' rule per line "
            "(for example '**/src/integrationTest/** = INT')"
        )
    if is_link_or_reparse(st) or not stat.S_ISREG(st.st_mode):
        raise ValueError(f"the test kind map {file} is not a regular file")
    if st.st_size > _TEST_KIND_MAP_MAX_BYTES:
        raise ValueError(f"the test kind map {file} is larger than {_TEST_KIND_MAP_MAX_BYTES} bytes")
    flags = os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_BINARY", 0)
    with os.fdopen(os.open(file, flags), "rb") as handle:
        data = handle.read(_TEST_KIND_MAP_MAX_BYTES + 1)
    if len(data) > _TEST_KIND_MAP_MAX_BYTES:
        raise ValueError(f"the test kind map {file} is larger than {_TEST_KIND_MAP_MAX_BYTES} bytes")
    try:
        text = data.decode("utf-8")
    except UnicodeDecodeError as not_utf8:
        raise ValueError(f"the test kind map {file} is not UTF-8 text") from not_utf8
    try:
        return parse_test_kind_map(text)
    except ValueError as invalid:
        raise ValueError(f"the test kind map {file}: {invalid}") from invalid


def format_header_line(tool: str = DEFAULT_TOOL_NAME, tool_version: str = DEFAULT_TOOL_VERSION) -> str:
    obj: dict[str, Any] = {
        "format_version": FORMAT_VERSION,
        "kind": "header",
    }
    safe_tool = sanitize_free_text(tool, MAX_TOOL_CHARS)
    if safe_tool is not None:
        obj["tool"] = safe_tool
    safe_version = sanitize_free_text(tool_version, MAX_TOOL_CHARS)
    if safe_version is not None:
        obj["tool_version"] = safe_version
    return json.dumps(obj, ensure_ascii=False, separators=(",", ":"))


def format_case_line(entry: CaseEntry) -> str:
    case_kind = normalize_case_kind(entry.case_kind)
    test_ref = normalize_test_ref(entry.test_ref)
    title = sanitize_qa_single_line(entry.title, MAX_TITLE_CHARS) or sanitize_qa_single_line(test_ref, MAX_TITLE_CHARS)
    purpose = sanitize_qa_multi_line(entry.purpose, MAX_PURPOSE_CHARS) or title
    obj: dict[str, Any] = {
        "format_version": FORMAT_VERSION,
        "kind": "case",
        "case_kind": case_kind,
        "test_ref": test_ref,
        "title": title,
        "purpose": purpose,
    }
    preconditions = sanitize_qa_multi_line(entry.preconditions, MAX_PRECONDITIONS_CHARS)
    if preconditions is not None:
        obj["preconditions"] = preconditions
    steps = sanitize_qa_multi_line(entry.steps, MAX_STEPS_CHARS)
    if steps is not None:
        obj["steps"] = steps
    expected_result = sanitize_qa_multi_line(entry.expected_result, MAX_EXPECTED_RESULT_CHARS)
    if expected_result is not None:
        obj["expected_result"] = expected_result
    priority = normalize_priority(entry.priority)
    if priority is not None:
        obj["priority"] = priority
    fw = sanitize_framework(entry.framework)
    if fw is not None:
        obj["framework"] = fw
    rel_path = sanitize_path(entry.path)
    if rel_path is not None:
        obj["path"] = rel_path
    tags = normalize_tags(entry.tags)
    if tags:
        obj["tags"] = tags
    if entry.disabled:
        obj["disabled"] = True
    return json.dumps(obj, ensure_ascii=False, separators=(",", ":"))


def format_result_line(entry: ResultEntry) -> str:
    test_ref = normalize_test_ref(entry.test_ref)
    if entry.outcome not in _OUTCOME_RANK:
        raise ValueError(f"invalid outcome: {entry.outcome}")
    if entry.flaky and entry.outcome != "PASS":
        raise ValueError("flaky requires PASS outcome")
    min_attempts = 2 if entry.flaky else 1
    if entry.attempts < min_attempts or entry.attempts > MAX_ATTEMPTS:
        raise ValueError(f"attempts out of range: {entry.attempts}")
    if entry.duration_ms is not None and entry.duration_ms < 0:
        raise ValueError("duration_ms must not be negative")

    obj: dict[str, Any] = {
        "format_version": FORMAT_VERSION,
        "kind": "result",
        "test_ref": test_ref,
        "outcome": entry.outcome,
    }
    if entry.flaky:
        obj["flaky"] = True
    if entry.attempts != 1:
        obj["attempts"] = entry.attempts
    if entry.duration_ms is not None:
        obj["duration_ms"] = int(entry.duration_ms)
    msg = sanitize_message(entry.message)
    if msg is not None:
        obj["message"] = msg
    return json.dumps(obj, ensure_ascii=False, separators=(",", ":"))


def _is_unc_or_device_path(raw: str) -> bool:
    if len(raw) < 2:
        return False
    return raw[0] in ("\\", "/") and raw[1] in ("\\", "/")


def _is_object_manager_path(raw: str) -> bool:
    """Whether ``raw`` starts with the prefix ``\\??\\`` that Windows passes through to the object manager."""
    return re.match(r"^[\\/]\?\?(?:[\\/]|$)", raw) is not None


def _reject_links_stepped_out_of(raw: str, label: str) -> None:
    """Refuses a ``..`` of ``raw`` that steps back out of a symbolic link or a junction: a POSIX system resolves the link
    before its parent, so the folder reached would not be the one the normalized path names."""
    absolute = raw if os.path.isabs(raw) else os.getcwd() + os.sep + raw
    drive, rest = os.path.splitdrive(absolute)
    current = Path(drive + os.sep) if rest[:1] in ("\\", "/") else Path(drive)
    for part in re.split(r"[\\/]+", rest):
        if part in ("", "."):
            continue
        if part == "..":
            st = lstat_or_none(current)
            if st is not None and is_link_or_reparse(st):
                raise OSError(f"refusing to step back out of a symlink or reparse point in {label}: {current}")
            current = current.parent
        else:
            current = current / part


def _is_drive_relative_path(raw: str) -> bool:
    if len(raw) < 2:
        return False
    if not (("A" <= raw[0] <= "Z") or ("a" <= raw[0] <= "z")) or raw[1] != ":":
        return False
    return len(raw) == 2 or raw[2] not in ("\\", "/")


def _is_reserved_windows_name(segment: str) -> bool:
    """Whether ``segment`` names a Windows device, also with an extension, a stream or trailing spaces and dots."""
    trimmed = segment.rstrip(". ")
    base = re.split(r"[.:]", trimmed, maxsplit=1)[0].rstrip(". ")
    return base.upper() in _RESERVED_WINDOWS_NAMES


def validate_user_path(raw_path: str, label: str) -> Path:
    """The absolute path of ``raw_path``, a path a person gave: refused (``OSError``) when it is blank, holds a NUL, is a
    UNC or device path, is relative to the current directory of a drive, or names a Windows device or an alternate data
    stream (a colon outside the drive) in any segment. Refused on every system, so a path names the same thing everywhere.
    Links are looked at by the caller."""
    if not isinstance(raw_path, str) or not raw_path.strip():
        raise OSError(f"{label} must not be blank")
    raw = raw_path.strip()
    if "\0" in raw:
        raise OSError(f"{label} must not contain NUL character")
    if _is_unc_or_device_path(raw_path) or _is_unc_or_device_path(raw) or _is_object_manager_path(raw):
        raise OSError(f"UNC and device {label}s are not permitted")
    if _is_drive_relative_path(raw):
        raise OSError(f"drive-relative {label}s are not permitted")
    for part in re.split(r"[\\/]+", raw):
        if _is_reserved_windows_name(part):
            raise OSError(f"reserved device name in {label}: {part}")
    _reject_links_stepped_out_of(raw, label)
    resolved = Path(os.path.abspath(raw))
    if resolved.anchor.startswith("\\\\") or resolved.anchor.startswith("//"):
        raise OSError(f"UNC root {label}s are not permitted")
    for part in resolved.parts[1:]:
        if _is_reserved_windows_name(part):
            raise OSError(f"reserved device name in {label}: {part}")
        if ":" in part:
            raise OSError(f"alternate data streams are not permitted in {label}: {part}")
    return resolved


def lstat_or_none(target: Path) -> os.stat_result | None:
    try:
        return os.lstat(target)
    except FileNotFoundError:
        return None


def is_link_or_reparse(st: os.stat_result) -> bool:
    if stat.S_ISLNK(st.st_mode):
        return True
    attrs = getattr(st, "st_file_attributes", 0)
    return bool(attrs & _FILE_ATTRIBUTE_REPARSE_POINT)


def validate_output_path(raw_path: str) -> Path:
    resolved = validate_user_path(raw_path, "output path")
    if resolved.parent == resolved:
        raise OSError("output path must have a parent directory")
    return resolved


def reject_links_along_ancestors(directory: Path) -> None:
    """Refuses (``OSError``) a symbolic link, a reparse point or a non-directory at any existing segment of ``directory``,
    from its root down to itself."""
    parts = directory.parts
    if not parts:
        return
    current = Path(parts[0])
    for part in parts[1:]:
        current = current / part
        st = lstat_or_none(current)
        if st is None:
            continue
        if is_link_or_reparse(st):
            raise OSError(f"refusing to traverse symlink or reparse point: {current}")
        if not stat.S_ISDIR(st.st_mode):
            raise OSError(f"ancestor is not a directory: {current}")


def _reject_link_or_dir_target(target: Path) -> None:
    st = lstat_or_none(target)
    if st is None:
        return
    if is_link_or_reparse(st):
        raise OSError(f"refusing to write through symlink or reparse point: {target}")
    if stat.S_ISDIR(st.st_mode):
        raise OSError(f"output target is a directory: {target}")


def write_ndjson_atomically(raw_path: str, lines: Sequence[str]) -> Path:
    target = validate_output_path(raw_path)
    parent = target.parent
    reject_links_along_ancestors(parent)
    parent.mkdir(parents=True, exist_ok=True)
    reject_links_along_ancestors(parent)
    _reject_link_or_dir_target(target)

    payload = "\n".join(lines) + "\n"
    fd, tmp_name = tempfile.mkstemp(prefix=".veridger-adapter-", suffix=".tmp", dir=str(parent))
    tmp_path = Path(tmp_name)
    moved = False
    primary_error: BaseException | None = None
    try:
        with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as handle:
            handle.write(payload)
        _reject_link_or_dir_target(target)
        os.replace(tmp_path, target)
        moved = True
        return target
    except BaseException as exc:
        primary_error = exc
        raise
    finally:
        if not moved:
            try:
                tmp_path.unlink(missing_ok=True)
            except OSError as cleanup_err:
                if primary_error is None:
                    raise
                note = f"failed to remove temporary file {tmp_path}: {cleanup_err}"
                if hasattr(primary_error, "add_note"):
                    primary_error.add_note(note)
                else:
                    # Python 3.10 has no notes on an exception: the cleanup failure is said, never dropped
                    print(f"veridger: {note}", file=sys.stderr)


def _extract_skip_reason(report: Any) -> str | None:
    longrepr = getattr(report, "longrepr", None)
    if isinstance(longrepr, tuple) and len(longrepr) >= 3:
        reason = str(longrepr[2])
        if reason.startswith("Skipped: "):
            reason = reason[len("Skipped: ") :]
        return sanitize_message(reason)
    wasxfail = getattr(report, "wasxfail", None)
    if isinstance(wasxfail, str) and wasxfail.strip():
        return sanitize_message(wasxfail)
    return sanitize_message(getattr(report, "longreprtext", None))


def _extract_failure_message(report: Any) -> str | None:
    longreprtext = getattr(report, "longreprtext", None)
    if isinstance(longreprtext, str) and longreprtext.strip():
        # Prefer the pytest 'E   ...' assertion/exception summary line when present
        for line in longreprtext.splitlines():
            stripped = line.strip()
            if stripped.startswith("E   "):
                candidate = sanitize_message(stripped[4:])
                if candidate is not None:
                    return candidate
        return sanitize_message(longreprtext)
    longrepr = getattr(report, "longrepr", None)
    if longrepr is not None:
        return sanitize_message(str(longrepr))
    return None


def _is_unittest_item(item: Any) -> bool:
    cls = getattr(item, "cls", None)
    try:
        import unittest

        return isinstance(cls, type) and issubclass(cls, unittest.TestCase)
    except ImportError:
        return False


def _is_item_disabled_in_source(item: Any) -> bool:
    if item.get_closest_marker("skip") is not None:
        return True
    # unittest.skip and a skipIf whose condition held mark the method or its class with __unittest_skip__.
    for target in (getattr(item, "obj", None), getattr(item, "cls", None)):
        if getattr(target, "__unittest_skip__", False) is True:
            return True
    for marker in item.iter_markers("skipif"):
        if (marker.args and marker.args[0] is True) or marker.kwargs.get("condition") is True:
            return True
    return False


def _get_sdk_meta(target: Any) -> dict[str, Any] | None:
    meta = getattr(target, "__veridger_case__", None)
    return meta if isinstance(meta, dict) else None


def _resolve_item_test_ref(item: Any) -> str:
    obj = getattr(item, "obj", None)
    meta = _get_sdk_meta(obj)
    if meta and isinstance(meta.get("test_ref"), str) and meta["test_ref"].strip():
        return normalize_test_ref(meta["test_ref"])
    return nodeid_to_key(item.nodeid)


def _resolve_item_title(item: Any, fallback_ref: str) -> str:
    obj = getattr(item, "obj", None)
    meta = _get_sdk_meta(obj)
    if meta and isinstance(meta.get("title"), str) and meta["title"].strip():
        return meta["title"].strip()
    # The test, not one parametrized run of it: originalname drops the "[params]" part of name.
    return getattr(item, "originalname", None) or getattr(item, "name", fallback_ref)


def _resolve_item_docstring(item: Any) -> str | None:
    func = getattr(item, "function", None) or getattr(item, "obj", None)
    doc = getattr(func, "__doc__", None) if func is not None else None
    if isinstance(doc, str) and doc.strip():
        cleaned = inspect.cleandoc(doc).strip()
        if cleaned:
            return cleaned
    return None


def _resolve_item_purpose(item: Any, resolved_title: str) -> str:
    obj = getattr(item, "obj", None)
    meta = _get_sdk_meta(obj)
    if meta and isinstance(meta.get("purpose"), str) and meta["purpose"].strip():
        return meta["purpose"].strip()
    doc = _resolve_item_docstring(item)
    if doc:
        return doc
    return resolved_title


def _iter_sdk_targets(item: Any) -> list[Any]:
    targets: list[Any] = []
    seen: set[int] = set()

    def _add(obj: Any) -> None:
        if obj is None:
            return
        obj_id = id(obj)
        if obj_id not in seen:
            seen.add(obj_id)
            targets.append(obj)

    chain: list[Any] = []
    node = getattr(item, "parent", None)
    while node is not None:
        chain.append(node)
        node = getattr(node, "parent", None)
    for ancestor in reversed(chain):
        _add(getattr(ancestor, "cls", None))
        _add(getattr(ancestor, "obj", None))
    _add(getattr(item, "cls", None))
    _add(getattr(item, "obj", None))
    return targets


def _resolve_inherited_sdk_field(item: Any, field_name: str) -> str | None:
    value: str | None = None
    for target in _iter_sdk_targets(item):
        meta = _get_sdk_meta(target)
        if meta and isinstance(meta.get(field_name), str) and meta[field_name].strip():
            value = meta[field_name].strip()
    return value


def _resolve_item_qa_field(item: Any, field_name: str) -> str | None:
    obj = getattr(item, "obj", None)
    meta = _get_sdk_meta(obj)
    if meta and isinstance(meta.get(field_name), str) and meta[field_name].strip():
        return meta[field_name].strip()
    return None


def _collect_item_tags(item: Any) -> list[str]:
    names: list[str] = []
    for marker in item.iter_markers():
        name = getattr(marker, "name", None)
        if isinstance(name, str) and name not in BUILTIN_MARKERS:
            names.append(name)
    for target in _iter_sdk_targets(item):
        meta = _get_sdk_meta(target)
        if meta and meta.get("tags"):
            for tag in meta["tags"]:
                if isinstance(tag, str) and tag.strip():
                    names.append(tag)
    return normalize_tags(names)


@dataclass
class _AttemptState:
    outcome: str | None = None
    message: str | None = None
    duration_sec: float = 0.0
    finalized: bool = False


class VeridgerPytestPlugin:
    """Collects pytest test cases and execution outcomes into Veridger v2 NDJSON files."""

    def __init__(
        self,
        *,
        manifest_out: str | None,
        results_out: str | None,
        project_root: Path,
        framework: str | None = None,
        kinds: TestKindMap | None = None,
        tool_name: str = DEFAULT_TOOL_NAME,
        tool_version: str = DEFAULT_TOOL_VERSION,
        is_xdist_worker: bool = False,
    ) -> None:
        self.manifest_out = manifest_out.strip() if manifest_out and manifest_out.strip() else None
        self.results_out = results_out.strip() if results_out and results_out.strip() else None
        self.project_root = project_root.resolve()
        # A framework given by option or environment names every case; otherwise a case of a unittest.TestCase is
        # unittest and any other is pytest, as the static discovery (veridger_discover) names them.
        self.framework = sanitize_framework(framework) if framework else None
        # The declared kind, else the one of veridger-test-kinds.txt at the project root, which is required.
        self.kinds = kinds if kinds is not None else load_test_kind_map(self.project_root)
        self.tool_name = tool_name
        self.tool_version = tool_version
        self.is_xdist_worker = bool(is_xdist_worker)
        self._cases: dict[str, CaseEntry] = {}
        self._folds: dict[str, ResultFold] = {}
        self._in_progress: dict[str, _AttemptState] = {}
        self._nodeid_refs: dict[str, str] = {}
        self._path_cache: dict[str, str | None] = {}

    def _sanitize_item_path(self, item_path: str | Path | None) -> str | None:
        if item_path is None:
            return None
        key = str(item_path)
        if key in self._path_cache:
            return self._path_cache[key]
        result = sanitize_path(key, self.project_root, root_resolved=True)
        self._path_cache[key] = result
        return result

    @staticmethod
    def _case_to_wire_meta(entry: CaseEntry) -> str:
        return json.dumps(
            {
                "test_ref": entry.test_ref,
                "case_kind": entry.case_kind,
                "title": entry.title,
                "purpose": entry.purpose,
                "preconditions": entry.preconditions,
                "steps": entry.steps,
                "expected_result": entry.expected_result,
                "priority": entry.priority,
                "framework": entry.framework,
                "path": entry.path,
                "tags": entry.tags,
                "disabled": entry.disabled,
            },
            separators=(",", ":"),
        )

    @property
    def enabled(self) -> bool:
        return self.manifest_out is not None or self.results_out is not None

    def pytest_collection_modifyitems(self, items: Sequence[Any]) -> None:
        if not self.enabled:
            return
        for item in items:
            self._register_item(item)

    def pytest_collectreport(self, report: Any) -> None:
        """A module or a class that cannot be collected runs no test at all: it is an ERROR, never a missing result."""
        if not self.enabled or self.is_xdist_worker or not getattr(report, "failed", False):
            return
        nodeid = str(getattr(report, "nodeid", "") or "").strip() or "<session>"
        test_ref = nodeid_to_key(nodeid) if nodeid != "<session>" else "collection"
        if test_ref not in self._cases:
            if len(self._cases) >= MAX_CASES:
                raise RuntimeError(f"test case count exceeds limit {MAX_CASES}")
            rel_path = self._sanitize_item_path(nodeid.split("::")[0]) if nodeid != "<session>" else None
            title = f"collection of {rel_path or nodeid}"
            self._cases[test_ref] = CaseEntry(
                test_ref=test_ref,
                case_kind=self.kinds.kind_of(rel_path),
                title=title,
                purpose=title,
                framework=self.framework or DEFAULT_FRAMEWORK,
                path=rel_path,
                tags=[],
                disabled=False,
            )
        self._record_attempt(f"collect:{nodeid}", test_ref, "ERROR", None, _extract_failure_message(report))

    def _register_item(self, item: Any) -> str:
        test_ref = _resolve_item_test_ref(item)
        self._nodeid_refs[item.nodeid] = test_ref
        disabled = _is_item_disabled_in_source(item)
        existing = self._cases.get(test_ref)
        if existing is None:
            if len(self._cases) >= MAX_CASES:
                raise RuntimeError(f"test case count exceeds limit {MAX_CASES}")
            item_path = getattr(item, "path", None)
            if item_path is None:
                fspath = getattr(item, "fspath", None)
                item_path = str(fspath) if fspath is not None else None
            rel_path = self._sanitize_item_path(item_path)
            case_kind = self.kinds.resolve(_resolve_inherited_sdk_field(item, "kind"), rel_path)
            title = _resolve_item_title(item, test_ref)
            purpose = _resolve_item_purpose(item, title)
            priority = normalize_priority(_resolve_inherited_sdk_field(item, "priority"))
            entry = CaseEntry(
                test_ref=test_ref,
                case_kind=case_kind,
                title=title,
                purpose=purpose,
                preconditions=_resolve_item_qa_field(item, "preconditions"),
                steps=_resolve_item_qa_field(item, "steps"),
                expected_result=_resolve_item_qa_field(item, "expected_result"),
                priority=priority,
                framework=self.framework or ("unittest" if _is_unittest_item(item) else DEFAULT_FRAMEWORK),
                path=rel_path,
                tags=_collect_item_tags(item),
                disabled=disabled,
            )
            self._cases[test_ref] = entry
        else:
            if disabled and not existing.disabled:
                existing.disabled = True
            # tests that share a test_ref are one case: it carries the tags of all of them, as the static discovery does
            existing.tags = normalize_tags([*existing.tags, *_collect_item_tags(item)])
            entry = existing
        if self.is_xdist_worker:
            # attached at collection: a test skipped by a marker never reaches a setup hook of this plugin, and its
            # report must still carry the case to the controller
            meta_json = self._case_to_wire_meta(entry)
            props = getattr(item, "user_properties", None)
            if isinstance(props, list):
                props[:] = [pair for pair in props if not (isinstance(pair, tuple) and pair and pair[0] == "_veridger_meta")]
                props.append(("_veridger_meta", meta_json))
        return test_ref

    def _hydrate_from_xdist_report(self, report: Any) -> str | None:
        props = getattr(report, "user_properties", None)
        if not props:
            return None
        raw_meta: str | None = None
        for pair in props:
            if isinstance(pair, (tuple, list)) and len(pair) == 2 and pair[0] == "_veridger_meta":
                raw_meta = str(pair[1])
                break
        if not raw_meta:
            return None
        data = json.loads(raw_meta)
        test_ref = normalize_test_ref(data["test_ref"])
        self._nodeid_refs[report.nodeid] = test_ref
        disabled = bool(data.get("disabled", False))
        existing = self._cases.get(test_ref)
        if existing is None:
            if len(self._cases) >= MAX_CASES:
                raise RuntimeError(f"test case count exceeds limit {MAX_CASES}")
            self._cases[test_ref] = CaseEntry(
                test_ref=test_ref,
                case_kind=normalize_case_kind(data.get("case_kind")),
                title=data.get("title") or test_ref,
                purpose=data.get("purpose") or data.get("title") or test_ref,
                preconditions=data.get("preconditions"),
                steps=data.get("steps"),
                expected_result=data.get("expected_result"),
                priority=normalize_priority(data.get("priority")),
                framework=data.get("framework") or self.framework or DEFAULT_FRAMEWORK,
                path=data.get("path"),
                tags=normalize_tags(data.get("tags") or []),
                disabled=disabled,
            )
        else:
            if disabled and not existing.disabled:
                existing.disabled = True
            existing.tags = normalize_tags([*existing.tags, *(data.get("tags") or [])])
        return test_ref

    def pytest_runtest_logreport(self, report: Any) -> None:
        if not self.enabled or self.is_xdist_worker:
            return
        hydrated_ref = self._hydrate_from_xdist_report(report)
        test_ref = hydrated_ref or self._nodeid_refs.get(report.nodeid) or nodeid_to_key(report.nodeid)
        if test_ref not in self._cases:
            if len(self._cases) >= MAX_CASES:
                raise RuntimeError(f"test case count exceeds limit {MAX_CASES}")
            # the name of the test as nodeid_to_key folds it: parameters (which may hold "::") are not part of it
            nodeid = report.nodeid.strip()
            bracket = nodeid.find("[")
            head = nodeid[:bracket] if bracket >= 0 and nodeid.endswith("]") else nodeid
            parts = head.split("::")
            rel_path = self._sanitize_item_path(parts[0])
            fallback_title = parts[-1] if len(parts) > 1 else test_ref
            self._cases[test_ref] = CaseEntry(
                test_ref=test_ref,
                case_kind=self.kinds.kind_of(rel_path),
                title=fallback_title,
                purpose=fallback_title,
                framework=self.framework or DEFAULT_FRAMEWORK,
                path=rel_path,
                tags=[],
                disabled=False,
            )

        when = getattr(report, "when", "call")
        outcome = getattr(report, "outcome", "")
        duration = float(getattr(report, "duration", 0.0) or 0.0)

        if outcome == "rerun":
            rerun_outcome = "ERROR" if when in ("setup", "teardown") else "FAIL"
            state = self._in_progress.pop(report.nodeid, None)
            total_sec = (state.duration_sec if state else 0.0) + max(0.0, duration)
            duration_ms = int(round(total_sec * 1000.0))
            self._record_attempt(report.nodeid, test_ref, rerun_outcome, duration_ms, _extract_failure_message(report))
            return

        state = self._in_progress.setdefault(report.nodeid, _AttemptState())
        if duration > 0.0:
            state.duration_sec += duration

        if when == "setup":
            if outcome == "failed":
                state.outcome = "ERROR"
                state.message = _extract_failure_message(report)
            elif outcome == "skipped":
                state.outcome = "SKIP"
                state.message = _extract_skip_reason(report)
        elif when == "call":
            if outcome == "passed":
                if state.outcome is None:
                    state.outcome = "PASS"
            elif outcome == "failed":
                state.outcome = "FAIL"
                state.message = _extract_failure_message(report)
            elif outcome == "skipped":
                state.outcome = "SKIP"
                state.message = _extract_skip_reason(report)
        elif when == "teardown":
            if outcome == "failed":
                if state.outcome is None or state.outcome in ("PASS", "SKIP"):
                    state.outcome = "ERROR"
                    state.message = _extract_failure_message(report)
            final_outcome = state.outcome or "PASS"
            duration_ms = int(round(state.duration_sec * 1000.0))
            self._record_attempt(report.nodeid, test_ref, final_outcome, duration_ms, state.message)
            self._in_progress.pop(report.nodeid, None)

    def _record_attempt(
        self, nodeid: str, test_ref: str, outcome: str, duration_ms: int | None, message: str | None
    ) -> None:
        # Folds by pytest nodeid, so only retries of the SAME test fold to a flaky PASS; the invocations that share a
        # test_ref are combined into one result line at the end (combine_invocations), which the server requires.
        fold = self._folds.get(nodeid)
        if fold is None:
            if len(self._folds) >= MAX_CASES:
                raise RuntimeError(f"test result count exceeds limit {MAX_CASES}")
            fold = ResultFold(test_ref)
            self._folds[nodeid] = fold
        fold.add_attempt(outcome, duration_ms=duration_ms, message=message)

    def pytest_sessionfinish(self, session: Any) -> None:
        if not self.enabled or self.is_xdist_worker:
            return
        for nodeid, state in list(self._in_progress.items()):
            if state.outcome is not None:
                test_ref = self._nodeid_refs.get(nodeid) or nodeid_to_key(nodeid)
                duration_ms = int(round(state.duration_sec * 1000.0))
                self._record_attempt(nodeid, test_ref, state.outcome, duration_ms, state.message)
        self._in_progress.clear()

        header = format_header_line(self.tool_name, self.tool_version)
        if self.manifest_out is not None:
            lines = [header, *(format_case_line(entry) for entry in self._cases.values())]
            write_ndjson_atomically(self.manifest_out, lines)

        collect_only = bool(getattr(getattr(session, "config", None), "option", None) and session.config.option.collectonly)
        if self.results_out is not None and not collect_only:
            by_ref: dict[str, list[ResultEntry]] = {}
            for fold in self._folds.values():
                by_ref.setdefault(fold.test_ref, []).append(fold.to_result())
            lines = [header, *(format_result_line(combine_invocations(ref, entries)) for ref, entries in by_ref.items())]
            write_ndjson_atomically(self.results_out, lines)


def pytest_addoption(parser: Any) -> None:
    group = parser.getgroup("veridger", "Veridger file-only test manifest and result output")
    group.addoption(
        "--veridger-manifest",
        action="store",
        default=None,
        dest="veridger_manifest",
        help="Write discovered test cases as Veridger test manifest v2 NDJSON to this file.",
    )
    group.addoption(
        "--veridger-results",
        action="store",
        default=None,
        dest="veridger_results",
        help="Write test execution outcomes as Veridger test manifest v2 NDJSON to this file.",
    )
    group.addoption(
        "--veridger-project-root",
        action="store",
        default=None,
        dest="veridger_project_root",
        help="Project root directory used to relativize source paths (defaults to pytest rootpath).",
    )
    group.addoption(
        "--veridger-framework",
        action="store",
        default=None,
        dest="veridger_framework",
        help="Framework name recorded in manifest case lines (defaults to 'pytest').",
    )


def pytest_configure(config: Any) -> None:
    manifest_out = config.getoption("veridger_manifest") or os.environ.get("VERIDGER_MANIFEST_OUT")
    results_out = config.getoption("veridger_results") or os.environ.get("VERIDGER_RESULTS_OUT")
    if not (manifest_out and manifest_out.strip()) and not (results_out and results_out.strip()):
        return
    root_opt = config.getoption("veridger_project_root") or os.environ.get("VERIDGER_PROJECT_ROOT")
    project_root = Path(root_opt) if root_opt else Path(str(getattr(config, "rootpath", os.getcwd())))
    framework = config.getoption("veridger_framework") or os.environ.get("VERIDGER_FRAMEWORK") or None
    is_xdist_worker = hasattr(config, "workerinput") or bool(os.environ.get("PYTEST_XDIST_WORKER"))
    try:
        plugin = VeridgerPytestPlugin(
            manifest_out=manifest_out,
            results_out=results_out,
            project_root=project_root,
            framework=framework,
            is_xdist_worker=is_xdist_worker,
        )
    except ValueError as refused:
        import pytest

        raise pytest.UsageError(f"veridger: {refused}") from refused
    config.pluginmanager.register(plugin, name="veridger_pytest_runtime")
