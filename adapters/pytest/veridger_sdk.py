# SPDX-License-Identifier: AGPL-3.0-or-later
"""Lightweight, zero-dependency Python decorator SDK for Veridger QA test cases.

Works with pytest and unittest without requiring network access or pytest installation at import time.
Metadata attached by ``@veridger_case`` is recognized identically by the pytest runtime plugin
(``veridger_pytest``) and the zero-execution static source scanner (``ledger-cli tests-scan``).
"""

from __future__ import annotations

import re
import unicodedata
from collections.abc import Callable, Iterable, Mapping
from typing import Any, TypeVar

_F = TypeVar("_F", bound=Callable[..., Any])

SDK_VERSION = "18.0.0"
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
CASE_KIND_RE = re.compile(r"[A-Z][A-Z0-9_]{0,31}")
_PRIORITIES = frozenset({"P1", "P2", "P3"})
_CONTROLLING_CATEGORIES = frozenset({"Cc", "Cf", "Cs", "Co", "Cn", "Zl", "Zp"})
_FILLERS = frozenset({0x3164, 0x115F, 0x1160, 0xFFA0, 0x2800})
_GRAPHEME_JOINER = 0x034F


def is_controlling(ch: str) -> bool:
    return unicodedata.category(ch) in _CONTROLLING_CATEGORIES


def _is_empty(ch: str) -> bool:
    return ch.isspace() or unicodedata.category(ch) == "Zs" or ord(ch) in _FILLERS


def _is_invisible_edge(ch: str) -> bool:
    return _is_empty(ch) or ord(ch) == _GRAPHEME_JOINER


def _is_visible_glyph(ch: str) -> bool:
    """A character of its own: not white space, a filler or a mark that needs a base character."""
    return not _is_empty(ch) and unicodedata.category(ch) not in ("Mn", "Me")


def strip_edges(text: str) -> str:
    start = 0
    end = len(text)
    while start < end and _is_invisible_edge(text[start]):
        start += 1
    while end > start and _is_invisible_edge(text[end - 1]):
        end -= 1
    return text[start:end]


def visible_or_none(text: str) -> str | None:
    """The text without its invisible edges, or None when nothing in it is visible."""
    return strip_edges(text) if any(_is_visible_glyph(ch) for ch in text) else None


def strict_text(raw: str | None, field_name: str) -> str | None:
    """The text of a one-line field in NFC without its invisible edges, or None when none is given or nothing in it is
    visible. A control or format character is refused, also at an edge: it is looked for before the edges are cut."""
    if raw is None:
        return None
    if not isinstance(raw, str):
        raise ValueError(f"{field_name} must be a string")
    normalized = unicodedata.normalize("NFC", raw)
    for ch in normalized:
        if is_controlling(ch):
            raise ValueError(f"{field_name} contains forbidden control or format code point U+{ord(ch):04X}")
    return visible_or_none(normalized)


def check_identifier(raw: str, field_name: str) -> str:
    if not isinstance(raw, str):
        raise ValueError(f"{field_name} must be a string")
    checked = strict_text(raw, field_name)
    if checked is None:
        raise ValueError(f"{field_name} must not be blank")
    if LEDGER_ID_PATTERN.search(checked):
        raise ValueError(f"{field_name} must not contain a ledger ID")
    return checked


def _validate_test_ref(test_ref: str | None) -> str | None:
    declared = strict_text(test_ref, "test_ref")
    if declared is None:
        return None
    checked = check_identifier(declared, "test_ref")
    if len(checked.encode("utf-8")) > MAX_KEY_BYTES:
        raise ValueError(f"test_ref exceeds {MAX_KEY_BYTES} UTF-8 bytes")
    return checked


def validate_kind(kind: str | None) -> str | None:
    """The case kind, or None when none is given."""
    checked = strict_text(kind, "case_kind")
    if checked is not None and not CASE_KIND_RE.fullmatch(checked):
        raise ValueError(f"invalid case_kind: {checked}")
    return checked


def validate_priority(priority: str | None) -> str | None:
    """``P1``, ``P2`` or ``P3``; None or blank is no priority, anything else is refused."""
    checked = strict_text(priority, "priority")
    if checked is not None and checked not in _PRIORITIES:
        raise ValueError(f"invalid priority: {checked}")
    return checked


def single_line(raw: str) -> str:
    """One line: line breaks and tabs become spaces, characters that a field may not hold are dropped."""
    spaced = unicodedata.normalize("NFC", re.sub(r"\r\n|[\r\n\t]", " ", raw))
    return "".join(ch for ch in spaced if not is_controlling(ch))


def _clipped_or_none(text: str, max_chars: int) -> str | None:
    visible = visible_or_none(text)
    return None if visible is None else visible_or_none(visible[:max_chars])


def sanitize_qa_single_line(raw: str | None, max_chars: int) -> str | None:
    """Single-line QA prose: line breaks and tabs become spaces, control and Bidi characters are dropped, ledger IDs are
    kept; at most ``max_chars`` code points."""
    if raw is None:
        return None
    if not isinstance(raw, str):
        raise ValueError("QA text field must be a string")
    return _clipped_or_none(single_line(raw), max_chars)


def sanitize_qa_multi_line(raw: str | None, max_chars: int) -> str | None:
    """Multi-line QA prose: LF and TAB are kept, other control and Bidi characters are dropped, ledger IDs are kept; at
    most ``max_chars`` code points."""
    if raw is None:
        return None
    if not isinstance(raw, str):
        raise ValueError("QA text field must be a string")
    normalized = unicodedata.normalize("NFC", raw.replace("\r\n", "\n").replace("\r", "\n"))
    return _clipped_or_none("".join(ch for ch in normalized if ch in ("\n", "\t") or not is_controlling(ch)), max_chars)


def declared_tags(tags: Any) -> Any:
    """The tags as a person declares them: a list, or one tag as a plain string, which is the list of that one tag. Anything
    else is given on as it is, for ``normalize_tags`` to refuse."""
    return (tags,) if isinstance(tags, str) else tags


def normalize_tags(tags: Iterable[str | None] | None) -> tuple[str, ...]:
    """The distinct tags, sorted; None is none, and a value that is no list, or an item that is no tag, is refused."""
    if tags is None:
        return ()
    if isinstance(tags, (str, bytes, Mapping)) or not isinstance(tags, Iterable):
        raise ValueError("tags must be a list of strings")
    unique: set[str] = set()
    for item in tags:
        checked = check_identifier(item, "tags")
        if "," in checked:
            raise ValueError("tag must not contain a comma")
        unique.add(checked)
    # by UTF-16 code units, the order in which the Java and JavaScript adapters write the same tags
    ordered = tuple(sorted(unique, key=lambda tag: tag.encode("utf-16-be")))
    if len(ordered) > MAX_TAG_COUNT:
        raise ValueError(f"more than {MAX_TAG_COUNT} tags on one case")
    # code points, as the server counts the joined tags (its column counts characters); len() counts code points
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
    tags: Iterable[str] | str | None = None,
) -> dict[str, Any]:
    """The validated metadata that ``@veridger_case`` attaches; raises ValueError when a value is refused."""
    return {
        "kind": validate_kind(kind),
        "test_ref": _validate_test_ref(test_ref),
        "title": sanitize_qa_single_line(title, MAX_TITLE_CHARS),
        "purpose": sanitize_qa_multi_line(purpose, MAX_PURPOSE_CHARS),
        "preconditions": sanitize_qa_multi_line(preconditions, MAX_PRECONDITIONS_CHARS),
        "steps": sanitize_qa_multi_line(steps, MAX_STEPS_CHARS),
        "expected_result": sanitize_qa_multi_line(expected_result, MAX_EXPECTED_RESULT_CHARS),
        "priority": validate_priority(priority),
        "tags": normalize_tags(declared_tags(tags)),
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
    tags: Iterable[str] | str | None = None,
) -> Callable[[_F], _F]:
    """Attach Veridger QA test case metadata to a test function or class.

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

    def decorator(target: Any) -> Any:
        setattr(target, VERIDGER_CASE_ATTR, meta)
        return target

    return decorator


def get_veridger_case_meta(target: Any) -> dict[str, Any] | None:
    """Return the metadata dict attached by ``@veridger_case``, or ``None`` if absent."""
    meta = getattr(target, VERIDGER_CASE_ATTR, None)
    return meta if isinstance(meta, dict) else None
