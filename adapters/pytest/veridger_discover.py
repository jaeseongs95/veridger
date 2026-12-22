# SPDX-License-Identifier: AGPL-3.0-or-later
"""Zero-execution discovery of pytest and unittest test cases, by the Python parser itself (``ast``).

It writes the same Veridger test manifest v2 case lines as the runtime plugin (``veridger_pytest``) without importing or
running any test module: the source is parsed, never executed. ``ledger-cli tests-scan`` runs it for Python sources.

Usage::

    python -I -B veridger_discover.py --out=<file> --root=<dir> [--framework=<name>] [--tool=<name>]
        [--files-from=<list>] [--files0-from=<list>] [<file>...]

A case's kind is the declared one (``@veridger_case(kind=...)``, also on an enclosing class), else the one that
``veridger-test-kinds.txt`` at ``--root`` gives its path. A file that Python cannot parse, or a ``@veridger_case`` whose
arguments are not literals, stops the discovery with the file and the line, and nothing is written. So does a
``pytestmark`` that only a run can tell: see ``_PytestmarkReader`` for what is read.
"""

from __future__ import annotations

import ast
import inspect
import os
import re
import stat
import sys
from collections import Counter
from collections.abc import Callable, Iterable
from pathlib import Path
from typing import Any

# With -I, Python leaves the folder of this script off sys.path; the plugin and the SDK beside it are part of this tool.
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import veridger_pytest as vp
import veridger_sdk

DEFAULT_TOOL = "veridger-pytest-discover"
MAX_FILE_BYTES = 2 * 1024 * 1024
_UNITTEST_BASES = frozenset({"TestCase", "IsolatedAsyncioTestCase"})


class DiscoveryError(Exception):
    """A source that cannot be read as the runtime would read it; the message names the file and the line."""

    def __init__(self, message: str):
        super().__init__(message)


class _Marks:
    """What the decorators and ``pytestmark`` of one level say: marker names, a literal skip, and SDK metadata.
    ``unittest_skipped`` counts for the function or the class it is written on, a marker for the classes inside too."""

    def __init__(self, names: Iterable[str] = (), *, skipped: bool = False, unittest_skipped: bool = False,
                 meta: dict | None = None):
        self.names = tuple(names)
        self.skipped = skipped
        self.unittest_skipped = unittest_skipped
        self.meta = meta


def _dotted(node: ast.AST) -> str | None:
    parts: list[str] = []
    while isinstance(node, ast.Attribute):
        parts.append(node.attr)
        node = node.value
    if isinstance(node, ast.Name):
        parts.append(node.id)
        return ".".join(reversed(parts))
    return None


def _marker_name(callee: str) -> str | None:
    """The pytest marker that a decorator names: ``pytest.mark.x`` or ``mark.x``."""
    parts = callee.split(".")
    if len(parts) >= 2 and parts[-2] == "mark":
        return parts[-1]
    return None


def _is_mark(node: ast.expr) -> bool:
    return _marker_name(_dotted(node.func if isinstance(node, ast.Call) else node) or "") is not None


# The value of an expression that only a run can tell.
_UNKNOWN = object()


def _literal(node: ast.expr | None) -> Any:
    """The value of a literal, also under ``not``, or ``_UNKNOWN``."""
    if node is None or isinstance(node, ast.Starred):
        return _UNKNOWN
    if isinstance(node, ast.UnaryOp) and isinstance(node.op, ast.Not):
        value = _literal(node.operand)
        return value if value is _UNKNOWN else not value
    try:
        return ast.literal_eval(node)
    except (ValueError, TypeError):
        return _UNKNOWN


def _marker_skips(marker: str, call: ast.Call | None) -> bool:
    if marker != "skipif" or call is None:
        return marker in ("skip", "skipif")
    kwargs = {k.arg: _literal(k.value) for k in call.keywords if k.arg is not None}
    args = [_literal(arg) for arg in call.args]
    if len(kwargs) < len(call.keywords):
        args.append(_UNKNOWN)  # the condition may be in the **mapping
    return vp.skipif_holds(args, kwargs)


def _unittest_skips(callee: str, call: ast.Call | None) -> bool:
    """Whether a decorator of unittest marks its target as skipped."""
    name = callee.removeprefix("unittest.")
    if name == "skip":
        return True
    if name not in ("skipIf", "skipUnless") or call is None:
        return False
    # the condition may be given by position or by name, as Python accepts both
    condition = _literal(call.args[0] if call.args else next(
        (k.value for k in call.keywords if k.arg == "condition"), None))
    return condition is not _UNKNOWN and bool(condition) == (name == "skipIf")


def _mark_aliases(tree: ast.Module) -> dict[str, ast.expr]:
    """The marks that a module gives a name of its own (``slow = pytest.mark.slow``): bound once, at its top level."""
    bound = Counter(node.id for node in ast.walk(tree)
                    if isinstance(node, ast.Name) and not isinstance(node.ctx, ast.Load))
    bound.update(node.name for node in ast.walk(tree)
                 if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)))
    return {stmt.targets[0].id: stmt.value for stmt in tree.body
            if isinstance(stmt, ast.Assign) and len(stmt.targets) == 1 and isinstance(stmt.targets[0], ast.Name)
            and stmt.targets[0].id != "pytestmark" and bound[stmt.targets[0].id] == 1 and _is_mark(stmt.value)}


def _named(node: ast.expr, aliases: dict[str, ast.expr]) -> ast.expr:
    return aliases.get(node.id, node) if isinstance(node, ast.Name) else node


def _read_marks(decorators: list[ast.expr], rel: str, aliases: dict[str, ast.expr]) -> _Marks:
    names: list[str] = []
    skipped = False
    unittest_skipped = False
    meta: dict | None = None
    for deco in (_named(d, aliases) for d in decorators):
        call = deco if isinstance(deco, ast.Call) else None
        callee = _dotted(call.func if call else deco)
        if callee is None:
            continue
        last = callee.split(".")[-1]
        if last == "veridger_case":
            meta = _sdk_meta(call, rel)
            continue
        marker = _marker_name(callee)
        if marker is not None:
            names.append(marker)
            skipped = skipped or _marker_skips(marker, call)
        else:
            unittest_skipped = unittest_skipped or _unittest_skips(callee, call)
    return _Marks(names, skipped=skipped, unittest_skipped=unittest_skipped, meta=meta)


def _is_pytestmark(target: ast.AST) -> bool:
    return isinstance(target, ast.Name) and target.id == "pytestmark"


_SCOPES = (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef, ast.Lambda)


def _touches_pytestmark(stmt: ast.AST) -> bool:
    """Whether a statement names ``pytestmark`` of the scope it stands in, in whatever way."""
    pending: list[ast.AST] = [stmt]
    while pending:
        node = pending.pop()
        if isinstance(node, _SCOPES):
            # the names inside are of another scope, but for those that it declares global
            if getattr(node, "name", None) == "pytestmark" or any(
                    isinstance(inner, ast.Global) and "pytestmark" in inner.names for inner in ast.walk(node)):
                return True
            continue
        # the name of an import, of `except ... as`, and of a pattern is a plain text of its node
        if _is_pytestmark(node) or "pytestmark" in (
                getattr(node, "asname", None) or getattr(node, "name", None), getattr(node, "rest", None)):
            return True
        pending.extend(ast.iter_child_nodes(node))
    return False


class _MarkValue:
    """What ``pytestmark`` holds: a list or a tuple of marks, or (``container`` None) one mark."""

    def __init__(self, container: type | None, items: tuple[ast.expr, ...]):
        self.container = container
        self.items = items


class _PytestmarkReader:
    """Reads the marks that ``pytestmark`` of a module or a class holds once its statements have run, as pytest finds them.

    Read are, at the level of the module or the class itself, ``pytestmark = <value>`` (also annotated),
    ``pytestmark += <value>`` and ``del pytestmark``, where a value is a mark (or the name that the module gives one), a list or
    a tuple of marks, also with ``*<value>``, ``<value> + <value>`` and ``pytestmark`` itself. Everything else that names
    ``pytestmark`` (a condition, a call, a loop) is something only a run can tell, and what Python or pytest would refuse
    (a mark plus a list, a tuple as the final value) is no set of marks: both stop the discovery with the line."""

    def __init__(self, rel: str, aliases: dict[str, ast.expr]):
        self.rel = rel
        self.aliases = aliases

    def _unreadable(self, node: ast.AST, why: str) -> DiscoveryError:
        return DiscoveryError(f"{self.rel}:{getattr(node, 'lineno', 0)}: pytestmark cannot be read without running it: {why}")

    def marks(self, body: list[ast.stmt], outer: Callable[[], _MarkValue | None]) -> _Marks:
        value = self.value(body, outer)
        if value is None:
            return _Marks()
        if value.container is tuple:
            last = next(stmt for stmt in reversed(body) if _touches_pytestmark(stmt))
            raise self._unreadable(last, "it ends as a tuple, and pytest takes one mark or a list of marks")
        return _read_marks(list(value.items), self.rel, self.aliases)

    def value(self, body: list[ast.stmt], outer: Callable[[], _MarkValue | None]) -> _MarkValue | None:
        """The value after ``body``; ``outer`` gives the one that a class body reads before it has its own."""
        current: _MarkValue | None = None
        for stmt in body:
            if isinstance(stmt, ast.Assign) and any(_is_pytestmark(t) for t in stmt.targets):
                if any(_touches_pytestmark(t) for t in stmt.targets if not _is_pytestmark(t)):
                    raise self._unreadable(stmt, "one statement assigns to it in two ways")
                current = self._evaluate(stmt.value, current, outer)
            elif isinstance(stmt, ast.AnnAssign) and _is_pytestmark(stmt.target):
                if stmt.value is not None:
                    current = self._evaluate(stmt.value, current, outer)
            elif isinstance(stmt, ast.AugAssign) and _is_pytestmark(stmt.target) and isinstance(stmt.op, ast.Add):
                if current is None:
                    raise self._unreadable(stmt, "'+=' on a value that is not set here")
                added = self._evaluate(stmt.value, current, outer)
                # a list takes whatever can be iterated, a tuple only another tuple
                if added.container is None or (current.container is not list and current.container is not added.container):
                    raise self._unreadable(stmt, "'+=' of these two values is an error")
                current = _MarkValue(current.container, current.items + added.items)
            elif isinstance(stmt, ast.Delete) and any(_is_pytestmark(t) for t in stmt.targets):
                if current is None:
                    raise self._unreadable(stmt, "'del' of a value that is not set here")
                current = None
            elif _touches_pytestmark(stmt):
                raise self._unreadable(stmt, "only plain assignments, '+=' and 'del' of marks are read")
        return current

    def _evaluate(self, node: ast.expr, current: _MarkValue | None, outer: Callable[[], _MarkValue | None]) -> _MarkValue:
        node = _named(node, self.aliases)
        if _is_mark(node):
            return _MarkValue(None, (node,))
        if _is_pytestmark(node):
            value = current if current is not None else outer()
            if value is None:
                raise self._unreadable(node, "it is read before it is set")
            return value
        if isinstance(node, (ast.List, ast.Tuple)):
            items: list[ast.expr] = []
            for element in node.elts:
                starred = isinstance(element, ast.Starred)
                value = self._evaluate(element.value if starred else element, current, outer)
                if starred == (value.container is None):
                    raise self._unreadable(element, "an element that is no mark")
                items.extend(value.items)
            return _MarkValue(list if isinstance(node, ast.List) else tuple, tuple(items))
        if isinstance(node, ast.BinOp) and isinstance(node.op, ast.Add):
            left = self._evaluate(node.left, current, outer)
            right = self._evaluate(node.right, current, outer)
            if left.container is None or left.container is not right.container:
                raise self._unreadable(node, "'+' of these two values is an error")
            return _MarkValue(left.container, left.items + right.items)
        raise self._unreadable(node, "the value is not made of marks written there")


def _sdk_meta(call: ast.Call | None, rel: str) -> dict:
    """The metadata of ``@veridger_case(...)``, validated by the SDK itself; its arguments must be literals."""
    if call is None:
        raise DiscoveryError(f"{rel}: @veridger_case needs its arguments")
    if call.args:
        raise DiscoveryError(f"{rel}:{call.lineno}: @veridger_case takes keyword arguments only")
    kwargs: dict[str, object] = {}
    for keyword in call.keywords:
        if keyword.arg is None:
            raise DiscoveryError(f"{rel}:{call.lineno}: @veridger_case arguments must be named literals, not **")
        try:
            kwargs[keyword.arg] = ast.literal_eval(keyword.value)
        except ValueError as not_literal:
            raise DiscoveryError(f"{rel}:{keyword.value.lineno}: @veridger_case({keyword.arg}=...) must be a literal") \
                from not_literal
    unknown = sorted(set(kwargs) - set(inspect.signature(veridger_sdk.veridger_case).parameters))
    if unknown:
        raise DiscoveryError(f"{rel}:{call.lineno}: @veridger_case: unknown arguments: {', '.join(unknown)}")
    try:
        return veridger_sdk.case_meta(**kwargs)
    except (TypeError, ValueError) as refused:
        raise DiscoveryError(f"{rel}:{call.lineno}: @veridger_case: {refused}") from refused


class _Scope:
    """One enclosing class (or the module) with what it gives to the tests inside."""

    def __init__(self, names: list[str], marks: _Marks, *, unittest: bool = False):
        self.names = names
        self.marks = marks
        self.unittest = unittest


def _is_unittest(cls: ast.ClassDef) -> bool:
    return any((_dotted(base) or "").split(".")[-1] in _UNITTEST_BASES for base in cls.bases)


def _has_constructor(cls: ast.ClassDef) -> bool:
    return any(isinstance(s, (ast.FunctionDef, ast.AsyncFunctionDef)) and s.name in ("__init__", "__new__")
               for s in cls.body)


def _test_methods(lineage: list[ast.ClassDef]) -> list[ast.FunctionDef | ast.AsyncFunctionDef]:
    """The test methods of a class, with those it inherits from the other classes of its lineage."""
    methods: list[ast.FunctionDef | ast.AsyncFunctionDef] = []
    names: set[str] = set()
    for cls in lineage:
        own = [s for s in cls.body if isinstance(s, (ast.FunctionDef, ast.AsyncFunctionDef)) and s.name not in names]
        names.update(s.name for s in own)
        methods.extend(s for s in own if s.name.startswith("test"))
    return methods


class _Classes:
    """The classes of a module, each with those of the same module that it inherits from (the others are not known)."""

    def __init__(self, tree: ast.Module):
        # by name, the position of the statement and the class; a name that is defined again means the class before it
        self._by_name: dict[str, list[tuple[int, ast.ClassDef]]] = {}
        self.position: dict[ast.ClassDef, int] = {}
        self._lineages: dict[ast.ClassDef, list[ast.ClassDef]] = {}
        for position, stmt in enumerate(tree.body):
            if isinstance(stmt, ast.ClassDef):
                self._by_name.setdefault(stmt.name, []).append((position, stmt))
                for cls in ast.walk(stmt):
                    if isinstance(cls, ast.ClassDef):
                        self.position[cls] = position

    def lineage(self, cls: ast.ClassDef) -> list[ast.ClassDef]:
        """The class and its bases, the nearest first, in the method resolution order of Python."""
        known = self._lineages.get(cls)
        if known is not None:
            return known
        bases = []
        for base in cls.bases:
            earlier = [c for at, c in self._by_name.get(_dotted(base) or "", []) if at < self.position[cls]]
            bases.extend(earlier[-1:])
        order = [cls]
        waiting = [seq for seq in [*(list(self.lineage(b)) for b in bases), list(bases)] if seq]
        while waiting:
            # the first head that no other sequence still has further back; without one Python refuses the class
            head = next((seq[0] for seq in waiting if not any(seq[0] in other[1:] for other in waiting)), waiting[0][0])
            order.append(head)
            waiting = [rest for rest in ([c for c in seq if c is not head] for seq in waiting) if rest]
        self._lineages[cls] = order
        return order


class _FileDiscovery:
    def __init__(self, rel: str, module: str, framework: str | None, kinds: vp.TestKindMap):
        self.rel = rel
        self.module = module
        self.framework = framework
        self.kinds = kinds
        self.cases: list[vp.CaseEntry] = []
        self.aliases: dict[str, ast.expr] = {}
        self._class_marks: dict[ast.ClassDef, _Marks] = {}

    def run(self, tree: ast.Module) -> list[vp.CaseEntry]:
        self.aliases = _mark_aliases(tree)
        reader = _PytestmarkReader(self.rel, self.aliases)
        classes = _Classes(tree)
        module_scope = _Scope(names=[], marks=reader.marks(tree.body, lambda: None))
        for stmt in tree.body:
            if isinstance(stmt, (ast.FunctionDef, ast.AsyncFunctionDef)) and stmt.name.startswith("test"):
                self._case(stmt, [module_scope])
            elif isinstance(stmt, ast.ClassDef):
                self._class(stmt, [module_scope], classes, reader, tree.body)
        return self.cases

    def _marks_of(self, cls: ast.ClassDef, classes: _Classes, reader: _PytestmarkReader, module: list[ast.stmt]) -> _Marks:
        """What the decorators and ``pytestmark`` of one class say; its body reads the names of the module as they are then."""
        known = self._class_marks.get(cls)
        if known is None:
            own = _read_marks(cls.decorator_list, self.rel, self.aliases)
            level = reader.marks(cls.body, lambda: reader.value(module[:classes.position[cls]], lambda: None))
            known = _Marks(own.names + level.names, skipped=own.skipped or level.skipped,
                           unittest_skipped=own.unittest_skipped, meta=own.meta)
            self._class_marks[cls] = known
        return known

    def _class(self, cls: ast.ClassDef, scopes: list[_Scope], classes: _Classes, reader: _PytestmarkReader,
               module: list[ast.stmt]) -> None:
        lineage = classes.lineage(cls)
        unittest = any(_is_unittest(c) for c in lineage) or any(s.unittest for s in scopes)
        if not unittest and (not cls.name.startswith("Test") or any(_has_constructor(c) for c in lineage)):
            return
        # a class has the marks of its bases too, and the metadata of the nearest one that has any
        inherited = [self._marks_of(c, classes, reader, module) for c in lineage]
        marks = _Marks((name for m in inherited for name in m.names), skipped=any(m.skipped for m in inherited),
                       unittest_skipped=any(m.unittest_skipped for m in inherited),
                       meta=next((m.meta for m in inherited if m.meta is not None), None))
        scope = _Scope(names=[*scopes[-1].names, cls.name], marks=marks, unittest=unittest)
        inner = [*scopes, scope]
        for method in _test_methods(lineage):
            self._case(method, inner)
        for stmt in cls.body:
            if isinstance(stmt, ast.ClassDef):
                self._class(stmt, inner, classes, reader, module)

    def _case(self, func: ast.FunctionDef | ast.AsyncFunctionDef, scopes: list[_Scope]) -> None:
        own = _read_marks(func.decorator_list, self.rel, self.aliases)
        levels = [s.marks for s in scopes] + [own]
        meta = own.meta or {}

        def inherited(name: str) -> str | None:
            value = None
            for marks in levels:
                candidate = (marks.meta or {}).get(name)
                if isinstance(candidate, str) and candidate.strip():
                    value = candidate.strip()
            return value

        tags: list[str] = []
        for level in levels:
            tags.extend(n for n in level.names if n not in vp.BUILTIN_MARKERS)
        for level in levels:
            tags.extend((level.meta or {}).get("tags") or ())
        default_ref = ".".join(p for p in [self.module, *scopes[-1].names, func.name] if p)
        test_ref = meta.get("test_ref") or vp.derived_test_ref(default_ref)
        title = meta.get("title") or func.name
        doc = ast.get_docstring(func, clean=False)
        cleaned = inspect.cleandoc(doc).strip() if doc and doc.strip() else None
        purpose = meta.get("purpose") or cleaned or title
        path = vp.sanitize_path(self.rel)
        framework = self.framework or ("unittest" if scopes[-1].unittest else vp.DEFAULT_FRAMEWORK)
        self.cases.append(
            vp.CaseEntry(
                test_ref=test_ref,
                case_kind=self.kinds.resolve(inherited("kind"), path),
                title=title,
                purpose=purpose,
                preconditions=meta.get("preconditions"),
                steps=meta.get("steps"),
                expected_result=meta.get("expected_result"),
                priority=vp.normalize_priority(inherited("priority")),
                framework=framework,
                path=path,
                tags=vp.normalize_tags(tags),
                disabled=any(level.skipped for level in levels) or own.unittest_skipped or scopes[-1].marks.unittest_skipped,
            )
        )


def _module_name(rel: str) -> str:
    stem = rel[:-3] if rel.endswith(".py") else rel
    return stem.replace("\\", "/").strip("/").replace("/", ".")


def _relative(path: Path, root: Path) -> str:
    try:
        return Path(os.path.abspath(path)).relative_to(root).as_posix()
    except ValueError:
        return path.name


def _checked_path(raw: str, label: str) -> Path:
    """The absolute path of ``raw`` (``vp.validate_user_path``) with every existing folder above it a plain folder."""
    try:
        path = vp.validate_user_path(raw, label)
        vp.reject_links_along_ancestors(path.parent)
    except OSError as refused:
        raise DiscoveryError(f"invalid {label}: {refused}") from refused
    return path


def _checked_root(raw: str) -> Path:
    """``--root``: an existing plain folder whose folders above are plain too, never reached through a link."""
    root = _checked_path(raw, "--root")
    st = vp.lstat_or_none(root)
    if st is None or vp.is_link_or_reparse(st) or not stat.S_ISDIR(st.st_mode):
        raise DiscoveryError(f"invalid --root: not a plain directory: {raw}")
    return root


def _read_plain_file(path: Path, rel: str) -> bytes:
    try:
        return vp.read_plain_file(path, MAX_FILE_BYTES)
    except FileNotFoundError as missing:
        raise DiscoveryError(f"{rel}: the file does not exist") from missing
    except OSError as refused:
        raise DiscoveryError(f"{rel}: {refused}") from refused


def _read_source(path: Path, rel: str) -> str:
    try:
        return _read_plain_file(path, rel).decode("utf-8-sig")
    except UnicodeDecodeError as not_utf8:
        raise DiscoveryError(f"{rel}: not UTF-8 text") from not_utf8


def discover_files(files: list[Path], root: Path, framework: str | None, kinds: vp.TestKindMap) -> list[vp.CaseEntry]:
    """The cases of ``files``, one per test_ref in the order they come first (tags merged, disabled kept)."""
    by_ref: dict[str, vp.CaseEntry] = {}
    for path in files:
        rel = _relative(path, root)
        source = _read_source(path, rel)
        try:
            tree = ast.parse(source, filename=rel)
        except SyntaxError as broken:
            raise DiscoveryError(f"{rel}:{broken.lineno or 0}: Python cannot parse it ({broken.msg})") from broken
        for case in _FileDiscovery(rel, _module_name(rel), framework, kinds).run(tree):
            existing = by_ref.get(case.test_ref)
            if existing is None:
                if len(by_ref) >= vp.MAX_CASES:
                    raise DiscoveryError(f"{rel}: more than {vp.MAX_CASES} test cases")
                by_ref[case.test_ref] = case
            else:
                existing.share_with(case.tags, case.disabled)
    return list(by_ref.values())


def run(argv: list[str]) -> int:
    out = None
    root = None
    framework = None
    tool = DEFAULT_TOOL
    files_from = None
    files0_from = None
    inputs: list[str] = []
    for arg in argv:
        if arg.startswith("--out="):
            out = arg[len("--out="):]
        elif arg.startswith("--root="):
            root = arg[len("--root="):]
        elif arg.startswith("--framework="):
            framework = vp.sanitize_framework(arg[len("--framework="):])
        elif arg.startswith("--tool="):
            tool = vp.sanitize_free_text(arg[len("--tool="):], vp.MAX_TOOL_CHARS) or DEFAULT_TOOL
        elif arg.startswith("--files-from="):
            files_from = arg[len("--files-from="):]
        elif arg.startswith("--files0-from="):
            files0_from = arg[len("--files0-from="):]
        elif arg.startswith("--"):
            raise DiscoveryError(f"unknown option: {arg}")
        else:
            inputs.append(arg)
    if not out:
        raise DiscoveryError("--out=<file> is required")
    if not root:
        raise DiscoveryError("--root=<dir> is required")
    root_path = _checked_root(root)
    if files_from:
        listing = _checked_path(files_from, "--files-from")
        try:
            text = _read_plain_file(listing, files_from).decode("utf-8-sig")
        except UnicodeDecodeError as not_utf8:
            raise DiscoveryError(f"{files_from}: not UTF-8 text") from not_utf8
        inputs.extend(line for line in re.split(r"\r\n|\r|\n", text) if line.strip())
    if files0_from:
        inputs.extend(_nul_separated_list(files0_from))
    if not inputs:
        raise DiscoveryError("at least one test file is required")
    try:
        kinds = vp.load_test_kind_map(root_path)
    except ValueError as no_map:
        raise DiscoveryError(str(no_map)) from no_map
    cases = discover_files([_checked_path(p, "test file") for p in inputs], root_path, framework, kinds)
    lines = [vp.format_header_line(tool, vp.DEFAULT_TOOL_VERSION), *(vp.format_case_line(c) for c in cases)]
    vp.write_ndjson_atomically(out, lines)
    return len(cases)


def _nul_separated_list(list_path: str) -> list[str]:
    """The paths of a list that a program writes: UTF-8, each path ended by a NUL byte and taken exactly as written, so a
    name with a line break or a space at either end arrives as it is. An empty entry is skipped; bytes that are not UTF-8
    are refused."""
    listing = _checked_path(list_path, "--files0-from")
    try:
        text = _read_plain_file(listing, list_path).decode("utf-8")
    except UnicodeDecodeError as not_utf8:
        raise DiscoveryError(f"{list_path}: not UTF-8 text") from not_utf8
    return [entry for entry in text.split("\0") if entry]


def main() -> int:
    try:
        count = run(sys.argv[1:])
    except DiscoveryError as refused:
        sys.stderr.write(f"veridger-discover: {refused}\n")
        return 2
    except (OSError, ValueError) as failed:
        sys.stderr.write(f"veridger-discover: {failed}\n")
        return 2
    sys.stdout.write(f"{count}\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
