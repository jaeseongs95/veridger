# SPDX-License-Identifier: AGPL-3.0-or-later
"""Unit and integration tests for the Veridger file-only pytest adapter."""

from __future__ import annotations

import contextlib
import importlib.util
import io
import itertools
import json
import os
import re
import shutil
import subprocess
import sys
from collections.abc import Callable, Iterable
from concurrent.futures import ThreadPoolExecutor
from functools import partial
from pathlib import Path
from types import SimpleNamespace
from typing import Any

import pytest
from packaging.specifiers import SpecifierSet

ADAPTER_DIR = Path(__file__).resolve().parent.parent
if str(ADAPTER_DIR) not in sys.path:
    sys.path.insert(0, str(ADAPTER_DIR))

import veridger_discover as vd
import veridger_pytest as vp
import veridger_sdk
from veridger_sdk import veridger_case, veridger_kind

pytestmark = veridger_kind("UNIT")

# the version of the package (pyproject.toml), which the release raises: the adapter and its SDK name the same one
[PACKAGE_VERSION] = re.findall(r'(?m)^version = "(.+)"$', (ADAPTER_DIR / "pyproject.toml").read_text(encoding="utf-8"))

# the contract vectors that the Java and JavaScript producers and the server share
VECTORS = json.loads((ADAPTER_DIR.parent / "contract" / "manifest-vectors.json").read_text(encoding="utf-8"))

SDK_IMPORT = "from veridger_sdk import veridger_case, veridger_kind\n\n"
UNIT_MODULE = f'{SDK_IMPORT}pytestmark = veridger_kind("UNIT")\n\n\n'
FINISHED = SimpleNamespace(option=SimpleNamespace(collectonly=False))


def _case(number: int, kind: str = "UNIT") -> str:
    return f"SHOP-TC-{kind}-{number:04d}"


def _read_ndjson(path: Path) -> list[dict[str, Any]]:
    text = path.read_text(encoding="utf-8")
    assert text.endswith("\n")
    assert "\r\n" not in text
    return [json.loads(line) for line in text.splitlines() if line.strip()]


def _write(root: Path, relative: str, source: str) -> Path:
    file = root / relative
    file.parent.mkdir(parents=True, exist_ok=True)
    file.write_text(source, encoding="utf-8")
    return file


def _run_pytest(root: Path, *args: str, env: dict[str, str] | None = None) -> subprocess.CompletedProcess[str]:
    """Runs pytest with the plugin in the folder ``root``, in a process of its own: what a run loads and sets stays in its
    process, so a second run there would not be the one that a user starts. Runs that do not need each other go through
    ``_at_once``."""
    variables = {key: value for key, value in os.environ.items() if not key.startswith(("VERIDGER_", "PYTEST_"))}
    variables |= {"PYTHONPATH": str(ADAPTER_DIR), "PYTHONIOENCODING": "utf-8", **(env or {})}
    return subprocess.run(
        [sys.executable, "-B", "-m", "pytest", "-p", "veridger_pytest", "-p", "no:cacheprovider", f"--rootdir={root}",
         "--import-mode=importlib", *args],
        cwd=str(root), env=variables, capture_output=True, encoding="utf-8", errors="replace", check=False, stdin=subprocess.DEVNULL,
    )


def _run_discover(root: Path, *args: str, script: str = "veridger_discover.py") -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        [sys.executable, "-I", "-B", str(ADAPTER_DIR / script), *args],
        cwd=str(root), capture_output=True, encoding="utf-8", errors="replace", check=False, stdin=subprocess.DEVNULL,
    )


def _at_once(calls: Iterable[Callable[[], Any]]) -> list[Any]:
    """The answers of calls that each wait for a child process, in the order of the calls. A few of them run at the same time,
    so no two may write the same file."""
    with ThreadPoolExecutor(max_workers=min(4, os.cpu_count() or 1)) as pool:
        answers = [pool.submit(call) for call in calls]
    return [answer.result() for answer in answers]


class Outcome:
    """What a run of pytest that was told to write both files wrote (None for a file that is not there), said and answered."""

    def __init__(self, proc: subprocess.CompletedProcess[str], manifest: list[dict[str, Any]] | None,
                 results: list[dict[str, Any]] | None):
        self.returncode = proc.returncode
        self.stdout = proc.stdout
        self.stderr = proc.stderr
        self.header = manifest[0] if manifest else None
        self.tests = None if manifest is None else _keyed(manifest[1:], "name")
        self.results = None if results is None else _keyed(results[1:], "case_id")

    @property
    def outcomes(self) -> dict[str, str]:
        assert self.results is not None, self.stdout + self.stderr
        return {case_id: row["outcome"] for case_id, row in self.results.items()}

    @property
    def kept(self) -> dict[str, dict[str, Any]]:
        assert self.tests is not None, self.stdout + self.stderr
        return self.tests


def _require_tools(*modules: str) -> None:
    """Fails the test when a tool that it runs is not there: a skipped test would look like a checked one."""
    missing = [module for module in modules if importlib.util.find_spec(module) is None]
    if missing:
        pytest.fail(f"{sys.executable} has no {', '.join(missing)}; install the tools of these tests with "
                    "python -m pip install --require-hashes -r .github/scripts/pytest-requirements.txt")


def _keyed(rows: list[dict[str, Any]], key: str) -> dict[str, dict[str, Any]]:
    keyed = {row[key]: row for row in rows}
    assert len(keyed) == len(rows), f"one line for each {key}"
    return keyed


def _run(root: Path, *args: str, env: dict[str, str] | None = None, out_folder: str = "out") -> Outcome:
    """A run that writes both files, to ``out_folder``: runs of one folder at the same time need one each."""
    manifest_out, results_out = root / out_folder / "m.ndjson", root / out_folder / "r.ndjson"
    for out in (manifest_out, results_out):
        out.unlink(missing_ok=True)
    proc = _run_pytest(root, f"--veridger-manifest={manifest_out}", f"--veridger-results={results_out}", *args, env=env)
    assert "INTERNALERROR" not in proc.stdout + proc.stderr, proc.stdout + proc.stderr
    return Outcome(proc, *(_read_ndjson(out) if out.exists() else None for out in (manifest_out, results_out)))


def _static_tests(root: Path, *files: Path) -> dict[str, dict[str, Any]]:
    """What the static discovery writes for ``files``."""
    out = root / "static-tests.ndjson"
    vd.run([f"--out={out}", f"--root={root}", *(str(f) for f in files)])
    return _keyed(_read_ndjson(out)[1:], "name")


def _collect_runtime_and_static(root: Path, *files: Path) -> tuple[dict[str, dict[str, Any]], dict[str, dict[str, Any]]]:
    """The tests of a run that only collects, and those of the static discovery in a process of its own."""
    runtime_out, static_out = root / "runtime.ndjson", root / "static.ndjson"
    names = [str(f) for f in files]
    collected = _run_pytest(root, "--collect-only", "-q", f"--veridger-manifest={runtime_out}", *names)
    discovered = _run_discover(root, f"--out={static_out}", f"--root={root}", *names)
    assert collected.returncode == 0, collected.stdout + collected.stderr
    assert discovered.returncode == 0, discovered.stdout + discovered.stderr
    return _keyed(_read_ndjson(runtime_out)[1:], "name"), _keyed(_read_ndjson(static_out)[1:], "name")


def _expand(value: Any) -> Any:
    """The text of a text value of the vectors."""
    if not isinstance(value, dict):
        return value
    return value.get("before", "") + value["repeat"] * value["count"] + value.get("then", "")


def _link_or_junction(link: Path, target: Path) -> None:
    """Links ``link`` to the folder ``target``: a symbolic link, or a junction where the user may make no symbolic link."""
    try:
        os.symlink(target, link, target_is_directory=True)
    except OSError as refused:
        # ERROR_PRIVILEGE_NOT_HELD: the one refusal that a junction gets around
        if getattr(refused, "winerror", None) != 1314:
            raise
        import _winapi

        _winapi.CreateJunction(str(target), str(link))


def _plugin(root: Path, **settings: Any) -> vp.VeridgerPytestPlugin:
    outputs = {"manifest_out": None, "results_out": str(root / "r.ndjson")}
    return vp.VeridgerPytestPlugin(project_root=root, **(outputs | settings))


def _report(nodeid: str, when: str, outcome: str, text: str | None = None, duration: float = 0.0, **more: Any) -> SimpleNamespace:
    return SimpleNamespace(nodeid=nodeid, when=when, outcome=outcome, duration=duration, longreprtext=text, **more)


def _finish(plugin: vp.VeridgerPytestPlugin) -> int:
    """Ends the session of a plugin; answers the exit status of the run, whose tests all passed."""
    session = SimpleNamespace(config=FINISHED, exitstatus=0)
    plugin.pytest_sessionfinish(session)
    return int(session.exitstatus)


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6859")
def test_the_sdk_takes_the_numbers_and_the_kinds_of_the_contract_and_refuses_everything_else() -> None:
    assert veridger_sdk.SDK_VERSION == vp.DEFAULT_TOOL_VERSION == PACKAGE_VERSION

    def target() -> None:
        pass

    for entry in VECTORS["caseIds"]["valid"]:
        def numbered() -> None:
            pass

        assert veridger_sdk.veridger_case(*entry["ids"])(numbered) is numbered, entry["name"]
        assert veridger_sdk.case_ids_of(numbered) == tuple(entry["ids"]), entry["name"]
    for entry in VECTORS["caseIds"]["invalid"]:
        with pytest.raises((TypeError, ValueError), match="@veridger_case"):
            veridger_sdk.veridger_case(*entry["ids"])
    for entry in VECTORS["caseIds"]["invalidValues"]:
        with pytest.raises(TypeError, match="SHOP-TC-UNIT-0001"):
            veridger_sdk.veridger_case(entry["value"])
    many = [_case(number) for number in range(1, 202)]
    assert veridger_sdk.case_ids_of(veridger_sdk.veridger_case(*many)(target)) == tuple(many)
    with pytest.raises(TypeError, match="written twice on target"):
        veridger_sdk.veridger_case(_case(1))(target)

    # the ways of earlier versions, and the decorator without its numbers, say what to write
    earlier: Any = veridger_sdk.veridger_case
    for fields in ({"test_ref": "cart.adds"}, {"kind": "UNIT"}, {"title": "Adds", "tags": ["fast"]}):
        with pytest.raises(TypeError, match=rf"no named arguments \({', '.join(sorted(fields))}\).*SHOP-TC-UNIT-0001"):
            earlier(**fields)
        with pytest.raises(TypeError, match="no named arguments"):
            earlier(_case(1), **fields)
    with pytest.raises(TypeError, match="SHOP-TC-UNIT-0001.*type function"):
        earlier(target)

    marked = type("Marked", (), {})
    with pytest.raises(TypeError, match="not on the class Marked"):
        earlier(_case(1))(marked)
    for kind in VECTORS["kinds"]["valid"]:
        declared = type("Declared", (), {})
        inherits = type("Inherits", (declared,), {})
        assert veridger_sdk.veridger_kind(kind)(declared) is declared
        assert (veridger_sdk.kind_of(declared), veridger_sdk.kind_of(inherits)) == (kind, kind)
    assert veridger_sdk.kind_of(marked) is None
    for wrong in (*VECTORS["kinds"]["invalid"], None, 1, ["UNIT"]):
        untyped: Any = wrong
        with pytest.raises((TypeError, ValueError), match="veridger_kind"):
            veridger_sdk.veridger_kind(untyped)
    on_function: Any = veridger_sdk.veridger_kind("UNIT")
    with pytest.raises(TypeError, match="belongs on a test class.*not on target"):
        on_function(target)
    on_function(marked)
    with pytest.raises(TypeError, match="twice on the class Marked"):
        on_function(marked)


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6860")
def test_names_paths_messages_suites_and_limits_follow_the_contract_vectors() -> None:
    for entry in VECTORS["names"]["cases"]:
        assert vp.display_name(_expand(entry["input"]) or "") == _expand(entry["expect"]), entry["name"]
    for entry in VECTORS["paths"]["cases"]:
        assert vp.sanitize_path(_expand(entry["input"])) == _expand(entry["expect"]), entry["name"]
    for entry in VECTORS["messages"]["cases"]:
        assert vp.sanitize_message(_expand(entry["input"])) == _expand(entry["expect"]), entry["name"]
    for suite in VECTORS["suites"]["valid"]:
        assert vp.setting_name(suite, "suite") == suite
    for suite in VECTORS["suites"]["invalid"]:
        with pytest.raises(ValueError, match="invalid suite name"):
            vp.setting_name(_expand(suite), "suite")
    for blank in (*VECTORS["suites"]["blank"], None):
        assert vp.setting_name(blank, "suite") is None
    assert VECTORS["limits"] == {
        "formatVersion": vp.FORMAT_VERSION,
        "maxNameBytes": vp.MAX_NAME_BYTES,
        "maxToolChars": vp.MAX_TOOL_CHARS,
        "maxPathChars": vp.MAX_PATH_CHARS,
        "maxFrameworkChars": vp.MAX_FRAMEWORK_CHARS,
        "maxSuiteChars": vp.MAX_SUITE_CHARS,
        "maxMessageChars": vp.MAX_MESSAGE_CHARS,
        "maxPartMessageChars": vp.MAX_PART_MESSAGE_CHARS,
        "maxLineBytes": vp.MAX_LINE_BYTES,
    }
    assert vp.display_name("k" * 600) != vp.display_name("k" * 601), "two long names stay two"
    longest = "f" * vp.MAX_FRAMEWORK_CHARS
    assert vp.sanitize_framework(longest) == longest
    assert vp.sanitize_framework("  ") is None
    for wrong in (longest + "f", "a b", "pytest\nx"):
        with pytest.raises(ValueError, match="invalid framework"):
            vp.sanitize_framework(wrong)


def _run_of(part: str, attempts: list[dict[str, Any]]) -> vp.Run:
    fold = vp.ResultFold()
    for attempt in attempts:
        fold.add_attempt(vp.Outcome(attempt["outcome"]), attempt.get("duration_ms"), attempt.get("message"))
    return fold.to_run(part)


def _result_line(runs: list[vp.Run]) -> dict[str, Any]:
    return json.loads(vp.format_result_line(_case(1), vp.result_of_runs(runs)))


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6861")
def test_the_runs_of_one_test_become_one_result_as_the_contract_vectors_say() -> None:
    combinations = VECTORS["results"]["combinations"]
    assert len(combinations) == 15, "every set of outcomes"
    for entry in combinations:
        for order in (entry["outcomes"], entry["outcomes"][::-1]):
            line = _result_line([_run_of(f"row {i}", [{"outcome": outcome}]) for i, outcome in enumerate(order)])
            assert (line["outcome"], line.get("flaky"), line.get("part_count", 1)) == (entry["expect"], None, len(order)), order
    for entry in VECTORS["results"]["tests"]:
        line = _result_line([_run_of(run["part"], run["attempts"]) for run in entry["runs"]])
        assert line == {"format_version": 3, "kind": "result", "case_id": _case(1), **entry["expect"]}, entry["name"]
    # every part is listed, the failed ones first
    line = _result_line([_run_of(f"row {i}", [{"outcome": "FAIL" if i >= 400 else "PASS"}]) for i in range(450)])
    assert (line["part_count"], len(line["parts"]), line["attempts"]) == (450, 450, 450)
    assert [part["name"] for part in line["parts"][:51]] == [*(f"row {i}" for i in range(400, 450)), "row 0"]
    # parts with the longest texts are listed as long as the server takes the line, and the count tells that others are left out
    widest = [_run_of(f"{i}" + '"' * 505, [{"outcome": "FAIL", "message": "\U0001F600" * 3000}]) for i in range(900)]
    text = vp.format_result_line(_case(1), vp.result_of_runs(widest))
    assert vp.MAX_LINE_BYTES - 8 * 1024 < len(text.encode("utf-8")) <= vp.MAX_LINE_BYTES
    assert json.loads(text)["part_count"] == 900
    assert len(json.loads(text)["parts"][0]["message"]) == vp.MAX_PART_MESSAGE_CHARS


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6862")
def test_an_attempt_without_an_outcome_of_the_files_is_refused_and_changes_nothing() -> None:
    fold: Any = vp.ResultFold()
    for _ in range(2):
        with pytest.raises(ValueError, match="invalid outcome: passed"):
            fold.add_attempt("passed")
        fold.add_attempt(vp.Outcome.ERROR)
    run = fold.to_run("row")
    assert (run.outcome, run.attempts) == (vp.Outcome.ERROR, 2)


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6863")
def test_the_tests_link_as_many_numbers_as_they_have() -> None:
    def declare(groups: list[dict[str, int]]) -> None:
        declared, number = vp.DeclaredTests(), itertools.count(1)
        for group in groups:
            for _ in range(group["tests"]):
                case_ids = [_case(next(number)) for _ in range(group["caseIdsEach"])]
                declared.add(vp.Declaration(name=f"test of {case_ids[0]}", case_ids=case_ids, kind="UNIT", framework="pytest",
                                            path=None, disabled=False, part=""))

    for entry in VECTORS["linkedCases"]["accepted"]:
        declare(entry["groups"])


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6864")
def test_safe_atomic_writer_rejects_unc_reserved_names_and_links(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    for bad in [
        "",
        "\\\\host\\share\\out.ndjson",
        "\\/host/share/out.ndjson",
        "/\\host/share/out.ndjson",
        "//host/share/out.ndjson",
        "\\\\?\\C:\\out.ndjson",
        "C:relative.ndjson",
        str(tmp_path / "NUL"),
        str(tmp_path / "NUL .ndjson"),
        str(tmp_path / "COM1.ndjson"),
        str(tmp_path / "LPT1."),
        str(tmp_path / "CONIN$"),
        str(tmp_path / "conout$.ndjson"),
        str(tmp_path / "COM0"),
        str(tmp_path / "lpt0.txt"),
        str(tmp_path / "COM\u00b9.ndjson"),
        str(tmp_path / "LPT\u00b3"),
        str(tmp_path / "NUL:stream"),
        str(tmp_path / "out.ndjson:hidden"),
        str(tmp_path / "out.ndjson:$DATA"),
        str(tmp_path / "dir:stream" / "out.ndjson"),
        "dir:stream/../out.ndjson",
        str(tmp_path / "dir:stream" / ".." / "out.ndjson"),
        "\\??\\C:\\out.ndjson",
        "/??/UNC/host/share/out.ndjson",
    ]:
        with pytest.raises(OSError):
            vp.validate_output_path(bad)
    assert vp.validate_output_path(str(tmp_path / "COM10.ndjson")).name == "COM10.ndjson"
    assert vp.validate_output_path(str(tmp_path / "CONINx.ndjson")).name == "CONINx.ndjson"

    real_dir = tmp_path / "real"
    real_dir.mkdir()
    link_dir = tmp_path / "linked"
    _link_or_junction(link_dir, real_dir)

    with pytest.raises(OSError):
        vp.write_ndjson_atomically(str(link_dir / "escaped.ndjson"), [vp.format_header_line()])
    assert not (real_dir / "escaped.ndjson").exists()
    # a parent-directory segment that steps back out of the link is refused, though the normalized path holds no link
    with pytest.raises(OSError, match="step back out"):
        vp.validate_output_path(f"{link_dir}{os.sep}..{os.sep}stepped.ndjson")
    # a root-relative path with a leading separator resolves against the drive root even when os.path.isabs returns False
    _drive, link_rest = os.path.splitdrive(str(link_dir))
    monkeypatch.chdir(tmp_path)
    monkeypatch.setattr(vp.os.path, "isabs", lambda _p: False)
    with pytest.raises(OSError, match="step back out"):
        vp.validate_output_path(f"{link_rest}{os.sep}..{os.sep}stepped.ndjson")
    monkeypatch.undo()
    assert vp.validate_output_path(str(tmp_path / "nested" / ".." / "plain.ndjson")) == tmp_path / "plain.ndjson"


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6865")
def test_a_real_run_and_collect_only_write_the_tests_the_results_and_the_count_of_tests_without_a_number(tmp_path: Path) -> None:
    ran = tmp_path / "ran.txt"
    _write(tmp_path, "pkg/test_sample.py", f"""\
import pytest
from pathlib import Path
from veridger_sdk import veridger_case, veridger_kind

pytestmark = [pytest.mark.filterwarnings("default"), veridger_kind("INT")]


@pytest.fixture
def broken_fixture():
    raise RuntimeError('setup boom')


@veridger_case("SHOP-TC-INT-0001")
def test_pass():
    Path({str(ran)!r}).write_text('ran', encoding='utf-8')


@veridger_case("SHOP-TC-INT-0002", "SHOP-TC-INT-0003")
def test_fail():
    assert 1 == 2, 'mismatch ACME-I-0044'


@veridger_case("SHOP-TC-INT-0004")
def test_setup_error(broken_fixture):
    pass


@pytest.mark.skip(reason='disabled in source')
@veridger_case("SHOP-TC-INT-0005")
def test_disabled():
    assert False


@pytest.mark.skipif(condition=True, reason='static skipif')
@veridger_case("SHOP-TC-INT-0006")
def test_static_skipif():
    assert False


@veridger_case("SHOP-TC-INT-0007")
def test_runtime_skip():
    pytest.skip('missing env')


@pytest.mark.parametrize('val', [1, 2, 3])
@veridger_case("SHOP-TC-INT-0008")
def test_param(val):
    assert val != 2


def test_without_a_number():
    assert False, 'still fails the run'
""")
    collected = _run(tmp_path, "--collect-only")
    assert collected.returncode == 0, collected.stdout + collected.stderr
    assert not ran.exists(), "--collect-only must not execute tests"
    assert collected.results is None, "--collect-only must not emit a results file"
    assert collected.header == {"format_version": 3, "kind": "header", "tool": "veridger-pytest-plugin",
                                "tool_version": PACKAGE_VERSION, "suite": "pytest"}
    assert collected.kept["pkg.test_sample.test_pass"] == {
        "format_version": 3, "kind": "test", "name": "pkg.test_sample.test_pass", "case_kind": "INT",
        "case_ids": ["SHOP-TC-INT-0001"], "framework": "pytest", "path": "pkg/test_sample.py"}
    assert {name.rpartition(".")[2] for name, row in collected.kept.items() if row.get("disabled")} == {
        "test_disabled", "test_static_skipif"}
    assert collected.kept["pkg.test_sample.test_without_a_number"]["case_ids"] == []
    assert len(collected.kept) == 8, "the rows of a parametrized test are one test"

    run = _run(tmp_path)
    assert run.returncode == 1, run.stdout + run.stderr
    assert ran.exists()
    assert run.tests == collected.tests
    assert run.outcomes == {_case(1, "INT"): "PASS", _case(2, "INT"): "FAIL", _case(3, "INT"): "FAIL", _case(4, "INT"): "ERROR",
                            _case(7, "INT"): "SKIP", _case(8, "INT"): "FAIL"}, "a test that the source disables has no result"
    assert run.results is not None
    assert run.results[_case(2, "INT")]["message"] == "AssertionError: mismatch [id]"
    assert run.results[_case(7, "INT")]["message"] == "missing env"
    rows = run.results[_case(8, "INT")]
    assert (rows["part_count"], rows["attempts"], rows.get("flaky")) == (3, 3, None)
    assert [(part["name"], part["outcome"]) for part in rows["parts"]] == [
        ("test_param[2]", "FAIL"), ("test_param[1]", "PASS"), ("test_param[3]", "PASS")]
    assert "1 of 8 tests have no test case number, so no result is recorded for them" in run.stderr


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6866")
def test_the_sources_of_the_contract_vectors_give_the_same_tests_in_a_run_and_in_the_static_discovery(tmp_path: Path) -> None:
    entries = VECTORS["sources"]["python"]
    assert entries
    calls = []
    for i, entry in enumerate(entries):
        root = tmp_path / f"vector-{i}"
        calls.append(partial(_collect_runtime_and_static, root,
                             *[_write(root, file["path"], file["source"]) for file in entry["files"]]))
    for entry, found in zip(entries, _at_once(calls), strict=True):
        expected = [(test["name"], test["kind"], test["caseIds"]) for test in entry["tests"]]
        for rows in found:
            assert [(row["name"], row["case_kind"], row["case_ids"]) for row in rows.values()] == expected, entry["name"]


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6867")
def test_what_the_contract_refuses_is_refused_with_every_place_named_and_nothing_is_written(tmp_path: Path) -> None:
    refused = VECTORS["sources"]["refused"]
    at_import, both, static_only = refused["pythonAtImport"], refused["python"], refused["pythonStaticOnly"]
    assert at_import and both and static_only
    entries = [*at_import, *both, *static_only]
    for i, entry in enumerate(entries):
        root = tmp_path / f"refused-{i}"
        files = [_write(root, file["path"], file["source"]) for file in entry["files"]]
        out = root / "static.ndjson"
        with pytest.raises(ValueError) as told:
            vd.run([f"--out={out}", f"--root={root}", *(str(f) for f in files)])
        assert all(mention in str(told.value) for mention in entry["mentions"]), (entry["why"], str(told.value))
        assert not out.exists(), entry["why"]

    runs = _at_once(partial(_run, tmp_path / f"refused-{i}") for i in range(len(entries)))
    for entry, run in zip(entries, runs, strict=True):
        if entry in static_only:
            assert (run.returncode, run.tests is not None) == (0, True), entry["why"]
            continue
        assert (run.tests, run.results) == (None, None), entry["why"]
        if entry in both:
            # every test passed, and the exit status still tells that there is no manifest
            assert run.returncode == 4, (entry["why"], run.stdout, run.stderr)
            assert " passed" in run.stdout and " failed" not in run.stdout, entry["why"]
            assert all(mention in run.stderr for mention in entry["mentions"]), (entry["why"], run.stderr)
        else:
            assert run.returncode == 2, (entry["why"], run.stdout, run.stderr)
            assert all(mention in run.stdout for mention in entry["mentions"]), (entry["why"], run.stdout)


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6868")
def test_a_test_belongs_to_the_module_and_the_class_that_declare_it_wherever_it_runs(tmp_path: Path) -> None:
    contracts = _write(tmp_path, "pkg/contracts.py", f"""{SDK_IMPORT}
class StoreContract:
    size = 1

    @veridger_case("SHOP-TC-INT-0001")
    def test_round_trips(self):
        assert self.size

    def test_unnumbered(self):
        pass
""")
    shared = _write(tmp_path, "pkg/shared.py", f"""{SDK_IMPORT}pytestmark = veridger_kind("INT")


@veridger_case("SHOP-TC-INT-0002")
def test_shared():
    pass
""")
    disk = _write(tmp_path, "pkg/test_disk.py", f"""{SDK_IMPORT}from pkg.contracts import StoreContract
from pkg.shared import test_shared

pytestmark = veridger_kind("INT")


class TestStore(StoreContract):
    pass


class TestEmpty(StoreContract):
    size = 0


class TestOwn(StoreContract):
    @veridger_case("SHOP-TC-INT-0003")
    def test_round_trips(self):
        pass
""")
    memory = _write(tmp_path, "pkg/test_memory.py", f"""{SDK_IMPORT}from pkg.contracts import StoreContract
from pkg.shared import test_shared

pytestmark = veridger_kind("INT")


@veridger_kind("INT")
class TestStore(StoreContract):
    pass
""")
    run = _run(tmp_path, env={"PYTHONPATH": f"{ADAPTER_DIR}{os.pathsep}{tmp_path}"})
    assert run.returncode == 1, run.stdout + run.stderr
    assert {name: (row["case_ids"], row["path"]) for name, row in run.kept.items()} == {
        "pkg.contracts.StoreContract.test_round_trips": ([_case(1, "INT")], "pkg/contracts.py"),
        "pkg.contracts.StoreContract.test_unnumbered": ([], "pkg/contracts.py"),
        "pkg.shared.test_shared": ([_case(2, "INT")], "pkg/shared.py"),
        "pkg.test_disk.TestOwn.test_round_trips": ([_case(3, "INT")], "pkg/test_disk.py"),
    }
    assert run.outcomes == {_case(1, "INT"): "FAIL", _case(2, "INT"): "PASS", _case(3, "INT"): "PASS"}
    assert run.results is not None
    # two classes of one name in two files are two parts
    assert {part["name"]: part["outcome"] for part in run.results[_case(1, "INT")]["parts"]} == {
        "pkg/test_disk.py::TestStore::test_round_trips": "PASS", "pkg/test_disk.py::TestEmpty::test_round_trips": "FAIL",
        "pkg/test_memory.py::TestStore::test_round_trips": "PASS"}
    # the static discovery sees the numbers where they are written, under the same names and with the same kind
    statics = _static_tests(tmp_path, contracts, shared, disk, memory)
    assert statics == {name: row for name, row in run.kept.items() if row["case_ids"]}


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6869")
def test_a_run_of_unittest_nested_and_factory_made_classes(tmp_path: Path) -> None:
    suite = _write(tmp_path, "test_classes.py", f"""import unittest
{SDK_IMPORT}
@veridger_kind("UNIT")
class AccountTests(unittest.TestCase):
    @veridger_case("SHOP-TC-UNIT-0001")
    def test_opens(self):
        pass

    @unittest.skip("later")
    @veridger_case("SHOP-TC-UNIT-0002")
    def test_closes(self):
        pass


@veridger_kind("UNIT")
class TestOuter:
    class TestInner:
        @veridger_kind("UNIT")
        class TestDeep:
            @veridger_case("SHOP-TC-UNIT-0003")
            def test_deep(self):
                pass


class TestWithInit:
    def __init__(self):
        pass

    def test_never_collected(self):
        pass


def test_inside_a_docstring_is_no_test():
    \"\"\"
    def test_ghost(): pass
    \"\"\"
    def test_nested_helper():
        pass


pytestmark = veridger_kind("UNIT")
""")
    runtime, static = _collect_runtime_and_static(tmp_path, suite)
    assert static == runtime
    assert {name: (row["framework"], row.get("disabled", False)) for name, row in static.items()} == {
        "test_classes.AccountTests.test_opens": ("unittest", False), "test_classes.AccountTests.test_closes": ("unittest", True),
        "test_classes.TestOuter.TestInner.TestDeep.test_deep": ("pytest", False),
        "test_classes.test_inside_a_docstring_is_no_test": ("pytest", False)}

    # classes that a function makes share their declaration: one test with a part for each
    _write(tmp_path, "made/test_made.py", f"""{UNIT_MODULE}def make(expected):
    class Made:
        @veridger_case("SHOP-TC-UNIT-0004")
        def test_made(self):
            assert expected
    return Made


TestOne = make(True)
TestTwo = make(False)
""")
    made = _run(tmp_path, str(tmp_path / "made"))
    assert list(made.kept) == ["made.test_made.make.<locals>.Made.test_made"]
    assert made.results is not None
    assert [(p["name"], p["outcome"]) for p in made.results[_case(4)]["parts"]] == [
        ("TestTwo.test_made", "FAIL"), ("TestOne.test_made", "PASS")]
    with pytest.raises(vd.DiscoveryError, match=r"test_made\.py:8: veridger_case is used where the discovery cannot read it"):
        _static_tests(tmp_path, tmp_path / "made" / "test_made.py")

    # functions that a function makes have names of their own, so their number is on two tests
    _write(tmp_path, "two/test_two.py", f"""{UNIT_MODULE}def make():
    @veridger_case("SHOP-TC-UNIT-0005")
    def check():
        pass
    return check


test_first = make()
test_second = make()
""")
    two = _run(tmp_path, str(tmp_path / "two"))
    assert (two.returncode, two.tests, two.results) == (4, None, None)
    assert "SHOP-TC-UNIT-0005 is on two tests" in two.stderr
    assert "two.test_two.test_first and two.test_two.test_second" in two.stderr


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6870")
def test_a_kind_from_any_other_place_is_refused_and_does_not_touch_a_run_that_writes_results_alone(tmp_path: Path) -> None:
    body = '    @veridger_case("SHOP-TC-UNIT-0001")\n    def test_one(self):\n        pass\n'
    sources = {
        "a mark on a class": (f'import pytest\n{SDK_IMPORT}@pytest.mark.veridger_kind("UNIT")\nclass TestA:\n{body}', "as a mark"),
        "the pytestmark of a class": (f'{SDK_IMPORT}class TestA:\n    pytestmark = veridger_kind("UNIT")\n{body}', "TestA"),
        "a mark on a function": (f'import pytest\n{UNIT_MODULE}@pytest.mark.veridger_kind("UNIT")\n@veridger_case("SHOP-TC-UNIT-0001")\n'
                                 "def test_one():\n    pass\n", "test_one"),
        "two kinds in one pytestmark": (f'{SDK_IMPORT}pytestmark = [veridger_kind("UNIT"), veridger_kind("INT")]\n\n\nclass TestA:\n{body}',
                                        "2 times (UNIT, INT)"),
        "a mark without a kind": (f"import pytest\n{SDK_IMPORT}pytestmark = pytest.mark.veridger_kind()\n\n\nclass TestA:\n{body}", "kind"),
        "a mark with a wrong kind": (f'import pytest\n{SDK_IMPORT}pytestmark = pytest.mark.veridger_kind("unit")\n\n\nclass TestA:\n{body}',
                                     "'unit'"),
    }
    roots = [tmp_path / f"place-{i}" for i in range(len(sources))]
    for root, (source, _) in zip(roots, sources.values(), strict=True):
        _write(root, "test_kind.py", source)
    failing = tmp_path / "failing"
    _write(failing, "test_f.py", "def test_f():\n    assert False\n")
    runs = _at_once(partial(_run, root) for root in [*roots, failing])
    alones = _at_once(partial(_run_pytest, root, f"--veridger-results={root / 'alone.ndjson'}") for root in roots)
    for root, run, alone, (why, (_, mention)) in zip(roots, runs[:-1], alones, sources.items(), strict=True):
        assert (run.returncode, run.tests, run.results) == (4, None, None), (why, run.stdout, run.stderr)
        assert mention in run.stderr and "test_kind.py" in run.stderr, (why, run.stderr)
        with pytest.raises(ValueError, match="kind"):
            _static_tests(root, root / "test_kind.py")

        assert alone.returncode == 0, (why, alone.stdout, alone.stderr)
        assert [row["outcome"] for row in _read_ndjson(root / "alone.ndjson")[1:]] == ["PASS"], why

    # the exit status of a run whose tests fail stays the one of pytest
    run = runs[-1]
    assert (run.returncode, run.tests) == (1, None)
    assert "test_f.py: the kind of its test functions is missing" in run.stderr


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6871")
def test_the_mark_of_the_sdk_is_known_to_pytest_also_in_a_run_that_writes_nothing(tmp_path: Path) -> None:
    _write(tmp_path, "test_strict.py", f"{UNIT_MODULE}def test_one():\n    pass\n")
    proc = _run_pytest(tmp_path, "--strict-markers", "-W", "error")
    assert proc.returncode == 0, proc.stdout + proc.stderr
    assert "veridger" not in proc.stderr


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6872")
def test_a_module_that_cannot_be_collected_is_an_error_of_its_tests_and_one_that_skips_itself_a_skip(tmp_path: Path) -> None:
    _write(tmp_path, "test_broken.py", f"""{UNIT_MODULE}import pytest


@veridger_case("SHOP-TC-UNIT-0001")
def test_never():
    pass


@pytest.mark.skip
@veridger_case("SHOP-TC-UNIT-0002")
def test_off():
    pass


class TestIn:
    @veridger_case("SHOP-TC-UNIT-0003")
    def test_in(self):
        pass


import no_such_module_anywhere
""")
    _write(tmp_path, "test_elsewhere.py", f"""import pytest
{SDK_IMPORT}pytest.skip("not on this system", allow_module_level=True)

pytestmark = veridger_kind("UNIT")


@veridger_case("SHOP-TC-UNIT-0004")
def test_there():
    pass


@pytest.mark.skip
@veridger_case("SHOP-TC-UNIT-0006")
def test_off_there():
    pass
""")
    _write(tmp_path, "test_fine.py", f'{UNIT_MODULE}@veridger_case("SHOP-TC-UNIT-0005")\ndef test_fine():\n    pass\n')
    run = _run(tmp_path, "--continue-on-collection-errors")
    assert run.returncode == 1, run.stdout + run.stderr
    assert run.outcomes == {_case(1): "ERROR", _case(3): "ERROR", _case(4): "SKIP", _case(5): "PASS"}
    assert run.results is not None
    assert run.results[_case(1)] == {"format_version": 3, "kind": "result", "case_id": _case(1), "outcome": "ERROR",
                                     "message": "ModuleNotFoundError: No module named 'no_such_module_anywhere'"}
    assert run.results[_case(4)]["message"] == "not on this system"
    assert run.kept == _static_tests(tmp_path, *sorted(tmp_path.glob("test_*.py"), key=lambda f: f.name != "test_broken.py"))
    # without the option pytest stops, and the results still name the tests of the broken module
    stopped = _run(tmp_path)
    assert (stopped.returncode, stopped.outcomes[_case(1)]) == (2, "ERROR")

    # a file that Python cannot parse shows no tests, so the files would lose them without a word
    unread = tmp_path / "unread"
    _write(unread, "test_syntax.py", "def test_x(:\n    pass\n")
    run = _run(unread)
    assert (run.returncode, run.tests, run.results) == (2, None, None)
    assert "test_syntax.py:1: Python cannot parse it" in run.stderr
    # a broken module whose tests have no number: no result can tell it, so it is said
    silent = tmp_path / "silent"
    _write(silent, "test_s.py", f"{UNIT_MODULE}import no_such_module_anywhere\n\n\ndef test_s():\n    pass\n")
    run = _run(silent)
    assert (run.returncode, run.results, list(run.kept)) == (2, {}, ["test_s.test_s"])
    assert "reaches no test with a number" in run.stderr and "no_such_module_anywhere" in run.stderr


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6873")
def test_a_doctest_is_not_listed_and_a_subtest_never_hides_what_its_test_did(tmp_path: Path) -> None:
    _write(tmp_path, "test_mixed.py", f'''{UNIT_MODULE}import unittest


def helper():
    """
    >>> 1 + 1
    3
    """


class TestSub(unittest.TestCase):
    @veridger_case("SHOP-TC-UNIT-0001")
    def test_rows(self):
        for row in range(3):
            with self.subTest(row=row):
                self.assertNotEqual(row, 1, "row one")

    @veridger_case("SHOP-TC-UNIT-0002")
    def test_one_row_skipped(self):
        with self.subTest(row=1):
            self.skipTest("not this row")

    @veridger_case("SHOP-TC-UNIT-0003")
    def test_skips_the_rest(self):
        with self.subTest(row=1):
            self.fail("row one failed")
        self.skipTest("the rest")
''')
    run = _run(tmp_path, "--doctest-modules")
    assert run.returncode == 1, run.stdout + run.stderr
    assert sorted(run.kept) == ["test_mixed.TestSub.test_one_row_skipped", "test_mixed.TestSub.test_rows",
                                "test_mixed.TestSub.test_skips_the_rest"]
    # pytest 9 reports a subtest of unittest on its own (addSubTest), so a skipped row leaves its test passed; pytest 8 has no
    # addSubTest, unittest hands the skip of the row to addSkip of the test, and pytest itself reports the whole test skipped
    one_row_skipped = "PASS" if SpecifierSet(">=9").contains(pytest.__version__) else "SKIP"
    assert run.outcomes == {_case(1): "FAIL", _case(2): one_row_skipped, _case(3): "FAIL"}
    assert run.results is not None and "row one failed" in run.results[_case(3)]["message"]
    assert run.results is not None and "row one" in run.results[_case(1)]["message"]


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6971")
def test_the_suite_and_the_variant_are_set_by_option_or_environment(tmp_path: Path) -> None:
    module = f"{UNIT_MODULE}def test_one():\n    pass\n"
    suite = _write(tmp_path, "test_s.py", module)

    def run_in(folder: str, arguments: tuple[str, ...], environment: dict[str, str] | None = None) -> Outcome:
        """A run in a folder of its own, for each writes its files there."""
        root = tmp_path / folder
        _write(root, "test_s.py", module)
        return _run(root, *arguments, env=environment)

    env = {"VERIDGER_SUITE": "from-env", "VERIDGER_VARIANT": "py3.14", "VERIDGER_FRAMEWORK": "nose"}
    named = (
        ((), None, ("pytest", None, "pytest")),
        (("--veridger-framework=robot",), None, ("robot", None, "robot")),
        (("--veridger-suite=web", "--veridger-variant=ubuntu"), None, ("web", "ubuntu", "pytest")),
        ((), env, ("from-env", "py3.14", "nose")),
        (("--veridger-suite=web",), env, ("web", "py3.14", "nose")),
    )
    invalid = ("--veridger-suite=a b", "--veridger-variant=a/b")
    runs = _at_once(partial(run_in, f"named-{i}", options, variables) for i, (options, variables, _) in enumerate(named))
    for run, (options, variables, expected) in zip(runs, named, strict=True):
        assert run.header is not None, run.stdout + run.stderr
        assert (run.header["suite"], run.header.get("variant"), run.kept["test_s.test_one"]["framework"]) == expected, (options, variables)
    refusals = _at_once(partial(run_in, f"invalid-{i}", (option,)) for i, option in enumerate(invalid))
    for option, refused in zip(invalid, refusals, strict=True):
        assert (refused.returncode, refused.tests) == (4, None), option
        assert "invalid" in refused.stderr

    out = tmp_path / "static.ndjson"
    for args, expected in (([], "pytest"), (["--framework=robot"], "robot"), (["--suite=web", "--framework=robot"], "web"),
                           (["--suite= "], "pytest")):
        vd.run([f"--out={out}", f"--root={tmp_path}", *args, str(suite)])
        assert _read_ndjson(out)[0]["suite"] == expected, args
    with pytest.raises(ValueError, match="invalid suite name"):
        vd.run([f"--out={out}", f"--root={tmp_path}", "--suite=a b", str(suite)])


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6972")
def test_a_worker_hands_the_tests_over_and_the_controller_finds_what_only_two_workers_together_show(tmp_path: Path) -> None:
    """The reports of real runs as a worker of xdist sends them, where a tuple arrives as a list."""
    files = {
        "test_worker_a.py": f"""import pytest
{UNIT_MODULE}@pytest.mark.parametrize("n", [1, 2])
@veridger_case("SHOP-TC-UNIT-0001")
def test_rows(n):
    assert n == 1


@pytest.mark.skip(reason="later")
@veridger_case("SHOP-TC-UNIT-0002")
def test_off():
    pass
""",
        "test_worker_b.py": f'''{UNIT_MODULE}@veridger_case("SHOP-TC-UNIT-0003")
def test_other():
    pass


def helper():
    """
    >>> 1
    1
    """
''',
        "test_worker_twice.py": f'{UNIT_MODULE}@veridger_case("SHOP-TC-UNIT-0003")\ndef test_twice():\n    pass\n',
        "recorder.py": """import json
import os


def pytest_runtest_logreport(report):
    fields = {key: getattr(report, key) for key in ("nodeid", "when", "outcome", "duration", "longrepr", "longreprtext", "user_properties")}
    with open(os.environ["RECORDED_REPORTS"], "a", encoding="utf-8") as out:
        out.write(json.dumps(fields, default=str) + "\\n")
""",
        "test_worker_kindless.py": f'{SDK_IMPORT}@veridger_case("SHOP-TC-UNIT-0004")\ndef test_kindless():\n    pass\n',
    }
    for name, source in files.items():
        _write(tmp_path, name, source)
    manifest_out, results_out = tmp_path / "m.ndjson", tmp_path / "r.ndjson"

    def reports_of(worker_id: str, suite: str) -> list[SimpleNamespace]:
        recorded = tmp_path / f"{suite}.reports"
        run = _run_pytest(tmp_path, str(tmp_path / suite), "-p", "recorder", "--doctest-modules", f"--veridger-manifest={manifest_out}",
                          f"--veridger-results={results_out}", env={"PYTEST_XDIST_WORKER": worker_id, "RECORDED_REPORTS": str(recorded)})
        assert recorded.exists(), run.stdout + run.stderr
        return [SimpleNamespace(**json.loads(line)) for line in recorded.read_text(encoding="utf-8").splitlines()]

    first, second, twice, kindless = _at_once((
        partial(reports_of, "gw0", "test_worker_a.py"), partial(reports_of, "gw1", "test_worker_b.py"),
        partial(reports_of, "gw0", "test_worker_twice.py"), partial(reports_of, "gw1", "test_worker_kindless.py")))
    assert not manifest_out.exists() and not results_out.exists(), "a worker writes nothing"

    def control(*reports: SimpleNamespace, more: tuple[SimpleNamespace, ...] = ()) -> int:
        controller = _plugin(tmp_path, manifest_out=str(manifest_out), results_out=str(results_out))
        for report in reports:
            controller.pytest_runtest_logreport(report)
        for report in more:
            controller.pytest_collectreport(report)
        return _finish(controller)

    interleaved = [report for pair in itertools.zip_longest(first, second) for report in pair if report is not None]
    assert control(*interleaved) == 0
    tests = _keyed(_read_ndjson(manifest_out)[1:], "name")
    assert tests == _static_tests(tmp_path, tmp_path / "test_worker_a.py", tmp_path / "test_worker_b.py")
    results = _keyed(_read_ndjson(results_out)[1:], "case_id")
    assert {case_id: row["outcome"] for case_id, row in results.items()} == {_case(1): "FAIL", _case(3): "PASS"}
    assert tests["test_worker_a.test_off"]["disabled"] is True
    assert [part["name"] for part in results[_case(1)]["parts"]] == ["test_rows[2]", "test_rows[1]"]

    # a worker that crashed names the nodeid alone; a file that no worker could collect is told by each of them
    crashed = SimpleNamespace(nodeid="test_worker_a.py::test_rows[2]", when="???", outcome="failed", longrepr="worker 'gw0' crashed")
    broken = SimpleNamespace(nodeid="test_worker_b.py", failed=True, skipped=False, longreprtext="E   ImportError: missing dep")
    assert control(crashed, more=(broken, broken)) == 0
    results = _keyed(_read_ndjson(results_out)[1:], "case_id")
    assert (results[_case(1)]["outcome"], results[_case(1)]["message"]) == ("ERROR", "worker 'gw0' crashed")
    assert (results[_case(3)]["outcome"], results[_case(3)].get("attempts", 1)) == ("ERROR", 1)

    for problem in (twice, kindless):
        manifest_out.unlink(missing_ok=True)
        results_out.unlink(missing_ok=True)
        assert control(*second, *problem) == 4
        assert not manifest_out.exists() and not results_out.exists()

    # a worker keeps nothing of a collection error, since the controller hears of it
    worker = _plugin(tmp_path, is_xdist_worker=True)
    worker.pytest_collectreport(broken)
    worker.pytest_runtest_logreport(crashed)
    assert _finish(worker) == 0
    assert (worker.tests, worker.results, results_out.exists()) == ([], [], False)


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6973")
def test_a_worker_is_known_by_its_input_or_its_environment(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    def configured(**more: Any) -> vp.VeridgerPytestPlugin:
        registered: list[vp.VeridgerPytestPlugin] = []
        options = {"veridger_manifest": str(tmp_path / "m.ndjson")}
        vp.pytest_configure(SimpleNamespace(
            getoption=options.get, rootpath=tmp_path, addinivalue_line=lambda _name, _line: None,
            pluginmanager=SimpleNamespace(register=lambda plugin, name: registered.append(plugin)), **more))
        return registered[0]

    monkeypatch.delenv("PYTEST_XDIST_WORKER", raising=False)
    assert configured().is_xdist_worker is False
    assert configured(workerinput={"workerid": "gw2"}).is_xdist_worker is True
    monkeypatch.setenv("PYTEST_XDIST_WORKER", "gw0")
    assert configured().is_xdist_worker is True


def _numbered_functions(names: list[str]) -> str:
    """A module of functions whose numbers count up from 1."""
    return UNIT_MODULE + "\n\n".join(f'@veridger_case("{_case(i)}")\ndef {name}():\n    pass\n' for i, name in enumerate(names, 1))


def _outcomes_of_reports(
    root: Path, runs: dict[str, list[tuple[str, str, str | None]]]
) -> dict[str, dict[str, Any]]:
    """The results by function name of a run whose reports are ``(when, outcome, text)``."""
    _write(root, "test_r.py", _numbered_functions(list(runs)))
    plugin = _plugin(root)
    for name, reports in runs.items():
        for when, outcome, text in reports:
            more = {"longrepr": ("f", 1, f"Skipped: {text}")} if outcome == "skipped" else {}
            plugin.pytest_runtest_logreport(_report(f"test_r.py::{name}", when, outcome, text, 0.01, **more))
    assert _finish(plugin) == 0
    results = _keyed(_read_ndjson(root / "r.ndjson")[1:], "case_id")
    assert list(results) == [_case(i) for i in range(1, len(runs) + 1)]
    return dict(zip(runs, results.values()))


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6974")
def test_the_teardown_after_a_rerun_report_is_no_attempt_of_its_own(tmp_path: Path) -> None:
    """A plugin that runs a failed test again reports the attempt as "rerun" and, in newer versions, its teardown after
    that: a test that failed every time is never a flaky PASS."""
    failed, passed = ("call", "failed"), ("call", "passed")
    first = [("setup", "passed"), ("call", "rerun")]
    end = ("teardown", "passed")
    runs = {
        "test_never": ([*first, end, ("setup", "passed"), failed, end], ("FAIL", False, 2)),
        "test_never_without_teardown": ([*first, ("setup", "passed"), failed, end], ("FAIL", False, 2)),
        "test_second": ([*first, end, ("setup", "passed"), passed, end], ("PASS", True, 2)),
        "test_third": ([*first, end, *first, end, ("setup", "passed"), passed, end], ("PASS", True, 3)),
        "test_teardown_too": ([*first, ("teardown", "rerun"), ("setup", "passed"), failed, end], ("ERROR", False, 2)),
        "test_setup": ([("setup", "rerun"), end, ("setup", "failed"), end], ("ERROR", False, 2)),
        "test_teardown_only": ([("setup", "passed"), passed, ("teardown", "rerun"), ("setup", "passed"), passed, end], ("PASS", True, 2)),
        "test_cut_off": ([*first, end], ("FAIL", False, 1)),
    }
    results = _outcomes_of_reports(tmp_path, {
        name: [(when, outcome, f"E   AssertionError: {when}") for when, outcome in reports] for name, (reports, _) in runs.items()})
    assert {name: (r["outcome"], r.get("flaky", False), r.get("attempts", 1)) for name, r in results.items()} == {
        name: expected for name, (_, expected) in runs.items()}
    assert results["test_second"] == {
        "format_version": 3, "kind": "result", "case_id": _case(3), "outcome": "PASS", "flaky": True, "attempts": 2,
        "duration_ms": 60, "message": "AssertionError: call"}


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6975")
def test_a_failure_around_the_call_makes_the_test_an_error_whatever_the_call_did(tmp_path: Path) -> None:
    call, setup, teardown = "E   AssertionError: call", "E   OSError: setup ACME-I-0010", "E   RuntimeError: teardown"
    results = _outcomes_of_reports(tmp_path, {
        "test_passed": [("setup", "passed", None), ("call", "passed", None), ("teardown", "failed", teardown)],
        "test_failed": [("setup", "passed", None), ("call", "failed", call), ("teardown", "failed", teardown)],
        "test_setup": [("setup", "failed", setup), ("teardown", "failed", teardown)],
        "test_skipped": [("setup", "skipped", "later"), ("teardown", "failed", teardown)],
        "test_only_a_rerun": [("setup", "rerun", setup)],
        "test_without_a_call": [("setup", "passed", None), ("teardown", "passed", None)],
        "test_only_a_setup": [("setup", "passed", None)],
        "test_skipped_at_the_end": [("setup", "passed", None), ("teardown", "skipped", "nothing to clean")],
    })
    assert {name: (r["outcome"], r["message"]) for name, r in results.items()} == {
        "test_passed": ("ERROR", "RuntimeError: teardown"), "test_failed": ("ERROR", "RuntimeError: teardown"),
        "test_setup": ("ERROR", "OSError: setup [id]"), "test_skipped": ("ERROR", "RuntimeError: teardown"),
        "test_only_a_rerun": ("ERROR", "OSError: setup [id]"),
        "test_without_a_call": ("ERROR", "pytest did not report the call of the test"),
        "test_only_a_setup": ("ERROR", "pytest did not report the call of the test"),
        "test_skipped_at_the_end": ("ERROR", "pytest did not report the call of the test")}


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6976")
def test_a_skip_in_the_teardown_leaves_the_outcome_of_the_call(tmp_path: Path) -> None:
    source = f"""import pytest
{UNIT_MODULE}@pytest.fixture
def skips_at_the_end():
    yield
    pytest.skip("nothing to clean")


@veridger_case("SHOP-TC-UNIT-0001")
def test_passes(skips_at_the_end):
    pass


@veridger_case("SHOP-TC-UNIT-0002")
def test_fails(skips_at_the_end):
    assert False, "the call"
"""
    _write(tmp_path, "test_t.py", source)
    run = _run(tmp_path)
    assert run.outcomes == {_case(1): "PASS", _case(2): "FAIL"}
    assert run.results is not None and run.results[_case(2)]["message"].startswith("AssertionError: the call")


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6977")
def test_a_report_of_no_known_test_is_said(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    _write(tmp_path, "test_cap.py", _numbered_functions(["test_one", "test_two"]))
    plugin = _plugin(tmp_path)
    for nodeid in ("test_cap.py::test_gone", "missing/test_m.py::test_x", "data/case.yaml::step[2]"):
        plugin.pytest_runtest_logreport(_report(nodeid, "call", "passed"))
        assert f"no test is known for {nodeid}" in capsys.readouterr().err
    assert (plugin.tests, plugin.results) == ([], [])


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6978")
def test_an_output_that_cannot_be_written_after_the_tests_ends_the_run_with_a_failure(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch, capsys: pytest.CaptureFixture[str]
) -> None:
    _write(tmp_path, "test_w.py", _numbered_functions(["test_one"]))
    plugin = _plugin(tmp_path)
    plugin.pytest_runtest_logreport(_report("test_w.py::test_one", "call", "passed"))

    def refuse(_src: Any, _dst: Any) -> None:
        raise OSError("the disk is full")

    monkeypatch.setattr(vp.os, "replace", refuse)
    assert _finish(plugin) == 4
    assert "the disk is full" in capsys.readouterr().err
    failed = SimpleNamespace(config=FINISHED, exitstatus=1)
    plugin.pytest_sessionfinish(failed)
    assert failed.exitstatus == 1, "the status of failed tests stays"


class Noted(OSError):
    """An error that keeps its notes, as every exception does since Python 3.11."""

    def __init__(self, message: str):
        super().__init__(message)
        self.notes: list[str] = []

    def add_note(self, note: str) -> None:
        self.notes.append(note)


def _patch_unlink(patch: pytest.MonkeyPatch, fake: Callable[..., None]) -> None:
    """Puts ``fake`` in the place of ``os.unlink``, which ``Path.unlink`` calls too. Where the system removes a name within an
    open folder, the fake is listed in ``os.supports_dir_fd`` as well, so that the adapter takes the same way as with the real
    function and the test reaches the removal of this system."""
    if os.unlink in os.supports_dir_fd:
        patch.setattr(vp.os, "supports_dir_fd", os.supports_dir_fd | {fake})
    patch.setattr(vp.os, "unlink", fake)


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6979")
def test_write_ndjson_atomically_skips_unlink_after_move_and_preserves_primary_error(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    unlink_calls: list[str] = []
    real_unlink = os.unlink

    def tracking_unlink(path: Any, *, dir_fd: int | None = None) -> None:
        unlink_calls.append(Path(path).name)
        real_unlink(path, dir_fd=dir_fd)

    _patch_unlink(monkeypatch, tracking_unlink)
    target = tmp_path / "clean.ndjson"
    vp.write_ndjson_atomically(str(target), [vp.format_header_line()])
    assert target.is_file()
    assert unlink_calls == []

    def fail_replace(src: Path, dst: Path) -> None:
        # the temporary file is written beside the target, so replacing it is a rename within one directory
        assert (Path(dst).name, Path(src).parent) == ("failed.ndjson", Path(dst).parent)
        raise Noted("primary replace failure")

    def fail_unlink(path: Any, **_folder: Any) -> None:
        unlink_calls.append(Path(path).name)
        raise OSError("cleanup unlink ebusy")

    monkeypatch.setattr(vp.os, "replace", fail_replace)
    _patch_unlink(monkeypatch, fail_unlink)
    failed_target = tmp_path / "failed.ndjson"
    with pytest.raises(Noted, match="primary replace failure") as primary:
        vp.write_ndjson_atomically(str(failed_target), [vp.format_header_line()])
    assert len(unlink_calls) == 1
    [note] = primary.value.notes
    assert "cleanup unlink ebusy" in note
    monkeypatch.undo()
    for leftover in unlink_calls:
        (tmp_path / leftover).unlink(missing_ok=True)


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6980")
def test_the_cached_path_of_a_file_is_the_one_of_the_uncached_check(tmp_path: Path) -> None:
    outside = tmp_path / "outside"
    outside.mkdir()
    project = tmp_path / "project"
    (project / "pkg").mkdir(parents=True)
    _link_or_junction(project / "linked", outside)
    plugin = _plugin(project)
    parent_outside = project / ".." / "outside" / "test_c.py"
    for path in (project / "pkg" / "test_a.py", project / "linked" / "test_b.py", parent_outside, project / "pkg" / "test_a.py"):
        assert plugin._relative(path) == vp.relative_path(path, project), path
    assert plugin._relative(project / "pkg" / "test_a.py") == "pkg/test_a.py"
    assert plugin._relative(project / "linked" / "test_b.py") == "test_b.py"
    assert plugin._relative(parent_outside) == "test_c.py"


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6981")
def test_static_discovery_refuses_what_it_cannot_read_as_python_reads_it(tmp_path: Path) -> None:
    test = "def test_x():\n    pass\n"
    number = f'@veridger_case("{_case(1)}")\n'
    method = f'    @veridger_case("{_case(1)}")\n    def test_m(self):\n        pass\n'
    unread = "is used where the discovery cannot read it"
    cases = {
        "syntax": ("def test_x(:\n    pass\n", ":1: Python cannot parse it"),
        "escape": ('def test_x():\n    """bad \\x escape"""\n', ":"),
        "computed": (f"{UNIT_MODULE}N = 1\n@veridger_case(N)\n{test}", ":7: @veridger_case(...) must hold its value as a text"),
        "joined": (f'{UNIT_MODULE}@veridger_case("SHOP-" + "TC-UNIT-0001")\n{test}', ":6: @veridger_case(...) must hold"),
        "unpacked": (f"{UNIT_MODULE}@veridger_case(*IDS)\n{test}", ":6: @veridger_case(...) must hold"),
        "bare": (f"{UNIT_MODULE}@veridger_case\n{test}", ":6: @veridger_case needs at least one"),
        "mapping": (f"{UNIT_MODULE}@veridger_case(**FIELDS)\n{test}", ":6: @veridger_case takes no named arguments"),
        "twice": (f'{UNIT_MODULE}{number}@veridger_case("{_case(2)}")\n{test}', "written twice"),
        "kind_twice": (f'{SDK_IMPORT}@veridger_kind("UNIT")\n@veridger_kind("UNIT")\nclass TestA:\n{method}', "written twice"),
        "kind_empty": (f"{SDK_IMPORT}@veridger_kind()\nclass TestA:\n{method}", ":3: veridger_kind takes one kind"),
        "renamed": (f"from veridger_sdk import veridger_case as numbered\n{test}", ":1: veridger_case must keep its name"),
        "another_name": (f"{UNIT_MODULE}numbered = veridger_case\n{test}", unread),
        "no_test": (f"{UNIT_MODULE}{number}def helper():\n    pass\n\n\n{test}", unread),
        "conditional": (f"{UNIT_MODULE}if True:\n    {number}    def test_x():\n        pass\n", unread),
        "replaced": (f"{UNIT_MODULE}{number}{test}\n\n{test}", unread),
        "factory": (f"{UNIT_MODULE}def make():\n    {number}    def test_x():\n        pass\n    return test_x\n\n\ntest_y = make()\n", unread),
        "kind_condition": (f'{SDK_IMPORT}if True:\n    veridger_kind("UNIT")\n\n\n{test}', unread),
        "kind_replaced": (f'{SDK_IMPORT}pytestmark = veridger_kind("INT")\npytestmark = veridger_kind("UNIT")\n\n\n{test}', unread),
        "kind_in_a_conditional_mark": (f'{SDK_IMPORT}if True:\n    pytestmark = veridger_kind("UNIT")\n\n\n{test}', "pytestmark cannot be read"),
        "unseen_base": (f"from elsewhere import Base\n{SDK_IMPORT}class TestA(Base):\n{method}", "the kind of the class TestA is missing"),
    }
    for name, (source, expected) in cases.items():
        suite = _write(tmp_path, f"test_{name}.py", source)
        out = tmp_path / f"{name}.ndjson"
        with pytest.raises(ValueError) as told:
            vd.run([f"--out={out}", f"--root={tmp_path}", str(suite)])
        assert f"test_{name}.py" in str(told.value) and expected in str(told.value), (name, str(told.value))
        assert not out.exists(), name
    # in a process of its own it says so and ends with a failure
    out = tmp_path / "cli.ndjson"
    proc = _run_discover(tmp_path, f"--out={out}", f"--root={tmp_path}", str(tmp_path / "test_bare.py"))
    assert (proc.returncode, proc.stdout, out.exists()) == (2, "", False)
    assert "veridger-discover: test_bare.py:6:" in proc.stderr

    # what the body of a test does with the SDK says nothing of the test, and other spellings of the same calls are read
    fine = _write(tmp_path, "test_fine.py", f"""import veridger_sdk
from veridger_sdk import veridger_kind as veridger_kind

KIND = veridger_sdk.veridger_kind(("UNIT"))
pytestmark: list = [KIND]


@veridger_sdk.veridger_case(
    "{_case(1)}",
)
async def test_one():
    @veridger_sdk.veridger_case(NUMBER)
    def test_inner():
        pass
    veridger_sdk.veridger_case(1)


@KIND
class TestTwo:
{method.replace(_case(1), _case(2)).replace("veridger_case", "veridger_sdk.veridger_case")}""")
    assert {name: row["case_ids"] for name, row in _static_tests(tmp_path, fine).items()} == {
        "test_fine.test_one": [_case(1)], "test_fine.TestTwo.test_m": [_case(2)]}


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6982")
def test_static_discovery_never_reads_through_a_link_or_a_device_name(tmp_path: Path) -> None:
    outside = tmp_path / "outside"
    _write(outside, "test_secret.py", f"{UNIT_MODULE}def test_secret():\n    pass\n")
    project = tmp_path / "project"
    _write(project, "test_own.py", f"{UNIT_MODULE}def test_own():\n    pass\n")
    _link_or_junction(project / "linked", outside)
    listing = _write(project, "files.txt", str(project / "linked" / "test_secret.py") + "\n")
    out = tmp_path / "out.ndjson"

    refusals = {
        "a root reached through a link": (f"--root={project / 'linked'}", str(project / "test_own.py")),
        "an input under a link": (f"--root={project}", str(project / "linked" / "test_secret.py")),
        "a listed input under a link": (f"--root={project}", f"--files-from={listing}"),
        "a device name": (f"--root={project}", str(project / "CONIN$")),
        "a data stream": (f"--root={project}", str(project / "test_own.py") + ":stream"),
        "a UNC root": ("--root=\\\\host\\share", str(project / "test_own.py")),
    }
    procs = _at_once(partial(_run_discover, project, f"--out={out}", *args) for args in refusals.values())
    for name, proc in zip(refusals, procs, strict=True):
        assert proc.returncode == 2, (name, proc.stdout, proc.stderr)
        assert "test_secret" not in proc.stdout, name
    assert not out.exists(), "a refusal writes nothing"

    proc = _run_discover(project, f"--out={out}", f"--root={project}", str(project / "test_own.py"))
    assert (proc.returncode, proc.stdout) == (0, "1\n"), proc.stdout + proc.stderr
    assert [row["name"] for row in _read_ndjson(out)[1:]] == ["test_own.test_own"]


@veridger_case("PG_LEDGER_MCP-TC-UNIT-8422")
def test_static_discovery_refuses_a_file_outside_the_project_root(tmp_path: Path) -> None:
    # by its name alone the file would be named as test_own.py of the project is, and no run names its tests so
    project = tmp_path / "project"
    _write(project, "test_own.py", f"{UNIT_MODULE}def test_own():\n    pass\n")
    elsewhere = _write(tmp_path / "elsewhere", "test_own.py", f"{UNIT_MODULE}def test_other():\n    pass\n")
    out = tmp_path / "out.ndjson"
    proc = _run_discover(project, f"--out={out}", f"--root={project}", str(project / "test_own.py"), str(elsewhere))
    assert proc.returncode == 2 and "the file is outside the project root" in proc.stderr, proc.stdout + proc.stderr
    assert not out.exists()


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6983")
def test_the_package_that_pip_installs_loads_the_plugin_once_whether_or_not_it_is_named(tmp_path: Path) -> None:
    """The wheel of the package in a virtual environment of its own, and then the editable package that the guide names: pytest
    loads the plugin by its entry point, naming it with -p does not register it a second time, and the package holds every module
    that a run needs."""
    _require_tools("pip", "setuptools")
    # whoever builds the package gets any setuptools of the range that it names: 77 is the first that takes its license expression
    [builder] = re.findall(r'(?m)^requires = \["setuptools(.+)"\]$', (ADAPTER_DIR / "pyproject.toml").read_text(encoding="utf-8"))
    assert not SpecifierSet(builder).contains("76.1.0")
    env = {key: value for key, value in os.environ.items() if not key.startswith(("PYTHON", "PYTEST_", "PIP_", "VERIDGER_"))}

    def python(executable: Path | str, *args: str) -> subprocess.CompletedProcess[str]:
        return subprocess.run([str(executable), "-B", *args], cwd=str(tmp_path), env=env, capture_output=True, encoding="utf-8",
                              errors="replace", check=False, stdin=subprocess.DEVNULL)

    # setuptools writes build/ and an egg-info beside the sources, so it gets a copy of them
    source, wheels, home = tmp_path / "source", tmp_path / "wheels", tmp_path / "venv"
    shutil.copytree(ADAPTER_DIR, source, ignore=shutil.ignore_patterns("tests", "__pycache__", "build", "*.egg-info"))
    pip = ("-m", "pip", "--isolated", "--disable-pip-version-check")
    built, made = _at_once((
        partial(python, sys.executable, *pip, "wheel", "--no-index", "--no-deps", "--no-build-isolation", f"--wheel-dir={wheels}",
                str(source)),
        partial(python, sys.executable, "-m", "venv", "--without-pip", str(home))))
    assert built.returncode == 0, built.stdout + built.stderr
    [wheel] = wheels.iterdir()
    assert made.returncode == 0, made.stdout + made.stderr
    installed_python = home / ("Scripts/python.exe" if (home / "Scripts").is_dir() else "bin/python")
    asked = python(installed_python, "-c", "import sysconfig; print(sysconfig.get_path('purelib'))")
    assert asked.returncode == 0, asked.stderr
    # pytest and setuptools come from the environment of these tests, as nothing may be downloaded
    (Path(asked.stdout.strip()) / "tools_of_the_tests.pth").write_text(f"{Path(pytest.__file__).parents[1]}\n", encoding="utf-8")

    project = tmp_path / "project"
    _write(project, "test_installed.py", f"import os\nfrom pathlib import Path\n\nimport veridger_pytest\n{UNIT_MODULE}"
           f'@veridger_case("{_case(1)}")\ndef test_one():\n'
           "    assert Path(veridger_pytest.__file__).resolve().is_relative_to(Path(os.environ['INSTALLED_IN']).resolve())\n")
    # a module that is not collected needs the static discovery, so the package has to hold it
    _write(project, "test_skipped.py", f"import pytest\n{UNIT_MODULE}pytest.importorskip('no_such_module')\n\n\n"
           f'@veridger_case("{_case(2)}")\ndef test_two():\n    pass\n')
    ways = ((), ("-p", "veridger_pytest"))
    for package, folder in ((("--no-deps", str(wheel)), home), (("--no-deps", "--no-build-isolation", "-e", str(source)), source)):
        installed = python(sys.executable, *pip, f"--python={installed_python}", "install", "--no-index", *package)
        assert installed.returncode == 0, installed.stdout + installed.stderr
        env["INSTALLED_IN"] = str(folder)
        outs = [[tmp_path / f"{kind}-{folder.name}-{len(named)}.ndjson" for kind in ("manifest", "results")] for named in ways]
        procs = _at_once(
            partial(python, installed_python, "-m", "pytest", *named, "-p", "no:cacheprovider", f"--rootdir={project}",
                    f"--veridger-manifest={manifest_out}", f"--veridger-results={results_out}", str(project))
            for named, (manifest_out, results_out) in zip(ways, outs, strict=True))
        for named, (manifest_out, results_out), proc in zip(ways, outs, procs, strict=True):
            assert proc.returncode == 0, (package, named, proc.stdout, proc.stderr)
            assert sorted(row["name"] for row in _read_ndjson(manifest_out)[1:]) == [
                "test_installed.test_one", "test_skipped.test_two"], (package, named)
            assert {row["case_id"]: row["outcome"] for row in _read_ndjson(results_out)[1:]} == {
                _case(1): "PASS", _case(2): "SKIP"}, (package, named)


def _without_times(results: dict[str, dict[str, Any]] | None) -> dict[str, dict[str, Any]]:
    """The results without what differs from run to run: the times, and the order in which the parts ended."""
    assert results is not None
    rows: dict[str, dict[str, Any]] = json.loads(json.dumps(results))
    for row in rows.values():
        for timed in (row, *row.get("parts", ())):
            timed.pop("duration_ms", None)
        row.get("parts", []).sort(key=lambda part: part["name"])
    return rows


@veridger_case("PG_LEDGER_MCP-TC-UNIT-7978")
def test_a_run_on_workers_writes_what_a_run_without_them_writes(tmp_path: Path) -> None:
    """Real workers of pytest-xdist, which send each report as JSON to the process that writes the files."""
    _require_tools("xdist")
    _write(tmp_path, "test_rows.py", f"""import pytest
{UNIT_MODULE}@pytest.mark.parametrize("ip", ["fe80::1", "a]::b", "x@y"])
@pytest.mark.xdist_group("net::1")
@veridger_case("SHOP-TC-UNIT-0001")
def test_rows(ip):
    assert ip != "a]::b"


@pytest.mark.skip(reason="later")
@veridger_case("SHOP-TC-UNIT-0002")
def test_off():
    pass


@veridger_case("SHOP-TC-UNIT-0003")
def test_skips():
    pytest.skip("missing env")


@veridger_case("SHOP-TC-UNIT-0004")
def test_says_one_line():
    pytest.fail("no price", pytrace=False)


@pytest.fixture
def broken():
    raise OSError("no disk")


@veridger_case("SHOP-TC-UNIT-0005")
def test_setup(broken):
    pass
""")
    _write(tmp_path, "sub/conftest.py", "import no_such_module_anywhere\n")
    _write(tmp_path, "sub/test_inner.py", f'{UNIT_MODULE}@veridger_case("SHOP-TC-UNIT-0006")\ndef test_inner():\n    pass\n')
    alone = _run(tmp_path, "--continue-on-collection-errors")
    expected = {_case(1): "FAIL", _case(3): "SKIP", _case(4): "FAIL", _case(5): "ERROR", _case(6): "ERROR"}
    assert alone.outcomes == expected
    assert alone.results is not None and alone.results[_case(4)]["message"] == "no price"
    ways = [("-n0",), ("-n2",), ("-nauto",),
            *(("-n2", f"--dist={way}") for way in ("loadfile", "loadscope", "loadgroup", "worksteal", "each"))]
    *shared, everywhere = _at_once(
        partial(_run, tmp_path, "--continue-on-collection-errors", *way, env={"PYTEST_XDIST_AUTO_NUM_WORKERS": "2"},
                out_folder=f"out-{i}") for i, way in enumerate(ways))
    for way, run in zip(ways, shared):
        assert (run.returncode, run.tests) == (alone.returncode, alone.tests), (way, run.stdout, run.stderr)
        assert _without_times(run.results) == _without_times(alone.results), way
    # each worker runs every test: two runs of a test at the same time, neither of them a retry of the other
    assert (everywhere.tests, everywhere.outcomes) == (alone.tests, expected), everywhere.stdout + everywhere.stderr
    assert everywhere.results is not None
    assert {case_id: row.get("attempts", 1) for case_id, row in everywhere.results.items()} == {
        _case(1): 6, _case(3): 2, _case(4): 2, _case(5): 2, _case(6): 1}


@veridger_case("PG_LEDGER_MCP-TC-UNIT-7979")
def test_a_test_that_ended_its_worker_is_an_error_also_when_another_worker_passes_it(tmp_path: Path) -> None:
    _require_tools("xdist")
    # xdist gives a test of a group to the next worker, and names the group in the report of the crash alone
    _write(tmp_path, "test_ends.py", f"""import os
from pathlib import Path

import pytest
{UNIT_MODULE}@pytest.mark.xdist_group("one")
@veridger_case("SHOP-TC-UNIT-0001")
def test_ends_the_process():
    seen = Path(__file__).with_name("seen")
    if not seen.exists():
        seen.touch()
        os._exit(3)


@veridger_case("SHOP-TC-UNIT-0002")
def test_after():
    pass
""")
    run = _run(tmp_path, "-n1", "--dist=loadgroup")
    assert (run.returncode, run.outcomes) == (1, {_case(1): "ERROR", _case(2): "PASS"}), run.stdout + run.stderr
    assert run.results is not None
    assert run.results[_case(1)]["message"].startswith("worker 'gw0' crashed while running 'test_ends.py::test_ends_the_process")
    assert "attempts" not in run.results[_case(1)]


@veridger_case("PG_LEDGER_MCP-TC-UNIT-8128")
def test_a_worker_that_ended_costs_no_other_worker_its_run_of_the_tests(tmp_path: Path) -> None:
    """Every worker runs every test (--dist=each): the test that ended one of them is an error, and a new worker runs the rest."""
    _require_tools("xdist")
    _write(tmp_path, "test_ends.py", f"""import os
{UNIT_MODULE}@veridger_case("SHOP-TC-UNIT-0001")
def test_ends_one_process():
    if os.environ["PYTEST_XDIST_WORKER"] == "gw0":
        os._exit(3)


@veridger_case("SHOP-TC-UNIT-0002")
def test_after():
    pass
""")
    run = _run(tmp_path, "-n2", "--dist=each")
    assert (run.returncode, run.outcomes) == (1, {_case(1): "ERROR", _case(2): "PASS"}), run.stdout + run.stderr
    assert run.results is not None
    assert run.results[_case(1)]["message"].startswith("worker 'gw0' crashed while running 'test_ends.py::test_ends_one_process")
    assert {case_id: row["attempts"] for case_id, row in run.results.items()} == {_case(1): 2, _case(2): 2}


@veridger_case("PG_LEDGER_MCP-TC-UNIT-8129")
def test_a_report_that_names_no_worker_counts_too_when_each_worker_runs_every_test(tmp_path: Path) -> None:
    """xdist puts its node on the reports that it passes on; another plugin may add one of its own in the controller."""
    _write(tmp_path, "test_r.py", _numbered_functions(["test_one"]))
    plugin = _plugin(tmp_path, runs_on_each_worker=True)
    worker = SimpleNamespace(gateway=SimpleNamespace(id="gw0"))
    for when in ("setup", "call", "teardown"):
        plugin.pytest_runtest_logreport(_report("test_r.py::test_one", when, "passed", node=worker))
    plugin.pytest_runtest_logreport(_report("test_r.py::test_one", "???", "failed", "it is gone"))
    assert _finish(plugin) == 0
    [(case_id, result)] = plugin.results
    assert (case_id, result.joined.outcome, result.joined.attempts) == (_case(1), "ERROR", 2)


@veridger_case("PG_LEDGER_MCP-TC-UNIT-7980")
def test_a_test_that_rerunfailures_runs_again_is_flaky_only_when_it_passes_in_the_end(tmp_path: Path) -> None:
    _require_tools("xdist", "pytest_rerunfailures")
    source = f"""from pathlib import Path

import pytest
{UNIT_MODULE}def fails_first(name):
    seen = Path(__file__).with_name(name)
    if not seen.exists():
        seen.touch()
        raise OSError(name)


@pytest.fixture
def at_start():
    fails_first("start")


@pytest.fixture
def at_end():
    yield
    fails_first("end")


@veridger_case("SHOP-TC-UNIT-0001")
def test_call():
    fails_first("call")


@veridger_case("SHOP-TC-UNIT-0002")
def test_start(at_start):
    pass


@veridger_case("SHOP-TC-UNIT-0003")
def test_end(at_end):
    pass


@veridger_case("SHOP-TC-UNIT-0004")
def test_never():
    assert False, "always"
"""
    ways: dict[str, tuple[str, ...]] = {"alone": (), "workers": ("-n2",)}
    for folder in ways:
        _write(tmp_path / folder, "test_again.py", source)
    runs = _at_once(partial(_run, tmp_path / folder, "--reruns=2", *workers) for folder, workers in ways.items())
    for folder, run in zip(ways, runs, strict=True):
        assert run.results is not None, run.stdout + run.stderr
        assert {case_id: (row["outcome"], row.get("flaky", False), row.get("attempts", 1), row.get("message"))
                for case_id, row in run.results.items()} == {
            _case(1): ("PASS", True, 2, "OSError: call"), _case(2): ("PASS", True, 2, "OSError: start"),
            _case(3): ("PASS", True, 2, "OSError: end"), _case(4): ("FAIL", False, 3, "AssertionError: always")}, folder


class NoNotes(OSError):
    """An error without add_note, as every exception is on Python 3.10."""

    def __init__(self, message: str):
        super().__init__(message)

    def __getattribute__(self, name: str) -> Any:
        if name == "add_note":
            raise AttributeError(name)
        return super().__getattribute__(name)


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6984")
def test_a_cleanup_failure_is_said_when_the_error_cannot_carry_a_note(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch, capsys: pytest.CaptureFixture[str]
) -> None:
    real_unlink = os.unlink
    leaked: list[Path] = []

    def fail_replace(src: Any, _dst: Any) -> None:
        leaked.append(Path(src))
        raise NoNotes("rename refused")

    def fail_unlink(name: Any, *, dir_fd: int | None = None) -> None:
        if Path(name).name in {file.name for file in leaked}:
            raise OSError("unlink refused")
        real_unlink(name, dir_fd=dir_fd)

    try:
        with monkeypatch.context() as patched:
            patched.setattr(vp.os, "replace", fail_replace)
            _patch_unlink(patched, fail_unlink)
            with pytest.raises(NoNotes, match="rename refused"):
                vp.write_ndjson_atomically(str(tmp_path / "out.ndjson"), [vp.format_header_line()])
    finally:
        for path in leaked:
            path.unlink(missing_ok=True)
    said = capsys.readouterr().err
    assert "failed to remove temporary file" in said and "unlink refused" in said, said


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6985")
def test_static_discovery_reads_the_nul_ended_list_that_tests_scan_writes(tmp_path: Path) -> None:
    """ledger-cli tests-scan hands the files over as a list of paths each ended by a NUL byte (--files0-from), the same
    list for every discoverer: each entry is a path exactly as written, and an empty entry is skipped."""
    first = _write(tmp_path, "test_first.py", f"{UNIT_MODULE}def test_one():\n    pass\n")
    second = _write(tmp_path, "test_second.py", f"{UNIT_MODULE}def test_two():\n    pass\n")
    listing = tmp_path / "files.list"
    listing.write_bytes(f"{first}\0\0{second}\0".encode("utf-8"))
    out = tmp_path / "static.ndjson"
    discovered = _run_discover(tmp_path, f"--out={out}", f"--root={tmp_path}", f"--files0-from={listing}")
    assert discovered.returncode == 0, discovered.stdout + discovered.stderr
    assert [row["name"] for row in _read_ndjson(out)[1:]] == ["test_first.test_one", "test_second.test_two"]

    listing.write_bytes(b"\xff\0")
    refused = _run_discover(tmp_path, f"--out={out}", f"--root={tmp_path}", f"--files0-from={listing}")
    assert refused.returncode != 0
    assert "not UTF-8" in refused.stderr


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6986")
def test_static_discovery_sanitizes_tool_option(tmp_path: Path) -> None:
    suite = _write(tmp_path, "test_tool.py", f"{UNIT_MODULE}def test_one():\n    pass\n")
    out = tmp_path / "tool.ndjson"
    cases = [
        ("", vd.DEFAULT_TOOL),
        ("   ", vd.DEFAULT_TOOL),
        ("\x00\u202e", vd.DEFAULT_TOOL),
        ("scan ACME-I-0001\x00\n\u202e", "scan [id]"),
        ("t" * (vp.MAX_TOOL_CHARS + 50), "t" * vp.MAX_TOOL_CHARS),
        ("custom-discover", "custom-discover"),
    ]
    for raw_tool, expected in cases:
        count = vd.run([f"--out={out}", f"--root={tmp_path}", f"--tool={raw_tool}", str(suite)])
        assert count == 1
        header = _read_ndjson(out)[0]
        assert header["tool"] == expected, repr(raw_tool)
    with pytest.raises(vd.DiscoveryError, match="unknown option"):
        vd.run([f"--out={out}", f"--root={tmp_path}", "--variant=x", str(suite)])


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6987")
def test_a_path_is_checked_as_it_is_given(tmp_path: Path) -> None:
    for given, expected in (
        (" out.ndjson", "white space"), ("out.ndjson ", "white space"), ("out.ndjson\n", "white space"),
        (f"{tmp_path / 'out.ndjson'}\r\n", "white space"), ("CLOCK$", "reserved device name"),
        ("clock$.ndjson", "reserved device name"), ("sub/CLOCK$ .txt", "reserved device name"),
        *((f"a{mark}b.ndjson", "direction of text") for mark in
          "\u061c\u200e\u200f\u202a\u202b\u202c\u202d\u202e\u2066\u2067\u2068\u2069"),
    ):
        with pytest.raises(OSError, match=expected):
            vp.validate_output_path(given)
    for given in VECTORS["givenPaths"]["refused"]:
        with pytest.raises(OSError):
            vp.validate_output_path(given)
    for given in VECTORS["givenPaths"]["accepted"]:
        vp.validate_output_path(given)
    _write(tmp_path, "plain.txt", "x")
    with pytest.raises(OSError, match="step back over a file"):
        vp.validate_output_path(f"{tmp_path / 'plain.txt'}{os.sep}..{os.sep}out.ndjson")

    # a folder whose name starts with two dots is a folder like any other
    dotted = _write(tmp_path, "..dir/test_d.py", f"{UNIT_MODULE}def test_d():\n    pass\n")
    assert vp.sanitize_path(dotted, tmp_path) == "..dir/test_d.py"
    assert [row["path"] for row in _static_tests(tmp_path, dotted).values()] == ["..dir/test_d.py"]

    # the project root may be no link, else the sources would be read from wherever it leads
    linked = tmp_path / "linked-root"
    real = tmp_path / "real-root"
    real.mkdir()
    _link_or_junction(linked, real)
    with pytest.raises(OSError, match="symlink or reparse point"):
        _plugin(linked)

    # pytest says so before it runs a test, and as an error of its usage
    ran = tmp_path / "ran.txt"
    suite = _write(tmp_path, "test_usage.py", f"def test_one():\n    open({str(ran)!r}, 'w').close()\n")
    for args in ((f"--veridger-project-root={linked}", f"--veridger-results={tmp_path / 'r.ndjson'}"),
                 (f"--veridger-project-root={tmp_path}", f"--veridger-results={tmp_path / 'NUL.ndjson'}")):
        proc = _run_pytest(tmp_path, *args, str(suite))
        assert proc.returncode == 4, proc.stdout + proc.stderr
        assert "veridger:" in proc.stderr and "INTERNALERROR" not in proc.stdout + proc.stderr
    # so may the folder that the nodeids are relative to, also when the project root is another one
    _write(real, "test_linked.py", "import no_such_module_anywhere\n")
    proc = _run_pytest(linked, f"--veridger-project-root={tmp_path}", f"--veridger-results={tmp_path / 'r.ndjson'}")
    assert proc.returncode == 4 and "symlink or reparse point" in proc.stderr, proc.stdout + proc.stderr
    assert not ran.exists()


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6988")
def test_a_folder_swapped_for_a_link_after_the_check_never_gives_a_file_from_outside(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    outside = tmp_path / "outside"
    _write(outside, "test_t.py", f"{UNIT_MODULE}def test_LEAKED_SECRET():\n    pass\n")
    real_open = os.open

    # the folder "sub" is swapped when the file of the named folder is about to be opened
    for trigger in ("first", "sub"):
        project = tmp_path / f"project-{trigger}"
        for folder in ("first", "sub"):
            _write(project, f"{folder}/test_t.py", f"{UNIT_MODULE}def test_{folder}():\n    pass\n")
        swapped: list[Path] = []

        def swapping_open(file: Any, *args: Any, **kwargs: Any) -> int:
            if not swapped and Path(file) == project / trigger / "test_t.py":
                swapped.append(Path(file))
                (project / "sub").rename(project / "aside")
                _link_or_junction(project / "sub", outside)
            return real_open(file, *args, **kwargs)

        out = tmp_path / f"{trigger}.ndjson"
        monkeypatch.setattr(os, "open", swapping_open)
        with pytest.raises(vd.DiscoveryError, match="symlink or reparse point|changed while it was read"):
            vd.run([f"--out={out}", f"--root={project}", str(project / "first" / "test_t.py"), str(project / "sub" / "test_t.py")])
        monkeypatch.setattr(os, "open", real_open)
        assert swapped and not out.exists(), trigger


@veridger_case("PG_LEDGER_MCP-TC-UNIT-7981")
def test_a_folder_swapped_for_a_link_while_the_output_is_written_gets_no_output(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    folder, aside = tmp_path / "out", tmp_path / "aside"
    real_opened = vp._opened

    @contextlib.contextmanager
    def opened_and_swapped(*args: Any, **text: Any) -> Any:
        with real_opened(*args, **text) as handle:
            yield handle
        folder.rename(aside)
        _link_or_junction(folder, aside)

    monkeypatch.setattr(vp, "_opened", opened_and_swapped)
    with pytest.raises(OSError, match="symlink or reparse point"):
        vp.write_ndjson_atomically(str(folder / "r.ndjson"), [vp.format_header_line()])
    assert list(aside.iterdir()) == []


@veridger_case("PG_LEDGER_MCP-TC-UNIT-8130")
def test_a_failed_write_removes_no_file_of_somebody_else(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch, capsys: pytest.CaptureFixture[str]
) -> None:
    folder, outside = tmp_path / "out", tmp_path / "outside"
    real_opened = vp._opened
    foreign: list[Path] = []

    @contextlib.contextmanager
    def opened_and_swapped(*args: Any, **text: Any) -> Any:
        with real_opened(*args, **text) as handle:
            yield handle
        [temporary] = folder.iterdir()
        foreign.append(_write(outside, temporary.name, "of somebody else"))
        folder.rename(tmp_path / "aside")
        _link_or_junction(folder, outside)

    monkeypatch.setattr(vp, "_opened", opened_and_swapped)
    with pytest.raises(OSError, match="symlink or reparse point") as refused:
        vp.write_ndjson_atomically(str(folder / "r.ndjson"), [vp.format_header_line()])
    assert list(outside.iterdir()) == foreign
    assert foreign[0].read_text(encoding="utf-8") == "of somebody else"
    # the file that is left behind is named: as a note of the error, or on Python 3.10 as a warning
    said = "".join(getattr(refused.value, "__notes__", ())) + capsys.readouterr().err
    assert f"failed to remove temporary file {folder / foreign[0].name}" in said


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6989")
def test_a_file_is_read_only_as_the_one_that_was_looked_at_and_below_plain_folders(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    file = _write(tmp_path, "sub/plain.txt", "looked at")
    other, later = _write(tmp_path, "other.txt", "another"), _write(tmp_path, "later.txt", "a later one")
    real_open = os.open

    def another_file() -> Path:
        os.replace(other, file)
        return file

    def another_file_after_the_opening() -> Path:
        # not every system replaces a file that is open, so the one that was looked at is opened where it is moved to
        opened = file.rename(tmp_path / "opened.txt")
        later.rename(file)
        return opened

    def the_same_file_through_a_link() -> Path:
        file.parent.rename(tmp_path / "aside")
        _link_or_junction(file.parent, tmp_path / "aside")
        return file

    assert vp.read_plain_file(file, 100) == b"looked at"
    # each change happens between the two looks at the file, and one check alone can see it
    for change, refusal in ((another_file, "changed while it was read"), (another_file_after_the_opening, "changed while it was read"),
                            (the_same_file_through_a_link, "symlink or reparse point")):
        def changing_open(path: Any, *args: Any, **kwargs: Any) -> int:
            return real_open(change() if Path(path) == file else path, *args, **kwargs)

        with monkeypatch.context() as patched:
            patched.setattr(os, "open", changing_open)
            with pytest.raises(OSError, match=refusal):
                vp.read_plain_file(file, 100)


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6990")
def test_the_reader_for_the_migration_takes_the_paths_as_the_discovery_does_and_says_what_is_wrong_in_one_line(tmp_path: Path) -> None:
    project, outside = tmp_path / "project", tmp_path / "outside"
    suite = _write(project, "test_old.py", "from veridger_sdk import veridger_case\n\n\n"
                   "@veridger_case(kind='UNIT', test_ref='cart.adds')\ndef test_adds():\n    pass\n")
    outside.mkdir()
    linked = project / "linked"
    _link_or_junction(linked, outside)
    listing = _write(project, "files.list", f"{suite}\0")
    _write(outside, "files.list", f"{suite}\0")

    def migrate(*given: str) -> subprocess.CompletedProcess[str]:
        return _run_discover(project, *given, script="veridger_migrate.py")

    root, files, out = f"--root={project}", f"--files0-from={listing}", project / "out.json"
    refusals = (
        (("badarg",), "unknown option: 'badarg'"), ((root, files, f"--out={out}", "--sdk=x"), "unknown option: '--sdk=x'"),
        ((root, files, f"--out={out}", root), f"an option given twice: {root!r}"),
        ((), "--root=<path> is required"), ((root, f"--out={out}"), "--files0-from=<path> is required"),
        ((root, files), "--out=<path> is required"), ((root, files, "--out"), "--out=<path> is required"),
        ((root, files, f"--out={linked / 'out.json'}"), "symlink or reparse point"),
        ((root, files, f"--out={linked}{os.sep}..{os.sep}out.json"), "step back out"),
        ((root, files, f"--out={out} "), "white space"), ((root, files, f"--out={project / 'NUL.json'}"), "reserved device name"),
        ((f"--root={linked}", files, f"--out={out}"), "invalid --root"),
        ((root, f"--files0-from={linked / 'files.list'}", f"--out={out}"), "invalid --files0-from"),
    )
    for (args, why), refused in zip(refusals, _at_once(partial(migrate, *args) for args, _ in refusals), strict=True):
        assert (refused.returncode, refused.stdout, refused.stderr.count("\n")) == (2, "", 1), (args, refused.stderr)
        assert refused.stderr.startswith("veridger-migrate: ") and why in refused.stderr, (args, refused.stderr)
    assert [p.name for p in outside.iterdir()] == ["files.list"] and not out.exists(), "a refusal writes nothing"

    done = migrate(root, files, f"--out={out}")
    assert (done.returncode, done.stdout, done.stderr) == (0, "", "")
    [source] = json.loads(out.read_text(encoding="utf-8"))
    assert (source["path"], source["tests"][0]["refs"], source["tests"][0]["kind"]) == ("test_old.py", ["cart.adds"], "UNIT")
    assert sorted(p.name for p in project.iterdir()) == ["files.list", "linked", "out.json", "test_old.py"], "no temporary file is left"


@veridger_case("PG_LEDGER_MCP-TC-UNIT-8131")
def test_the_reader_for_the_migration_keeps_two_classes_of_one_name_apart(tmp_path: Path) -> None:
    suite = _write(tmp_path, "test_old.py", "from veridger_sdk import veridger_case\n\n\n" + "\n\n".join(
        f'@veridger_case(kind="{kind}")\nclass TestCart:\n    def test_{name}(self):\n        pass\n'
        for kind, name in (("UNIT", "adds"), ("INT", "stores"))))
    listing, out = _write(tmp_path, "files.list", f"{suite}\0"), tmp_path / "out.json"
    done = _run_discover(tmp_path, f"--root={tmp_path}", f"--files0-from={listing}", f"--out={out}", script="veridger_migrate.py")
    assert (done.returncode, done.stderr) == (0, "")
    [source] = json.loads(out.read_text(encoding="utf-8"))
    assert [(test["name"], test["kind"]) for test in source["tests"]] == [
        ("test_old.TestCart.test_adds", "UNIT"), ("test_old.TestCart.test_stores", "INT")]
    # each class gets the edit that states its kind
    places = {holder["key"]: holder["edits"][0]["start"] for holder in source["holders"]}
    text = suite.read_bytes().decode("utf-8")
    assert [[places[key] for key in test["holders"]] for test in source["tests"]] == [
        [text.index('@veridger_case(kind="UNIT")')], [text.index('@veridger_case(kind="INT")')]]


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6991")
def test_what_fails_afterwards_never_replaces_the_first_error(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    class BrokenStream(io.TextIOBase):
        def write(self, _text: str) -> int:
            raise BrokenPipeError("the reader is gone")

    closed = io.StringIO()
    closed.close()
    real_unlink = os.unlink

    def fail_replace(_src: Any, _dst: Any) -> None:
        raise NoNotes("rename refused")

    def fail_unlink(path: Any, *, dir_fd: int | None = None) -> None:
        real_unlink(path, dir_fd=dir_fd)
        raise OSError("unlink refused")

    kindless = _write(tmp_path, "test_kindless.py", "def test_one():\n    pass\n")
    for stream in (BrokenStream(), closed, None):
        with monkeypatch.context() as patched:
            patched.setattr(vp.os, "replace", fail_replace)
            _patch_unlink(patched, fail_unlink)
            patched.setattr(sys, "stderr", stream)
            with pytest.raises(NoNotes, match="rename refused"):
                vp.write_ndjson_atomically(str(tmp_path / "out.ndjson"), [vp.format_header_line()])
            # a problem that nobody can read is still told by the exit status
            plugin = _plugin(tmp_path, manifest_out=str(tmp_path / "m.ndjson"))
            plugin.pytest_runtest_logreport(_report(f"{kindless.name}::test_one", "call", "passed"))
            assert _finish(plugin) == 4

    class FailingHandle:
        def __init__(self, fd: int):
            self.fd = fd

        def fileno(self) -> int:
            return self.fd

        def read(self, _size: int) -> bytes:
            raise OSError("read refused")

        def close(self) -> None:
            os.close(self.fd)
            raise OSError("close refused")

    plain = _write(tmp_path, "plain.txt", "abc")
    with monkeypatch.context() as patched:
        patched.setattr(vp.os, "fdopen", lambda fd, _mode: FailingHandle(fd))
        with pytest.raises(OSError, match="read refused"):
            vp.read_plain_file(plain, 10)


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6992")
def test_a_name_that_is_long_or_holds_a_number_of_a_ledger_never_costs_the_output(tmp_path: Path) -> None:
    long_name = "test_" + "\u00e9" * 300
    suite = _write(tmp_path, "ACME-I-0001/test_ok.py", _numbered_functions(["test_ok", long_name, f"{long_name}_b"]))
    run = _run(tmp_path)
    assert run.returncode == 0, run.stdout + run.stderr
    assert run.outcomes == {_case(1): "PASS", _case(2): "PASS", _case(3): "PASS"}
    names = list(run.kept)
    assert names[0] == "ACME-I-0001.test_ok.test_ok", "a name is there to be read"
    assert all(len(name.encode("utf-8")) <= vp.MAX_NAME_BYTES and name[-17] == "~" for name in names[1:])
    assert {row["path"] for row in run.kept.values()} == {"[id]/test_ok.py"}
    assert _static_tests(tmp_path, suite) == run.tests


@veridger_case("PG_LEDGER_MCP-TC-UNIT-8366")
def test_a_link_that_fails_for_another_reason_than_the_right_to_link_is_no_junction(
        tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    target = tmp_path / "target"
    target.mkdir()

    def broken(*_: Any, **__: Any) -> None:
        raise OSError("the disk is gone")

    monkeypatch.setattr(os, "symlink", broken)

    with pytest.raises(OSError, match="the disk is gone"):
        _link_or_junction(tmp_path / "link", target)
    assert not (tmp_path / "link").exists()


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6993")
def test_the_file_of_a_nodeid_comes_off_before_the_parameters_do(tmp_path: Path) -> None:
    for nodeid, expected in {
        "pkg/route[v1]/test_api.py::test_get": ("pkg/route[v1]/test_api.py", "test_get"),
        "pkg/route[v1]/test_api.py::test_post[a]": ("pkg/route[v1]/test_api.py", "test_post[a]"),
        "./pkg/test_cart.py::TestCart::test_add[1-2]": ("pkg/test_cart.py", "TestCart::test_add[1-2]"),
        "a/test_p.py::test_x[b.py::c]": ("a/test_p.py", "test_x[b.py::c]"),
        "dir.py::foo/test_a.py::test_x": ("dir.py::foo/test_a.py", "test_x"),
        "dir.py::[x]/test_a.py::test_x[c.py::d/e]": ("dir.py::[x]/test_a.py", "test_x[c.py::d/e]"),
        "dir.py::foo/test_a.py": ("dir.py::foo/test_a.py", ""),
        "a/test_p.py": ("a/test_p.py", ""),
        "data/case[1].yaml": ("data/case[1].yaml", ""),
    }.items():
        assert vp.split_nodeid(nodeid) == expected, nodeid

    places = [("test_x",), ("test_ip",), ("TestCls", "test_m"), ("TestCls", "test_m1"), ("TestCls", "test_foo"),
              ("TestCls", "TestIn", "test_m")]
    tests = [SimpleNamespace(place=place) for place in places]
    for names, place in {
        "test_ip[fe80::1]": ("test_ip",),
        "test_x[[1]]": ("test_x",),
        "test_x[a\nb]": ("test_x",),
        "test_x@group": ("test_x",),
        "test_x[a]@group": ("test_x",),
        "TestCls[1]::test_m": ("TestCls", "test_m"),
        "TestCls[a[0]]::test_m1": ("TestCls", "test_m1"),
        "TestCls[[1]]::test_m1": ("TestCls", "test_m1"),
        "TestCls[a]::test_foo]::test_m1": ("TestCls", "test_m1"),
        "TestCls[a]::test_foo[b]::test_m1": ("TestCls", "test_m1"),
        "TestCls[]]::TestIn[[]::test_m[x::y]": ("TestCls", "TestIn", "test_m"),
        "TestCls[a]::TestIn[b]::TestIn::test_m": ("TestCls", "TestIn", "test_m"),
        "test_x[": None, "test_x]": None, "TestCls[::test_m": None,
        "test_other": None, "test_x2": None, "xtest_x": None,
    }.items():
        assert [test.place for test in vp._tests_below(names, tests)] == ([] if place is None else [place]), names
        assert place is None or vp.is_run_of(names, place), names
    assert not vp.is_run_of("test_x", ())
    # a search that tries every way to divide such a text into names and parameters never comes to an end
    nested = ("TestIn",) * 20
    many = "TestIn[" + "x]::TestIn[" * 500
    assert not vp.is_run_of(f"{many}x", nested)
    assert vp.is_run_of(f"{many}x]", nested)
    in_class = places[2:]
    assert [[test.place for test in vp._tests_below(names, tests)] for names in ("", "TestCls", "TestCls[a[0]]", "TestCls[1]::TestIn")
            ] == [places, in_class, in_class, in_class[-1:]]
    # a class that was not collected loses all of its tests, also when its parameters read like the name of one of them
    assert [test.place for test in vp._tests_below("TestCls[a]::test_foo[1]]", tests, uncollected=True)] == in_class
    assert [test.place for test in vp._tests_below("TestCls[1]::TestIn", tests, uncollected=True)] == in_class[-1:]

    suite = _write(tmp_path, "route[v1]/test_api.py", f"import pytest\n{UNIT_MODULE}"
                   "@pytest.mark.parametrize('ip', ['fe80::1', 'a]::b', '[1]::c'])\n"
                   f'@veridger_case("{_case(1)}")\ndef test_get(ip):\n    pass\n\n\n'
                   f'@veridger_case("{_case(2)}")\ndef test_post():\n    pass\n')
    # pytest takes no '[' in an argument, but it collects such a folder
    run = _run(tmp_path)
    assert run.returncode == 0, run.stdout + run.stderr
    assert list(run.kept) == ["route[v1].test_api.test_get", "route[v1].test_api.test_post"]
    assert run.results is not None
    assert [p["name"] for p in run.results[_case(1)]["parts"]] == ["test_get[fe80::1]", "test_get[a]::b]", "test_get[[1]::c]"]
    assert _static_tests(tmp_path, suite) == run.tests


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6994")
def test_a_class_with_brackets_in_its_parameters_keeps_its_methods_apart(tmp_path: Path) -> None:
    body = "".join(f'    @veridger_case("{_case(i)}")\n    def {name}(self):\n        pass\n\n'
                   for i, name in enumerate(("test_m1", "test_foo"), 1))
    _write(tmp_path, "test_p.py", f"{UNIT_MODULE}class TestParam:\n{body}")
    for class_name in ("TestParam", "TestParam[a[0]]", "TestParam[[1]]", "TestParam[a]::test_foo]"):
        # a worker that crashed names the nodeid alone
        crashed = _plugin(tmp_path)
        crashed.pytest_runtest_logreport(_report(f"test_p.py::{class_name}::test_m1", "???", "failed", "worker 'gw0' crashed"))
        assert _finish(crashed) == 0
        assert [(case_id, result.joined.outcome) for case_id, result in crashed.results] == [(_case(1), "ERROR")], class_name
        for below, expected in (("", [_case(1), _case(2)]), ("::test_m1", [_case(1)])):
            broken = _plugin(tmp_path)
            broken.pytest_collectreport(SimpleNamespace(nodeid=f"test_p.py::{class_name}{below}", failed=True, skipped=False,
                                                       longreprtext="E   x"))
            assert [case_id for case_id, _ in broken.results] == expected, (class_name, below)


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6995")
def test_a_folder_whose_conftest_cannot_be_loaded_is_an_error_of_every_test_below_it(tmp_path: Path) -> None:
    test = UNIT_MODULE + '@veridger_case("{}")\ndef test_{}():\n    pass\n'
    _write(tmp_path, "test_ok.py", test.format(_case(1), "ok"))
    conftest = _write(tmp_path, "sub/conftest.py", "import no_such_module_anywhere\n")
    _write(tmp_path, "sub/test_inner.py", test.format(_case(2), "inner"))
    _write(tmp_path, "sub/deep/er/test_deep.py", test.format(_case(3), "deep"))
    _write(tmp_path, "sub/package/__init__.py", "")
    _write(tmp_path, "sub/package/test_packed.py", test.format(_case(4), "packed"))
    # neither of these is a file that pytest would collect
    _write(tmp_path, "sub/helpers.py", test.format(_case(5), "helper"))
    _write(tmp_path, "sub/node_modules/test_foreign.py", test.format(_case(6), "foreign"))

    expected = {_case(1): "PASS", _case(2): "ERROR", _case(3): "ERROR", _case(4): "ERROR"}
    run = _run(tmp_path, "--continue-on-collection-errors")
    assert (run.returncode, run.outcomes) == (1, expected), run.stdout + run.stderr
    assert run.results is not None
    assert "No module named 'no_such_module_anywhere'" in run.results[_case(3)]["message"]
    assert run.kept["sub.deep.er.test_deep.test_deep"]["path"] == "sub/deep/er/test_deep.py"

    conftest.write_text("import pytest\n\npytest.skip('not on this system', allow_module_level=True)\n", encoding="utf-8")
    assert _run(tmp_path).outcomes == {case_id: "PASS" if case_id == _case(1) else "SKIP" for case_id in expected}

    # a file below that shows no tests, or a folder that cannot be listed, would lose them without a word
    conftest.write_text("import no_such_module_anywhere\n", encoding="utf-8")
    broken = _write(tmp_path, "sub/test_syntax.py", "def test_x(:\n")
    run = _run(tmp_path, "--continue-on-collection-errors")
    assert (run.tests, run.results) == (None, None)
    assert "sub/test_syntax.py:1: Python cannot parse it" in run.stderr
    broken.unlink()
    _write(tmp_path, "listed_folders.py", """import pytest


class Listed(pytest.Directory):
    def collect(self):
        raise ValueError("the list of tests is broken")


def pytest_collect_directory(path, parent):
    return Listed.from_parent(parent, path=path) if path.name == "deep" else None
""")
    run = _run(tmp_path, "-p", "listed_folders", "--continue-on-collection-errors",
               env={"PYTHONPATH": f"{ADAPTER_DIR}{os.pathsep}{tmp_path}"})
    assert (run.tests, run.results) == (None, None)
    assert "not known: sub: ValueError: the list of tests is broken" in run.stderr


@veridger_case("PG_LEDGER_MCP-TC-UNIT-8132")
def test_a_folder_whose_conftest_cannot_be_loaded_holds_none_of_the_files_that_a_conftest_above_leaves_out(tmp_path: Path) -> None:
    _write(tmp_path, "conftest.py", """import pytest

collect_ignore = ["sub/test_listed.py"]
collect_ignore_glob = ["sub/deep/*_off.py"]


def pytest_ignore_collect(collection_path):
    return True if collection_path.name == "test_hooked.py" else None


class Late(pytest.Dir):
    is_there = False

    def collect(self):
        if not self.is_there:
            self.is_there = True
            raise OSError("not there yet")
        return super().collect()


def pytest_collect_directory(path, parent):
    return Late.from_parent(parent, path=path) if path.name == "late" else None
""")
    _write(tmp_path, "sub/conftest.py", "import no_such_module_anywhere\n")
    # this folder fails after its own conftest.py was loaded, which then counts for it and the folders below
    _write(tmp_path, "late/conftest.py", 'collect_ignore = ["test_own.py"]\ncollect_ignore_glob = ["deep/*_off.py"]\n')
    files = ("test_ok.py", "sub/test_inner.py", "sub/deep/test_deep.py", "sub/test_listed.py", "sub/deep/test_glob_off.py",
             "sub/deep/test_hooked.py", "late/test_late.py", "late/test_own.py", "late/deep/test_own_off.py", "late/test_hooked.py")
    for i, file in enumerate(files, 1):
        _write(tmp_path, file, f'{UNIT_MODULE}@veridger_case("{_case(i)}")\ndef test_{i}():\n    pass\n')
    run = _run(tmp_path, "--continue-on-collection-errors")
    assert run.outcomes == {_case(1): "PASS", _case(2): "ERROR", _case(3): "ERROR", _case(7): "ERROR"}, run.stdout + run.stderr
    assert len(run.kept) == 4


@veridger_case("PG_LEDGER_MCP-TC-UNIT-8133")
def test_the_results_alone_are_written_and_the_skipped_tests_that_they_lose_are_said(tmp_path: Path) -> None:
    _write(tmp_path, "test_ok.py", _numbered_functions(["test_ok"]))
    _write(tmp_path, "sub/conftest.py", "import pytest\n\npytest.skip('not on this system', allow_module_level=True)\n")
    _write(tmp_path, "sub/test_inner.py", f'{UNIT_MODULE}@veridger_case("{_case(2)}")\ndef test_inner():\n    pass\n')
    _write(tmp_path, "sub/test_syntax.py", "def test_x(:\n")
    results_out = tmp_path / "r.ndjson"
    alone, both = _at_once((partial(_run_pytest, tmp_path, f"--veridger-results={results_out}"), partial(_run, tmp_path)))
    assert alone.returncode == 0, alone.stdout + alone.stderr
    assert {row["case_id"]: row["outcome"] for row in _read_ndjson(results_out)[1:]} == {_case(1): "PASS", _case(2): "SKIP"}
    assert "sub/test_syntax.py:1: Python cannot parse it" in alone.stderr
    assert "no result is recorded for them" in alone.stderr
    # a manifest without them would say that they are gone
    assert (both.returncode, both.tests, both.results) == (4, None, None)


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6996")
def test_a_worker_hands_over_the_files_of_a_folder_that_it_could_not_collect(tmp_path: Path) -> None:
    _write(tmp_path, "sub/test_inner.py", _numbered_functions(["test_inner"]))

    class Folder(pytest.Directory):
        nodeid = "sub"

        def collect(self) -> Any:
            return [SimpleNamespace(nodeid=f"{self.nodeid}/test_inner.py")]

    folder: Any = Folder.__new__(Folder)
    folder.path = tmp_path / "sub"
    folder.config = SimpleNamespace(pluginmanager=pytest.PytestPluginManager())
    report: Any = pytest.CollectReport("sub", "failed", "E   ImportError: missing dep", None)
    worker, controller = _plugin(tmp_path, is_xdist_worker=True), _plugin(tmp_path)
    worker.pytest_collectstart(folder)
    worker.pytest_collectreport(report)
    # the way of pytest-xdist: the report as builtin values, sent as JSON and made a report again
    sent = pytest.CollectReport._from_json(json.loads(json.dumps(report._to_json())))
    for _ in range(2):
        controller.pytest_collectreport(sent)
    assert _finish(controller) == 0
    assert [(case_id, result.joined.outcome, len(result.parts)) for case_id, result in controller.results] == [(_case(1), "ERROR", 1)]


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6997")
def test_the_folder_of_the_nodeids_may_be_another_one_than_the_project_root(tmp_path: Path) -> None:
    broken = _write(tmp_path, "py/tests/test_b.py", f'{UNIT_MODULE}import no_such_module_anywhere\n\n\n@veridger_case("{_case(1)}")\n'
                    "def test_b():\n    pass\n")
    run = _run(tmp_path / "py", f"--veridger-project-root={tmp_path}")
    assert run.outcomes == {_case(1): "ERROR"}
    assert run.tests == _static_tests(tmp_path, broken)
    assert list(run.kept) == ["py.tests.test_b.test_b"]


@veridger_case("PG_LEDGER_MCP-TC-UNIT-7982")
def test_a_nodeid_that_leads_out_of_the_root_folder_of_pytest_gives_no_test(
    tmp_path: Path, capsys: pytest.CaptureFixture[str]
) -> None:
    secret = _write(tmp_path, "outside/test_secret.py", _numbered_functions(["test_secret"]))
    project = tmp_path / "project"
    _write(project, "sub/test_own.py", _numbered_functions(["test_own"]))
    # the last one comes back to a file of the project, but only by a way out of the folder
    for file in ("../outside/test_secret.py", "sub/../../outside/test_secret.py", secret.as_posix(), "../project/sub/test_own.py"):
        plugin = _plugin(project)
        plugin.pytest_runtest_logreport(_report(f"{file}::test_secret", "???", "failed", "worker 'gw0' crashed"))
        assert (plugin.tests, plugin.results) == ([], []), file
        assert "outside the root folder of pytest" in capsys.readouterr().err, file
        # a file that was not collected is a loss that keeps the files from being written
        plugin.pytest_collectreport(SimpleNamespace(nodeid=file, failed=True, skipped=False, longreprtext="E   ImportError: x"))
        assert (plugin.tests, _finish(plugin)) == ([], 4), file
        assert not (project / "r.ndjson").exists(), file


@veridger_case("PG_LEDGER_MCP-TC-UNIT-8134")
def test_a_nodeid_of_a_file_outside_the_project_gives_no_test(tmp_path: Path, capsys: pytest.CaptureFixture[str]) -> None:
    """The root folder of pytest may hold more than the project."""
    _write(tmp_path, "other/test_other.py", _numbered_functions(["test_other"]))
    project = tmp_path / "project"
    _write(project, "sub/test_own.py", _numbered_functions(["test_own"]))
    plugin = _plugin(project, nodeid_root=tmp_path)
    plugin.pytest_runtest_logreport(_report("other/test_other.py::test_other", "???", "failed", "worker 'gw0' crashed"))
    assert (plugin.tests, plugin.results) == ([], [])
    assert "outside the project root" in capsys.readouterr().err
    plugin.pytest_runtest_logreport(_report("project/sub/test_own.py::test_own", "???", "failed", "worker 'gw0' crashed"))
    assert [(test.name, test.path) for test in plugin.tests] == [("sub.test_own.test_own", "sub/test_own.py")]
    plugin.pytest_collectreport(
        SimpleNamespace(nodeid="other/test_other.py", failed=True, skipped=False, longreprtext="E   ImportError: x"))
    assert (len(plugin.tests), _finish(plugin)) == (1, 4)
    assert not (project / "r.ndjson").exists()


_DISABLED = {
    "unittest.skipUnless(False, 'r')": True, "unittest.skipUnless(condition=False, reason='r')": True,
    "unittest.skipUnless(0, 'r')": True, "unittest.skipUnless(True, 'r')": False, "unittest.skipUnless(not True, 'r')": True,
    "unittest.skipIf(1, 'r')": True, "unittest.skipIf('text', 'r')": True, "unittest.skipIf('', 'r')": False,
    "unittest.skip('r')": True, "pytest.mark.skip": True, "pytest.mark.skipif(1, reason='r')": True,
    "pytest.mark.skipif(0, reason='r')": False, "pytest.mark.skipif(False, True, reason='r')": True,
    "pytest.mark.skipif([], reason='r')": False, "pytest.mark.skipif([0], reason='r')": True,
    "pytest.mark.skipif(reason='r')": True, "pytest.mark.skipif(True, condition=False, reason='r')": False,
    "pytest.mark.skipif('True', reason='r')": False, "pytest.mark.skipif(not 0, reason='r')": True,
    "named_skip": True,
    "unittest.case.skip('r')": True, "unittest.case.skipIf(True, 'r')": True, "unittest.case.skipIf(condition=False, reason='r')": False,
    "unittest.case.skipUnless(False, 'r')": True, "case.skip('r')": True,
}


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6998")
def test_static_discovery_and_a_run_agree_on_what_a_literal_condition_disables(tmp_path: Path) -> None:
    functions = "".join(f"@{decorator}\ndef test_f{i}():\n    pass\n\n\n" for i, decorator in enumerate(_DISABLED))
    methods = "".join(f"@{decorator}\nclass TestC{i}(unittest.TestCase):\n    def test_m(self):\n        pass\n\n\n"
                      for i, decorator in enumerate(_DISABLED))
    # a test that one of its classes runs is not disabled
    shared = ("class Shared:\n    def test_s(self):\n        pass\n\n\n@pytest.mark.skip\nclass TestOff(Shared):\n    pass\n\n\n"
              "class TestOn(Shared):\n    pass\n\n\nclass Off:\n    def test_o(self):\n        pass\n\n\n"
              "@pytest.mark.skip\nclass TestOffToo(Off):\n    pass\n")
    suite = _write(tmp_path, "test_conditions.py", f"import unittest\nfrom unittest import case\n\nimport pytest\n{UNIT_MODULE}"
                   f"named_skip = pytest.mark.skipif(True, reason='r')\n\n\n{functions}{methods}{shared}")
    runtime, static = _collect_runtime_and_static(tmp_path, suite)
    assert static == runtime
    for i, (decorator, expected) in enumerate(_DISABLED.items()):
        assert static[f"test_conditions.test_f{i}"].get("disabled", False) is expected, decorator
        assert static[f"test_conditions.TestC{i}.test_m"].get("disabled", False) is expected, decorator
    assert "disabled" not in static["test_conditions.Shared.test_s"]
    assert static["test_conditions.Off.test_o"]["disabled"] is True


_BOUND_AGAIN = (
    "import math as slow", "import slow.inner", "from math import pi as slow", "slow = 1", "class slow:\n    pass",
    "match 1:\n    case slow:\n        pass",
    "match [1]:\n    case [*slow]:\n        pass", "match {}:\n    case {**slow}:\n        pass",
    "def change():\n    global slow\n    slow = 1\n\n\nchange()", "def helper(size=(slow := 1)):\n    return size",
    "def helper(*, size=(slow := 1)):\n    return size", "helper = lambda size=(slow := 1): size",
    "@(slow := staticmethod)\ndef helper():\n    pass", "class Helper:\n    global slow\n    slow = 1",
    "class Helper:\n    def change(self):\n        global slow\n        slow = 1\n\n\nHelper().change()",
    "class Helper((slow := object)):\n    pass",
    "class Helper(metaclass=(slow := type)):\n    pass", "@(slow := staticmethod)\nclass Helper:\n    pass",
)
_BOUND_ELSEWHERE = (
    "def helper(slow):\n    return slow", "def helper():\n    slow = 1\n    return slow", "helper = lambda slow: slow",
    "sizes = [slow for slow in (1, 2)]", "class Helper:\n    slow = 1", "class Helper:\n    def slow(self):\n        pass",
    "class Helper[slow]:\n    pass", "class Helper:\n    class slow:\n        pass", "type Sizes[slow] = list[slow]",
    # a function that nothing calls changes nothing
    "def change():\n    global slow\n    slow = 1",
    "class Helper:\n    def change(self):\n        global slow\n        slow = 1",
    # the name of a clause that does not run keeps its value
    "try:\n    pass\nexcept OSError as slow:\n    pass",
)
# in a class a name is that of the module until the class gives it a value, and the class inside does not see that value
_BOUND_IN_A_CLASS = """slow = pytest.mark.skip
fast = pytest.mark.usefixtures()


class TestOuter:
    @slow
    def test_above(self):
        pass

    slow = pytest.mark.usefixtures()
    fast = pytest.mark.skip

    @slow
    def test_slow(self):
        pass

    @fast
    def test_fast(self):
        pass

    class TestInner:
        @slow
        def test_slow(self):
            pass

        @fast
        def test_fast(self):
            pass


class TestOwnName:
    @slow
    def slow(self):
        pass

    @fast
    def test_fast(self):
        pass


class TestMarked:
    slow = pytest.mark.usefixtures()
    pytestmark = slow

    def test_one(self):
        pass


@slow
class TestDecorated:
    slow = 1

    def test_one(self):
        pass


class TestClauseNotRun:
    try:
        pass
    except OSError as slow:
        pass

    @slow
    def test_one(self):
        pass


class TestClauseRan:
    # the clause removes the name of the class, which then is that of the module again
    fast = pytest.mark.skip
    try:
        raise OSError
    except OSError as fast:
        pass

    @fast
    def test_one(self):
        pass
"""


@veridger_case("PG_LEDGER_MCP-TC-UNIT-8135")
def test_static_discovery_knows_a_named_mark_only_while_the_module_gives_the_name_no_other_value(tmp_path: Path) -> None:
    def suites(folder: str, statements: tuple[str, ...]) -> list[Path]:
        return [_write(tmp_path, f"{folder}/test_{i}.py", f"import pytest\n{UNIT_MODULE}slow = pytest.mark.skip\n{statement}\n\n\n"
                       "@slow\ndef test_one():\n    pass\n") for i, statement in enumerate(statements)]

    again = _static_tests(tmp_path, *suites("again", _BOUND_AGAIN))
    assert {statement: again[f"again.test_{i}.test_one"].get("disabled", False) for i, statement in enumerate(_BOUND_AGAIN)} == {
        statement: False for statement in _BOUND_AGAIN}
    # what gives the name no new value takes nothing from the mark, as the run shows
    runtime, static = _collect_runtime_and_static(tmp_path, *suites("elsewhere", _BOUND_ELSEWHERE))
    assert static == runtime
    assert [row.get("disabled", False) for row in static.values()] == [True] * len(_BOUND_ELSEWHERE)


@veridger_case("PG_LEDGER_MCP-TC-UNIT-8144")
def test_static_discovery_reads_a_named_mark_in_a_class_by_the_scope_that_python_takes(tmp_path: Path) -> None:
    suite = _write(tmp_path, "test_scopes.py", f"import pytest\n{UNIT_MODULE}{_BOUND_IN_A_CLASS}")
    runtime, static = _collect_runtime_and_static(tmp_path, suite)
    assert static == runtime
    assert {name.removeprefix("test_scopes."): row.get("disabled", False) for name, row in static.items()} == {
        "TestOuter.test_above": True, "TestOuter.test_slow": False, "TestOuter.test_fast": True,
        "TestOuter.TestInner.test_slow": True, "TestOuter.TestInner.test_fast": False, "TestOwnName.test_fast": False,
        "TestMarked.test_one": False, "TestDecorated.test_one": True, "TestClauseNotRun.test_one": True,
        "TestClauseRan.test_one": False}


# each takes the mark that the name stands for where it is read, in the ways in which Python gives a name its value
_NAMED_IN_PYTHON_WAYS = {
    "class_deletes_module": "slow = pytest.mark.usefixtures()\n\n\nclass Helper:\n    global slow\n    del slow\n\n\n"
                            "slow = pytest.mark.skip\n\n\n@slow\ndef test_one():\n    pass\n",
    "assigned_again": "slow = pytest.mark.usefixtures()\nslow = pytest.mark.skip\n\n\n@slow\ndef test_one():\n    pass\n\n\n"
                      "slow = pytest.mark.usefixtures()\n\n\n@slow\ndef test_two():\n    pass\n",
    "annotated_in_parentheses": "(slow): object = pytest.mark.skip\n\n\n@slow\ndef test_one():\n    pass\n",
    "class_global": "class Helper:\n    global slow\n    slow = pytest.mark.skip\n\n\n@slow\ndef test_one():\n    pass\n",
    "unpacked": "slow, fast = pytest.mark.skip, pytest.mark.usefixtures()\n\n\n@slow\ndef test_one():\n    pass\n\n\n"
                "@fast\ndef test_two():\n    pass\n",
    "walrus": "@(slow := pytest.mark.skip)\ndef test_one():\n    pass\n\n\n@slow\ndef test_two():\n    pass\n\n\n"
              "other = (off := pytest.mark.skip)\n\n\n@off\ndef test_three():\n    pass\n",
    "called_alias": "skip_if = pytest.mark.skipif\n\n\n@skip_if(True, reason='r')\ndef test_one():\n    pass\n",
}


@veridger_case("PG_LEDGER_MCP-TC-UNIT-8444")
def test_static_discovery_and_a_run_agree_on_a_mark_name_however_python_binds_it(tmp_path: Path) -> None:
    files = [_write(tmp_path, f"test_{name}.py", f"import pytest\n{UNIT_MODULE}{source}")
             for name, source in _NAMED_IN_PYTHON_WAYS.items()]
    runtime, static = _collect_runtime_and_static(tmp_path, *files)
    assert static == runtime
    assert {name.removeprefix("test_"): row.get("disabled", False) for name, row in static.items()} == {
        "class_deletes_module.test_one": True, "assigned_again.test_one": True, "assigned_again.test_two": False,
        "annotated_in_parentheses.test_one": True, "class_global.test_one": True, "unpacked.test_one": True,
        "unpacked.test_two": False, "walrus.test_one": True, "walrus.test_two": True, "walrus.test_three": True,
        "called_alias.test_one": True}


# each is read otherwise than pytest reads it unless the discovery follows what Python and MarkDecorator do
_DRIFTING = {
    "walrus_nested": "@(outer := (inner := pytest.mark.skip))\ndef test_one():\n    pass\n\n\n@inner\ndef test_two():\n"
                     "    pass\n\n\n@outer\ndef test_three():\n    pass\n",
    "walrus_generator": "@(marks := pytest.mark).skip\ndef test_one():\n    pass\n\n\n@marks.skip\ndef test_two():\n"
                        "    pass\n",
    "walrus_condition": "@pytest.mark.skipif((outer := (inner := True)), reason='r')\ndef test_one():\n    pass\n",
    "called_again": "off = pytest.mark.skipif(False, reason='r')\non = off(True)\n\n\n@off(True)\ndef test_one():\n"
                    "    pass\n\n\n@on\ndef test_two():\n    pass\n\n\n@off()\ndef test_three():\n    pass\n\n\n"
                    "@pytest.mark.skipif(False, reason='r')(True)\ndef test_four():\n    pass\n\n\n"
                    "@pytest.mark.skipif.with_args(True, reason='r')\ndef test_five():\n    pass\n\n\n"
                    "@off(condition=True)\ndef test_six():\n    pass\n",
    "starred": "slow, *rest = pytest.mark.skip, pytest.mark.usefixtures(), pytest.mark.xfail\n"
               "*head, last = pytest.mark.usefixtures(), pytest.mark.skip\n"
               "one, two = (*(pytest.mark.skip,), pytest.mark.usefixtures())\n\n\n@slow\ndef test_one():\n    pass\n\n\n"
               "@last\ndef test_two():\n    pass\n\n\n@one\ndef test_three():\n    pass\n\n\n"
               "@two\ndef test_four():\n    pass\n",
    "global_uncalled": "slow = pytest.mark.skip\n\n\ndef change():\n    global slow\n    slow = pytest.mark.usefixtures()"
                       "\n\n\n@slow\ndef test_one():\n    pass\n",
    "imported_mark": "from pytest import mark as m\n\n\n@m.skip\ndef test_one():\n    pass\n\n\n"
                     "@m.skipif(True, reason='r')\ndef test_two():\n    pass\n\n\nclass TestMarked:\n"
                     "    pytestmark = [m.skip]\n\n    def test_three(self):\n        pass\n",
    "assigned_generator": "m = pytest.mark\nslow = m.skip\n\n\n@m.skip\ndef test_one():\n    pass\n\n\n@slow\n"
                          "def test_two():\n    pass\n",
}


@veridger_case("PG_LEDGER_MCP-TC-UNIT-8622")
def test_static_discovery_and_a_run_agree_on_marks_that_are_combined_unpacked_or_renamed(tmp_path: Path) -> None:
    files = [_write(tmp_path, f"test_{name}.py", f"import pytest\n{UNIT_MODULE}{source}")
             for name, source in _DRIFTING.items()]
    runtime, static = _collect_runtime_and_static(tmp_path, *files)
    assert static == runtime
    enabled = {name.removeprefix("test_") for name, row in static.items() if not row.get("disabled", False)}
    assert enabled == {"called_again.test_three", "starred.test_four"}
    assert len(static) == 22


@veridger_case("PG_LEDGER_MCP-TC-UNIT-8367")
def test_static_discovery_takes_case_for_the_module_of_unittest_only_where_it_is_that_module(tmp_path: Path) -> None:
    own = "class Own:\n    def skip(self, reason):\n        return lambda test: test\n\n\n"
    local = _write(tmp_path, "test_local.py", f"{UNIT_MODULE}{own}case = Own()\n\n\n@case.skip('r')\ndef test_one():\n    pass\n")
    shadowed = _write(tmp_path, "test_shadowed.py",
                      f"from unittest import case\n{UNIT_MODULE}{own}@case.skip('r')\ndef test_module():\n    pass\n\n\n"
                      "class TestOwn:\n    case = Own()\n\n    @case.skip('r')\n    def test_own(self):\n        pass\n")
    runtime, static = _collect_runtime_and_static(tmp_path, local, shadowed)
    assert static == runtime
    assert {name: row.get("disabled", False) for name, row in static.items()} == {
        "test_local.test_one": False, "test_shadowed.test_module": True, "test_shadowed.TestOwn.test_own": False}


@veridger_case("PG_LEDGER_MCP-TC-UNIT-8368")
def test_static_discovery_refuses_a_mark_that_reads_its_own_name_before_it_has_a_value(tmp_path: Path) -> None:
    test = "@off\ndef test_one():\n    pass\n"
    in_module = _write(tmp_path, "test_module.py",
                       f"import pytest\n{UNIT_MODULE}off = pytest.mark.skipif(off, reason='r')\n\n\n{test}")
    in_class = _write(tmp_path, "test_class.py", f"import pytest\n{UNIT_MODULE}class TestOne:\n"
                      "    off = pytest.mark.skipif(off, reason='r')\n\n    @off\n    def test_one(self):\n        pass\n")
    for suite in (in_module, in_class):
        with pytest.raises(vd.DiscoveryError, match=rf"^{suite.name}:\d+: off is used in its own definition"):
            _static_tests(tmp_path, suite)
        proc = _run_pytest(tmp_path, "--collect-only", "-q", str(suite))
        assert proc.returncode == 2 and "NameError: name 'off' is not defined" in proc.stdout, proc.stdout + proc.stderr
    # in a class the name in the value is that of the module, which has one
    outer = _write(tmp_path, "test_outer.py", f"import pytest\n{UNIT_MODULE}off = True\n\n\nclass TestOne:\n"
                   "    off = pytest.mark.skipif(off, reason='r')\n\n    @off\n    def test_one(self):\n        pass\n")
    assert list(_static_tests(tmp_path, outer)) == ["test_outer.TestOne.test_one"]


@veridger_case("PG_LEDGER_MCP-TC-UNIT-8136")
def test_a_test_that_the_source_switches_off_stands_in_the_manifest_alone_as_the_contract_vectors_say(tmp_path: Path) -> None:
    entries = VECTORS["switchedOff"]["tests"]
    assert {entry["disabled"] for entry in entries} == {True, False}
    _write(tmp_path, "test_off.py", f"import pytest\n{UNIT_MODULE}" + "\n\n".join(
        ("@pytest.mark.skip\n" if entry["disabled"] else "")
        + f'@veridger_case("{_case(i)}")\ndef test_{i}():\n    pytest.skip("while it runs")\n' for i, entry in enumerate(entries, 1)))
    run = _run(tmp_path)
    assert [row.get("disabled", False) for row in run.kept.values()] == [entry["disabled"] for entry in entries]
    assert run.outcomes == {_case(i): entry["outcome"] for i, entry in enumerate(entries, 1) if entry["resultLine"]}


_MARKS_READ = {
    "pytestmark = [mark.a] + [mark.b]": "ab",
    "pytestmark = mark.a\npytestmark = [mark.b]": "b",
    "pytestmark = [mark.a]\npytestmark = pytestmark + [mark.b]": "ab",
    "pytestmark = [mark.a]\npytestmark = [*pytestmark, mark.b]": "ab",
    "pytestmark = [mark.a]\npytestmark += (mark.b,)": "ab",
    "pytestmark = [*(mark.a, mark.b), mark.c]": "abc",
    "pytestmark = [mark.a]\ndel pytestmark": "",
    "pytestmark = [mark.a]\ndel pytestmark\npytestmark = mark.b": "b",
    "pytestmark = []": "",
    "pytestmark: list = [mark.a('x', y=1)]": "a",
    "pytestmark = [mark.a]\npytestmark: list = [mark.b]": "b",
    "other = pytestmark = [mark.a]": "a",
}
_MARKS_REFUSED_BY_PYTHON = (
    "pytestmark = mark.a\npytestmark += [mark.b]", "pytestmark = [mark.a]\npytestmark += mark.b", "pytestmark = (mark.a, mark.b)",
    "pytestmark = [mark.a] + (mark.b,)", "pytestmark = [[mark.a]]", "pytestmark = [*mark.a]", "pytestmark += [mark.a]",
    "del pytestmark", "pytestmark = [*pytestmark]", "pytestmark = [mark.a]\ndel pytestmark, pytestmark",
    "pytestmark = [mark.a]\ndel pytestmark, pytestmark[0]",
)
_MARKS_ONLY_A_RUN_TELLS = (
    "if True:\n    pytestmark = [mark.a]", "pytestmark = [mark.a]\npytestmark.append(mark.b)", "pytestmark = [mark.a][:1]",
    "pytestmark = [mark.a] if True else []", "pytestmark = list((mark.a,))", "pytestmark = [m for m in (mark.a,)]",
    "for pytestmark in ([mark.a],):\n    pass", "pytestmark = [mark.a]\npytestmark[0] = mark.b", "pytestmark = [mark.a] * 1",
    "pytestmark, other = [mark.a], 1", "def fill():\n    global pytestmark\n    pytestmark = [mark.a]\n\n\nfill()",
    "try:\n    pytestmark = [mark.a]\nfinally:\n    pass", "import pytest as pytestmark\npytestmark = [mark.a]",
)


@veridger_case("PG_LEDGER_MCP-TC-UNIT-6999")
def test_static_discovery_reads_pytestmark_as_pytest_does_or_says_that_it_cannot(tmp_path: Path) -> None:
    head = f"from pytest import mark\n{SDK_IMPORT}\n"
    test = '@veridger_kind("UNIT")\nclass TestOne:\n    def test_one(self):\n        pass\n'

    def module(statements: str) -> str:
        return f"{head}{statements}\n\n\n{test}"

    def in_class(statements: str) -> str:
        body = "".join(f"    {line}\n" if line else "\n" for line in statements.split("\n"))
        return head + test.replace("    def test_one", f"{body}\n    def test_one")

    shapes = {"module": module, "class": in_class}
    # which marks are left shows in the one that skips: each letter takes its turn to be that one
    expected = {}
    for (shape, build), (i, (level, left)), letter in itertools.product(shapes.items(), enumerate(_MARKS_READ.items()), "abc"):
        file = f"read/test_{shape}_{i}_{letter}.py"
        _write(tmp_path, file, build(level.replace(f"mark.{letter}", "mark.skip")))
        expected[file] = (letter in left, level)
    # the kind counts as the marks do: the one of the module is the one that is left
    _write(tmp_path, "read/test_kinds.py", f'{head}pytestmark = [mark.xfail]\npytestmark = [veridger_kind("UNIT"), *pytestmark]\n\n\n'
           "def test_one():\n    pass\n")
    _write(tmp_path, "read/test_mixed.py", f"""import pytest
from pytest import mark
{SDK_IMPORT}
off = pytest.mark.skip
pytestmark = [mark.usefixtures()]


@off
@veridger_kind("SEC")
class TestReadsTheModule:
    pytestmark = [*pytestmark, mark.xfail]

    def test_one(self):
        pass


pytestmark = [mark.xfail]


@veridger_kind("SEC")
class Base:
    pytestmark = mark.skip

    @veridger_case("SHOP-TC-SEC-0001")
    def test_base(self):
        pass


class Left(Base):
    pass


class Right(Base):
    @veridger_case("SHOP-TC-SEC-0002")
    def test_base(self):
        pass


class TestDiamond(Left, Right):
    pass


class WithInit:
    def __init__(self):
        pass

    def test_never(self):
        pass


class TestInheritsInit(WithInit):
    pass
""")
    files = sorted((tmp_path / "read").glob("test_*.py"))
    runtime, static = _collect_runtime_and_static(tmp_path, *files)
    # a numbered test that its subclasses replace runs nowhere here, though a class of another module may run it
    replaced = static.pop("read.test_mixed.Base.test_base")
    assert (replaced["case_ids"], replaced["case_kind"]) == ([_case(1, "SEC")], "SEC")
    assert static == runtime
    by_path = {row["path"]: row for row in static.values()}
    for file, (disabled, level) in expected.items():
        assert by_path[file].get("disabled", False) is disabled, (file, level)
    assert static["read.test_kinds.test_one"]["case_kind"] == "UNIT"
    diamond = static["read.test_mixed.Right.test_base"]
    assert (diamond["disabled"], diamond["case_kind"], diamond["case_ids"]) == (True, "SEC", [_case(2, "SEC")])
    assert not [name for name in static if "never" in name]

    # what Python or pytest refuses is an error in both; what only a run tells is an error of the static discovery alone
    for name, levels in (("refused", _MARKS_REFUSED_BY_PYTHON), ("unknown", _MARKS_ONLY_A_RUN_TELLS)):
        for (shape, build), (i, level) in itertools.product(shapes.items(), enumerate(levels)):
            suite = _write(tmp_path, f"{name}/test_{shape}_{i}.py", build(level))
            with pytest.raises(vd.DiscoveryError, match=rf"^{name}/test_{shape}_{i}\.py:\d+: pytestmark cannot be read"):
                _static_tests(tmp_path, suite)
    # a name of the module has no value above the statement that gives it one
    late = "late_skip = mark.skip\n"
    suites = []
    for i, (source, used_at) in enumerate(((f"{head}pytestmark = [late_skip]\n{late}\n\n{test}", 5),
                                           (f"{head}@late_skip\n{test}\n\n{late}", 5),
                                           (f"{head}{in_class('pytestmark = late_skip').removeprefix(head)}\n\n{late}", 7))):
        suites.append(_write(tmp_path, f"late/test_late_{i}.py", source))
        with pytest.raises(vd.DiscoveryError, match=rf"^late/test_late_{i}\.py:{used_at}: late_skip is used before line \d+ defines it"):
            _static_tests(tmp_path, suites[i])
    proc, *procs = _at_once(
        partial(_run_pytest, tmp_path, "--collect-only", "-q", str(asked)) for asked in (tmp_path / "refused", *suites))
    assert proc.returncode == 2, proc.stdout + proc.stderr
    assert "test_one" not in proc.stdout.partition("ERRORS")[0]
    for proc in procs:
        assert proc.returncode == 2 and "NameError: name 'late_skip' is not defined" in proc.stdout, proc.stdout + proc.stderr
    # a function that only reads the name of its own scope says nothing of the module
    harmless = _write(tmp_path, "test_harmless.py", f"{UNIT_MODULE}def helper(pytestmark):\n    return pytestmark\n\n\n"
                      "def test_one():\n    pytestmark = 1\n    assert pytestmark\n")
    assert list(_static_tests(tmp_path, harmless)) == ["test_harmless.test_one"]


@veridger_case("PG_LEDGER_MCP-TC-UNIT-8413")
def test_the_paths_that_a_conftest_leaves_out_are_read_as_pytest_reads_them(tmp_path: Path) -> None:
    conftest = SimpleNamespace(__file__=str(tmp_path / "pkg" / "conftest.py"),
                               collect_ignore=["sub/test_text.py", Path("elsewhere") / "test_path.py", tmp_path / "test_abs.py"])

    listed = vp._OfTheFolders([conftest])._listed("collect_ignore")

    # a text is relative to the folder of the conftest.py, a path object is taken as it is, also a relative one
    assert listed == [os.path.abspath(tmp_path / "pkg" / "sub" / "test_text.py"), str(Path("elsewhere") / "test_path.py"),
                      str(tmp_path / "test_abs.py")]


@veridger_case("PG_LEDGER_MCP-TC-UNIT-8414")
def test_a_backslash_in_the_name_of_a_folder_stays_where_the_system_separates_with_a_slash(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(os, "sep", "/")
    assert vp.split_nodeid("we\\ird/test_x.py::test_a") == ("we\\ird/test_x.py", "test_a")
    monkeypatch.setattr(os, "sep", "\\")
    assert vp.split_nodeid("pkg\\test_x.py::test_a") == ("pkg/test_x.py", "test_a")


@veridger_case("PG_LEDGER_MCP-TC-UNIT-8415")
def test_a_temporary_file_is_removed_only_from_the_folder_it_was_made_in(tmp_path: Path) -> None:
    made = tmp_path / "out" / ".veridger-adapter-1.tmp"
    made.parent.mkdir()
    made.write_text("mine", encoding="utf-8")
    created = os.lstat(made)
    vp._remove_created(made, created)
    assert not made.exists()

    # another file of the same name in its place is not this program's: it stays
    made.write_text("theirs", encoding="utf-8")
    other = tmp_path / "other"
    other.write_text("x", encoding="utf-8")
    with pytest.raises(OSError, match="no longer at this path"):
        vp._remove_created(made, os.lstat(other))
    assert made.read_text(encoding="utf-8") == "theirs"

    # a folder that leads elsewhere by now holds a file of the same name that is not this program's: it stays
    created = os.lstat(made)
    elsewhere = tmp_path / "elsewhere"
    elsewhere.mkdir()
    victim = elsewhere / made.name
    victim.write_text("theirs", encoding="utf-8")
    made.parent.rename(tmp_path / "moved")
    _link_or_junction(made.parent, elsewhere)
    with pytest.raises(OSError, match="no longer at this path"):
        vp._remove_created(made, created)
    assert victim.read_text(encoding="utf-8") == "theirs"


@veridger_case("PG_LEDGER_MCP-TC-UNIT-8418")
def test_static_discovery_binds_a_mark_name_as_python_does(tmp_path: Path) -> None:
    head = f"import pytest\n{UNIT_MODULE}"
    files = [
        # an annotation without a value gives the name no value, so the mark stays the only one
        _write(tmp_path, "test_annotated.py", f"{head}slow = pytest.mark.skip\nslow: object\n\n\n@slow\ndef test_one():\n    pass\n"),
        # an annotated assignment and a chained one give the name the mark as a plain one does
        _write(tmp_path, "test_assigned.py", f"{head}slow: object = pytest.mark.skip\nfast = off = pytest.mark.skip\n\n\n"
               "@slow\ndef test_annotated():\n    pass\n\n\n@off\ndef test_chained():\n    pass\n"),
        # a name that a class deleted is that of the module again
        _write(tmp_path, "test_deleted.py", f"{head}slow = pytest.mark.skip\n\n\nclass TestOne:\n    slow = pytest.mark.slow\n"
               "    del slow\n\n    @slow\n    def test_one(self):\n        pass\n"),
    ]
    runtime, static = _collect_runtime_and_static(tmp_path, *files)
    assert static == runtime
    assert {name: row.get("disabled", False) for name, row in static.items()} == {
        "test_annotated.test_one": True, "test_assigned.test_annotated": True, "test_assigned.test_chained": True,
        "test_deleted.TestOne.test_one": True}


_MARKS_THAT_MAY_BE_PYTEST = {
    "through_a_module": ("import unittest, veridger_sdk\n", "veridger_sdk.pytest.mark.skip"),
    "attribute_of_a_module": ("import compat\n", "compat.mark.skip"),
    "pytest_of_a_module": ("from compat import pytest\n", "pytest.mark.skip"),
    "mark_of_a_module": ("from compat import mark\n", "mark.skip"),
    "import_in_a_try": ("try:\n    import pytest\nexcept ImportError:\n    pytest = None\n", "pytest.mark.skip"),
    "import_for_the_checker": ("from typing import TYPE_CHECKING\nif TYPE_CHECKING:\n    import pytest\nelse:\n"
                               "    pytest = make()\n", "pytest.mark.skip"),
    "imported_by_a_call": ("from pytest import importorskip\npytest = importorskip('pytest')\n", "pytest.mark.skip"),
    "imported_by_importlib": ("import importlib\npytest = importlib.import_module('pytest')\n", "pytest.mark.skip"),
    "imported_by_the_builtin": ("pytest = __import__('pytest')\n", "pytest.mark.skip"),
    "second_name": ("import pytest as pt\npytest = pt\n", "pytest.mark.skip"),
    "name_of_an_attribute": ("import compat\npytest = compat.pytest\n", "pytest.mark.skip"),
    "changed_in_a_branch_only": ("import pytest\nif FAKE:\n    pytest = make()\n", "pytest.mark.skip"),
    "imported_again": ("pytest = None\nimport pytest\n", "pytest.mark.skip"),
    "read_by_getattr": ("import pytest\nmark = getattr(pytest, 'mark')\n", "mark.skip"),
    "read_by_a_subscript": ("import sys\nimport pytest\npytest = sys.modules['pytest']\n", "pytest.mark.skip"),
    "one_branch_of_a_condition": ("import pytest\nmark = pytest.mark if True else None\n", "mark.skip"),
    "one_side_of_or": ("import pytest\nmark = None or pytest.mark\n", "mark.skip"),
    "made_by_an_unknown_call": ("import pytest\nimport functools\npytest = functools.partial(make)()\n", "pytest.mark.skip"),
}


@veridger_case("PG_LEDGER_MCP-TC-UNIT-8772")
@pytest.mark.parametrize("head, mark", _MARKS_THAT_MAY_BE_PYTEST.values(), ids=list(_MARKS_THAT_MAY_BE_PYTEST))
def test_static_discovery_reads_a_mark_unless_its_name_is_surely_not_pytest(tmp_path: Path, head: str, mark: str) -> None:
    suite = _write(tmp_path, "test_marked.py", f"{head}{UNIT_MODULE}@{mark}\ndef test_one():\n    pass\n")
    assert _static_tests(tmp_path, suite)["test_marked.test_one"].get("disabled", False)


@veridger_case("PG_LEDGER_MCP-TC-UNIT-8719")
def test_static_discovery_refuses_a_mark_of_a_name_that_is_not_the_one_of_pytest(tmp_path: Path) -> None:
    for name, head, mark in (("test_rebound", "import pytest\nimport types\npytest = types.SimpleNamespace()\n", "pytest.mark.skip"),
                             ("test_own", "import types\nmark = types.SimpleNamespace()\n", "mark.skip"),
                             ("test_function", "def mark():\n    pass\n", "mark.skip"),
                             ("test_class", "import pytest\nclass pytest:\n    pass\n", "pytest.mark.skip"),
                             ("test_alias", "import types\ncompat = types.SimpleNamespace()\n", "compat.mark.skip"),
                             ("test_literal", "mark = None\n", "mark.skip"),
                             ("test_either", "import types\nmark = types.SimpleNamespace() or None\n", "mark.skip"),
                             ("test_branches", "import types\nmark = types.SimpleNamespace() if FAKE else {}\n", "mark.skip")):
        suite = _write(tmp_path, f"{name}.py", f"{head}{UNIT_MODULE}@{mark}\ndef test_one():\n    pass\n")
        with pytest.raises(vd.DiscoveryError, match=rf"^{name}\.py:\d+: .*not the one of pytest"):
            _static_tests(tmp_path, suite)
    # the names that an import of pytest gives stay markers
    imported = _write(tmp_path, "test_imported.py", f"import pytest as pt\nfrom pytest import mark\n{UNIT_MODULE}"
                      "@pt.mark.skip\ndef test_one():\n    pass\n\n\n@mark.skip\ndef test_two():\n    pass\n")
    assert {name: row.get("disabled", False) for name, row in _static_tests(tmp_path, imported).items()} == {
        "test_imported.test_one": True, "test_imported.test_two": True}


@veridger_case("PG_LEDGER_MCP-TC-UNIT-8419")
def test_static_discovery_refuses_a_class_mark_that_reads_a_module_name_given_only_below_the_class(tmp_path: Path) -> None:
    suite = _write(tmp_path, "test_below.py", f"import pytest\n{UNIT_MODULE}class TestOne:\n"
                   "    off = pytest.mark.skipif(off, reason='r')\n\n    @off\n    def test_one(self):\n        pass\n\n\noff = True\n")
    with pytest.raises(vd.DiscoveryError, match=r"^test_below.py:\d+: off is used in its own definition"):
        _static_tests(tmp_path, suite)
    proc = _run_pytest(tmp_path, "--collect-only", "-q", str(suite))
    assert proc.returncode == 2 and "NameError: name 'off' is not defined" in proc.stdout, proc.stdout + proc.stderr
