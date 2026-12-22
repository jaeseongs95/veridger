# SPDX-License-Identifier: AGPL-3.0-or-later
"""File-only pytest plugin that writes Veridger test manifest v2 (NDJSON) and result files.

Zero network calls. Dormant unless --veridger-manifest / VERIDGER_MANIFEST_OUT or
--veridger-results / VERIDGER_RESULTS_OUT is configured. Compatible with --collect-only
for manifest discovery without executing tests, and with pytest-rerunfailures (outcome='rerun')
for flaky retry reporting.
"""

from __future__ import annotations

import hashlib
import inspect
import json
import os
import re
import stat
import sys
import tempfile
from contextlib import contextmanager
from functools import lru_cache
from pathlib import Path
from typing import IO, Any, Callable, Iterable, Iterator, Sequence

import veridger_sdk
from veridger_sdk import LEDGER_ID_PATTERN, check_identifier, is_controlling

FORMAT_VERSION = 2
DEFAULT_TOOL_NAME = "veridger-pytest-plugin"
DEFAULT_TOOL_VERSION = "18.0.0"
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
        "CLOCK$",
        *(f"COM{i}" for i in range(10)),
        *(f"LPT{i}" for i in range(10)),
        *(f"COM{d}" for d in "\u00b9\u00b2\u00b3"),
        *(f"LPT{d}" for d in "\u00b9\u00b2\u00b3"),
    }
)

# The characters that embed, override or isolate the direction of text, so that a name reads as another one.
_DIRECTION_CONTROL_RE = re.compile("[\u061c\u200e\u200f\u202a-\u202e\u2066-\u2069]")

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
    kind = veridger_sdk.validate_kind(raw)
    if kind is None:
        raise ValueError("case_kind is required")
    return kind


# One rule for a priority and for QA prose, the one of the SDK that @veridger_case applies.
normalize_priority = veridger_sdk.validate_priority
sanitize_qa_single_line = veridger_sdk.sanitize_qa_single_line
sanitize_qa_multi_line = veridger_sdk.sanitize_qa_multi_line


def mask_ledger_ids(text: str | None) -> str | None:
    if text is None:
        return None
    return LEDGER_ID_PATTERN.sub("[id]", text)


def _strip_controlling(text: str) -> str:
    return veridger_sdk.strip_edges("".join(ch for ch in text if not is_controlling(ch)))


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
    candidate = veridger_sdk.visible_or_none(str(file_path))
    if candidate is None:
        return None
    if project_root is not None:
        p = Path(candidate)
        if p.is_absolute():
            resolved_root = project_root if root_resolved else project_root.resolve()
            try:
                candidate = str(p.resolve().relative_to(resolved_root))
            except ValueError:
                candidate = p.name
    normalized = veridger_sdk.single_line(candidate).replace("\\", "/")
    while normalized.startswith("./"):
        normalized = normalized[2:]
    cleaned = veridger_sdk.visible_or_none(mask_ledger_ids(normalized) or "")
    if cleaned is None or len(cleaned) > MAX_PATH_CHARS:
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


def warn(text: str) -> Exception | None:
    """Writes one warning line to the standard error stream. A stream that is gone or broken never replaces the error or
    the result that the caller is about: the failure is answered, and there is no other place to tell it."""
    try:
        sys.stderr.write(f"veridger: {text}\n")
    except Exception as stream_failure:
        return stream_failure
    return None


def _note(primary: BaseException, text: str) -> None:
    """Adds what failed after ``primary`` to it as a note; Python 3.10 has no notes on an exception, so there it is said."""
    if hasattr(primary, "add_note"):
        primary.add_note(text)
    else:
        warn(text)


_UNNAMED_TEST = "(unnamed test)"


@lru_cache(maxsize=MAX_CASES)
def derived_test_ref(raw: str) -> str:
    """The test_ref of a test from the name its runner gives it. Nobody declared that name as an identifier, so whatever
    it holds, it never costs the output file of the whole run: line breaks and tabs become spaces, characters that a
    test_ref may not hold are dropped, a ledger ID is masked with a warning (one for a name, which the cache is for), and
    a name of more than ``MAX_KEY_BYTES`` keeps its start and ends with ``~`` and the first 16 hex digits of the SHA-256 of
    the whole, so that two long names stay two. Static discovery and the plugin come here, as the JavaScript adapters do
    with the same rules."""
    ref = veridger_sdk.visible_or_none(veridger_sdk.single_line(raw)) or _UNNAMED_TEST
    if LEDGER_ID_PATTERN.search(ref):
        ref = LEDGER_ID_PATTERN.sub("[id]", ref)
        warn(f"derived test_ref contained a ledger ID; masked to '{ref}'. "
             "Use @veridger_case(test_ref='...') for a stable runner identifier.")
    encoded = ref.encode("utf-8")
    if len(encoded) > MAX_KEY_BYTES:
        digest = "~" + hashlib.sha256(encoded).hexdigest()[:16]
        # "ignore" drops the bytes of a code point that the cut went through, and only those
        ref = veridger_sdk.strip_edges(encoded[:MAX_KEY_BYTES - len(digest)].decode("utf-8", "ignore")) + digest
    return normalize_test_ref(ref)


# The parameters of a class or another node above the test: a closed group that a further name of Python follows.
_INNER_PARAMETERS_RE = re.compile(r"\[[^\[\]]*\](?=::[^\W\d]\w*(?:::|\[|$))")


def _split_nodeid(nodeid: str) -> tuple[str, list[str]]:
    """The file of a nodeid and the names below it, without the parameters of a parametrized test. The file comes off
    first, since a folder may have a '[' in its name; and a parameter may hold a '::', a '[' or a ']'."""
    in_python = nodeid.find(".py::")
    file_end = in_python + len(".py") if in_python >= 0 else nodeid.find("::")
    if file_end < 0:
        file_part, names = nodeid, ""
    else:
        file_part, names = nodeid[:file_end], nodeid[file_end + len("::"):]
    file_part = file_part.replace("\\", "/")
    while file_part.startswith("./"):
        file_part = file_part[2:]
    if in_python >= 0:
        # no name of Python holds a '[', so whatever starts there is no part of the name
        names = _INNER_PARAMETERS_RE.sub("", names).partition("[")[0]
    elif names.endswith("]"):
        names = names.partition("[")[0]
    return file_part, names.split("::") if names else []


def nodeid_to_key(nodeid: str) -> str:
    """Converts a pytest nodeid into a stable Veridger test reference: the test function, with every parametrized
    invocation folded into it (the parameters are part of the run, not of the case)."""
    file_part, names = _split_nodeid(nodeid)
    if file_part.endswith(".py") and names:
        module_part = file_part[:-3].replace("/", ".")
        return derived_test_ref(".".join([module_part, *names] if module_part else names))
    return derived_test_ref("::".join([file_part, *names]))


class CaseEntry:
    """A case line of the manifest."""

    def __init__(
        self,
        *,
        test_ref: str,
        case_kind: str,
        title: str | None = None,
        purpose: str | None = None,
        preconditions: str | None = None,
        steps: str | None = None,
        expected_result: str | None = None,
        priority: str | None = None,
        framework: str | None = None,
        path: str | None = None,
        tags: Iterable[str] = (),
        disabled: bool = False,
    ):
        self.test_ref = test_ref
        self.case_kind = case_kind
        self.title = title
        self.purpose = purpose
        self.preconditions = preconditions
        self.steps = steps
        self.expected_result = expected_result
        self.priority = priority
        self.framework = framework
        self.path = path
        self.tags = list(tags)
        self.disabled = disabled

    def share_with(self, tags: Iterable[str], disabled: bool) -> None:
        """Takes in another test of the same test_ref: the case carries the tags of both, and is disabled when one is."""
        self.tags = normalize_tags([*self.tags, *tags])
        self.disabled = self.disabled or disabled


class ResultEntry:
    """A result line of the results file."""

    def __init__(
        self,
        *,
        test_ref: str,
        outcome: str,
        flaky: bool = False,
        attempts: int = 1,
        duration_ms: int | None = None,
        message: str | None = None,
    ):
        self.test_ref = test_ref
        self.outcome = outcome
        self.flaky = flaky
        self.attempts = attempts
        self.duration_ms = duration_ms
        self.message = message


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

    def __init__(self, test_ref: str):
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
    """The segments of a glob: ``_ANY_SEGMENTS`` for a ``**``, else the text of the segment."""
    segments: list[Any] = []
    for segment in glob.split("/"):
        if segment == "**":
            segments.append(_ANY_SEGMENTS)
        elif "**" in segment:
            raise ValueError(f"line {line_no} uses '**' inside a segment; it stands for whole segments only")
        else:
            segments.append(segment)
    return segments


def _matches_with_star(
    pattern: Sequence[Any], items: Sequence[str], star: Any, matches_one: Callable[[Any, str], bool]
) -> bool:
    """Whether ``pattern`` matches all of ``items``, where its element ``star`` stands for any run of items, also an empty
    one, and any other element for one item that ``matches_one`` accepts. Only the last star is ever tried again (what an
    earlier one took is enough for it), so the time is at most the product of the two lengths, however many stars follow
    each other."""
    p = 0
    i = 0
    after_star = -1
    resume_at = 0
    while i < len(items):
        if p < len(pattern) and pattern[p] == star:
            p += 1
            after_star = p
            resume_at = i
        elif p < len(pattern) and matches_one(pattern[p], items[i]):
            p += 1
            i += 1
        elif after_star >= 0:
            resume_at += 1
            p = after_star
            i = resume_at
        else:
            return False
    return all(rest == star for rest in pattern[p:])


def _matches_kind_segment(segment: str, name: str) -> bool:
    return _matches_with_star(segment, name, "*", lambda wanted, ch: wanted in ("?", ch))


class TestKindMap:
    """The rules of veridger-test-kinds.txt; build it with parse_test_kind_map or load_test_kind_map."""

    __test__ = False

    def __init__(self, rules: list[tuple[str, list[Any], str]]):
        self._rules = tuple(rules)

    def kind_of(self, relative_path: str | None) -> str:
        if relative_path is None:
            return TEST_KIND_FALLBACK
        normalized = str(relative_path).replace("\\", "/")
        while normalized.startswith("./"):
            normalized = normalized[2:]
        segments = normalized.split("/") if normalized else []
        for _glob, pattern, kind in self._rules:
            if _matches_with_star(pattern, segments, _ANY_SEGMENTS, _matches_kind_segment):
                return kind
        return TEST_KIND_FALLBACK

    def resolve(self, declared_kind: str | None, relative_path: str | None) -> str:
        return veridger_sdk.validate_kind(declared_kind) or self.kind_of(relative_path)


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
        if not veridger_sdk.CASE_KIND_RE.fullmatch(kind):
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
    """Reads veridger-test-kinds.txt at project_root, which is checked as a path that a person gave (``OSError``), without
    following a link in it or above it; raises ValueError when the file is missing or invalid."""
    file = validate_user_path(os.fspath(project_root), "project root") / TEST_KIND_MAP_FILE
    try:
        data = read_plain_file(file, _TEST_KIND_MAP_MAX_BYTES)
    except FileNotFoundError as missing:
        raise ValueError(
            f"the test kind map {file} is missing: create it with one '<glob> = <KIND>' rule per line "
            "(for example '**/src/integrationTest/** = INT')"
        ) from missing
    except OSError as refused:
        raise ValueError(f"the test kind map {file}: {refused}") from refused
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
    """Refuses a parent-directory segment of ``raw`` that steps back out of a symbolic link, a junction or a file: a POSIX
    system resolves the link before its parent, so the folder reached would not be the one the normalized path names."""
    absolute = os.path.join(os.getcwd(), raw)
    drive, rest = os.path.splitdrive(absolute)
    current = Path(drive + os.sep) if rest[:1] in ("\\", "/") else Path(drive)
    for part in re.split(r"[\\/]+", rest):
        if part in ("", "."):
            continue
        if part == "..":
            st = lstat_or_none(current)
            if st is not None and is_link_or_reparse(st):
                raise OSError(f"refusing to step back out of a symlink or reparse point in {label}: {current}")
            if st is not None and not stat.S_ISDIR(st.st_mode):
                raise OSError(f"refusing to step back over a file in {label}: {current}")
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
    """The absolute path of ``raw_path``, a path a person gave: refused (``OSError``) when it is blank, starts or ends with
    white space (which one program would cut and another keep, so that they would open two files), holds a NUL or a
    character that changes the direction of text, is a UNC or device path, is relative to the current directory of a drive,
    or names a Windows device or an alternate data stream (a colon outside the drive) in any segment. The text is checked
    as given, before anything resolves it. Refused on every system, so a path names the same thing everywhere. Links are
    looked at by the caller."""
    if not isinstance(raw_path, str) or not raw_path.strip():
        raise OSError(f"{label} must not be blank")
    raw = raw_path
    if "\0" in raw:
        raise OSError(f"{label} must not contain NUL character")
    if raw != raw.strip():
        raise OSError(f"{label} must not start or end with white space")
    if _DIRECTION_CONTROL_RE.search(raw):
        raise OSError(f"{label} must not contain a character that changes the direction of text")
    if _is_unc_or_device_path(raw) or _is_object_manager_path(raw):
        raise OSError(f"UNC and device {label}s are not permitted")
    if _is_drive_relative_path(raw):
        raise OSError(f"drive-relative {label}s are not permitted")
    for index, part in enumerate(re.split(r"[\\/]+", raw)):
        if _is_reserved_windows_name(part):
            raise OSError(f"reserved device name in {label}: {part}")
        is_drive = (
            index == 0
            and len(part) == 2
            and (("A" <= part[0] <= "Z") or ("a" <= part[0] <= "z"))
            and part[1] == ":"
        )
        if ":" in part and not is_drive:
            raise OSError(f"alternate data streams are not permitted in {label}: {part}")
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


@contextmanager
def _opened(fd: int, mode: str, **text: Any) -> Iterator[IO[Any]]:
    """The file of the descriptor ``fd``; it is closed whatever happens, and a failed close never replaces the error of
    the block."""
    handle = os.fdopen(fd, mode, **text)
    try:
        yield handle
    except BaseException as primary:
        try:
            handle.close()
        except OSError as unclosed:
            _note(primary, f"failed to close the file: {unclosed}")
        raise
    handle.close()


def read_plain_file(file: Path, max_bytes: int) -> bytes:
    """The bytes of the plain file at the absolute path ``file``, at most ``max_bytes``: every folder above it must be a
    plain folder, it is looked at without following a link, then opened (with O_NOFOLLOW where the system has it), and the
    opened file must be the one looked at (same device and inode). O_NOFOLLOW says nothing of the folders above the file and
    does not exist on every system, so the folders and the file are looked at again while the file is open, before any of
    its bytes is given: a file or a folder swapped for a link or another one since an earlier check is refused
    (``OSError``). A missing file raises ``FileNotFoundError``."""
    reject_links_along_ancestors(file.parent)
    before = os.lstat(file)
    if is_link_or_reparse(before) or not stat.S_ISREG(before.st_mode):
        raise OSError("not a regular file")
    if before.st_size > max_bytes:
        raise OSError(f"larger than {max_bytes} bytes")
    try:
        fd = os.open(file, os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_BINARY", 0))
    except OSError as unopened:
        raise OSError(f"cannot be opened ({unopened.strerror})") from unopened
    with _opened(fd, "rb") as handle:
        opened = os.fstat(handle.fileno())
        reject_links_along_ancestors(file.parent)
        after = lstat_or_none(file)
        if (not stat.S_ISREG(opened.st_mode) or not os.path.samestat(opened, before)
                or after is None or is_link_or_reparse(after) or not os.path.samestat(opened, after)):
            raise OSError("changed while it was read")
        data = handle.read(max_bytes + 1)
    if len(data) > max_bytes:
        raise OSError(f"larger than {max_bytes} bytes")
    return data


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
    try:
        with _opened(fd, "w", encoding="utf-8", newline="\n") as handle:
            handle.write(payload)
        _reject_link_or_dir_target(target)
        os.replace(tmp_path, target)
    except BaseException as primary:
        try:
            tmp_path.unlink(missing_ok=True)
        except OSError as cleanup_err:
            _note(primary, f"failed to remove temporary file {tmp_path}: {cleanup_err}")
        raise
    return target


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


_LITERAL_TYPES = (bool, int, float, complex, bytes, tuple, list, dict, set, type(None), type(...))


def skipif_holds(args: Sequence[Any], kwargs: dict[str, Any]) -> bool:
    """Whether ``@pytest.mark.skipif`` with these arguments skips its test, as pytest decides it: ``condition=`` stands
    before the positional ones, one that holds is enough, and none at all skips always. A string is an expression that
    only the run evaluates, and another object may not even have a truth: neither says that the source disables the test."""
    conditions = (kwargs["condition"],) if "condition" in kwargs else tuple(args)
    return not conditions or any(isinstance(c, _LITERAL_TYPES) and bool(c) for c in conditions)


def _is_item_disabled_in_source(item: Any) -> bool:
    if item.get_closest_marker("skip") is not None:
        return True
    # unittest.skip, and a skipIf or skipUnless whose condition says so, mark the method or its class.
    for target in (getattr(item, "obj", None), getattr(item, "cls", None)):
        if getattr(target, "__unittest_skip__", False) is True:
            return True
    return any(skipif_holds(marker.args, marker.kwargs) for marker in item.iter_markers("skipif"))


def _get_sdk_meta(target: Any) -> dict[str, Any] | None:
    meta = getattr(target, "__veridger_case__", None)
    return meta if isinstance(meta, dict) else None


def _resolve_item_test_ref(item: Any) -> str:
    obj = getattr(item, "obj", None)
    meta = _get_sdk_meta(obj)
    if meta and isinstance(meta.get("test_ref"), str) and meta["test_ref"].strip():
        return normalize_test_ref(meta["test_ref"])
    # pytest knows the name without the parameters; the text of a nodeid only lets one read it
    name = getattr(item, "name", None)
    original = getattr(item, "originalname", None)
    if name and original and item.nodeid.endswith(f"::{name}"):
        return nodeid_to_key(item.nodeid[:-len(name)] + original)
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
            names.extend(meta["tags"])
    return normalize_tags(names)


class _AttemptState:
    """What the reports of one attempt of the test ``nodeid`` have said so far."""

    def __init__(self, nodeid: str):
        self.nodeid = nodeid
        self.outcome: str | None = None
        self.message: str | None = None
        self.duration_sec = 0.0
        # reported as "rerun": it failed and the test runs again
        self.rerun = False

    def fail(self, when: str, message: str | None) -> None:
        """A failure of the call is a FAIL, one around it an ERROR, the worst outcome, whatever the call did (a failed call
        included); an ERROR of the setup keeps its message."""
        if when == "call":
            self.outcome = "FAIL"
            self.message = message
        elif self.outcome != "ERROR":
            self.outcome = "ERROR"
            self.message = message


class VeridgerPytestPlugin:
    """Collects pytest test cases and execution outcomes into Veridger v2 NDJSON files."""

    def __init__(
        self,
        *,
        manifest_out: str | None,
        results_out: str | None,
        project_root: str | os.PathLike[str],
        framework: str | None = None,
        kinds: TestKindMap | None = None,
        tool_name: str = DEFAULT_TOOL_NAME,
        tool_version: str = DEFAULT_TOOL_VERSION,
        is_xdist_worker: bool = False,
    ):
        self.manifest_out = manifest_out if manifest_out and manifest_out.strip() else None
        self.results_out = results_out if results_out and results_out.strip() else None
        # a path that cannot be written is said before the tests run, not after them
        for output in (self.manifest_out, self.results_out):
            if output is not None:
                validate_output_path(output)
        self.project_root = validate_user_path(os.fspath(project_root), "project root")
        reject_links_along_ancestors(self.project_root)
        # one spelling of the same folder (letter case, short names of Windows) for the paths that are made relative to it
        self._resolved_root = self.project_root.resolve()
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
        result = sanitize_path(key, self._resolved_root, root_resolved=True)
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
            rel_path = self._sanitize_item_path(_split_nodeid(nodeid)[0]) if nodeid != "<session>" else None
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
            # tests that share a test_ref are one case: it carries the tags of all of them, as the static discovery does
            existing.share_with(_collect_item_tags(item), disabled)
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
            existing.share_with(data.get("tags") or [], disabled)
        return test_ref

    def pytest_runtest_logreport(self, report: Any) -> None:
        if not self.enabled or self.is_xdist_worker:
            return
        hydrated_ref = self._hydrate_from_xdist_report(report)
        test_ref = hydrated_ref or self._nodeid_refs.get(report.nodeid) or nodeid_to_key(report.nodeid)
        if test_ref not in self._cases:
            if len(self._cases) >= MAX_CASES:
                raise RuntimeError(f"test case count exceeds limit {MAX_CASES}")
            file_part, names = _split_nodeid(report.nodeid)
            rel_path = self._sanitize_item_path(file_part)
            fallback_title = names[-1] if names else test_ref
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

        state = self._in_progress.get(report.nodeid)
        if state is not None and state.rerun and when != "teardown":
            # The report "rerun" does not end an attempt: its teardown may still follow, which is no attempt of its own.
            # Only the next setup or call starts another one.
            self._finish_attempt(test_ref, state)
            state = None
        if state is None:
            state = self._in_progress[report.nodeid] = _AttemptState(report.nodeid)
        if duration > 0.0:
            state.duration_sec += duration

        if outcome in ("failed", "rerun"):
            state.fail(when, _extract_failure_message(report))
            state.rerun = state.rerun or outcome == "rerun"
        elif outcome == "skipped" and when != "teardown":
            state.outcome = "SKIP"
            state.message = _extract_skip_reason(report)
        elif outcome == "passed" and when == "call" and state.outcome is None:
            state.outcome = "PASS"
        if when == "teardown" and not state.rerun:
            self._finish_attempt(test_ref, state)

    def _finish_attempt(self, test_ref: str, state: _AttemptState) -> None:
        duration_ms = int(round(state.duration_sec * 1000.0))
        self._record_attempt(state.nodeid, test_ref, state.outcome or "PASS", duration_ms, state.message)
        self._in_progress.pop(state.nodeid, None)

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
                self._finish_attempt(self._nodeid_refs.get(nodeid) or nodeid_to_key(nodeid), state)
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
    project_root = root_opt or str(getattr(config, "rootpath", os.getcwd()))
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
    except (OSError, ValueError) as refused:
        import pytest

        raise pytest.UsageError(f"veridger: {refused}") from refused
    config.pluginmanager.register(plugin, name="veridger_pytest_runtime")
