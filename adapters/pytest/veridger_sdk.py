# SPDX-License-Identifier: AGPL-3.0-or-later
"""Lightweight, zero-dependency Python SDK that links tests to the test cases of a Veridger ledger.

``@veridger_case("SHOP-TC-UNIT-0001")`` names, on a test function, the numbers that the server issued for its test cases.
``veridger_kind("UNIT")`` declares the kind of the tests of a class, as its decorator, or of a module, in its ``pytestmark``.
The pytest runtime plugin (``veridger_pytest``) and the zero-execution static source scanner (``ledger-cli tests-scan``)
read the same numbers and kinds. Nothing here needs network access, and only a ``pytestmark`` needs pytest.
"""

from __future__ import annotations

import re
import unicodedata
from collections.abc import Callable, Sequence
from typing import Any, NoReturn, TypeVar

_F = TypeVar("_F", bound=Callable[..., Any])
_C = TypeVar("_C", bound=type)

SDK_VERSION = "18.0.0"
MAX_CASE_IDS = 100

_CASE_IDS_ATTR = "__veridger_case_ids__"
_KIND_ATTR = "__veridger_kind__"

LEDGER_ID_PATTERN = re.compile(
    r"(?<![A-Za-z0-9])[A-Z][A-Z0-9_]{0,31}-(?:I|D|S|T|ADR|VER|TP|TR|TC(?:-[A-Z][A-Z0-9_]{0,31})?)-[0-9]{1,18}(?![0-9])"
)
_CASE_ID_RE = re.compile(r"[A-Z][A-Z0-9_]{0,31}-TC-([A-Z][A-Z0-9_]{0,31})-[0-9]{4,18}")
_KIND_RE = re.compile(r"[A-Z][A-Z0-9_]{0,31}")
_CONTROLLING_CATEGORIES = frozenset({"Cc", "Cf", "Cs", "Co", "Cn", "Zl", "Zp"})
_FILLERS = frozenset({0x3164, 0x115F, 0x1160, 0xFFA0, 0x2800})
# signs that show nothing but stand for themselves in a notation: beside other text they are kept, also at an edge
_BLANK_SIGNS = frozenset({0x1D159, 0x13441, 0x13442})
_GRAPHEME_JOINER = 0x034F


def is_controlling(ch: str) -> bool:
    return unicodedata.category(ch) in _CONTROLLING_CATEGORIES


def _is_empty(ch: str) -> bool:
    return ch.isspace() or unicodedata.category(ch) == "Zs" or ord(ch) in _FILLERS


def _is_invisible_edge(ch: str) -> bool:
    return _is_empty(ch) or ord(ch) == _GRAPHEME_JOINER


def _is_visible_glyph(ch: str) -> bool:
    """A character of its own: not white space, a filler, a mark that needs a base character or a blank sign."""
    return not _is_empty(ch) and ord(ch) not in _BLANK_SIGNS and unicodedata.category(ch) not in ("Mn", "Me")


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


def single_line(raw: str) -> str:
    """One line in Unicode NFC: line breaks and tabs become spaces, and the characters that a field may not hold are dropped
    first, as one of them may have kept two others from being composed."""
    spaced = re.sub(r"\r\n|[\r\n\t]", " ", raw)
    return unicodedata.normalize("NFC", "".join(ch for ch in spaced if not is_controlling(ch)))


def check_case_ids(case_ids: Sequence[object]) -> tuple[str, ...]:
    """The numbers of ``@veridger_case``, checked: at least one, each a text exactly as the server issued it, none twice."""
    if not case_ids:
        raise TypeError('@veridger_case needs at least one test case number, such as @veridger_case("SHOP-TC-UNIT-0001")')
    if len(case_ids) > MAX_CASE_IDS:
        raise ValueError(f"@veridger_case takes at most {MAX_CASE_IDS} test case numbers")
    checked: list[str] = []
    for case_id in case_ids:
        if not isinstance(case_id, str):
            raise TypeError('@veridger_case takes test case numbers as text, one after the other, such as '
                            f'@veridger_case("SHOP-TC-UNIT-0001"), and not a value of the type {type(case_id).__name__}')
        if not _CASE_ID_RE.fullmatch(case_id):
            raise ValueError(f"@veridger_case: {case_id!r} is no test case number, such as 'SHOP-TC-UNIT-0001'")
        if case_id in checked:
            raise ValueError(f"@veridger_case names the number {case_id} twice")
        checked.append(case_id)
    return tuple(checked)


def kind_of_case_id(case_id: str) -> str:
    """The kind in a test case number."""
    match = _CASE_ID_RE.fullmatch(case_id)
    if match is None:
        raise ValueError(f"{case_id!r} is no test case number")
    return match.group(1)


def check_kind(kind: object) -> str:
    """The kind of ``veridger_kind``, checked: the code of a test case kind, exactly as written."""
    if not isinstance(kind, str):
        raise TypeError('veridger_kind takes the code of a test case kind, such as veridger_kind("UNIT"), and not a value of '
                        f"the type {type(kind).__name__}")
    if not _KIND_RE.fullmatch(kind):
        raise ValueError(f'veridger_kind takes the code of a test case kind, such as veridger_kind("UNIT"), and not {kind!r}')
    return kind


def refuse_named_arguments(names: Sequence[str]) -> NoReturn:
    """Refuses the named arguments that earlier versions of ``@veridger_case`` took."""
    raise TypeError(f"@veridger_case takes no named arguments ({', '.join(sorted(names))}): write the number of the test case, "
                    '@veridger_case("SHOP-TC-UNIT-0001"). The ledger keeps the title, the purpose and the other fields, and '
                    "veridger_kind declares the kind")


def veridger_case(*case_ids: str, **earlier_fields: NoReturn) -> Callable[[_F], _F]:
    """Links a test function to the test cases it checks, by the numbers that the server issued for them.

    Example::

        @veridger_case("SHOP-TC-UNIT-0001")
        def test_adds_item():
            ...

        @veridger_case("SHOP-TC-UNIT-0002", "SHOP-TC-UNIT-0007")
        def test_refuses_a_guest():
            ...

    A number belongs to one test function; the runs of a parametrized one are parts of its result. The static discovery reads
    the numbers in the source, so they must be written there as texts.
    """
    if earlier_fields:
        refuse_named_arguments(tuple(earlier_fields))
    checked = check_case_ids(case_ids)

    def decorator(target: Any) -> Any:
        if isinstance(target, type):
            raise TypeError(f"@veridger_case belongs on a test function, and not on the class {target.__name__}: a number belongs "
                            "to one test")
        if case_ids_of(target):
            raise TypeError(f"@veridger_case is written twice on {getattr(target, '__name__', target)}: give all numbers to one")
        setattr(target, _CASE_IDS_ATTR, checked)
        return target

    return decorator


class _DeclaredKind:
    """What ``veridger_kind(...)`` gives: the decorator of a class, and a mark that pytest takes in ``pytestmark``."""

    def __init__(self, kind: str):
        self._kind = kind

    def __call__(self, target: Any) -> Any:
        if not isinstance(target, type):
            raise TypeError(f"veridger_kind belongs on a test class or in the pytestmark of a module, and not on "
                            f"{getattr(target, '__name__', target)}: a function has the kind of its class or its module")
        if _KIND_ATTR in vars(target):
            raise TypeError(f"veridger_kind is written twice on the class {target.__name__}, and a class has one kind")
        setattr(target, _KIND_ATTR, self._kind)
        return target

    @property
    def mark(self) -> Any:
        """The mark that pytest looks for in each item of ``pytestmark``."""
        import pytest

        return pytest.mark.veridger_kind(self._kind).mark


def veridger_kind(kind: str) -> Callable[[_C], _C]:
    """Declares the kind of the tests of a class, or of a module, with the code of a test case kind.

    Example::

        pytestmark = veridger_kind("UNIT")      # every test of the module

        @veridger_kind("INT")
        class TestStore:                        # and of the classes inside; a subclass inherits it
            ...

    A class has one kind, and neither its methods nor the classes inside change it. The static discovery reads the kind in the
    source, so it must be written there as a text.
    """
    return _DeclaredKind(check_kind(kind))


def case_ids_of(target: object) -> tuple[str, ...]:
    """The numbers that ``@veridger_case`` put on a test function, or none."""
    return getattr(target, _CASE_IDS_ATTR, ())


def kind_of(cls: type) -> str | None:
    """The kind that ``veridger_kind`` put on a class or on the nearest of its bases that has one, or None."""
    return getattr(cls, _KIND_ATTR, None)
