# SPDX-License-Identifier: AGPL-3.0-or-later
"""File-only pytest plugin that writes Veridger test manifest v3 (NDJSON) and result files.

Zero network calls. Dormant unless --veridger-manifest / VERIDGER_MANIFEST_OUT or
--veridger-results / VERIDGER_RESULTS_OUT is configured. Compatible with --collect-only
for manifest discovery without executing tests, and with pytest-rerunfailures (outcome='rerun')
for flaky retry reporting.
"""

from __future__ import annotations

import fnmatch
import hashlib
import json
import os
import re
import stat
import sys
import tempfile
from contextlib import contextmanager, suppress
from enum import Enum
from pathlib import Path
from typing import IO, TYPE_CHECKING, Any, Iterable, Iterator, Sequence

import veridger_sdk
from veridger_sdk import LEDGER_ID_PATTERN, is_controlling

if TYPE_CHECKING:
    from veridger_discover import SourceTest

FORMAT_VERSION = 3
DEFAULT_TOOL_NAME = "veridger-pytest-plugin"
DEFAULT_TOOL_VERSION = "18.4.2"
DEFAULT_FRAMEWORK = "pytest"

MAX_NAME_BYTES = 512
MAX_TOOL_CHARS = 100
MAX_FRAMEWORK_CHARS = 32
MAX_SUITE_CHARS = 64
MAX_PATH_CHARS = 1000
MAX_MESSAGE_CHARS = 2000
MAX_PART_MESSAGE_CHARS = 500
# What the server reads in one line: a result line lists its parts, the failed ones first, as long as it stays within it.
MAX_LINE_BYTES = 1024 * 1024
_MAX_DURATION_MS = (1 << 63) - 1

# an escape sequence of a terminal: one that sets a color or the like, or one with a text of its own, such as a link or a title
_ANSI_ESCAPE_RE = re.compile(r"\x1b(?:\[[0-?]{0,32}[ -/]{0,8}[@-~]|\][^\x07\x1b]*(?:\x07|\x1b\\))")
_FRAMEWORK_RE = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{0,31}")
_SUITE_RE = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
_UNNAMED_TEST = "(unnamed test)"
# The part of a test that a failure around it makes: its file could not be collected.
_OUTSIDE_PART = "(outside the test)"
_KIND_MARK = "veridger_kind"
_WORKER_PROPERTY = "_veridger_test"
_FOLDER_ATTRIBUTE = "_veridger_files"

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


class Outcome(str, Enum):
    """The outcome of a test, a part or an attempt, as the files name it."""

    PASS = "PASS"
    SKIP = "SKIP"
    FAIL = "FAIL"
    ERROR = "ERROR"


class _Phase(str, Enum):
    """The part of a test that a report of pytest is about. The report of a worker of xdist that crashed names another one."""

    SETUP = "setup"
    CALL = "call"
    TEARDOWN = "teardown"


class _Reported(str, Enum):
    """The outcome that a report of pytest names; "rerun" is the one of pytest-rerunfailures for a test that runs again."""

    PASSED = "passed"
    FAILED = "failed"
    SKIPPED = "skipped"
    RERUN = "rerun"


_OUTCOME_RANK = {
    Outcome.PASS: 0,
    Outcome.SKIP: 1,
    Outcome.FAIL: 2,
    Outcome.ERROR: 3,
}
# Where the parts of an outcome stand in a result line; one that is not named here keeps its place behind them.
_PART_ORDER = {Outcome.ERROR: 0, Outcome.FAIL: 1}

_FILE_ATTRIBUTE_REPARSE_POINT = getattr(stat, "FILE_ATTRIBUTE_REPARSE_POINT", 0x0400)


def mask_ledger_ids(text: str) -> str:
    return LEDGER_ID_PATTERN.sub("[id]", text)


def _strip_controlling(text: str) -> str:
    return veridger_sdk.strip_edges("".join(ch for ch in text if not is_controlling(ch)))


def sanitize_framework(raw: str | None) -> str | None:
    if raw is None:
        return None
    stripped = raw.strip()
    if not stripped:
        return None
    masked = mask_ledger_ids(stripped)
    if not _FRAMEWORK_RE.fullmatch(masked):
        raise ValueError("invalid framework name")
    return masked


def setting_name(raw: str | None, what: str) -> str | None:
    """The name of a suite or a variant that a person set, or None when it is blank; any other text is refused."""
    text = (raw or "").strip()
    if not text:
        return None
    if not _SUITE_RE.fullmatch(text):
        raise ValueError(f"invalid {what} name {text!r}: letters, digits, '.', '_' and '-', at most {MAX_SUITE_CHARS}")
    return text


def sanitize_free_text(raw: str | None, max_chars: int) -> str | None:
    if raw is None:
        return None
    cleaned = _strip_controlling(mask_ledger_ids(raw.strip()))
    return cleaned[:max_chars] or None


def relative_path(
    file_path: str | Path | None,
    project_root: Path | None = None,
    *,
    root_resolved: bool = False,
) -> str | None:
    """The cleaned path of a file, below ``project_root`` when one is given (the bare name of a file outside it)."""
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
    return veridger_sdk.visible_or_none(normalized)


def sanitize_path(file_path: str | Path | None, project_root: Path | None = None) -> str | None:
    """The path of a file as a test line holds it: without the numbers of a ledger, and none when it is too long."""
    relative = relative_path(file_path, project_root)
    cleaned = None if relative is None else mask_ledger_ids(relative)
    return None if cleaned is None or len(cleaned) > MAX_PATH_CHARS else cleaned


def module_name(relative: str | None) -> str:
    """The dotted name of a module from its path below the project root."""
    stem = (relative or "").removesuffix(".py")
    return stem.strip("/").replace("/", ".")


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
    return _strip_controlling(mask_ledger_ids(first))[:MAX_MESSAGE_CHARS] or None


def warn(text: str) -> None:
    """Writes one warning line to the standard error stream. A stream that is gone, closed or broken never replaces the error
    or the result that the caller is about, and there is no other place to tell it."""
    if sys.stderr is not None:
        with suppress(OSError, ValueError):
            sys.stderr.write(f"veridger: {text}\n")


def _note(primary: BaseException, text: str) -> None:
    """Adds what failed after ``primary`` to it as a note; Python 3.10 has no notes on an exception, so there it is said."""
    if hasattr(primary, "add_note"):
        primary.add_note(text)
    else:
        warn(text)


def display_name(raw: str) -> str:
    """The name of a test or a part as the manifest holds it. A name is there to be read and to tell two tests apart, so
    whatever it holds, it never costs the output file of the whole run: line breaks and tabs become spaces, characters that
    a name may not hold are dropped, and a name of more than ``MAX_NAME_BYTES`` keeps its start and ends with ``~`` and the
    first 16 hex digits of the SHA-256 of the whole, so that two long names stay two. The JavaScript adapters have the same
    rules."""
    name = veridger_sdk.visible_or_none(veridger_sdk.single_line(raw)) or _UNNAMED_TEST
    encoded = name.encode("utf-8")
    if len(encoded) <= MAX_NAME_BYTES:
        return name
    digest = "~" + hashlib.sha256(encoded).hexdigest()[:16]
    # "ignore" drops the bytes of a code point that the cut went through, and only those
    return encoded[:MAX_NAME_BYTES - len(digest)].decode("utf-8", "ignore") + digest


def _file_end(nodeid: str) -> int:
    """Where the ".py::" that ends the file of a nodeid stands, or -1. A folder may hold that text too, and so may parameters.
    Behind the one of the file stand names, and no name holds a "/" (up to the parameters, or to the group of xdist behind an
    "@", which may hold one): the first such place is it."""
    at = nodeid.find(".py::")
    while at >= 0:
        names = nodeid[at + 5:].partition("[")[0].partition("@")[0]
        if names and "/" not in names:
            return at
        at = nodeid.find(".py::", at + 1)
    return -1


def split_nodeid(nodeid: str) -> tuple[str, str]:
    """The Python file of a nodeid, and the names below it with their parameters. The names stay one text, since a parameter
    may hold a '::', a '[' or a ']': only the names that the file declares tell where one ends (``is_run_of``)."""
    end = _file_end(nodeid)
    file_part, names = (nodeid, "") if end < 0 else (nodeid[:end + 3], nodeid[end + 5:])
    # pytest writes the separator of the system as "/"; where that separator is another one, a path given in it is read the
    # same way, and where it is "/" a backslash is a character of a name like any other
    file_part = file_part.replace(os.sep, "/")
    while file_part.startswith("./"):
        file_part = file_part[2:]
    return file_part, names


def without_group(nodeid: str) -> str:
    """The nodeid of a Python test without the group of xdist (``--dist loadgroup``), which stands behind the names after an '@'.
    Some reports of one run have it and others do not, such as the one of a worker that crashed."""
    names_at = _file_end(nodeid)
    group_at = nodeid.find("@", max(names_at, nodeid.rfind("]")))
    return nodeid if names_at < 0 or group_at < 0 else nodeid[:group_at]


def is_run_of(names: str, place: Sequence[str]) -> bool:
    """Whether the names of a nodeid are those of ``place``, each with whatever parameters it has. A group of xdist may stand
    behind them, after an '@'. Parameters may hold any text, also one that reads as the next name, so every place where a name
    can end is kept, and the text is searched once for each name: the time grows with its length, whatever it holds. Where the
    parameters of a class and a name below it read like the parameters of another name, the text is a run of both places, as
    nothing in it tells them apart."""
    # a '::' and an '@' more, so that the first name begins as the others do, and an '@' always follows the last one
    text = f"::{names}@"
    ends = {0}
    for below in (*(f"::{name}" for name in place), "@"):
        # the parameters that open first can hold all that later ones could
        opened = min((end for end in ends if text.startswith("[", end)), default=len(text))
        ends = {end + len(below) for end in ends if text.startswith(below, end)}
        closed = text.find(f"]{below}", opened + 1)
        while closed >= 0:
            ends.add(closed + 1 + len(below))
            closed = text.find(f"]{below}", closed + 1)
    return bool(ends)


def _tests_below(names: str, tests: list[SourceTest], uncollected: bool = False) -> list[SourceTest]:
    """The tests of the class or the function that the names of a nodeid lead to; all of them when it names the file alone. The
    names of a class with parameters can read like those of a function in it: of an ``uncollected`` place the tests of both are
    taken, as each of them may be lost."""
    if not names:
        return tests
    depths = [max((depth for depth in range(1, len(test.place) + 1) if is_run_of(names, test.place[:depth])), default=0)
              for test in tests]
    deepest = max(depths, default=0)
    return [test for test, depth in zip(tests, depths) if depth == deepest > 0 or uncollected and depth > 0]


class _OfTheFolders:
    """What the conftest.py modules above a folder say of the files below it, as a plugin: their hooks, and the paths that the
    nearest one with ``collect_ignore`` or ``collect_ignore_glob`` leaves out."""

    def __init__(self, conftests: Sequence[Any]):
        self._conftests = conftests

    def pytest_ignore_collect(self, collection_path: Path) -> bool | None:
        is_left_out = (collection_path in map(Path, self._listed("collect_ignore"))
                       or any(fnmatch.fnmatch(str(collection_path), glob) for glob in self._listed("collect_ignore_glob")))
        return True if is_left_out else None

    def _listed(self, name: str) -> list[str]:
        """The paths as pytest reads them (``Config._getconftest_pathlist``): a text is relative to the folder of the conftest.py,
        and a path object is taken as it is, also a relative one."""
        nearest = next((conftest for conftest in reversed(self._conftests) if hasattr(conftest, name)), None)
        if nearest is None:
            return []
        folder = Path(nearest.__file__).parent
        return [str(Path(path)) if isinstance(path, os.PathLike)
                else os.path.abspath(folder / path.replace("/", os.sep)) for path in getattr(nearest, name)]


class _Hooks:
    """The hooks of a module that say what is collected, as a plugin of their own."""

    def __init__(self, module: Any):
        for name in ("pytest_ignore_collect", "pytest_collect_directory", "pytest_collect_file", "pytest_pycollect_makemodule"):
            if hasattr(module, name):
                setattr(self, name, getattr(module, name))


@contextmanager
def _conftests_above(folder: Any) -> Iterator[None]:
    """Lets the conftest.py modules of a folder and of those above it count for everything below it. pytest asks them only for a
    folder whose own conftest.py it could load, and would list the files that they leave out."""
    manager = folder.config.pluginmanager
    around = (folder.path, *folder.path.parents)
    conftests = [(Path(file).parent, plugin) for plugin in manager.get_plugins()
                 if (file := getattr(plugin, "__file__", None)) is not None and Path(file).name == "conftest.py"]
    # the nearest one last, for the plugin that is registered last is asked first
    above = [plugin for place in reversed(around) for parent, plugin in conftests if parent == place]
    lent = [_OfTheFolders(above), *map(_Hooks, above)]
    for plugin in lent:
        manager.register(plugin)
    try:
        yield
    finally:
        for plugin in lent:
            manager.unregister(plugin)


def _files_below(folder: Any) -> list[str] | str:
    """The nodeids of the files that pytest would collect below a folder, whose conftest.py it could not load; or, as a text,
    why they are not known. Listing a folder runs neither a test module nor a conftest.py."""
    import pytest

    def listed() -> list[str]:
        files: dict[str, None] = {}
        pending = [folder]
        with _conftests_above(folder):
            while pending:
                for node in pending.pop().collect():
                    if isinstance(node, pytest.Directory):
                        pending.append(node)
                    else:
                        files[node.nodeid] = None
        return list(files)

    listing = pytest.CallInfo.from_call(listed, "collect", reraise=(KeyboardInterrupt, SystemExit))
    return listing.result if listing.excinfo is None else listing.excinfo.exconly()


class Problem:
    """Something in what the tests declare that keeps the files from being written. One of ``manifest_only`` (a kind) says
    nothing against the results, so it counts only when a manifest is written."""

    def __init__(self, text: str, manifest_only: bool = False):
        self.text = text
        self.manifest_only = manifest_only


class Declaration:
    """What the source says of a test where one class or module runs it. A test is one wherever it runs, so ``name`` is made
    of the module and the class that declare its function, and ``part`` tells the runs apart."""

    def __init__(
        self,
        *,
        name: str,
        case_ids: Iterable[str],
        kind: str | None,
        framework: str,
        path: str | None,
        disabled: bool,
        part: str,
        problems: Iterable[Problem] = (),
    ):
        self.name = name
        self.case_ids = tuple(case_ids)
        self.kind = kind
        self.framework = framework
        self.path = path
        self.disabled = disabled
        self.part = part
        self.problems = tuple(problems)

    def to_json(self) -> str:
        """The text that a worker of xdist hands to the controller."""
        return json.dumps({**vars(self), "problems": [vars(problem) for problem in self.problems]})

    @classmethod
    def from_json(cls, text: str) -> Declaration:
        fields = json.loads(text)
        problems = [Problem(**problem) for problem in fields.pop("problems")]
        return cls(**fields, problems=problems)


class DeclaredTest:
    """A test line of the manifest."""

    def __init__(self, name: str, declared: Declaration):
        self.name = name
        self.case_ids = declared.case_ids
        self.kind = declared.kind
        self.framework = declared.framework
        self.path = declared.path
        self.disabled = declared.disabled


class Run:
    """What one part of a test did, its retries folded."""

    def __init__(
        self,
        part: str,
        outcome: Outcome,
        flaky: bool = False,
        attempts: int = 1,
        duration_ms: int | None = None,
        message: str | None = None,
    ):
        self.part = part
        self.outcome = outcome
        self.flaky = flaky
        self.attempts = attempts
        self.duration_ms = duration_ms
        self.message = message


class JoinedResult:
    """The joined result of a test and its parts, the failed ones first."""

    def __init__(self, joined: Run, parts: Sequence[Run]):
        self.joined = joined
        self.parts = parts


def resolve_kind(
    path: str, module_kind: str | None, classes: Sequence[tuple[str, str | None]]
) -> tuple[str | None, tuple[Problem, ...]]:
    """The kind of the tests of a place, and what is wrong with it. ``classes`` are the classes around the test, the
    outermost first, each with the kind that ``veridger_kind`` gave it or a base of it. The outermost one, or a module of
    functions, has the kind; nothing inside changes it."""
    if not classes:
        if module_kind is not None:
            return module_kind, ()
        return None, (Problem(f"{path}: the kind of its test functions is missing: write pytestmark = veridger_kind(\"UNIT\") in "
                              "the module, with the code of their kind", True),)
    outer, kind = classes[0]
    if kind is not None and module_kind is not None and kind != module_kind:
        return kind, (Problem(f"{path}: the module declares the kind {module_kind}, and its class {outer} the kind {kind}: "
                              "declare one of them", True),)
    kind = kind or module_kind
    if kind is None:
        return None, (Problem(f"{path}: the kind of the class {outer} is missing: write @veridger_kind(\"UNIT\") above it, with "
                              "the code of its kind", True),)
    return kind, tuple(
        Problem(f"{path}: the class {name} changes the kind of the class {outer} around it from {kind} to {own}: an inner class "
                "has the kind of the outer one", True)
        for name, own in classes[1:] if own is not None and own != kind)


class DeclaredTests:
    """The tests of a manifest by name, with every problem of what they declare. A problem does not stop the collection: all
    of them are told at once, and then nothing is written."""

    def __init__(self):
        self._tests: dict[str, DeclaredTest] = {}
        self._test_of_case: dict[str, DeclaredTest] = {}
        self._problems: dict[str, bool] = {}

    @property
    def tests(self) -> list[DeclaredTest]:
        return list(self._tests.values())

    def add_problem(self, problem: Problem) -> None:
        self._problems[problem.text] = problem.manifest_only and self._problems.get(problem.text, True)

    def add(self, declared: Declaration) -> DeclaredTest:
        """Adds a test, or one more place that runs a known one; answers the entry that is kept. A test that runs somewhere is
        not disabled."""
        for problem in declared.problems:
            self.add_problem(problem)
        name = display_name(declared.name)
        entry = self._tests.get(name)
        if entry is None:
            entry = self._tests[name] = DeclaredTest(name, declared)
            self._own_numbers(entry)
        else:
            if entry.case_ids != declared.case_ids:
                self.add_problem(Problem(f"two tests with different test case numbers have the name {name}: give them different "
                                         "names"))
            if entry.kind is not None and declared.kind is not None and entry.kind != declared.kind:
                self.add_problem(Problem(f"{name}: the classes that run it declare the kinds {entry.kind} and {declared.kind}, "
                                         "and a test has one", True))
            entry.kind = entry.kind or declared.kind
            entry.disabled = entry.disabled and declared.disabled
        if declared.kind is not None:
            for case_id in declared.case_ids:
                kind = veridger_sdk.kind_of_case_id(case_id)
                if kind != declared.kind:
                    self.add_problem(Problem(f"{name}: the number {case_id} is of the kind {kind}, but its class or module "
                                             f"declares the kind {declared.kind}", True))
        return entry

    def _own_numbers(self, entry: DeclaredTest) -> None:
        for case_id in entry.case_ids:
            other = self._test_of_case.setdefault(case_id, entry)
            if other is not entry:
                self.add_problem(Problem(f"the number {case_id} is on two tests, and a test case belongs to one: {other.name} and "
                                         f"{entry.name}"))

    def require_no_problems(self, *, with_manifest: bool) -> None:
        """Raises one ``ValueError`` with every problem that keeps these files from being written."""
        counted = [text for text, manifest_only in self._problems.items() if with_manifest or not manifest_only]
        if counted:
            raise ValueError("nothing was written, because of what the tests declare:\n" + "\n".join(f"- {t}" for t in counted))


def _joined(part: str, runs: Iterable[Run]) -> Run:
    """One result of several runs that are no retries of each other: a failing one is never hidden as a flaky PASS. The worst
    FAIL/ERROR wins; else PASS, flaky when a run passed only on a retry; else SKIP. The message is the first one that a run
    with this outcome has. Attempts and durations add up."""
    attempts = 0
    duration: int | None = None
    worst: Run | None = None
    passed: list[Run] = []
    skipped: list[Run] = []
    for run in runs:
        attempts += run.attempts
        if run.duration_ms is not None:
            duration = min(_MAX_DURATION_MS, (duration or 0) + run.duration_ms)
        if run.outcome == Outcome.PASS:
            passed.append(run)
        elif run.outcome == Outcome.SKIP:
            skipped.append(run)
        elif (worst is None or _OUTCOME_RANK[run.outcome] > _OUTCOME_RANK[worst.outcome]
              or (run.outcome == worst.outcome and not worst.message)):
            worst = run
    tries = max(1, attempts)
    if worst is not None:
        return Run(part, worst.outcome, attempts=tries, duration_ms=duration, message=worst.message)
    if passed:
        flaky = next((run for run in passed if run.flaky), None)
        if flaky is None:
            return Run(part, Outcome.PASS, attempts=tries, duration_ms=duration)
        return Run(part, Outcome.PASS, True, max(2, tries), duration, flaky.message)
    return Run(part, Outcome.SKIP, attempts=tries, duration_ms=duration,
               message=next((r.message for r in skipped if r.message), None))


def result_of_runs(runs: Sequence[Run]) -> JoinedResult:
    """The result of a test from its runs. Runs of one part name are one part, told apart from each other by nothing."""
    by_part: dict[str, list[Run]] = {}
    for run in runs:
        by_part.setdefault(display_name(run.part), []).append(run)
    parts = [_joined(name, part_runs) for name, part_runs in by_part.items()]
    parts.sort(key=lambda part: _PART_ORDER.get(part.outcome, len(_PART_ORDER)))
    return JoinedResult(_joined("", runs), parts)


class ResultFold:
    """Folds the attempts of one run: the same test with the same values, which the runner tried again. A pass at the end after a
    failure is a flaky PASS; a failure that no later pass follows makes the gravest attempt count, with the first message that an
    attempt with this outcome has."""

    def __init__(self):
        self.attempts = 0
        self.passed = False
        self.last_passed = False
        self.failed = False
        self.worst: Outcome | None = None
        self.worst_message: str | None = None
        self.fail_message: str | None = None
        self.duration_ms: int | None = None

    def add_attempt(
        self,
        outcome: Outcome,
        duration_ms: int | None = None,
        message: str | None = None,
    ) -> None:
        if outcome not in _OUTCOME_RANK:
            raise ValueError(f"invalid outcome: {outcome}")
        self.attempts += 1
        msg = sanitize_message(message)
        self.last_passed = outcome == Outcome.PASS
        if self.last_passed:
            self.passed = True
        else:
            if outcome != Outcome.SKIP:
                self.failed = True
                if self.fail_message is None and msg is not None:
                    self.fail_message = msg
            rank = _OUTCOME_RANK[outcome]
            worst_rank = -1 if self.worst is None else _OUTCOME_RANK[self.worst]
            if rank > worst_rank:
                self.worst = outcome
                self.worst_message = msg
            elif rank == worst_rank and self.worst_message is None:
                self.worst_message = msg
        if duration_ms is not None and duration_ms >= 0:
            self.duration_ms = min(_MAX_DURATION_MS, (self.duration_ms or 0) + int(duration_ms))

    def to_run(self, part: str) -> Run:
        tries = max(1, self.attempts)
        if self.last_passed and self.failed:
            return Run(part, Outcome.PASS, True, max(2, tries), self.duration_ms, self.fail_message)
        if self.passed and not self.failed:
            return Run(part, Outcome.PASS, attempts=tries, duration_ms=self.duration_ms)
        return Run(part, self.worst or Outcome.SKIP, attempts=tries, duration_ms=self.duration_ms, message=self.worst_message)


def _json_line(obj: dict[str, Any]) -> str:
    return json.dumps(obj, ensure_ascii=False, separators=(",", ":"))


def format_header_line(
    tool: str = DEFAULT_TOOL_NAME,
    tool_version: str = DEFAULT_TOOL_VERSION,
    *,
    suite: str = DEFAULT_FRAMEWORK,
    variant: str | None = None,
) -> str:
    """The first line of every file: the tool, the suite and, when one is set, the variant of the run."""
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
    obj["suite"] = suite
    if variant is not None:
        obj["variant"] = variant
    return _json_line(obj)


def format_test_line(entry: DeclaredTest) -> str:
    obj: dict[str, Any] = {
        "format_version": FORMAT_VERSION,
        "kind": "test",
        "name": display_name(entry.name),
        "case_kind": veridger_sdk.check_kind(entry.kind),
        "case_ids": list(entry.case_ids),
        "framework": entry.framework,
    }
    safe_path = sanitize_path(entry.path)
    if safe_path is not None:
        obj["path"] = safe_path
    if entry.disabled:
        obj["disabled"] = True
    return _json_line(obj)


def _add_measures(obj: dict[str, Any], run: Run, max_message_chars: int) -> None:
    if run.duration_ms is not None:
        obj["duration_ms"] = run.duration_ms
    message = sanitize_message(run.message)
    if message is not None:
        obj["message"] = message[:max_message_chars]


def format_result_line(case_id: str, result: JoinedResult) -> str:
    """The result line of one test case from the result of its test. A line lists the parts, the failed ones first, as long as
    it stays within ``MAX_LINE_BYTES``, and ``part_count`` tells how many there were."""
    joined = result.joined
    obj: dict[str, Any] = {
        "format_version": FORMAT_VERSION,
        "kind": "result",
        "case_id": case_id,
        "outcome": joined.outcome,
    }
    if joined.flaky:
        obj["flaky"] = True
    if joined.attempts != 1:
        obj["attempts"] = joined.attempts
    _add_measures(obj, joined, MAX_MESSAGE_CHARS)
    if len(result.parts) > 1:
        obj["part_count"] = len(result.parts)
        obj["parts"] = []
        size = len(_json_line(obj).encode("utf-8"))
        for part in result.parts:
            line: dict[str, Any] = {"name": part.part, "outcome": part.outcome}
            if part.flaky:
                line["flaky"] = True
            _add_measures(line, part, MAX_PART_MESSAGE_CHARS)
            size += len(_json_line(line).encode("utf-8")) + 1
            if size > MAX_LINE_BYTES:
                break
            obj["parts"].append(line)
    return _json_line(obj)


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


# White space and control characters, as every program of the product knows them at the edge of a path.
_PATH_EDGE = r"\x00-\x20\x7f-\xa0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000\ufeff"
_PATH_EDGE_RE = re.compile(rf"\A[{_PATH_EDGE}]|[{_PATH_EDGE}]\Z")


def validate_user_path(raw_path: str, label: str) -> Path:
    """The absolute path of ``raw_path``, a path a person gave: refused (``OSError``) when it is blank, starts or ends with
    white space or a control character (which one program would cut and another keep, so that they would open two files), holds
    a NUL or a character that changes the direction of text, is a UNC or device path, is relative to the current directory of a
    drive, or names a Windows device or an alternate data stream (a colon outside the drive) in any segment. The text is checked
    as given, before anything resolves it. Refused on every system, so a path names the same thing everywhere. Links are
    looked at by the caller."""
    if not isinstance(raw_path, str) or not raw_path.strip():
        raise OSError(f"{label} must not be blank")
    raw = raw_path
    if "\0" in raw:
        raise OSError(f"{label} must not contain NUL character")
    if _PATH_EDGE_RE.search(raw):
        raise OSError(f"{label} must not start or end with white space or a control character")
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


def _plain_folder(raw_path: str | os.PathLike[str], label: str) -> Path:
    """The absolute path of a folder that the sources are read below, never reached through a link."""
    folder = validate_user_path(os.fspath(raw_path), label)
    reject_links_along_ancestors(folder)
    return folder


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


def read_plain_file(file: Path, max_bytes: int | None = None) -> bytes:
    """The bytes of the plain file at the absolute path ``file``, at most ``max_bytes`` when that is given: every folder
    above it must be a plain folder, it is looked at without following a link, then opened (with O_NOFOLLOW where the system has it), and the
    opened file must be the one looked at (same device and inode). O_NOFOLLOW says nothing of the folders above the file and
    does not exist on every system, so the folders and the file are looked at again while the file is open, before any of
    its bytes is given: a file or a folder swapped for a link or another one since an earlier check is refused
    (``OSError``). A missing file raises ``FileNotFoundError``."""
    reject_links_along_ancestors(file.parent)
    before = os.lstat(file)
    if is_link_or_reparse(before) or not stat.S_ISREG(before.st_mode):
        raise OSError("not a regular file")
    if max_bytes is not None and before.st_size > max_bytes:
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
        data = handle.read() if max_bytes is None else handle.read(max_bytes + 1)
    if max_bytes is not None and len(data) > max_bytes:
        raise OSError(f"larger than {max_bytes} bytes")
    return data


def _remove_created(file: Path, created: os.stat_result) -> None:
    """Removes the file that this program created at ``file``, and no other one: a folder above may lead somewhere else by now,
    where a file of the same name belongs to somebody else. Raises ``OSError`` when it is not there.

    Where the system removes a name within an open folder (``dir_fd``), the folder is opened once, and the file is looked at and
    removed in that very folder, so a folder swapped in between leads nowhere else; the file is removed only when it is the one
    created, wherever its folder is now. Elsewhere (Windows) the look and the removal follow each other at once."""
    if os.unlink in os.supports_dir_fd and os.stat in os.supports_dir_fd:
        folder = os.open(file.parent, os.O_RDONLY | getattr(os, "O_DIRECTORY", 0))
        try:
            try:
                now = os.stat(file.name, dir_fd=folder, follow_symlinks=False)
            except FileNotFoundError:
                now = None
            if now is None or not os.path.samestat(created, now):
                raise OSError("it is no longer at this path")
            os.unlink(file.name, dir_fd=folder)
        finally:
            os.close(folder)
        return
    now = lstat_or_none(file)
    if now is None or not os.path.samestat(created, now):
        raise OSError("it is no longer at this path")
    file.unlink(missing_ok=True)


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
    created = os.fstat(fd)
    try:
        with _opened(fd, "w", encoding="utf-8", newline="\n") as handle:
            handle.write(payload)
        # looked at again: a folder above may have been swapped for a link while the file was written
        reject_links_along_ancestors(parent)
        _reject_link_or_dir_target(target)
        os.replace(tmp_path, target)
    except BaseException as primary:
        try:
            _remove_created(tmp_path, created)
        except OSError as cleanup_err:
            _note(primary, f"failed to remove temporary file {tmp_path}: {cleanup_err}")
        raise
    return target


def _failure_text(report: Any) -> str | None:
    """What a report says of a failure, without the line about the worker that ``longreprtext`` has first when xdist sent it."""
    longrepr = getattr(report, "longrepr", None)
    return getattr(report, "longreprtext", None) if longrepr is None else str(longrepr)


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
    return sanitize_message(_failure_text(report))


def _extract_failure_message(report: Any) -> str | None:
    text = _failure_text(report)
    # Prefer the pytest 'E   ...' assertion/exception summary line when present
    for line in (text or "").splitlines():
        stripped = line.strip()
        if stripped.startswith("E   "):
            candidate = sanitize_message(stripped[4:])
            if candidate is not None:
                return candidate
    return sanitize_message(text)


def _worker_of(report: Any) -> str | None:
    """The id of the worker that a report comes from. xdist puts its node on the reports that it passes on; one that another
    plugin makes in the controller has none, and is of no worker."""
    return getattr(getattr(getattr(report, "node", None), "gateway", None), "id", None)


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


def _declaring_class(cls: type | None, function_name: str) -> type | None:
    """The class whose body holds the function that ``cls`` runs under this name."""
    if cls is None:
        return None
    return next((base for base in cls.__mro__ if function_name in vars(base)), cls)


def _declaring_module(item: Any, function_name: str, owner: type | None) -> str:
    """The name of the module that declares the test: the one of its class, or the one that a function is imported from under
    its own name."""
    if owner is not None:
        return owner.__module__
    imported_from = getattr(item.function, "__module__", None)
    if imported_from is not None and getattr(sys.modules.get(imported_from), function_name, None) is item.function:
        return imported_from
    return item.module.__name__


def _module_kind(item: Any, path: str) -> tuple[str | None, list[Problem]]:
    """The kind that ``pytestmark`` of the module declares, and every other place where a mark tries to."""
    kinds: list[str] = []
    problems: list[Problem] = []
    for node, mark in item.iter_markers_with_node(_KIND_MARK):
        if getattr(node, "obj", None) is not item.module:
            problems.append(Problem(f"{path}: {node.name} has the kind as a mark of pytest: write @veridger_kind(...) above the "
                                    "class, or pytestmark = veridger_kind(...) in the module", True))
            continue
        try:
            (kind,) = mark.args
            kinds.append(veridger_sdk.check_kind(kind))
        except (TypeError, ValueError) as refused:
            problems.append(Problem(f"{path}: the kind in pytestmark cannot be read: {refused}", True))
    if len(kinds) > 1:
        problems.append(Problem(f"{path}: pytestmark declares the kind {len(kinds)} times ({', '.join(kinds)}), and the tests of a "
                                "module have one", True))
    return (kinds[0] if kinds else None), problems


class _AttemptState:
    """What the reports of one attempt of the run ``key`` have said so far."""

    def __init__(self, key: tuple[str, str | None]):
        self.key = key
        self.outcome: Outcome | None = None
        self.message: str | None = None
        self.duration_sec = 0.0
        # reported as "rerun": it failed and the test runs again
        self.rerun = False

    def fail(self, when: _Phase | str, message: str | None) -> None:
        """A failure of the call is a FAIL, whose first message (the one of a failed subtest) is kept; one around it an ERROR,
        the worst outcome, whatever the call did; an ERROR of the setup keeps its message."""
        if when == _Phase.CALL:
            if self.outcome != Outcome.FAIL:
                self.outcome = Outcome.FAIL
                self.message = message
        elif self.outcome != Outcome.ERROR:
            self.outcome = Outcome.ERROR
            self.message = message


class _Folded:
    """The attempts of one run, a part of the test ``name``."""

    def __init__(self, name: str, part: str):
        self.name = name
        self.part = part
        self.fold = ResultFold()


class VeridgerPytestPlugin:
    """Collects pytest tests and execution outcomes into Veridger v3 NDJSON files."""

    def __init__(
        self,
        *,
        manifest_out: str | None,
        results_out: str | None,
        project_root: str | os.PathLike[str],
        nodeid_root: str | os.PathLike[str] | None = None,
        framework: str | None = None,
        suite: str | None = None,
        variant: str | None = None,
        tool_name: str = DEFAULT_TOOL_NAME,
        tool_version: str = DEFAULT_TOOL_VERSION,
        is_xdist_worker: bool = False,
        runs_on_each_worker: bool = False,
    ):
        self.manifest_out = manifest_out if manifest_out and manifest_out.strip() else None
        self.results_out = results_out if results_out and results_out.strip() else None
        # a path that cannot be written is said before the tests run, not after them
        for output in (self.manifest_out, self.results_out):
            if output is not None:
                validate_output_path(output)
        self.project_root = _plain_folder(project_root, "project root")
        # one spelling of the same folder (letter case, short names of Windows) for the paths that are made relative to it
        self._resolved_root = self.project_root.resolve()
        # the folder that the nodeids of pytest are relative to, which may be another one
        self._nodeid_root = self.project_root if nodeid_root is None else _plain_folder(nodeid_root, "root folder of pytest")
        # A framework given by option or environment names every test; otherwise a test of a unittest.TestCase is
        # unittest and any other is pytest, as the static discovery (veridger_discover) names them.
        self.framework = sanitize_framework(framework)
        self.suite = setting_name(suite, "suite") or self.framework or DEFAULT_FRAMEWORK
        self.variant = setting_name(variant, "variant")
        self.tool_name = tool_name
        self.tool_version = tool_version
        self.is_xdist_worker = bool(is_xdist_worker)
        # with "--dist each" every worker of xdist runs every test, and the runs of two workers are no retries of each other
        self.runs_on_each_worker = runs_on_each_worker
        self._declared = DeclaredTests()
        # what each nodeid is a run of; None for an item that is no Python test function, such as a doctest
        self._items: dict[str, tuple[str, str] | None] = {}
        # a run is known by its nodeid, and by its worker too when each worker has one
        self._folds: dict[tuple[str, str | None], _Folded] = {}
        self._outside: list[tuple[str, Run]] = []
        self._uncollected: set[str] = set()
        self._folders: dict[str, Any] = {}
        self._in_progress: dict[tuple[str, str | None], _AttemptState] = {}
        self._relative_paths: dict[str, str | None] = {}
        self._sources: dict[str, list[SourceTest]] = {}

    @property
    def enabled(self) -> bool:
        return self.manifest_out is not None or self.results_out is not None

    @property
    def tests(self) -> list[DeclaredTest]:
        return self._declared.tests

    def _relative(self, file: str | Path | None) -> str | None:
        key = str(file)
        if key not in self._relative_paths:
            self._relative_paths[key] = relative_path(file, self._resolved_root, root_resolved=True)
        return self._relative_paths[key]

    def pytest_collection_modifyitems(self, items: Sequence[Any]) -> None:
        if not self.enabled:
            return
        for item in items:
            self._register_item(item)

    def _register_item(self, item: Any) -> None:
        # a doctest or an item of another plugin can hold neither a number nor a kind, and the static discovery lists none
        declared = self._declaration_of(item) if getattr(item, "function", None) is not None else None
        if self.is_xdist_worker:
            # attached at collection: a test skipped by a marker never reaches a setup hook of this plugin, and its
            # report must still carry the test to the controller
            item.user_properties[:] = [pair for pair in item.user_properties if pair[0] != _WORKER_PROPERTY]
            item.user_properties.append((_WORKER_PROPERTY, "" if declared is None else declared.to_json()))
        self._add_run(item.nodeid, declared)

    def _add_run(self, nodeid: str, declared: Declaration | None) -> None:
        self._items[nodeid] = None if declared is None else (self._declared.add(declared).name, declared.part)

    def _declaration_of(self, item: Any) -> Declaration:
        """What the source says of a collected test function; it is known by the module and the class that declare it."""
        function_name = getattr(item, "originalname", None) or item.name
        path = self._relative(item.path)
        shown_path = path or item.nodeid
        owner = _declaring_class(item.cls, function_name)
        declared_in = _declaring_module(item, function_name, owner)
        chain = item.listchain()
        module_at = next(k for k, node in enumerate(chain) if getattr(node, "obj", None) is item.module)
        below_module = chain[module_at + 1:]
        if declared_in == item.module.__name__:
            module_text = module_name(path)
            part = ".".join(node.name for node in below_module)
        else:
            path = self._path_of_module(declared_in)
            module_text = declared_in if path is None else module_name(path)
            part = item.nodeid
        module_kind, problems = _module_kind(item, shown_path)
        classes = [node.obj for node in below_module if isinstance(node.obj, type)]
        kind, kind_problems = resolve_kind(
            shown_path, module_kind, [(cls.__qualname__, veridger_sdk.kind_of(cls)) for cls in classes])
        return Declaration(
            name=".".join(p for p in (module_text, owner.__qualname__ if owner is not None else None, function_name) if p),
            case_ids=veridger_sdk.case_ids_of(item.obj),
            kind=kind,
            framework=self.framework or ("unittest" if _is_unittest_item(item) else DEFAULT_FRAMEWORK),
            path=path,
            disabled=_is_item_disabled_in_source(item),
            part=part,
            problems=(*problems, *kind_problems),
        )

    def _path_of_module(self, name: str) -> str | None:
        """The path of an imported module below the project root, or None for one from elsewhere."""
        file = getattr(sys.modules.get(name), "__file__", None)
        return self._relative(file) if file is not None and self._is_in_project(Path(file)) else None

    def _is_in_project(self, file: Path) -> bool:
        return file.resolve().is_relative_to(self._resolved_root)

    def _source_tests(self, file_part: str) -> list[SourceTest]:
        """The tests that the source of a file shows, by the static discovery: for a file whose items pytest does not give. This
        is the only place where the name in a report opens a file. It has to be the name of a file below the folder of the
        nodeids, without a step back out of it, and the file has to be in the project; any other is refused (``ValueError``), as
        is one reached through a link."""
        # imported here: the discovery is built on this module, and most runs never need it
        import veridger_discover

        if not file_part.endswith(".py"):
            return []
        if file_part not in self._sources:
            try:
                file = validate_user_path(str(self._nodeid_root / file_part), "test file path")
            except OSError as refused:
                raise ValueError(str(refused)) from refused
            if ".." in file_part.split("/") or not file.is_relative_to(self._nodeid_root):
                raise ValueError(f"the test file is outside the root folder of pytest: {file_part}")
            if not self._is_in_project(file):
                raise ValueError(f"the test file is outside the project root: {file_part}")
            self._sources[file_part] = veridger_discover.read_tests(file, self._relative(file) or file_part, self.framework)
        return self._sources[file_part]

    def pytest_collectstart(self, collector: Any) -> None:
        import pytest

        if self.enabled and isinstance(collector, pytest.Directory):
            self._folders[collector.nodeid] = collector

    def pytest_collectreport(self, report: Any) -> None:
        """A folder, a module or a class that cannot be collected runs no test at all: each test in it is an ERROR, never a
        missing result, and a SKIP when it skips itself."""
        failed, skipped = report.failed, report.skipped
        if not self.enabled or not (failed or skipped):
            return
        nodeid = str(report.nodeid)
        files = getattr(report, _FOLDER_ATTRIBUTE, None)
        if files is None and nodeid in self._folders:
            files = _files_below(self._folders[nodeid])
        if self.is_xdist_worker:
            # the controller collects nothing itself, so the report takes the files of the folder to it
            setattr(report, _FOLDER_ATTRIBUTE, files)
            return
        # every worker of xdist says it again
        if nodeid in self._uncollected:
            return
        self._uncollected.add(nodeid)
        found = self._uncollected_tests(nodeid, files, skipped)
        message = _extract_failure_message(report) if failed else _extract_skip_reason(report)
        reached = False
        for test in found:
            entry = self._declared.add(test.declaration)
            if skipped:
                self._outside.append((entry.name, Run(test.declaration.part, Outcome.SKIP, message=message)))
            elif not test.declaration.disabled:
                self._outside.append((entry.name, Run(_OUTSIDE_PART, Outcome.ERROR, attempts=0, message=message)))
                reached = reached or bool(entry.case_ids)
        if failed and not reached:
            warn("a failure outside the tests reaches no test with a number, so no result holds it: "
                 + ": ".join(part for part in (nodeid, message) if part))

    def _uncollected_tests(self, nodeid: str, files: list[str] | str | None, skipped: bool) -> list[SourceTest]:
        """The tests below a nodeid that was not collected, in ``files`` when it is a folder, with a problem for each place whose
        tests are not known."""
        if isinstance(files, str):
            self._add_unknown(f"the tests of a folder that was not collected are not known: {nodeid}: {files}", skipped)
            return []
        file_part, names = split_nodeid(nodeid)
        found: list[SourceTest] = []
        for file in [file_part] if files is None else files:
            try:
                found.extend(_tests_below(names, self._source_tests(file), uncollected=True))
            except ValueError as unreadable:
                self._add_unknown(f"the tests of a file that was not collected are not known: {unreadable}", skipped)
        return found

    def _add_unknown(self, text: str, skipped: bool) -> None:
        """Tests that are lost keep the files from being written. Of skipped ones the results alone lose no more than a SKIP, as
        when this Python cannot parse a file that is skipped for that reason: they are written, and the loss is said."""
        self._declared.add_problem(Problem(text, manifest_only=skipped))
        if skipped and self.manifest_out is None:
            warn(f"{text}; no result is recorded for them")

    def _known_run(self, report: Any, nodeid: str) -> tuple[str, str] | None:
        """The test and the part that a report on ``nodeid`` is about, or None when it is about none that is listed."""
        carried = next((value for key, value in getattr(report, "user_properties", None) or () if key == _WORKER_PROPERTY), None)
        if carried is not None and nodeid not in self._items:
            self._add_run(nodeid, Declaration.from_json(carried) if carried else None)
        if nodeid not in self._items:
            # a worker of xdist that crashed gives no more than the nodeid
            file_part, names = split_nodeid(nodeid)
            try:
                source = [test for test in _tests_below(names, self._source_tests(file_part)) if is_run_of(names, test.place)]
            except ValueError as unreadable:
                warn(str(unreadable))
                source = []
            if len(source) == 1:
                self._add_run(nodeid, source[0].declaration)
            else:
                self._items[nodeid] = None
                warn(f"no test is known for {nodeid}, so no result is recorded for it")
        return self._items[nodeid]

    def pytest_runtest_logreport(self, report: Any) -> None:
        if not self.enabled or self.is_xdist_worker:
            return
        nodeid = without_group(report.nodeid)
        if self._known_run(report, nodeid) is None:
            return
        key = (nodeid, _worker_of(report) if self.runs_on_each_worker else None)
        when = getattr(report, "when", _Phase.CALL)
        outcome = getattr(report, "outcome", "")
        duration = float(getattr(report, "duration", 0.0) or 0.0)

        state = self._in_progress.get(key)
        if state is not None and state.rerun and when != _Phase.TEARDOWN:
            # The report "rerun" does not end an attempt: its teardown may still follow, which is no attempt of its own.
            # Only the next setup or call starts another one.
            self._finish_attempt(state)
            state = None
        if state is None:
            state = self._in_progress[key] = _AttemptState(key)
        if hasattr(report, "context"):
            # a subtest: the report of the call that holds it follows, with the time of both
            if outcome == _Reported.FAILED:
                state.fail(when, _extract_failure_message(report))
            return
        if duration > 0.0:
            state.duration_sec += duration

        if outcome in (_Reported.FAILED, _Reported.RERUN):
            state.fail(when, _extract_failure_message(report))
            state.rerun = state.rerun or outcome == _Reported.RERUN
        elif outcome == _Reported.SKIPPED and when != _Phase.TEARDOWN and state.outcome is None:
            state.outcome = Outcome.SKIP
            state.message = _extract_skip_reason(report)
        elif outcome == _Reported.PASSED and when == _Phase.CALL and state.outcome is None:
            state.outcome = Outcome.PASS
        if when == _Phase.TEARDOWN and not state.rerun:
            self._finish_attempt(state)

    def _finish_attempt(self, state: _AttemptState) -> None:
        self._in_progress.pop(state.key, None)
        if state.outcome is None:
            state.outcome = Outcome.ERROR
            state.message = "pytest did not report the call of the test"
        run = self._items.get(state.key[0])
        if run is None:
            return
        # Folded by the key, so only retries of the SAME run make a flaky PASS; the runs of one test are its parts.
        folded = self._folds.get(state.key)
        if folded is None:
            folded = self._folds[state.key] = _Folded(*run)
        folded.fold.add_attempt(state.outcome, int(round(state.duration_sec * 1000.0)), state.message)

    @property
    def results(self) -> list[tuple[str, JoinedResult]]:
        """The result of every test case that ran, in the order of the tests. A test that the source disables is in the manifest
        alone: the server takes no result for it."""
        runs: dict[str, list[Run]] = {}
        for folded in self._folds.values():
            runs.setdefault(folded.name, []).append(folded.fold.to_run(folded.part))
        for name, run in self._outside:
            runs.setdefault(name, []).append(run)
        return [(case_id, result_of_runs(runs[test.name]))
                for test in self.tests if test.name in runs and not test.disabled for case_id in test.case_ids]

    def write(self, *, with_results: bool) -> None:
        """Writes the files that are set. Raises, and writes neither, when what the tests declare has a problem."""
        self._declared.require_no_problems(with_manifest=self.manifest_out is not None)
        header = format_header_line(self.tool_name, self.tool_version, suite=self.suite, variant=self.variant)
        tests = self.tests
        if self.manifest_out is not None:
            write_ndjson_atomically(self.manifest_out, [header, *(format_test_line(test) for test in tests)])
        if self.results_out is not None and with_results:
            write_ndjson_atomically(self.results_out,
                                    [header, *(format_result_line(case_id, result) for case_id, result in self.results)])
            unnumbered = sum(1 for test in tests if not test.case_ids)
            if unnumbered:
                warn(f"{unnumbered} of {len(tests)} tests have no test case number, so no result is recorded for them")

    def pytest_sessionfinish(self, session: Any) -> None:
        if not self.enabled or self.is_xdist_worker:
            return
        for state in list(self._in_progress.values()):
            self._finish_attempt(state)
        try:
            self.write(with_results=not session.config.option.collectonly)
        except (OSError, ValueError) as refused:
            # the results of the tests stay as they are, but a missing file never passes unseen
            import pytest

            warn(str(refused))
            session.exitstatus = session.exitstatus or pytest.ExitCode.USAGE_ERROR


def pytest_addoption(parser: Any) -> None:
    group = parser.getgroup("veridger", "Veridger file-only test manifest and result output")
    group.addoption(
        "--veridger-manifest",
        action="store",
        default=None,
        dest="veridger_manifest",
        help="Write the collected tests as Veridger test manifest v3 NDJSON to this file.",
    )
    group.addoption(
        "--veridger-results",
        action="store",
        default=None,
        dest="veridger_results",
        help="Write the results of the test cases as Veridger test manifest v3 NDJSON to this file.",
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
        help="Framework name recorded in the test lines (defaults to 'unittest' for a unittest.TestCase, else 'pytest').",
    )
    group.addoption(
        "--veridger-suite",
        action="store",
        default=None,
        dest="veridger_suite",
        help="Name of the suite that the tests belong to (defaults to the framework given, else 'pytest').",
    )
    group.addoption(
        "--veridger-variant",
        action="store",
        default=None,
        dest="veridger_variant",
        help="Name of the environment of this run, such as 'ubuntu', when a suite runs in several.",
    )


def pytest_configure(config: Any) -> None:
    # known also in a run that writes nothing, where --strict-markers would refuse the pytestmark of the SDK
    config.addinivalue_line("markers", f"{_KIND_MARK}(kind): the kind of the test cases of a module, set by veridger_kind")

    def setting(name: str, variable: str) -> str | None:
        return config.getoption(name) or os.environ.get(variable) or None

    manifest_out = setting("veridger_manifest", "VERIDGER_MANIFEST_OUT")
    results_out = setting("veridger_results", "VERIDGER_RESULTS_OUT")
    if not (manifest_out and manifest_out.strip()) and not (results_out and results_out.strip()):
        return
    root = str(getattr(config, "rootpath", os.getcwd()))
    try:
        plugin = VeridgerPytestPlugin(
            manifest_out=manifest_out,
            results_out=results_out,
            project_root=setting("veridger_project_root", "VERIDGER_PROJECT_ROOT") or root,
            nodeid_root=root,
            framework=setting("veridger_framework", "VERIDGER_FRAMEWORK"),
            suite=setting("veridger_suite", "VERIDGER_SUITE"),
            variant=setting("veridger_variant", "VERIDGER_VARIANT"),
            is_xdist_worker=hasattr(config, "workerinput") or bool(os.environ.get("PYTEST_XDIST_WORKER")),
            # an option of xdist, unknown without it
            runs_on_each_worker=config.getoption("dist", None) == "each",
        )
    except (OSError, ValueError) as refused:
        import pytest

        raise pytest.UsageError(f"veridger: {refused}") from refused
    config.pluginmanager.register(plugin, name="veridger_pytest_runtime")
