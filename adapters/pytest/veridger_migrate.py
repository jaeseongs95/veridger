# SPDX-License-Identifier: AGPL-3.0-or-later
"""Reads the test sources of a project of Veridger 17 for ``ledger-cli tests-migrate plan``, which carries this file and runs it:
what the old ``@veridger_case(kind=..., test_ref=...)`` says of each test, and the places where the kind and the number of the
test belong now. It changes nothing.

A place counts UTF-16 units from the start of the text, without a byte order mark, as the caller does; in the text of an edit,
``$KIND`` and ``$CASE`` stand for the kind and the number.
"""

from __future__ import annotations

import ast
import json
import os
import re
import sys
from pathlib import Path
from typing import Any

_TOOL_FOLDER = os.path.dirname(os.path.abspath(__file__))
if _TOOL_FOLDER not in sys.path:
    sys.path.insert(0, _TOOL_FOLDER)

import veridger_discover as vd
import veridger_pytest as vp

_SDK_MODULE = "veridger_sdk"
_CASE = "veridger_case"
_KIND = "veridger_kind"
_OPTIONS = ("--root", "--files0-from", "--out")


class _OldMark:
    """The arguments of an old ``@veridger_case``; ``None`` for a text that only a run can tell."""

    def __init__(self, call: ast.Call | None):
        keywords = {} if call is None else {k.arg: k.value for k in call.keywords}
        self.is_written = None not in keywords
        self.test_ref = self._text(keywords.get("test_ref"))
        self.kind = self._text(keywords.get("kind"))

    @staticmethod
    def _text(node: ast.expr | None) -> str | None:
        """The text of an argument; empty when it is not given."""
        if node is None:
            return ""
        try:
            value = ast.literal_eval(node)
        except (ValueError, TypeError):
            return None
        return "" if value is None else value.strip() if isinstance(value, str) else None


class _OldMarkReader(vd.MarkReader):
    """Reads the marks as the discovery does, and keeps an old ``@veridger_case`` instead of refusing it."""

    def __init__(self, rel: str, aliases: dict[str, ast.expr]):
        super().__init__(rel, aliases)
        self.old: dict[ast.expr, _OldMark] = {}

    def _case_ids(self, call: ast.Call | None, node: ast.expr) -> tuple[str, ...]:
        if call is None or call.keywords or not call.args:
            self.old[node] = _OldMark(call)
            return ()
        return super()._case_ids(call, node)

    def old_mark(self, node: vd.TestFunction | ast.ClassDef) -> tuple[ast.expr, _OldMark] | None:
        return next(((d, self.old[d]) for d in node.decorator_list if d in self.old), None)


class _Places:
    """Turns the places of the parser, a line and a column in UTF-8 bytes, into places in the text."""

    def __init__(self, source: str):
        self.source = source
        self.starts = [0, *(found.end() for found in re.finditer(r"\r\n|\r|\n", source))]
        self.line_break = (re.search(r"\r\n|\r|\n", source) or ["\n"])[0]
        self.is_wide = any(ch > "\uffff" for ch in source)

    def index(self, line: int, column: int) -> int:
        start = self.starts[line - 1]
        # a character takes at least one byte, so the column never lies behind this slice
        return start + len(self.source[start:start + column].encode("utf-8")[:column].decode("utf-8"))

    def start(self, node: Any) -> int:
        return self.index(node.lineno, node.col_offset)

    def end(self, node: Any) -> int:
        return self.index(node.end_lineno, node.end_col_offset)

    def line_end(self, line: int) -> int:
        """The end of a line without its line break."""
        end = self.starts[line] if line < len(self.starts) else len(self.source)
        return len(self.source[:end].rstrip("\r\n"))

    def edit(self, start: int, end: int, text: str) -> dict[str, Any]:
        return {"start": self.units(start), "end": self.units(end), "text": text}

    def units(self, index: int) -> int:
        return len(self.source[:index].encode("utf-16-le")) // 2 if self.is_wide else index

    def decorator_start(self, decorator: ast.expr) -> int:
        """The '@' before a decorator."""
        return self.source.rindex("@", 0, self.start(decorator))

    def above(self, node: vd.TestFunction | ast.ClassDef, text: str) -> dict[str, Any]:
        """The edit that writes a decorator above those of a function or a class."""
        first = node.decorator_list[0] if node.decorator_list else None
        at = self.start(node) if first is None else self.decorator_start(first)
        line = self.source[max(self.source.rfind("\n", 0, at), self.source.rfind("\r", 0, at)) + 1:at]
        indent = line[:len(line) - len(line.lstrip())]
        return self.edit(at, at, f"{text}{self.line_break}{indent}")


class _OldTest:
    """A test function with the names, the classes and the holders of the kind of every place that runs it."""

    def __init__(self, func: vd.TestFunction, name: str):
        self.func = func
        self.name = name
        self.holders: list[str] = []
        self.refs: list[str] = []
        self.classes: list[ast.ClassDef] = []


class _FileReader(vd.FileDiscovery):
    def __init__(self, rel: str, source: str):
        super().__init__(rel, ast.parse(source, filename=rel), None)
        self.reader = _OldMarkReader(rel, vd.mark_aliases(self.tree))
        self.pytestmarks = vd.PytestmarkReader(self.reader)
        self.places = _Places(source)
        self.holders: dict[str, dict[str, Any]] = {}
        self.old_tests: dict[ast.AST, _OldTest] = {}
        # functions of the module and its classes have the kind of the module, else every class has one of its own
        self.has_functions = bool(vd.own_tests(self.tree.body))

    def _add(self, func: vd.TestFunction, owner: ast.ClassDef | None, scopes: list[vd.ClassScope]) -> None:
        super()._add(func, owner, scopes)
        added = self.tests[-1]
        test = self.old_tests.setdefault(func, _OldTest(func, added.declaration.name))
        around = [] if owner is None else [*self._around(self.classes.qualname[owner]), *self._around(scopes[-1].name)]
        top = next((cls for cls in reversed(around) if self.classes.qualname[cls] == scopes[0].name), None)
        for known, new in ((test.refs, [added.declaration.name, ".".join([vp.module_name(self.rel), *added.place])]),
                           (test.classes, around), (test.holders, [self._holder(top, added)])):
            known.extend(item for item in dict.fromkeys(new) if item not in known)

    def _around(self, name: str) -> list[ast.ClassDef]:
        """The class of that name and the ones it stands in, the outermost first."""
        return [cls for cls, around in self.classes.qualname.items() if f"{name}.".startswith(f"{around}.")]

    def _holder(self, top: ast.ClassDef | None, added: vd.SourceTest) -> str:
        kind = added.declaration.kind
        if top is None or (self.has_functions and kind is None):
            return self._module_holder()
        key = f"{self.rel}#{top.name}"
        self.holders.setdefault(key, {
            "key": key, "name": f"{vp.module_name(self.rel)}.{top.name}", "kind": kind,
            "edits": [self.places.above(top, f'@{_KIND}("$KIND")')], "refusal": None})
        return key

    def _module_holder(self) -> str:
        key = f"{self.rel}#{self.rel}"
        if key not in self.holders:
            kinds = self.module_marks.kinds
            holder = {"key": key, "name": self.rel, "kind": kinds[0] if kinds else None, "edits": [], "refusal": None}
            self.holders[key] = holder
            if not kinds:
                self._edit_pytestmark(holder)
        return key

    def _edit_pytestmark(self, holder: dict[str, Any]) -> None:
        places = self.places
        mark = f'{_KIND}("$KIND")'
        at, before, after = self._top()
        set_here = [stmt for stmt in self.tree.body if vd.touches_pytestmark(stmt)]
        if not set_here:
            holder["edits"] = [places.edit(at, at, f"{before}{before}pytestmark = {mark}{after}{after}")]
            return
        stmt = set_here[0]
        value = stmt.value if isinstance(stmt, (ast.Assign, ast.AnnAssign)) else None
        if len(set_here) > 1 or value is None or places.start(stmt) < at:
            holder["refusal"] = "its pytestmark is not set once, after the imports: add the kind to it by hand"
        elif isinstance(value, ast.List):
            inside = places.start(value) + 1
            holder["edits"] = [places.edit(inside, inside, f"{mark}, " if value.elts else mark)]
        elif vd.is_mark(self.reader.named_mark(value)):
            start, end = places.start(value), places.end(value)
            holder["edits"] = [places.edit(start, start, f"[{mark}, "), places.edit(end, end, "]")]
        else:
            holder["refusal"] = "its pytestmark is neither a mark nor a list written there: add the kind to it by hand"

    def _top(self) -> tuple[int, str, str]:
        """Where new statements go, with the line breaks before and after them: after the last import before the first function
        or class, after the text that describes the module, or before its first statement."""
        last = None
        for position, stmt in enumerate(self.tree.body):
            if isinstance(stmt, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
                break
            is_text = position == 0 and isinstance(stmt, ast.Expr) and isinstance(stmt.value, ast.Constant)
            if isinstance(stmt, (ast.Import, ast.ImportFrom)) or is_text:
                last = stmt
        line_break = self.places.line_break
        if last is None:
            first = self.tree.body[0]
            decorators = getattr(first, "decorator_list", [])
            at = self.places.decorator_start(decorators[0]) if decorators else self.places.start(first)
            return at, "", line_break
        return self.places.line_end(last.end_lineno), line_break, ""

    def _imports(self) -> dict[str, Any]:
        found = next((stmt for stmt in self.tree.body if isinstance(stmt, ast.ImportFrom) and stmt.module == _SDK_MODULE), None)
        names = [] if found is None else [alias.name for alias in found.names]
        missing = {"caseName": None if _CASE in names else _CASE, "kindName": None if _KIND in names else _KIND, "refusal": None}
        if found is not None:
            at = self.places.units(self.places.end(found.names[-1]))
            return {**missing, "at": at, "before": ", ", "separator": ", ", "after": ""}
        at, before, after = self._top()
        return {**missing, "at": self.places.units(at), "before": f"{before}from {_SDK_MODULE} import ",
                "separator": ", ", "after": after}

    def _test(self, test: _OldTest) -> dict[str, Any]:
        places = self.places
        found = {"name": test.name, "holders": test.holders, "refs": test.refs, "declaredRef": False, "kind": None,
                 "caseIds": list(self.reader.on_function(test.func).case_ids), "marked": False, "edits": [], "refusal": None}
        for cls in test.classes:
            self._take_kind(found, self.reader.old_mark(cls))
        own = self.reader.old_mark(test.func)
        self._take_kind(found, own)
        if own is None:
            if not found["caseIds"]:
                found["edits"] = [places.above(test.func, f'@{_CASE}("$CASE")')]
            return found
        decorator, mark = own
        found["marked"] = True
        callee = decorator.func if isinstance(decorator, ast.Call) else decorator
        found["edits"] = [places.edit(places.end(callee), places.end(decorator), '("$CASE")')]
        if mark.test_ref is None or not mark.is_written:
            found["refusal"] = "the test_ref of its @veridger_case is not a text written there"
        elif mark.test_ref:
            found["refs"] = [mark.test_ref]
            found["declaredRef"] = True
        return found

    def _take_kind(self, found: dict[str, Any], old: tuple[ast.expr, _OldMark] | None) -> None:
        if old is None:
            return
        _, mark = old
        if mark.kind is None or not mark.is_written:
            for holder in found["holders"]:
                self.holders[holder]["refusal"] = f"the kind that {found['name']} declares is not a text written there"
        elif mark.kind:
            found["kind"] = mark.kind

    def _outer_marker(self, cls: ast.ClassDef, tests: list[_OldTest]) -> dict[str, Any] | None:
        old = self.reader.old_mark(cls)
        if old is None:
            return None
        decorator, _ = old
        return {"name": f"{vp.module_name(self.rel)}.{self.classes.qualname[cls]}",
                "edits": [self.places.edit(self.places.decorator_start(decorator), self.places.end(decorator), "")],
                "tests": [k for k, test in enumerate(tests) if cls in test.classes]}

    def read(self) -> dict[str, Any]:
        self.run()
        tests = list(self.old_tests.values())
        markers = [self._outer_marker(cls, tests) for cls in self.classes.position] if tests else []
        return {"path": self.rel, "imports": self._imports() if tests else None, "tests": [self._test(test) for test in tests],
                "holders": list(self.holders.values()), "outerMarkers": [m for m in markers if m is not None]}


def _read_file(path: Path, root: Path) -> dict[str, Any]:
    rel = vd.relative_to_root(path, root)
    try:
        return _FileReader(rel, vd.read_source(path, rel)).read()
    except SyntaxError as broken:
        raise vd.DiscoveryError(f"{rel}:{broken.lineno or 0}: Python cannot parse it ({broken.msg})") from broken


def _options(argv: list[str]) -> dict[str, str]:
    given = {}
    for arg in argv:
        name, _, value = arg.partition("=")
        if name not in _OPTIONS:
            raise vd.DiscoveryError(f"unknown option: {arg!r}")
        given[name] = value
    for name in _OPTIONS:
        if not given.get(name):
            raise vd.DiscoveryError(f"{name}=<path> is required")
    return given


def main() -> int:
    try:
        given = _options(sys.argv[1:])
        root = vd.checked_root(given["--root"])
        files = [vd.checked_path(name, "test file") for name in vd.nul_separated_list(given["--files0-from"])]
        sources = [_read_file(path, root) for path in files]
        vp.write_ndjson_atomically(given["--out"], [json.dumps(sources)])
    except (OSError, RuntimeError, ValueError) as refused:
        sys.stderr.write(f"veridger-migrate: {refused}\n")
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
