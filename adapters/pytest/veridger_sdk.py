# SPDX-License-Identifier: AGPL-3.0-or-later
"""Lightweight, zero-dependency Python decorator SDK for Veridger test cases.

Works with pytest and unittest without requiring network access or pytest installation at import time.
Metadata attached by ``@veridger_case`` is recognized identically by the pytest runtime plugin
(``veridger_pytest``) and the zero-execution static source scanner (``ledger-cli tests-scan``).
"""

from __future__ import annotations

import re
import unicodedata
from typing import Any, Callable, Iterable, TypeVar

_F = TypeVar("_F", bound=Callable[..., Any])

VERIDGER_CASE_ATTR = "__veridger_case__"
MAX_KEY_BYTES = 512
MAX_TAG_COUNT = 100
MAX_TAGS_JOINED_CHARS = 1000

_LEDGER_ID_RE = re.compile(
    r"(?<![A-Za-z0-9_])[A-Z][A-Z0-9_]{0,31}-(?:I|D|S|T|ADR|VER|TC|TP|TR)-[0-9]{1,18}(?![0-9])"
)
_CONTROLLING_CATEGORIES = frozenset({"Cc", "Cf", "Cs", "Co", "Cn", "Zl", "Zp"})


def _check_identifier(raw: str, field_name: str) -> str:
    if not isinstance(raw, str):
        raise ValueError(f"{field_name} must be a string")
    normalized = unicodedata.normalize("NFC", raw.strip())
    if not normalized:
        raise ValueError(f"{field_name} must not be blank")
    for ch in normalized:
        if unicodedata.category(ch) in _CONTROLLING_CATEGORIES:
            raise ValueError(f"{field_name} contains forbidden control or format code point U+{ord(ch):04X}")
    if _LEDGER_ID_RE.search(normalized):
        raise ValueError(f"{field_name} must not contain a ledger ID")
    return normalized


def _validate_key(key: str | None) -> str | None:
    if key is None:
        return None
    checked = _check_identifier(key, "key")
    if len(checked.encode("utf-8")) > MAX_KEY_BYTES:
        raise ValueError(f"test case key exceeds {MAX_KEY_BYTES} UTF-8 bytes")
    return checked


def _validate_tags(tags: Iterable[str] | None) -> tuple[str, ...]:
    if tags is None:
        return ()
    if isinstance(tags, str):
        tags = (tags,)
    unique: set[str] = set()
    for item in tags:
        if item is None:
            continue
        text = str(item)
        if not text.strip():
            continue
        checked = _check_identifier(text, "tags")
        if "," in checked:
            raise ValueError("tag must not contain a comma")
        unique.add(checked)
    ordered = tuple(sorted(unique))
    if len(ordered) > MAX_TAG_COUNT:
        raise ValueError(f"more than {MAX_TAG_COUNT} tags on one case")
    if len(",".join(ordered)) > MAX_TAGS_JOINED_CHARS:
        raise ValueError(f"joined tags exceed {MAX_TAGS_JOINED_CHARS} characters")
    return ordered


def veridger_case(
    *,
    key: str | None = None,
    name: str | None = None,
    tags: Iterable[str] | None = None,
) -> Callable[[_F], _F]:
    """Attach Veridger case metadata (stable key, display name, tags) to a test function or class.

    Example::

        @veridger_case(key="auth.login.rejects_expired", name="Reject expired tokens", tags=["security"])
        def test_expired_token():
            ...
    """
    validated_key = _validate_key(key)
    validated_name = name.strip() if isinstance(name, str) and name.strip() else None
    validated_tags = _validate_tags(tags)
    meta = {
        "key": validated_key,
        "name": validated_name,
        "tags": validated_tags,
    }

    def decorator(target: _F) -> _F:
        setattr(target, VERIDGER_CASE_ATTR, meta)
        return target

    return decorator


def get_veridger_case_meta(target: Any) -> dict[str, Any] | None:
    """Return the metadata dict attached by ``@veridger_case``, or ``None`` if absent."""
    meta = getattr(target, VERIDGER_CASE_ATTR, None)
    return meta if isinstance(meta, dict) else None
