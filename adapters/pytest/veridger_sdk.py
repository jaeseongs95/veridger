# SPDX-License-Identifier: AGPL-3.0-or-later
"""Lightweight, zero-dependency Python decorator SDK for Veridger v17 QA test cases.

Works with pytest and unittest without requiring network access or pytest installation at import time.
Metadata attached by ``@veridger_case`` is recognized identically by the pytest runtime plugin
(``veridger_pytest``) and the zero-execution static source scanner (``ledger-cli tests-scan``).
"""

from __future__ import annotations

import re
import unicodedata
from typing import Any, Callable, Iterable, TypeVar

_F = TypeVar("_F", bound=Callable[..., Any])

SDK_VERSION = "17.0.2"
VERIDGER_CASE_ATTR = "__veridger_case__"
MAX_KEY_BYTES = 512
MAX_TITLE_CHARS = 300
MAX_PURPOSE_CHARS = 2000
MAX_PRECONDITIONS_CHARS = 2000
MAX_STEPS_CHARS = 4000
MAX_EXPECTED_RESULT_CHARS = 2000
MAX_TAG_COUNT = 100
MAX_TAGS_JOINED_CHARS = 1000

LEDGER_ID_PATTERN = re.compile(
    r"(?<![A-Za-z0-9_])[A-Z][A-Z0-9_]{0,31}-(?:I|D|S|T|ADR|VER|TP|TR|TC(?:-[A-Z][A-Z0-9_]{0,31})?)-[0-9]{1,18}(?![0-9])"
)
_CASE_KIND_RE = re.compile(r"^[A-Z][A-Z0-9_]{0,31}$")
_PRIORITIES = frozenset({"P1", "P2", "P3"})
_CONTROLLING_CATEGORIES = frozenset({"Cc", "Cf", "Cs", "Co", "Cn", "Zl", "Zp"})


def is_controlling(ch: str) -> bool:
    return unicodedata.category(ch) in _CONTROLLING_CATEGORIES


def check_identifier(raw: str, field_name: str) -> str:
    if not isinstance(raw, str):
        raise ValueError(f"{field_name} must be a string")
    normalized = unicodedata.normalize("NFC", raw.strip())
    if not normalized:
        raise ValueError(f"{field_name} must not be blank")
    for ch in normalized:
        if is_controlling(ch):
            raise ValueError(f"{field_name} contains forbidden control or format code point U+{ord(ch):04X}")
    if LEDGER_ID_PATTERN.search(normalized):
        raise ValueError(f"{field_name} must not contain a ledger ID")
    return normalized


def _validate_test_ref(test_ref: str | None) -> str | None:
    if test_ref is None:
        return None
    if isinstance(test_ref, str) and not test_ref.strip():
        return None
    checked = check_identifier(test_ref, "test_ref")
    if len(checked.encode("utf-8")) > MAX_KEY_BYTES:
        raise ValueError(f"test_ref exceeds {MAX_KEY_BYTES} UTF-8 bytes")
    return checked


def _validate_kind(kind: str | None) -> str | None:
    if kind is None:
        return None
    if not isinstance(kind, str):
        raise ValueError("kind must be a string")
    trimmed = kind.strip()
    if not trimmed:
        return None
    if not _CASE_KIND_RE.match(trimmed):
        raise ValueError(f"invalid case_kind: {trimmed}")
    return trimmed


def _validate_priority(priority: str | None) -> str | None:
    if priority is None:
        return None
    if not isinstance(priority, str):
        raise ValueError("priority must be a string")
    trimmed = priority.strip()
    if not trimmed:
        return None
    if trimmed not in _PRIORITIES:
        raise ValueError(f"invalid priority: {trimmed}")
    return trimmed


def _sanitize_qa_single_line(raw: str | None, max_chars: int) -> str | None:
    if raw is None:
        return None
    if not isinstance(raw, str):
        raise ValueError("QA text field must be a string")
    collapsed = unicodedata.normalize(
        "NFC",
        raw.replace("\r\n", " ").replace("\r", " ").replace("\n", " ").replace("\t", " "),
    ).strip()
    if not collapsed:
        return None
    cleaned = "".join(ch for ch in collapsed if not is_controlling(ch)).strip()
    if not cleaned:
        return None
    clipped = cleaned[:max_chars].strip()
    return clipped or None


def _sanitize_qa_multi_line(raw: str | None, max_chars: int) -> str | None:
    if raw is None:
        return None
    if not isinstance(raw, str):
        raise ValueError("QA text field must be a string")
    normalized = unicodedata.normalize("NFC", raw.replace("\r\n", "\n").replace("\r", "\n")).strip()
    if not normalized:
        return None
    cleaned = "".join(ch for ch in normalized if ch in ("\n", "\t") or not is_controlling(ch)).strip()
    if not cleaned:
        return None
    clipped = cleaned[:max_chars].strip()
    return clipped or None


def normalize_tags(tags: Iterable[str | None] | str | None) -> tuple[str, ...]:
    """The distinct tags in sorted order; a single string is one tag, None or blank items are dropped, other values are refused."""
    if tags is None:
        return ()
    if isinstance(tags, str):
        tags = (tags,)
    unique: set[str] = set()
    for item in tags:
        if item is None:
            continue
        if isinstance(item, str) and not item.strip():
            continue
        checked = check_identifier(item, "tags")
        if "," in checked:
            raise ValueError("tag must not contain a comma")
        unique.add(checked)
    ordered = tuple(sorted(unique))
    if len(ordered) > MAX_TAG_COUNT:
        raise ValueError(f"more than {MAX_TAG_COUNT} tags on one case")
    if len(",".join(ordered)) > MAX_TAGS_JOINED_CHARS:
        raise ValueError(f"joined tags exceed {MAX_TAGS_JOINED_CHARS} characters")
    return ordered


def case_meta(
    *,
    kind: str | None = None,
    test_ref: str | None = None,
    title: str | None = None,
    purpose: str | None = None,
    preconditions: str | None = None,
    steps: str | None = None,
    expected_result: str | None = None,
    priority: str | None = None,
    tags: Iterable[str] | None = None,
) -> dict[str, Any]:
    """The validated metadata that ``@veridger_case`` attaches; raises ValueError when a value is refused."""
    return {
        "kind": _validate_kind(kind),
        "test_ref": _validate_test_ref(test_ref),
        "title": _sanitize_qa_single_line(title, MAX_TITLE_CHARS),
        "purpose": _sanitize_qa_multi_line(purpose, MAX_PURPOSE_CHARS),
        "preconditions": _sanitize_qa_multi_line(preconditions, MAX_PRECONDITIONS_CHARS),
        "steps": _sanitize_qa_multi_line(steps, MAX_STEPS_CHARS),
        "expected_result": _sanitize_qa_multi_line(expected_result, MAX_EXPECTED_RESULT_CHARS),
        "priority": _validate_priority(priority),
        "tags": normalize_tags(tags),
    }


def veridger_case(
    *,
    kind: str | None = None,
    test_ref: str | None = None,
    title: str | None = None,
    purpose: str | None = None,
    preconditions: str | None = None,
    steps: str | None = None,
    expected_result: str | None = None,
    priority: str | None = None,
    tags: Iterable[str] | None = None,
) -> Callable[[_F], _F]:
    """Attach Veridger v17 QA test case metadata to a test function or class.

    Example::

        @veridger_case(
            kind="SEC",
            test_ref="auth.login.rejects_expired",
            title="Reject expired tokens (PRJ-S-0001)",
            purpose="Verify expired tokens return 401",
            preconditions="Signed token older than TTL",
            steps="1. Send request with expired token",
            expected_result="HTTP 401 Unauthorized",
            priority="P1",
            tags=["security"],
        )
        def test_expired_token():
            ...
    """
    meta = case_meta(
        kind=kind,
        test_ref=test_ref,
        title=title,
        purpose=purpose,
        preconditions=preconditions,
        steps=steps,
        expected_result=expected_result,
        priority=priority,
        tags=tags,
    )

    def decorator(target: _F) -> _F:
        setattr(target, VERIDGER_CASE_ATTR, meta)
        return target

    return decorator


def get_veridger_case_meta(target: Any) -> dict[str, Any] | None:
    """Return the metadata dict attached by ``@veridger_case``, or ``None`` if absent."""
    meta = getattr(target, VERIDGER_CASE_ATTR, None)
    return meta if isinstance(meta, dict) else None
