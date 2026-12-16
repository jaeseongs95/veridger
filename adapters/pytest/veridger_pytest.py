# SPDX-License-Identifier: AGPL-3.0-or-later
"""File-only pytest plugin that writes Veridger test manifest v1 (NDJSON) and result files.

Zero network calls. Dormant unless --veridger-manifest / VERIDGER_MANIFEST_OUT or
--veridger-results / VERIDGER_RESULTS_OUT is configured. Compatible with --collect-only
for manifest discovery without executing tests, and with pytest-rerunfailures (outcome='rerun')
for flaky retry reporting.
"""

from __future__ import annotations

import json
import os
import re
import stat
import tempfile
import unicodedata
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Iterable, Sequence

FORMAT_VERSION = 1
DEFAULT_TOOL_NAME = "veridger-pytest-plugin"
DEFAULT_TOOL_VERSION = "16.1.0"
DEFAULT_FRAMEWORK = "pytest"

MAX_KEY_BYTES = 512
MAX_TOOL_CHARS = 100
MAX_FRAMEWORK_CHARS = 32
MAX_NAME_CHARS = 500
MAX_PATH_CHARS = 1000
MAX_TAG_COUNT = 100
MAX_TAGS_JOINED_CHARS = 1000
MAX_MESSAGE_CHARS = 2000
MAX_ATTEMPTS = 100
MAX_CASES = 100_000

_LEDGER_ID_RE = re.compile(
    r"(?<![A-Za-z0-9_])[A-Z][A-Z0-9_]{0,31}-(?:I|D|S|T|ADR|VER|TC|TP|TR)-[0-9]{1,18}(?![0-9])"
)
_ANSI_ESCAPE_RE = re.compile(r"\x1b\[[0-?]{0,32}[ -/]{0,8}[@-~]")
_FRAMEWORK_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,31}$")

_CONTROLLING_CATEGORIES = frozenset({"Cc", "Cf", "Cs", "Co", "Cn", "Zl", "Zp"})

_RESERVED_WINDOWS_NAMES = frozenset(
    {
        "CON",
        "PRN",
        "AUX",
        "NUL",
        *(f"COM{i}" for i in range(1, 10)),
        *(f"LPT{i}" for i in range(1, 10)),
    }
)

_BUILTIN_MARKERS = frozenset(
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


def _is_controlling(ch: str) -> bool:
    return unicodedata.category(ch) in _CONTROLLING_CATEGORIES


def check_identifier_text(raw: str, field_name: str) -> str:
    if not isinstance(raw, str):
        raise ValueError(f"{field_name} is required")
    normalized = unicodedata.normalize("NFC", raw.strip())
    if not normalized:
        raise ValueError(f"{field_name} must not be blank")
    for ch in normalized:
        if _is_controlling(ch):
            raise ValueError(f"{field_name} contains forbidden control or format code point U+{ord(ch):04X}")
    if _LEDGER_ID_RE.search(normalized):
        raise ValueError(f"{field_name} must not contain a ledger ID")
    return normalized


def normalize_key(raw: str) -> str:
    checked = check_identifier_text(raw, "key")
    if len(checked.encode("utf-8")) > MAX_KEY_BYTES:
        raise ValueError(f"test case key exceeds {MAX_KEY_BYTES} UTF-8 bytes")
    return checked


def contains_ledger_id(text: str | None) -> bool:
    return isinstance(text, str) and bool(_LEDGER_ID_RE.search(text))


def mask_ledger_ids(text: str | None) -> str | None:
    if text is None:
        return None
    return _LEDGER_ID_RE.sub("[id]", text)


def _strip_controlling(text: str) -> str:
    return "".join(ch for ch in text if not _is_controlling(ch)).strip()


def sanitize_framework(raw: str | None) -> str | None:
    if raw is None:
        return None
    stripped = raw.strip()
    if not stripped:
        return None
    masked = mask_ledger_ids(stripped) or ""
    if not _FRAMEWORK_RE.match(masked):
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


def sanitize_path(file_path: str | Path | None, project_root: Path | None = None) -> str | None:
    if file_path is None:
        return None
    candidate = str(file_path).strip()
    if not candidate:
        return None
    if project_root is not None:
        p = Path(candidate)
        if p.is_absolute():
            try:
                candidate = str(p.resolve().relative_to(project_root.resolve()))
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


def normalize_tags(raw_tags: Iterable[str] | None) -> list[str]:
    if raw_tags is None:
        return []
    unique: set[str] = set()
    for item in raw_tags:
        if item is None:
            continue
        text = str(item)
        if not text.strip():
            continue
        checked = check_identifier_text(text, "tags")
        if "," in checked:
            raise ValueError("tag must not contain a comma")
        unique.add(checked)
    sorted_tags = sorted(unique)
    if len(sorted_tags) > MAX_TAG_COUNT:
        raise ValueError(f"more than {MAX_TAG_COUNT} tags on one case")
    if len(",".join(sorted_tags)) > MAX_TAGS_JOINED_CHARS:
        raise ValueError(f"joined tags exceed {MAX_TAGS_JOINED_CHARS} characters")
    return sorted_tags


def nodeid_to_key(nodeid: str) -> str:
    """Converts a pytest nodeid into a stable Veridger test key matching pytest --junitxml."""
    if not isinstance(nodeid, str) or not nodeid.strip():
        raise ValueError("nodeid must not be blank")
    parts = nodeid.strip().split("::")
    file_part = parts[0].replace("\\", "/")
    while file_part.startswith("./"):
        file_part = file_part[2:]
    if file_part.endswith(".py") and len(parts) > 1:
        module_part = file_part[:-3].replace("/", ".")
        key_parts = [module_part, *parts[1:]] if module_part else parts[1:]
        return normalize_key(".".join(key_parts))
    return normalize_key("::".join([file_part, *parts[1:]]))


@dataclass
class CaseEntry:
    key: str
    framework: str | None
    name: str | None
    path: str | None
    tags: list[str] = field(default_factory=list)
    disabled: bool = False


@dataclass
class ResultEntry:
    key: str
    outcome: str
    flaky: bool = False
    attempts: int = 1
    duration_ms: int | None = None
    message: str | None = None


class ResultFold:
    """Folds multiple attempts of one test case key matching Veridger XmlCaseMerger rules."""

    def __init__(self, key: str) -> None:
        self.key = normalize_key(key)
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
        *,
        attempt_count: int = 1,
        was_flaky: bool = False,
    ) -> None:
        if outcome not in _OUTCOME_RANK:
            raise ValueError(f"invalid outcome: {outcome}")
        count = max(1, min(int(attempt_count), MAX_ATTEMPTS))
        self.attempts = min(MAX_ATTEMPTS, self.attempts + count)
        msg = sanitize_message(message)
        if was_flaky:
            self.failed = True
            if self.fail_message is None and msg is not None:
                self.fail_message = msg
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
                key=self.key,
                outcome="PASS",
                flaky=flaky,
                attempts=final_tries,
                duration_ms=self.duration_ms,
                message=self.fail_message if flaky else None,
            )
        return ResultEntry(
            key=self.key,
            outcome=self.worst or "SKIP",
            flaky=False,
            attempts=tries,
            duration_ms=self.duration_ms,
            message=self.worst_message,
        )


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
    obj: dict[str, Any] = {
        "format_version": FORMAT_VERSION,
        "kind": "case",
        "key": normalize_key(entry.key),
    }
    fw = sanitize_framework(entry.framework)
    if fw is not None:
        obj["framework"] = fw
    name = sanitize_free_text(entry.name, MAX_NAME_CHARS)
    if name is not None:
        obj["name"] = name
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
    key = normalize_key(entry.key)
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
        "key": key,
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


def _is_drive_relative_path(raw: str) -> bool:
    if len(raw) < 2:
        return False
    if not (("A" <= raw[0] <= "Z") or ("a" <= raw[0] <= "z")) or raw[1] != ":":
        return False
    return len(raw) == 2 or raw[2] not in ("\\", "/")


def _is_reserved_windows_name(segment: str) -> bool:
    trimmed = segment.rstrip(". ")
    base = trimmed.split(".", 1)[0].rstrip(". ")
    return base.upper() in _RESERVED_WINDOWS_NAMES


def _lstat_or_none(target: Path) -> os.stat_result | None:
    try:
        return os.lstat(target)
    except FileNotFoundError:
        return None


def _is_link_or_reparse(st: os.stat_result) -> bool:
    if stat.S_ISLNK(st.st_mode):
        return True
    attrs = getattr(st, "st_file_attributes", 0)
    return bool(attrs & _FILE_ATTRIBUTE_REPARSE_POINT)


def validate_output_path(raw_path: str) -> Path:
    if not isinstance(raw_path, str) or not raw_path.strip():
        raise OSError("output path must not be blank")
    raw = raw_path.strip()
    if "\0" in raw:
        raise OSError("output path must not contain NUL character")
    if _is_unc_or_device_path(raw):
        raise OSError("UNC and device output paths are not permitted")
    if _is_drive_relative_path(raw):
        raise OSError("drive-relative output paths are not permitted")
    resolved = Path(os.path.abspath(raw))
    if resolved.anchor.startswith("\\\\") or resolved.anchor.startswith("//"):
        raise OSError("UNC root output paths are not permitted")
    for part in resolved.parts[1:]:
        if _is_reserved_windows_name(part):
            raise OSError(f"reserved device name in output path: {part}")
    if resolved.parent == resolved:
        raise OSError("output path must have a parent directory")
    return resolved


def _reject_links_along_ancestors(directory: Path) -> None:
    parts = directory.parts
    if not parts:
        return
    current = Path(parts[0])
    for part in parts[1:]:
        current = current / part
        st = _lstat_or_none(current)
        if st is None:
            continue
        if _is_link_or_reparse(st):
            raise OSError(f"refusing to traverse symlink or reparse point: {current}")
        if not stat.S_ISDIR(st.st_mode):
            raise OSError(f"ancestor is not a directory: {current}")


def _reject_link_or_dir_target(target: Path) -> None:
    st = _lstat_or_none(target)
    if st is None:
        return
    if _is_link_or_reparse(st):
        raise OSError(f"refusing to write through symlink or reparse point: {target}")
    if stat.S_ISDIR(st.st_mode):
        raise OSError(f"output target is a directory: {target}")


def write_ndjson_atomically(raw_path: str, lines: Sequence[str]) -> Path:
    target = validate_output_path(raw_path)
    parent = target.parent
    _reject_links_along_ancestors(parent)
    parent.mkdir(parents=True, exist_ok=True)
    _reject_links_along_ancestors(parent)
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
            except OSError:
                if primary_error is None:
                    raise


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


def _is_item_disabled_in_source(item: Any) -> bool:
    if item.get_closest_marker("skip") is not None:
        return True
    for marker in item.iter_markers("skipif"):
        if marker.args and marker.args[0] is True:
            return True
    return False


def _get_sdk_meta(target: Any) -> dict[str, Any] | None:
    meta = getattr(target, "__veridger_case__", None)
    return meta if isinstance(meta, dict) else None


def _item_param_suffix(nodeid: str) -> str:
    leaf = nodeid.split("::")[-1]
    bracket = leaf.find("[")
    if bracket >= 0 and leaf.endswith("]"):
        return leaf[bracket:]
    return ""


def _resolve_item_key(item: Any) -> str:
    obj = getattr(item, "obj", None)
    meta = _get_sdk_meta(obj)
    if meta and isinstance(meta.get("key"), str) and meta["key"].strip():
        base = normalize_key(meta["key"])
        suffix = _item_param_suffix(item.nodeid)
        return normalize_key(base + suffix) if suffix else base
    return nodeid_to_key(item.nodeid)


def _resolve_item_name(item: Any, fallback_key: str) -> str:
    obj = getattr(item, "obj", None)
    meta = _get_sdk_meta(obj)
    if meta and isinstance(meta.get("name"), str) and meta["name"].strip():
        return meta["name"].strip()
    return getattr(item, "name", fallback_key)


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


def _collect_item_tags(item: Any) -> list[str]:
    names: list[str] = []
    for marker in item.iter_markers():
        name = getattr(marker, "name", None)
        if isinstance(name, str) and name not in _BUILTIN_MARKERS:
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
    """Collects pytest test cases and execution outcomes into Veridger NDJSON files."""

    def __init__(
        self,
        *,
        manifest_out: str | None,
        results_out: str | None,
        project_root: Path,
        framework: str = DEFAULT_FRAMEWORK,
        tool_name: str = DEFAULT_TOOL_NAME,
        tool_version: str = DEFAULT_TOOL_VERSION,
    ) -> None:
        self.manifest_out = manifest_out.strip() if manifest_out and manifest_out.strip() else None
        self.results_out = results_out.strip() if results_out and results_out.strip() else None
        self.project_root = project_root.resolve()
        self.framework = sanitize_framework(framework) or DEFAULT_FRAMEWORK
        self.tool_name = tool_name
        self.tool_version = tool_version
        self._cases: dict[str, CaseEntry] = {}
        self._folds: dict[str, ResultFold] = {}
        self._in_progress: dict[str, _AttemptState] = {}
        self._nodeid_keys: dict[str, str] = {}

    @property
    def enabled(self) -> bool:
        return self.manifest_out is not None or self.results_out is not None

    def pytest_collection_modifyitems(self, session: Any, config: Any, items: Sequence[Any]) -> None:
        if not self.enabled:
            return
        for item in items:
            self._register_item(item)

    def _register_item(self, item: Any) -> str:
        key = _resolve_item_key(item)
        self._nodeid_keys[item.nodeid] = key
        disabled = _is_item_disabled_in_source(item)
        existing = self._cases.get(key)
        if existing is None:
            if len(self._cases) >= MAX_CASES:
                raise RuntimeError(f"test case count exceeds limit {MAX_CASES}")
            item_path = getattr(item, "path", None)
            if item_path is None:
                fspath = getattr(item, "fspath", None)
                item_path = str(fspath) if fspath is not None else None
            self._cases[key] = CaseEntry(
                key=key,
                framework=self.framework,
                name=_resolve_item_name(item, key),
                path=sanitize_path(item_path, self.project_root),
                tags=_collect_item_tags(item),
                disabled=disabled,
            )
        elif disabled and not existing.disabled:
            existing.disabled = True
        return key

    def pytest_runtest_logreport(self, report: Any) -> None:
        if not self.enabled:
            return
        key = self._nodeid_keys.get(report.nodeid) or nodeid_to_key(report.nodeid)
        if key not in self._cases:
            if len(self._cases) >= MAX_CASES:
                raise RuntimeError(f"test case count exceeds limit {MAX_CASES}")
            parts = report.nodeid.split("::")
            rel_path = sanitize_path(parts[0], self.project_root) if parts else None
            self._cases[key] = CaseEntry(
                key=key,
                framework=self.framework,
                name=parts[-1] if parts else key,
                path=rel_path,
                tags=[],
                disabled=False,
            )

        when = getattr(report, "when", "call")
        outcome = getattr(report, "outcome", "")
        duration = float(getattr(report, "duration", 0.0) or 0.0)

        if outcome == "rerun":
            rerun_outcome = "ERROR" if when in ("setup", "teardown") else "FAIL"
            state = self._in_progress.pop(key, None)
            total_sec = (state.duration_sec if state else 0.0) + max(0.0, duration)
            duration_ms = int(round(total_sec * 1000.0))
            self._record_attempt(key, rerun_outcome, duration_ms, _extract_failure_message(report))
            return

        state = self._in_progress.setdefault(key, _AttemptState())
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
            self._record_attempt(key, final_outcome, duration_ms, state.message)
            self._in_progress.pop(key, None)

    def _record_attempt(self, key: str, outcome: str, duration_ms: int | None, message: str | None) -> None:
        fold = self._folds.get(key)
        if fold is None:
            if len(self._folds) >= MAX_CASES:
                raise RuntimeError(f"test result count exceeds limit {MAX_CASES}")
            fold = ResultFold(key)
            self._folds[key] = fold
        fold.add_attempt(outcome, duration_ms=duration_ms, message=message)

    def pytest_sessionfinish(self, session: Any, exitstatus: int) -> None:
        if not self.enabled:
            return
        for key, state in list(self._in_progress.items()):
            if state.outcome is not None:
                duration_ms = int(round(state.duration_sec * 1000.0))
                self._record_attempt(key, state.outcome, duration_ms, state.message)
        self._in_progress.clear()

        header = format_header_line(self.tool_name, self.tool_version)
        if self.manifest_out is not None:
            lines = [header, *(format_case_line(entry) for entry in self._cases.values())]
            write_ndjson_atomically(self.manifest_out, lines)

        collect_only = bool(getattr(getattr(session, "config", None), "option", None) and session.config.option.collectonly)
        if self.results_out is not None and not collect_only:
            lines = [header, *(format_result_line(fold.to_result()) for fold in self._folds.values())]
            write_ndjson_atomically(self.results_out, lines)


def pytest_addoption(parser: Any) -> None:
    group = parser.getgroup("veridger", "Veridger file-only test manifest and result output")
    group.addoption(
        "--veridger-manifest",
        action="store",
        default=None,
        dest="veridger_manifest",
        help="Write discovered test cases as Veridger test manifest v1 NDJSON to this file.",
    )
    group.addoption(
        "--veridger-results",
        action="store",
        default=None,
        dest="veridger_results",
        help="Write test execution outcomes as Veridger test manifest v1 NDJSON to this file.",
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
    framework = config.getoption("veridger_framework") or os.environ.get("VERIDGER_FRAMEWORK") or DEFAULT_FRAMEWORK
    plugin = VeridgerPytestPlugin(
        manifest_out=manifest_out,
        results_out=results_out,
        project_root=project_root,
        framework=framework,
    )
    config.pluginmanager.register(plugin, name="veridger_pytest_runtime")
