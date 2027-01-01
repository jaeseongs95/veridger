# SPDX-License-Identifier: AGPL-3.0-or-later
"""Zero-execution discovery of pytest and unittest tests, by the Python parser itself (``ast``).

It writes the same Veridger test manifest v3 test lines as the runtime plugin (``veridger_pytest``) without importing or
running any test module: the source is parsed, never executed. ``ledger-cli tests-scan`` runs it for Python sources.

Usage::

    python -I -B veridger_discover.py --out=<file> --root=<dir> [--framework=<name>] [--suite=<name>] [--tool=<name>]
        [--files-from=<list>] [--files0-from=<list>] [<file>...]

The numbers of a test are those of ``@veridger_case(...)`` above its function, and its kind is the one of ``veridger_kind(...)``
above its class or in the ``pytestmark`` of its module. A file that Python cannot parse, or a number or a kind that is not
written there as a text, stops the discovery with the file and the line, and nothing is written. So does a ``pytestmark``
that only a run can tell: see ``PytestmarkReader`` for what is read. A base class of another module is not seen: a class
that has its kind from there has to declare it again.
"""

from __future__ import annotations

import ast
import os
import re
import stat
import sys
from collections.abc import Callable, Iterable
from pathlib import Path
from typing import Any

# With -I, Python leaves the folder of this script off sys.path; the plugin and the SDK beside it are part of this tool.
_TOOL_FOLDER = os.path.dirname(os.path.abspath(__file__))
if _TOOL_FOLDER not in sys.path:
    sys.path.insert(0, _TOOL_FOLDER)

import veridger_pytest as vp
import veridger_sdk

DEFAULT_TOOL = "veridger-pytest-discover"
_UNITTEST_BASES = frozenset({"TestCase", "IsolatedAsyncioTestCase"})
_CASE = "veridger_case"
_KIND = "veridger_kind"
_SDK_NAMES = frozenset({_CASE, _KIND})
# a module that names one of these may call a function that it never names
_DYNAMIC_LOOKUPS = frozenset({"globals", "locals", "vars", "eval", "exec", "getattr", "__dict__"})
TestFunction = ast.FunctionDef | ast.AsyncFunctionDef


class DiscoveryError(ValueError):
    """A source that cannot be read as the runtime would read it; the message names the file and the line."""

    def __init__(self, message: str):
        super().__init__(message)


class SourceTest:
    """A test as the source shows it; ``place`` is the class that runs it, as the names of a nodeid, and its function."""

    def __init__(self, declaration: vp.Declaration, place: tuple[str, ...]):
        self.declaration = declaration
        self.place = place


class _Marks:
    """What the decorators and ``pytestmark`` of one level say: a literal skip, and the numbers and the kinds of the SDK.
    ``unittest_skipped`` counts for the function or the class it is written on, a marker for the classes inside too."""

    def __init__(self, *, skipped: bool = False, unittest_skipped: bool = False, case_ids: tuple[str, ...] = (),
                 kinds: tuple[str, ...] = ()):
        self.skipped = skipped
        self.unittest_skipped = unittest_skipped
        self.case_ids = case_ids
        self.kinds = kinds


def _dotted(node: ast.AST) -> str | None:
    parts: list[str] = []
    while isinstance(node, ast.Attribute):
        parts.append(node.attr)
        node = node.value
    if isinstance(node, ast.Name):
        parts.append(node.id)
        return ".".join(reversed(parts))
    return None


def _last_name(node: ast.AST) -> str | None:
    """The name itself, or the last one of a dotted name."""
    return node.attr if isinstance(node, ast.Attribute) else node.id if isinstance(node, ast.Name) else None


def _marker_name(callee: str) -> str | None:
    """The pytest marker that a decorator names: ``pytest.mark.x`` or ``mark.x``."""
    parts = callee.split(".")
    if len(parts) >= 2 and parts[-2] == "mark":
        return parts[-1]
    return None


# a value that the source writes out, which is an object of its own and so neither pytest nor its mark
_OWN_VALUES = (ast.Constant, ast.JoinedStr, ast.List, ast.Tuple, ast.Set, ast.Dict, ast.ListComp, ast.SetComp, ast.DictComp,
               ast.GeneratorExp, ast.Lambda)


def _may_be_pytest(value: ast.expr) -> bool:
    """Whether a value that a name is given can be pytest or its mark. Only what the source shows to be an object of its own
    cannot; what only a run can tell, such as a subscript or an unknown call, can."""
    while isinstance(value, ast.NamedExpr):
        value = value.value
    if isinstance(value, ast.IfExp):
        return _may_be_pytest(value.body) or _may_be_pytest(value.orelse)
    if isinstance(value, ast.BoolOp):
        return any(_may_be_pytest(part) for part in value.values)
    if isinstance(value, ast.Call):
        return _last_name(value.func) != "SimpleNamespace"
    return not isinstance(value, _OWN_VALUES)


def is_mark(node: ast.expr) -> bool:
    callee = _dotted(node.func if isinstance(node, ast.Call) else node) or ""
    return _marker_name(callee) is not None or callee.split(".")[-1] == _KIND


def _is_marker(node: ast.expr) -> bool:
    """Whether a node is a marker of pytest, called or not."""
    return _marker_name(_dotted(node.func if isinstance(node, ast.Call) else node) or "") is not None


def _is_generator(node: ast.expr) -> bool:
    """Whether a node is ``pytest.mark`` itself, whose attributes are the markers."""
    parts = (_dotted(node) or "").split(".")
    return len(parts) >= 2 and parts[-1] == "mark"


def _standing_for(node: ast.expr, lookup: Callable[[ast.Name], ast.expr | None]) -> ast.expr:
    """What an expression of a mark stands for: ``name := mark`` is the mark at any depth, a name is what ``lookup`` gives it,
    also as the start of a dotted name, and a call of a marker that was called before (also through ``with_args``) is one call
    with the arguments of both, as pytest combines them. A node that nothing changes is returned itself."""
    while isinstance(node, ast.NamedExpr):
        node = node.value
    if isinstance(node, ast.Name):
        return lookup(node) or node
    if isinstance(node, ast.Attribute):
        value = _standing_for(node.value, lookup)
        return node if value is node.value else ast.copy_location(ast.Attribute(value=value, attr=node.attr, ctx=node.ctx), node)
    if not isinstance(node, ast.Call):
        return node
    func = _standing_for(node.func, lookup)
    if isinstance(func, ast.Attribute) and func.attr == "with_args" and _is_marker(func.value):
        func = func.value
    args, keywords = node.args, node.keywords
    if isinstance(func, ast.Call) and _is_marker(func):
        later = {keyword.arg for keyword in keywords if keyword.arg is not None}
        args = [*func.args, *args]
        keywords = [*(k for k in func.keywords if k.arg not in later), *keywords]
        func = func.func
    return node if func is node.func else ast.copy_location(ast.Call(func=func, args=args, keywords=keywords), node)


def _elements(value: ast.expr) -> list[ast.expr] | None:
    """The elements of a tuple or a list that is written out, also with ``*`` of another one, or None when only a run can tell."""
    while isinstance(value, ast.NamedExpr):
        value = value.value
    if not isinstance(value, (ast.Tuple, ast.List)):
        return None
    elements: list[ast.expr] = []
    for element in value.elts:
        if not isinstance(element, ast.Starred):
            elements.append(element)
            continue
        inner = _elements(element.value)
        if inner is None:
            return None
        elements.extend(inner)
    return elements


# The value of an expression that only a run can tell.
_UNKNOWN = object()


def _literal(node: ast.expr | None) -> Any:
    """The value of a literal, also under ``not`` or ``name :=``, or ``_UNKNOWN``."""
    while isinstance(node, ast.NamedExpr):
        node = node.value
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


def _root_name(node: ast.AST) -> ast.AST:
    """The node that a dotted name starts with."""
    while isinstance(node, ast.Attribute):
        node = node.value
    return node


def _unittest_skips(callee: str, call: ast.Call | None, *, of_unittest_case: bool) -> bool:
    """Whether a decorator of unittest marks its target as skipped. ``of_unittest_case`` tells that the name ``callee`` starts
    with is the module ``case`` of unittest and not one of the source's own."""
    name = callee.removeprefix("unittest.")
    # unittest takes them from its module "case"
    if name != callee or of_unittest_case:
        name = name.removeprefix("case.")
    if name == "skip":
        return True
    if name not in ("skipIf", "skipUnless") or call is None:
        return False
    # the condition may be given by position or by name, as Python accepts both
    condition = _literal(call.args[0] if call.args else next(
        (k.value for k in call.keywords if k.arg == "condition"), None))
    return condition is not _UNKNOWN and bool(condition) == (name == "skipIf")


def _bound_name(node: ast.AST) -> str | None:
    """The name that a node gives a value or deletes, or None. The one of a definition, of an import, of ``except ... as`` and of
    a pattern is a plain text of its node."""
    if isinstance(node, ast.Name):
        return None if isinstance(node.ctx, ast.Load) else node.id
    name = getattr(node, "asname", None) or getattr(node, "name", None) or getattr(node, "rest", None)
    # "import a.b" binds a
    return name.partition(".")[0] if isinstance(name, str) else None


_SCOPES = (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef, ast.Lambda)


def _nodes_of(body: list[ast.stmt]) -> list[ast.AST]:
    """The nodes that statements of a module or of the body of a class evaluate in its own scope. The names inside a function
    or a class that stands there are of that one, and so are its type parameters and what a comprehension runs over; the
    decorators, the bases, the defaults and the annotations are evaluated where it stands."""
    nodes: list[ast.AST] = []
    pending: list[ast.AST] = list(body)
    while pending:
        node = pending.pop()
        nodes.append(node)
        if isinstance(node, _SCOPES):
            around = (getattr(node, "args", None), getattr(node, "returns", None), *getattr(node, "decorator_list", ()),
                      *getattr(node, "bases", ()), *getattr(node, "keywords", ()))
            pending.extend(part for part in around if part is not None)
        elif isinstance(node, ast.comprehension):
            pending.extend((node.iter, *node.ifs))
        else:
            own = getattr(node, "type_params", ())
            pending.extend(child for child in ast.iter_child_nodes(node) if child not in own)
    return nodes


def _bindings(scope: ast.Module | ast.ClassDef, nodes: list[ast.AST]) -> dict[str, list[ast.AST]]:
    """The nodes that give each name of a scope a value or delete it. The names that a function or a class declares global are
    those of the module."""
    bindings: dict[str, list[ast.AST]] = {}
    # an annotation without a value gives its name none
    annotated = {node.target for node in nodes if isinstance(node, ast.AnnAssign) and node.value is None}
    for node in nodes:
        name = _bound_name(node)
        if name is not None and node not in annotated:
            bindings.setdefault(name, []).append(node)
    declared = [node for top in nodes if isinstance(top, _SCOPES) for node in ast.walk(top)] if isinstance(scope, ast.Module) else nodes
    for node in declared:
        for name in node.names if isinstance(node, ast.Global) else ():
            if isinstance(scope, ast.Module):
                bindings.setdefault(name, []).append(node)
            else:
                bindings.pop(name, None)
    return bindings


def _position(node: Any) -> tuple[int, int]:
    return node.lineno, node.col_offset


def _reads(value: ast.expr, name: str) -> list[ast.AST]:
    """The places where evaluating ``value`` reads ``name``; what a lambda or a comprehension holds is not read there."""
    places: list[ast.AST] = []
    pending: list[ast.AST] = [value]
    while pending:
        node = pending.pop()
        if isinstance(node, (ast.Lambda, ast.ListComp, ast.SetComp, ast.DictComp, ast.GeneratorExp)):
            continue
        if isinstance(node, ast.Name) and node.id == name and isinstance(node.ctx, ast.Load):
            places.append(node)
        pending.extend(ast.iter_child_nodes(node))
    return places


class _Scope:
    """The names that a module or the body of a class holds while its statements run: the mark that a name stands for, or None for
    any other value. A name that is not there has no value in the scope."""

    def __init__(self, names: dict[str, ast.expr | None], bindings: dict[str, list[ast.AST]], declared: frozenset[str],
                 *, hooked: bool = False):
        self.names = names
        self.bindings = bindings
        self.declared = declared
        # the names that were last given a value that is shown not to be pytest
        self.foreign: set[str] = set()
        # a class with a base, a keyword or a decorator, whose methods may be called without being named
        self.hooked = hooked


class _NameRun:
    """Follows the names of a module and of its classes in the order in which Python evaluates them when the module is loaded, and
    notes the mark that each name stands for where it is read. What only a run can tell (a branch, a loop, a ``try``, a function
    that may run while the module is loaded and gives a ``global`` name a value) leaves a name that stands for no mark."""

    def __init__(self, rel: str, tree: ast.Module):
        self.rel = rel
        self.tree = tree
        self.aliases: dict[ast.AST, ast.expr] = {}
        self.cases: set[ast.AST] = set()
        # the places where a name is one that the source shows not to be the one of pytest
        self.foreign: set[ast.AST] = set()
        self.imported_cases = {alias for node in ast.walk(tree)
                               if isinstance(node, ast.ImportFrom) and node.module == "unittest" and not node.level
                               for alias in node.names if alias.name == "case"}
        self.module = _Scope({}, _bindings(tree, _nodes_of(tree.body)), frozenset())
        self.mentioned = {node.id if isinstance(node, ast.Name) else node.attr for node in ast.walk(tree)
                          if isinstance(node, (ast.Name, ast.Attribute)) and isinstance(node.ctx, ast.Load)}
        # the reads of a name that had no value: of a name that gets a mark further down, they are refused as a run refuses them
        self.early: list[ast.Name] = []

    def run(self) -> None:
        for stmt in self.tree.body:
            self._execute(self.module, stmt)
        for node in self.early:
            mark = self.module.names.get(node.id)
            if mark is not None:
                self.aliases[node] = mark

    def _has_value(self, scope: _Scope, name: str) -> bool:
        return name in scope.names or name in self.module.names

    def _value(self, scope: _Scope, name: str) -> ast.expr | None:
        return (scope.names if name in scope.names else self.module.names).get(name)

    def _bind(self, scope: _Scope, name: str, mark: ast.expr | None, *, foreign: bool = False) -> None:
        holder = self.module if name in scope.declared else scope
        # the value of pytestmark is read by PytestmarkReader and is no name of one mark
        holder.names[name] = None if name == "pytestmark" else mark
        (holder.foreign.add if foreign else holder.foreign.discard)(name)

    def _spoil(self, scope: _Scope, stmt: ast.AST) -> None:
        """Every name that ``stmt`` binds or deletes in its scope stands for no mark from here on."""
        for node in _nodes_of([stmt]):
            name = _bound_name(node)
            if name is None:
                continue
            # "except ... as" leaves its name as it was when the clause does not run, and removes it when it does: a later read
            # that succeeds finds what stood there before. Only a class body then falls back to the name of the module.
            if isinstance(node, ast.ExceptHandler) and not (
                    scope is not self.module and name in scope.names and name in self.module.names):
                continue
            self._bind(scope, name, None)

    def _standing(self, scope: _Scope, value: ast.expr) -> ast.expr:
        return _standing_for(value, lambda name: self._value(scope, name.id))

    def _mark_of(self, scope: _Scope, value: ast.expr) -> ast.expr | None:
        while isinstance(value, ast.NamedExpr):
            value = value.value
        if isinstance(value, ast.Name):
            return self._value(scope, value.id)
        value = self._standing(scope, value)
        return value if is_mark(value) or _is_generator(value) else None

    def _execute(self, scope: _Scope, stmt: ast.stmt) -> None:
        if isinstance(stmt, ast.Assign):
            self._assign(scope, stmt.targets, stmt.value)
        elif isinstance(stmt, ast.AnnAssign):
            # an annotation without a value gives its name none
            if stmt.value is not None:
                self._assign(scope, [stmt.target], stmt.value)
            self._evaluate(scope, stmt.annotation)
        elif isinstance(stmt, ast.Delete):
            for target in stmt.targets:
                for node in _nodes_of([ast.Expr(value=target)]):
                    if isinstance(node, ast.Name) and isinstance(node.ctx, ast.Del):
                        (self.module if node.id in scope.declared else scope).names.pop(node.id, None)
        elif isinstance(stmt, ast.Expr):
            self._evaluate(scope, stmt.value)
        elif isinstance(stmt, (ast.FunctionDef, ast.AsyncFunctionDef)):
            self._define_function(scope, stmt)
        elif isinstance(stmt, ast.ClassDef):
            self._define_class(scope, stmt)
        elif isinstance(stmt, ast.ImportFrom) and stmt.module == "pytest" and not stmt.level:
            for alias in stmt.names:
                generator = None
                if alias.name == "mark":
                    pytest_name = ast.copy_location(ast.Name(id="pytest", ctx=ast.Load()), alias)
                    generator = ast.copy_location(ast.Attribute(value=pytest_name, attr="mark", ctx=ast.Load()), alias)
                self._bind(scope, alias.asname or alias.name, generator)
        else:
            self._spoil(scope, stmt)

    def _assign(self, scope: _Scope, targets: list[ast.expr], value: ast.expr) -> None:
        if is_mark(self._standing(scope, value)):
            for target in targets:
                if isinstance(target, ast.Name) and not self._has_value(scope, target.id) and _reads(value, target.id):
                    raise DiscoveryError(
                        f"{self.rel}:{value.lineno}: {target.id} is used in its own definition, before it has a value")
        self._evaluate(scope, value)
        for target in targets:
            self._assign_one(scope, target, value)

    def _assign_one(self, scope: _Scope, target: ast.expr, value: ast.expr) -> None:
        if isinstance(target, ast.Name):
            self._bind(scope, target.id, self._mark_of(scope, value), foreign=not _may_be_pytest(value))
            return
        pairs = self._unpacked(target, value)
        if pairs is None:
            self._evaluate(scope, target)
            self._spoil(scope, ast.Expr(value=target))
            return
        # all values are there before the first name takes its own
        marks = [self._mark_of(scope, source) for _, source in pairs]
        for (element, source), mark in zip(pairs, marks):
            if isinstance(element, ast.Name):
                self._bind(scope, element.id, mark, foreign=not _may_be_pytest(source))
            else:
                self._assign_one(scope, element, source)

    @staticmethod
    def _unpacked(target: ast.expr, value: ast.expr) -> list[tuple[ast.expr, ast.expr]] | None:
        """Each target of an unpacking with its value, as Python shares them out (a ``*name`` takes a list of what the others
        leave), or None when only a run can tell, or when Python refuses it."""
        values = _elements(value)
        if not isinstance(target, (ast.Tuple, ast.List)) or values is None:
            return None
        targets = target.elts
        star = next((i for i, element in enumerate(targets) if isinstance(element, ast.Starred)), None)
        if star is None:
            return list(zip(targets, values)) if len(targets) == len(values) else None
        after = len(targets) - star - 1
        if len(values) < star + after:
            return None
        rest = ast.copy_location(ast.List(elts=values[star:len(values) - after], ctx=ast.Load()), value)
        return [*zip(targets[:star], values), (targets[star].value, rest),
                *zip(targets[star + 1:], values[len(values) - after:])]

    def _define_function(self, scope: _Scope, func: TestFunction) -> None:
        for part in (*func.decorator_list, func.args, func.returns):
            if part is not None:
                self._evaluate(scope, part)
        if self._may_run(scope, func):
            # when it runs is not known
            nodes = list(ast.walk(func))
            declared = {name for node in nodes if isinstance(node, ast.Global) for name in node.names}
            for name in declared.intersection(_bound_name(node) for node in nodes):
                self.module.names[name] = None
                self.module.foreign.discard(name)
        self._bind(scope, func.name, None, foreign=True)

    def _may_run(self, scope: _Scope, func: TestFunction) -> bool:
        """Whether something may call a function while the module is loaded: its name is read, or it is called without that."""
        return (bool(func.decorator_list) or scope.hooked or func.name.startswith("__") or func.name in self.mentioned
                or not _DYNAMIC_LOOKUPS.isdisjoint(self.mentioned))

    def _define_class(self, scope: _Scope, cls: ast.ClassDef) -> None:
        for part in (*cls.decorator_list, *cls.bases, *cls.keywords):
            self._evaluate(scope, part)
        nodes = _nodes_of(cls.body)
        declared = frozenset(name for node in nodes if isinstance(node, ast.Global) for name in node.names)
        body = _Scope({}, _bindings(cls, nodes), declared,
                      hooked=scope.hooked or bool(cls.bases or cls.keywords or cls.decorator_list))
        # a class inside does not see the names of this one: it has a scope of its own over the module
        for stmt in cls.body:
            self._execute(body, stmt)
        self._bind(scope, cls.name, None, foreign=True)

    def _evaluate(self, scope: _Scope, node: ast.AST) -> None:
        if isinstance(node, ast.NamedExpr):
            self._evaluate(scope, node.value)
            self._bind(scope, node.target.id, self._mark_of(scope, node.value), foreign=not _may_be_pytest(node.value))
        elif isinstance(node, ast.Lambda):
            self._evaluate(scope, node.args)
        elif isinstance(node, (ast.ListComp, ast.SetComp, ast.DictComp, ast.GeneratorExp)):
            self._evaluate(scope, node.generators[0].iter)
            # whether a ':=' inside runs is not known
            for inner in ast.walk(node):
                if isinstance(inner, ast.NamedExpr):
                    self._bind(scope, inner.target.id, None)
        elif isinstance(node, ast.BoolOp):
            self._evaluate(scope, node.values[0])
            for value in node.values[1:]:
                self._maybe_evaluate(scope, value)
        elif isinstance(node, ast.IfExp):
            self._evaluate(scope, node.test)
            self._maybe_evaluate(scope, node.body)
            self._maybe_evaluate(scope, node.orelse)
        elif isinstance(node, ast.Name):
            if isinstance(node.ctx, ast.Load):
                self._read(scope, node)
        else:
            for child in ast.iter_child_nodes(node):
                self._evaluate(scope, child)

    def _maybe_evaluate(self, scope: _Scope, node: ast.expr) -> None:
        self._evaluate(scope, node)
        self._spoil(scope, ast.Expr(value=node))

    def _read(self, scope: _Scope, node: ast.Name) -> None:
        mark = self._value(scope, node.id)
        if mark is not None:
            self.aliases[node] = mark
        elif not self._has_value(scope, node.id):
            self.early.append(node)
        holder = scope if node.id in scope.names else self.module
        bound_by = holder.bindings.get(node.id, ())
        if node.id == "case" and bound_by and all(bound in self.imported_cases for bound in bound_by):
            self.cases.add(node)
        if node.id in holder.foreign:
            self.foreign.add(node)


def mark_aliases(tree: ast.Module, rel: str) -> tuple[dict[ast.AST, ast.expr], set[ast.AST], set[ast.AST]]:
    """The mark that each name stands for where a module or the body of a class reads it, the places where the name ``case``
    is the module of unittest, and those where a name is shown not to be the one of pytest: the module or the class gave it a value of
    its own outright, and neither an import nor an alias. A name that the class has given a value above that place is its own; any other one is that of the
    module, and never that of a class around it. A mark whose definition reads its own name before that has a value stops the
    discovery, as it stops a run."""
    names = _NameRun(rel, tree)
    names.run()
    return names.aliases, names.cases, names.foreign


class MarkReader:
    """Reads the decorators and the marks of one file, and remembers which calls of the SDK it has read."""

    def __init__(self, rel: str, tree: ast.Module):
        self.rel = rel
        self.aliases, self.unittest_cases, self.foreign = mark_aliases(tree, rel)
        # the names of the SDK in the calls that were read; any other one would be lost without a word
        self.read_names: set[ast.expr] = set()

    def named_mark(self, node: ast.expr) -> ast.expr:
        """The mark that an expression stands for (``_standing_for`` with the names of ``mark_aliases``). The marks that are read
        are all evaluated while the module is loaded, from its top to its end, so a name has no value above the statement that
        gives it one."""
        return _standing_for(node, self._named)

    def _named(self, node: ast.Name) -> ast.expr | None:
        mark = self.aliases.get(node)
        if mark is not None and _position(node) < _position(mark):
            raise DiscoveryError(f"{self.rel}:{node.lineno}: {node.id} is used before line {mark.lineno} defines it")
        return mark

    def on_function(self, func: TestFunction) -> _Marks:
        marks = self._read(func.decorator_list)
        if marks.kinds:
            raise DiscoveryError(f"{self.rel}:{func.lineno}: veridger_kind belongs on a test class or in the pytestmark of a "
                                 f"module, and not on {func.name}: a function has the kind of its class or its module")
        return marks

    def on_class(self, cls: ast.ClassDef) -> _Marks:
        marks = self._read(cls.decorator_list)
        if marks.case_ids:
            raise DiscoveryError(f"{self.rel}:{cls.lineno}: @veridger_case belongs on a test function, and not on the class "
                                 f"{cls.name}: a number belongs to one test")
        if len(marks.kinds) > 1:
            raise DiscoveryError(f"{self.rel}:{cls.lineno}: veridger_kind is written twice on the class {cls.name}, and a class "
                                 "has one kind")
        for decorator in cls.decorator_list:
            self._refuse_kind_mark(decorator)
        return marks

    def _refuse_kind_mark(self, node: ast.expr) -> None:
        node = self.named_mark(node)
        callee = _dotted(node.func if isinstance(node, ast.Call) else node) or ""
        if _marker_name(callee) == _KIND:
            raise DiscoveryError(f"{self.rel}:{node.lineno}: a class has its kind from @veridger_kind(...), and not from a mark "
                                 "of pytest")

    def in_pytestmark(self, values: Iterable[ast.expr]) -> _Marks:
        return self._read(values)

    def _read(self, nodes: Iterable[ast.expr]) -> _Marks:
        skipped = False
        unittest_skipped = False
        case_ids: tuple[str, ...] = ()
        kinds: list[str] = []
        for node in map(self.named_mark, nodes):
            call = node if isinstance(node, ast.Call) else None
            callee_node = call.func if call else node
            callee = _dotted(callee_node)
            if callee is None:
                continue
            last = callee.split(".")[-1]
            if last == _CASE:
                if case_ids:
                    raise DiscoveryError(f"{self.rel}:{node.lineno}: @veridger_case is written twice: give all numbers to one")
                case_ids = self._case_ids(call, node)
                self.read_names.add(callee_node)
            elif last == _KIND:
                kinds.append(self._kind(call, node))
                self.read_names.add(callee_node)
            elif (marker := _marker_name(callee)) is not None:
                # only where the root itself is pytest or mark: in ``module.pytest.mark.x`` it is a module that holds pytest
                if len(callee.split(".")) <= 3 and _root_name(callee_node) in self.foreign:
                    raise DiscoveryError(f"{self.rel}:{node.lineno}: {callee} reads a name that is not the one of pytest, "
                                         "so the source does not tell what it does")
                skipped = skipped or _marker_skips(marker, call)
            else:
                unittest_skipped = unittest_skipped or _unittest_skips(
                    callee, call, of_unittest_case=_root_name(callee_node) in self.unittest_cases)
        return _Marks(skipped=skipped, unittest_skipped=unittest_skipped, case_ids=case_ids, kinds=tuple(kinds))

    def _case_ids(self, call: ast.Call | None, node: ast.expr) -> tuple[str, ...]:
        """The numbers of ``@veridger_case(...)``, checked by the SDK itself; they must be written there as texts."""
        try:
            if call is None:
                return veridger_sdk.check_case_ids(())
            if call.keywords:
                veridger_sdk.refuse_named_arguments([k.arg or "**" for k in call.keywords])
            return veridger_sdk.check_case_ids([self._written(arg, "@veridger_case(...)") for arg in call.args])
        except (TypeError, ValueError) as refused:
            if isinstance(refused, DiscoveryError):
                raise
            raise DiscoveryError(f"{self.rel}:{node.lineno}: {refused}") from refused

    def _kind(self, call: ast.Call | None, node: ast.expr) -> str:
        if call is None or call.keywords or len(call.args) != 1:
            raise DiscoveryError(f'{self.rel}:{node.lineno}: veridger_kind takes one kind, such as veridger_kind("UNIT")')
        kind = self._written(call.args[0], "veridger_kind(...)")
        try:
            return veridger_sdk.check_kind(kind)
        except (TypeError, ValueError) as refused:
            raise DiscoveryError(f"{self.rel}:{node.lineno}: {refused}") from refused

    def _written(self, node: ast.expr, where: str) -> object:
        value = _literal(node)
        if value is _UNKNOWN:
            raise DiscoveryError(f"{self.rel}:{node.lineno}: {where} must hold its value as a text written there, because the "
                                 "source is read and not run")
        return value


def _is_pytestmark(target: ast.AST) -> bool:
    return isinstance(target, ast.Name) and target.id == "pytestmark"


def touches_pytestmark(stmt: ast.AST) -> bool:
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
        if _is_pytestmark(node) or _bound_name(node) == "pytestmark":
            return True
        pending.extend(ast.iter_child_nodes(node))
    return False


class _MarkValue:
    """What ``pytestmark`` holds: a list or a tuple of marks, or (``container`` None) one mark."""

    def __init__(self, container: type | None, items: tuple[ast.expr, ...]):
        self.container = container
        self.items = items


class PytestmarkReader:
    """Reads the marks that ``pytestmark`` of a module or a class holds once its statements have run, as pytest finds them.

    Read are, at the level of the module or the class itself, ``pytestmark = <value>`` (also annotated),
    ``pytestmark += <value>`` and ``del pytestmark``, where a value is a mark (or the name that the module gives one), a list or
    a tuple of marks, also with ``*<value>``, ``<value> + <value>`` and ``pytestmark`` itself. Everything else that names
    ``pytestmark`` (a condition, a call, a loop) is something only a run can tell, and what Python or pytest would refuse
    (a mark plus a list, a tuple as the final value) is no set of marks: both stop the discovery with the line."""

    def __init__(self, reader: MarkReader):
        self.reader = reader

    def _unreadable(self, node: ast.AST, why: str) -> DiscoveryError:
        return DiscoveryError(
            f"{self.reader.rel}:{getattr(node, 'lineno', 0)}: pytestmark cannot be read without running it: {why}")

    def marks(self, body: list[ast.stmt], outer: Callable[[], _MarkValue | None]) -> _Marks:
        value = self.value(body, outer)
        if value is None:
            return _Marks()
        if value.container is tuple:
            last = next(stmt for stmt in reversed(body) if touches_pytestmark(stmt))
            raise self._unreadable(last, "it ends as a tuple, and pytest takes one mark or a list of marks")
        return self.reader.in_pytestmark(value.items)

    def value(self, body: list[ast.stmt], outer: Callable[[], _MarkValue | None]) -> _MarkValue | None:
        """The value after ``body``; ``outer`` gives the one that a class body reads before it has its own."""
        current: _MarkValue | None = None
        for stmt in body:
            if isinstance(stmt, ast.Assign) and any(_is_pytestmark(t) for t in stmt.targets):
                if any(touches_pytestmark(t) for t in stmt.targets if not _is_pytestmark(t)):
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
                for target in stmt.targets:
                    if _is_pytestmark(target):
                        if current is None:
                            raise self._unreadable(stmt, "'del' of a value that is not set here")
                        current = None
                    elif touches_pytestmark(target):
                        raise self._unreadable(stmt, "one statement deletes from it in two ways")
            elif touches_pytestmark(stmt):
                raise self._unreadable(stmt, "only plain assignments, '+=' and 'del' of marks are read")
        return current

    def _evaluate(self, node: ast.expr, current: _MarkValue | None, outer: Callable[[], _MarkValue | None]) -> _MarkValue:
        node = self.reader.named_mark(node)
        if is_mark(node):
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


class ClassScope:
    """One enclosing class with what it gives to the tests inside; ``kind`` is the one it declares or inherits."""

    def __init__(self, node: ast.ClassDef, name: str, marks: _Marks, kind: str | None, *, unittest: bool):
        self.node = node
        self.name = name
        self.marks = marks
        self.kind = kind
        self.unittest = unittest


def _is_unittest(cls: ast.ClassDef) -> bool:
    return any((_dotted(base) or "").split(".")[-1] in _UNITTEST_BASES for base in cls.bases)


def _has_constructor(cls: ast.ClassDef) -> bool:
    return any(isinstance(s, (ast.FunctionDef, ast.AsyncFunctionDef)) and s.name in ("__init__", "__new__")
               for s in cls.body)


def own_tests(body: list[ast.stmt]) -> list[TestFunction]:
    """The test functions of a body: of several with one name, the last, which Python keeps."""
    kept = {s.name: s for s in body if isinstance(s, (ast.FunctionDef, ast.AsyncFunctionDef))}
    return [s for s in kept.values() if s.name.startswith("test")]


def _test_methods(lineage: list[ast.ClassDef]) -> list[tuple[ast.ClassDef, TestFunction]]:
    """The test methods of a class, each with the class of its lineage that declares it."""
    methods: dict[str, tuple[ast.ClassDef, TestFunction]] = {}
    for cls in lineage:
        for method in own_tests(cls.body):
            methods.setdefault(method.name, (cls, method))
    return list(methods.values())


class _Classes:
    """The classes of a module, each with those of the same module that it inherits from (the others are not known)."""

    def __init__(self, tree: ast.Module):
        # by name, the position of the statement and the class; a name that is defined again means the class before it
        self._by_name: dict[str, list[tuple[int, ast.ClassDef]]] = {}
        self.position: dict[ast.ClassDef, int] = {}
        self.qualname: dict[ast.ClassDef, str] = {}
        # each class with the ones that it stands in, the outermost first and itself last; a name may be of several classes
        self.around: dict[ast.ClassDef, tuple[ast.ClassDef, ...]] = {}
        self._lineages: dict[ast.ClassDef, list[ast.ClassDef]] = {}
        for position, stmt in enumerate(tree.body):
            if isinstance(stmt, ast.ClassDef):
                self._by_name.setdefault(stmt.name, []).append((position, stmt))
                self._place(stmt, position, ())

    def _place(self, cls: ast.ClassDef, position: int, outer: tuple[ast.ClassDef, ...]) -> None:
        around = (*outer, cls)
        self.position[cls] = position
        self.around[cls] = around
        self.qualname[cls] = ".".join(c.name for c in around)
        for stmt in cls.body:
            if isinstance(stmt, ast.ClassDef):
                self._place(stmt, position, around)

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


class FileDiscovery:
    def __init__(self, rel: str, tree: ast.Module, framework: str | None):
        self.rel = rel
        self.framework = framework
        self.tree = tree
        self.tests: list[SourceTest] = []
        self.reader = MarkReader(rel, tree)
        self.pytestmarks = PytestmarkReader(self.reader)
        self.classes = _Classes(tree)
        self.module_marks = _Marks()
        self._class_marks: dict[ast.ClassDef, _Marks] = {}
        self._listed: set[TestFunction] = set()

    def run(self) -> list[SourceTest]:
        self.module_marks = self.pytestmarks.marks(self.tree.body, lambda: None)
        if len(self.module_marks.kinds) > 1:
            raise DiscoveryError(f"{self.rel}: pytestmark declares the kind {len(self.module_marks.kinds)} times "
                                 f"({', '.join(self.module_marks.kinds)}), and the tests of a module have one")
        module_tests = own_tests(self.tree.body)
        for stmt in self.tree.body:
            if stmt in module_tests:
                self._add(stmt, None, [])
            elif isinstance(stmt, ast.ClassDef):
                self._class(stmt, [])
        self._uncollected_contracts()
        self._refuse_unread_names()
        return self.tests

    def _marks_of(self, cls: ast.ClassDef) -> _Marks:
        """What the decorators and ``pytestmark`` of one class say; its body reads the names of the module as they are then."""
        known = self._class_marks.get(cls)
        if known is None:
            own = self.reader.on_class(cls)
            module = self.tree.body[:self.classes.position[cls]]
            level = self.pytestmarks.marks(cls.body, lambda: self.pytestmarks.value(module, lambda: None))
            if level.kinds:
                raise DiscoveryError(f"{self.rel}:{cls.lineno}: the class {cls.name} has the kind in its pytestmark: write "
                                     "@veridger_kind(...) above it")
            known = _Marks(skipped=own.skipped or level.skipped, unittest_skipped=own.unittest_skipped, kinds=own.kinds)
            self._class_marks[cls] = known
        return known

    def _class(self, cls: ast.ClassDef, scopes: list[ClassScope]) -> None:
        lineage = self.classes.lineage(cls)
        unittest = any(_is_unittest(c) for c in lineage) or any(s.unittest for s in scopes)
        if not unittest and (not cls.name.startswith("Test") or any(_has_constructor(c) for c in lineage)):
            return
        inner = [*scopes, self._scope(cls, unittest=unittest)]
        for owner, method in _test_methods(lineage):
            self._add(method, owner, inner)
        for stmt in cls.body:
            if isinstance(stmt, ast.ClassDef):
                self._class(stmt, inner)

    def _scope(self, cls: ast.ClassDef, *, unittest: bool) -> ClassScope:
        """A class has the marks of its bases too, and the kind of the nearest one that has any."""
        inherited = [self._marks_of(c) for c in self.classes.lineage(cls)]
        marks = _Marks(skipped=any(m.skipped for m in inherited), unittest_skipped=any(m.unittest_skipped for m in inherited))
        kind = next((m.kinds[0] for m in inherited if m.kinds), None)
        return ClassScope(cls, self.classes.qualname[cls], marks, kind, unittest=unittest)

    def _uncollected_contracts(self) -> None:
        """Lists the tests with a number in the classes that pytest does not collect here, because classes of other modules
        run them. Their kind is the one declared here, else the one of their number, since the class that runs them has it."""
        for cls in self.classes.position:
            for method in own_tests(cls.body):
                if method in self._listed:
                    continue
                case_ids = self.reader.on_function(method).case_ids
                if case_ids:
                    scopes = [self._scope(c, unittest=_is_unittest(c)) for c in self.classes.around[cls]]
                    if scopes[0].kind is None and not self.module_marks.kinds:
                        scopes[0].kind = veridger_sdk.kind_of_case_id(case_ids[0])
                    self._add(method, cls, scopes)

    def _refuse_unread_names(self) -> None:
        """Refuses a use of the SDK that nothing above has read, because the numbers or the kind in it would be lost. What the
        body of a function does with it, but for the decorators of a function that is made there, declares nothing."""
        pending: list[tuple[ast.AST, bool, bool]] = [(self.tree, False, False)]
        while pending:
            node, in_function, in_test = pending.pop()
            if isinstance(node, ast.ImportFrom | ast.Import):
                renamed = next((a.name for a in node.names if a.name in _SDK_NAMES and a.asname not in (None, a.name)), None)
                if renamed is not None:
                    raise DiscoveryError(f"{self.rel}:{node.lineno}: {renamed} must keep its name, because its calls are read in "
                                         "the source")
                continue
            if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
                decorators = [] if in_test else node.decorator_list
                pending.extend((decorator, False, False) for decorator in decorators)
                is_function = not isinstance(node, ast.ClassDef)
                inside = (in_function or is_function, in_test or (is_function and node.name.startswith("test")))
                pending.extend((stmt, *inside) for stmt in node.body)
                continue
            if isinstance(node, ast.expr) and not in_function and _last_name(node) in _SDK_NAMES \
                    and node not in self.reader.read_names:
                raise DiscoveryError(f"{self.rel}:{node.lineno}: {_last_name(node)} is used where the discovery cannot read it: "
                                     "write @veridger_case(...) directly above a function of the module or of a class whose name "
                                     "starts with 'test', and veridger_kind(...) above a class or in the pytestmark of the module")
            pending.extend((child, in_function, in_test) for child in ast.iter_child_nodes(node))

    def _add(self, func: TestFunction, owner: ast.ClassDef | None, scopes: list[ClassScope]) -> None:
        self._listed.add(func)
        own = self.reader.on_function(func)
        module_kind = self.module_marks.kinds[0] if self.module_marks.kinds else None
        kind, problems = vp.resolve_kind(self.rel, module_kind, [(s.name, s.kind) for s in scopes])
        place = (*(s.name.rpartition(".")[2] for s in scopes), func.name)
        unittest = bool(scopes) and scopes[-1].unittest
        owner_name = None if owner is None else self.classes.qualname[owner]
        self.tests.append(SourceTest(
            vp.Declaration(
                name=".".join(p for p in (vp.module_name(self.rel), owner_name, func.name) if p),
                case_ids=own.case_ids,
                kind=kind,
                framework=self.framework or ("unittest" if unittest else vp.DEFAULT_FRAMEWORK),
                path=self.rel,
                disabled=(self.module_marks.skipped or own.skipped or own.unittest_skipped
                          or any(s.marks.skipped for s in scopes) or bool(scopes) and scopes[-1].marks.unittest_skipped),
                part=".".join(place),
                problems=problems,
            ), place))


def relative_to_root(path: Path, root: Path) -> str:
    """The path of a file that is given below ``root``, as the names of its tests hold it. A file outside the root is refused: its
    name alone would be the same as that of another file elsewhere, and no run names its tests so."""
    try:
        relative = Path(os.path.abspath(path)).relative_to(root).as_posix()
    except ValueError:
        raise DiscoveryError(f"{path}: the file is outside the project root {root}") from None
    return vp.relative_path(relative) or path.name


def checked_path(raw: str, label: str) -> Path:
    """The absolute path of ``raw`` (``vp.validate_user_path``) with every existing folder above it a plain folder."""
    try:
        path = vp.validate_user_path(raw, label)
        vp.reject_links_along_ancestors(path.parent)
    except OSError as refused:
        raise DiscoveryError(f"invalid {label}: {refused}") from refused
    return path


def checked_root(raw: str) -> Path:
    """``--root``: an existing plain folder whose folders above are plain too, never reached through a link."""
    root = checked_path(raw, "--root")
    st = vp.lstat_or_none(root)
    if st is None or vp.is_link_or_reparse(st) or not stat.S_ISDIR(st.st_mode):
        raise DiscoveryError(f"invalid --root: not a plain directory: {raw}")
    return root


def _read_plain_file(path: Path, rel: str) -> bytes:
    try:
        return vp.read_plain_file(path)
    except FileNotFoundError as missing:
        raise DiscoveryError(f"{rel}: the file does not exist") from missing
    except OSError as refused:
        raise DiscoveryError(f"{rel}: {refused}") from refused


def read_source(path: Path, rel: str) -> str:
    try:
        return _read_plain_file(path, rel).decode("utf-8-sig")
    except UnicodeDecodeError as not_utf8:
        raise DiscoveryError(f"{rel}: not UTF-8 text") from not_utf8


def read_tests(path: Path, rel: str, framework: str | None) -> list[SourceTest]:
    """The tests that one file shows, each once for every class that runs it; ``rel`` is its path below the project root."""
    source = read_source(path, rel)
    try:
        tree = ast.parse(source, filename=rel)
    except SyntaxError as broken:
        raise DiscoveryError(f"{rel}:{broken.lineno or 0}: Python cannot parse it ({broken.msg})") from broken
    return FileDiscovery(rel, tree, framework).run()


def discover_files(files: list[Path], root: Path, framework: str | None) -> list[vp.DeclaredTest]:
    """The tests of ``files`` in the order they come first. Raises when what they declare has a problem, with all of them."""
    declared = vp.DeclaredTests()
    for path in files:
        for test in read_tests(path, relative_to_root(path, root), framework):
            declared.add(test.declaration)
    declared.require_no_problems(with_manifest=True)
    return declared.tests


def run(argv: list[str]) -> int:
    out = None
    root = None
    framework = None
    suite = None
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
        elif arg.startswith("--suite="):
            suite = vp.setting_name(arg[len("--suite="):], "suite")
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
    root_path = checked_root(root)
    if files_from:
        listing = checked_path(files_from, "--files-from")
        try:
            text = _read_plain_file(listing, files_from).decode("utf-8-sig")
        except UnicodeDecodeError as not_utf8:
            raise DiscoveryError(f"{files_from}: not UTF-8 text") from not_utf8
        inputs.extend(line for line in re.split(r"\r\n|\r|\n", text) if line.strip())
    if files0_from:
        inputs.extend(nul_separated_list(files0_from))
    if not inputs:
        raise DiscoveryError("at least one test file is required")
    tests = discover_files([checked_path(p, "test file") for p in inputs], root_path, framework)
    header = vp.format_header_line(tool, vp.DEFAULT_TOOL_VERSION, suite=suite or framework or vp.DEFAULT_FRAMEWORK)
    vp.write_ndjson_atomically(out, [header, *(vp.format_test_line(test) for test in tests)])
    return len(tests)


def nul_separated_list(list_path: str) -> list[str]:
    """The paths of a list that a program writes: UTF-8, each path ended by a NUL byte and taken exactly as written, so a
    name with a line break or a space at either end arrives as it is. An empty entry is skipped; bytes that are not UTF-8
    are refused."""
    listing = checked_path(list_path, "--files0-from")
    try:
        text = _read_plain_file(listing, list_path).decode("utf-8")
    except UnicodeDecodeError as not_utf8:
        raise DiscoveryError(f"{list_path}: not UTF-8 text") from not_utf8
    return [entry for entry in text.split("\0") if entry]


def main() -> int:
    try:
        count = run(sys.argv[1:])
    except (OSError, RuntimeError, ValueError) as refused:
        sys.stderr.write(f"veridger-discover: {refused}\n")
        return 2
    sys.stdout.write(f"{count}\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
