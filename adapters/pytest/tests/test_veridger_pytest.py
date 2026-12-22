# SPDX-License-Identifier: AGPL-3.0-or-later
"""Unit and integration tests for the Veridger file-only pytest adapter."""

from __future__ import annotations

import itertools
import json
import os
import shutil
import subprocess
import sys
import time
import tomllib
from pathlib import Path
from types import SimpleNamespace
from typing import Any

import pytest

ADAPTER_DIR = Path(__file__).resolve().parent.parent
if str(ADAPTER_DIR) not in sys.path:
    sys.path.insert(0, str(ADAPTER_DIR))

import veridger_pytest as vp

# the version of the package (pyproject.toml), which the release raises: the adapter and its SDK name the same one
PACKAGE_VERSION = tomllib.loads((ADAPTER_DIR / "pyproject.toml").read_text(encoding="utf-8"))["project"]["version"]


@pytest.fixture(autouse=True)
def _kind_map(tmp_path: Path) -> None:
    """Every producer needs the kind map at its project root; these tests use tmp_path as the root (every path UNIT)."""
    (tmp_path / vp.TEST_KIND_MAP_FILE).write_text("** = UNIT\n", encoding="utf-8")


def _read_ndjson(path: Path) -> list[dict]:
    text = path.read_text(encoding="utf-8")
    assert text.endswith("\n")
    assert "\r\n" not in text
    return [json.loads(line) for line in text.splitlines() if line.strip()]


def _collect_runtime_and_static(
    tmp_path: Path, suite: Path | list[Path], markers: str
) -> tuple[list[dict[str, Any]], list[dict[str, Any]]]:
    suites = [str(s) for s in (suite if isinstance(suite, list) else [suite])]
    runtime_out = tmp_path / "runtime.ndjson"
    env = dict(os.environ)
    env["PYTHONPATH"] = str(ADAPTER_DIR) + os.pathsep + env.get("PYTHONPATH", "")
    collected = subprocess.run(
        [sys.executable, "-B", "-m", "pytest", "-p", "veridger_pytest", "--collect-only", "-q",
         f"--rootdir={tmp_path}", f"--veridger-manifest={runtime_out}", f"--veridger-project-root={tmp_path}",
         "-o", f"markers={markers}", *suites],
        cwd=str(tmp_path), env=env, capture_output=True, text=True, check=False,
        stdin=subprocess.DEVNULL,
    )
    assert collected.returncode == 0, collected.stdout + collected.stderr

    static_out = tmp_path / "static.ndjson"
    discovered = subprocess.run(
        [sys.executable, "-I", "-B", str(ADAPTER_DIR / "veridger_discover.py"), f"--out={static_out}",
         f"--root={tmp_path}", *suites],
        cwd=str(tmp_path), capture_output=True, text=True, check=False,
        stdin=subprocess.DEVNULL,
    )
    assert discovered.returncode == 0, discovered.stdout + discovered.stderr
    return _read_ndjson(runtime_out)[1:], _read_ndjson(static_out)[1:]


def test_key_normalization_ledger_id_hygiene_and_sanitization() -> None:
    assert vp.FORMAT_VERSION == 2
    assert vp.DEFAULT_TOOL_VERSION == PACKAGE_VERSION
    assert vp.normalize_test_ref("  cafe\u0301.test  ") == "caf\u00e9.test"
    assert vp.nodeid_to_key("pkg/test_cart.py::TestCart::test_add[1-2]") == "pkg.test_cart.TestCart.test_add"
    assert vp.nodeid_to_key("pkg/test_cart.py::test_simple") == "pkg.test_cart.test_simple"

    assert len(vp.normalize_test_ref("a" * 512)) == 512
    with pytest.raises(ValueError):
        vp.normalize_test_ref("a" * 513)
    with pytest.raises(ValueError):
        vp.normalize_test_ref("\u00e9" * 257)
    with pytest.raises(ValueError):
        vp.normalize_test_ref("   ")
    with pytest.raises(ValueError):
        vp.normalize_test_ref("bad\u202ebidi")
    with pytest.raises(ValueError):
        vp.normalize_test_ref("pkg.test_cart.ACME-T-0001")
    with pytest.raises(ValueError):
        vp.normalize_test_ref("pkg.test_cart.test_case[ACME-T-0001]")
    with pytest.raises(ValueError):
        vp.normalize_test_ref("pkg.test_cart.ACME-TC-UNIT-0001")
    with pytest.raises(ValueError):
        vp.normalize_test_ref("pkg.test_cart.ACME-TC-0001")

    for missing in (None, "  "):
        with pytest.raises(ValueError, match="case_kind is required"):
            vp.normalize_case_kind(missing)
    assert vp.normalize_case_kind(" IT_DB ") == "IT_DB"
    with pytest.raises(ValueError):
        vp.normalize_case_kind("unit")

    assert vp.normalize_priority(None) is None
    assert vp.normalize_priority("P1") == "P1"
    with pytest.raises(ValueError):
        vp.normalize_priority("P4")

    # QA prose preserves ledger IDs while stripping disallowed control/Bidi chars
    assert (
        vp.sanitize_qa_single_line("Check ACME-S-0001\nand\tACME-TC-UNIT-0002\u202e", 300)
        == "Check ACME-S-0001 and ACME-TC-UNIT-0002"
    )
    assert vp.sanitize_qa_multi_line("Line 1 ACME-I-0005\r\n\tLine 2\u202e", 2000) == "Line 1 ACME-I-0005\n\tLine 2"

    assert (
        vp.mask_ledger_ids("failed on ACME-I-0007, STUDIO-ADR-0002, ACME-TC-SEC-0009")
        == "failed on [id], [id], [id]"
    )
    assert (
        vp.sanitize_message("\n\x1b[31mAssertionError: bad value ACME-TC-UNIT-0009\x1b[0m\ntraceback line")
        == "AssertionError: bad value [id]"
    )
    assert len(vp.sanitize_message("x" * 2500) or "") == 2000
    assert vp.normalize_tags(["slow", "api", "slow"]) == ["api", "slow"]
    with pytest.raises(ValueError, match="must not be blank"):
        vp.normalize_tags(["api", ""])
    with pytest.raises(ValueError, match="must not be blank"):
        vp.normalize_tags(["api", "  "])
    with pytest.raises(ValueError, match="tags must be a string"):
        vp.normalize_tags(["api", None])
    from_untyped_code: Any = object()
    with pytest.raises(ValueError, match="tags must be a string"):
        vp.normalize_tags(["api", from_untyped_code])

    def _blank_tag_fn() -> None:
        pass

    _blank_tag_fn.__veridger_case__ = {"tags": ["   "]}
    blank_item = SimpleNamespace(
        nodeid="test_blank.py::test_blank",
        obj=_blank_tag_fn,
        cls=None,
        parent=None,
        iter_markers=lambda *_a: [],
    )
    with pytest.raises(ValueError, match="must not be blank"):
        vp._collect_item_tags(blank_item)
    with pytest.raises(ValueError):
        vp.normalize_tags(["a,b"])
    with pytest.raises(ValueError):
        vp.normalize_tags(["ACME-T-0005"])
    with pytest.raises(ValueError):
        vp.normalize_tags(["ACME-TC-SEC-0005"])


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


def test_rerun_folding_and_failure_precedence(tmp_path: Path) -> None:
    manifest_out = tmp_path / "manifest.ndjson"
    results_out = tmp_path / "results.ndjson"
    plugin = vp.VeridgerPytestPlugin(
        manifest_out=str(manifest_out),
        results_out=str(results_out),
        project_root=tmp_path,
    )

    plugin.pytest_runtest_logreport(
        SimpleNamespace(
            nodeid="pkg/test_flaky.py::test_retries",
            when="call",
            outcome="rerun",
            duration=0.05,
            longreprtext="E   AssertionError: attempt 1 failed for ACME-I-0010\nfull trace",
        )
    )
    plugin.pytest_runtest_logreport(
        SimpleNamespace(nodeid="pkg/test_flaky.py::test_retries", when="setup", outcome="passed", duration=0.01)
    )
    plugin.pytest_runtest_logreport(
        SimpleNamespace(nodeid="pkg/test_flaky.py::test_retries", when="call", outcome="passed", duration=0.02)
    )
    plugin.pytest_runtest_logreport(
        SimpleNamespace(nodeid="pkg/test_flaky.py::test_retries", when="teardown", outcome="passed", duration=0.01)
    )

    plugin.pytest_runtest_logreport(
        SimpleNamespace(
            nodeid="pkg/test_flaky.py::test_always_fails",
            when="call",
            outcome="rerun",
            duration=0.01,
            longreprtext="E   AssertionError: try 1",
        )
    )
    plugin.pytest_runtest_logreport(
        SimpleNamespace(
            nodeid="pkg/test_flaky.py::test_always_fails",
            when="call",
            outcome="failed",
            duration=0.02,
            longreprtext="E   AssertionError: try 2",
        )
    )
    plugin.pytest_runtest_logreport(
        SimpleNamespace(nodeid="pkg/test_flaky.py::test_always_fails", when="teardown", outcome="passed", duration=0.0)
    )

    session = SimpleNamespace(config=SimpleNamespace(option=SimpleNamespace(collectonly=False)))
    plugin.pytest_sessionfinish(session)

    rows = _read_ndjson(results_out)
    by_ref = {r["test_ref"]: r for r in rows[1:]}
    assert by_ref["pkg.test_flaky.test_retries"] == {
        "format_version": 2,
        "kind": "result",
        "test_ref": "pkg.test_flaky.test_retries",
        "outcome": "PASS",
        "flaky": True,
        "attempts": 2,
        "duration_ms": 90,
        "message": "AssertionError: attempt 1 failed for [id]",
    }
    assert by_ref["pkg.test_flaky.test_always_fails"]["outcome"] == "FAIL"
    assert "flaky" not in by_ref["pkg.test_flaky.test_always_fails"]
    assert by_ref["pkg.test_flaky.test_always_fails"]["attempts"] == 2


def test_real_pytest_collect_only_and_execution(tmp_path: Path) -> None:
    (tmp_path / vp.TEST_KIND_MAP_FILE).write_text("pkg/** = INT\n", encoding="utf-8")
    suite_dir = tmp_path / "pkg"
    suite_dir.mkdir()
    marker_file = tmp_path / "ran.txt"
    (suite_dir / "test_sample.py").write_text(
        "\n".join(
            [
                "import pytest",
                "from pathlib import Path",
                "",
                "@pytest.fixture",
                "def broken_fixture():",
                "    raise RuntimeError('setup boom')",
                "",
                "@pytest.mark.smoke",
                "def test_pass():",
                "    '''Verify addition works for ACME-S-0001.'''",
                f"    Path({str(marker_file)!r}).write_text('ran', encoding='utf-8')",
                "    assert 1 + 1 == 2",
                "",
                "def test_fail():",
                "    assert 1 == 2, 'mismatch ACME-I-0044'",
                "",
                "def test_setup_error(broken_fixture):",
                "    assert True",
                "",
                "@pytest.mark.skip(reason='disabled in source')",
                "def test_disabled():",
                "    assert False",
                "",
                "@pytest.mark.skipif(True, reason='static skipif')",
                "def test_static_skipif():",
                "    assert False",
                "",
                "def test_runtime_skip():",
                "    pytest.skip('missing env')",
                "",
                "@pytest.mark.parametrize('val', [1, 2])",
                "def test_param(val):",
                "    assert val > 0",
            ]
        )
        + "\n",
        encoding="utf-8",
    )

    env = os.environ.copy()
    existing_pp = env.get("PYTHONPATH", "")
    env["PYTHONPATH"] = str(ADAPTER_DIR) if not existing_pp else f"{ADAPTER_DIR}{os.pathsep}{existing_pp}"

    collect_manifest = tmp_path / "collect-manifest.ndjson"
    collect_results = tmp_path / "collect-results.ndjson"
    collect_proc = subprocess.run(
        [
            sys.executable,
            "-B",
            "-m",
            "pytest",
            "-p",
            "veridger_pytest",
            "--collect-only",
            f"--veridger-manifest={collect_manifest}",
            f"--veridger-results={collect_results}",
            f"--veridger-project-root={tmp_path}",
            "-o",
            "markers=smoke: smoke tests",
            str(suite_dir),
        ],
        cwd=str(tmp_path),
        env=env,
        capture_output=True,
        text=True,
        check=False,
        stdin=subprocess.DEVNULL,
    )
    assert collect_proc.returncode == 0, collect_proc.stdout + collect_proc.stderr
    assert not marker_file.exists(), "--collect-only must not execute tests"
    assert collect_manifest.is_file()
    assert not collect_results.exists(), "--collect-only must not emit results file"

    collected = _read_ndjson(collect_manifest)
    assert collected[0]["format_version"] == 2
    assert collected[0]["kind"] == "header"
    assert collected[0]["tool"] == "veridger-pytest-plugin"
    assert collected[0]["tool_version"] == vp.DEFAULT_TOOL_VERSION
    c_by_ref = {row["test_ref"]: row for row in collected[1:]}
    assert c_by_ref["pkg.test_sample.test_pass"]["case_kind"] == "INT"
    assert c_by_ref["pkg.test_sample.test_pass"]["title"] == "test_pass"
    assert c_by_ref["pkg.test_sample.test_pass"]["purpose"] == "Verify addition works for ACME-S-0001."
    assert c_by_ref["pkg.test_sample.test_pass"]["tags"] == ["smoke"]
    assert c_by_ref["pkg.test_sample.test_pass"]["path"] == "pkg/test_sample.py"
    assert "disabled" not in c_by_ref["pkg.test_sample.test_pass"]
    assert c_by_ref["pkg.test_sample.test_disabled"]["disabled"] is True
    assert c_by_ref["pkg.test_sample.test_static_skipif"]["disabled"] is True
    assert "disabled" not in c_by_ref["pkg.test_sample.test_runtime_skip"]
    assert "pkg.test_sample.test_param" in c_by_ref
    assert not [ref for ref in c_by_ref if "[" in ref], "parametrized invocations fold into the test"

    run_manifest = tmp_path / "run-manifest.ndjson"
    run_results = tmp_path / "run-results.ndjson"
    run_proc = subprocess.run(
        [
            sys.executable,
            "-B",
            "-m",
            "pytest",
            "-p",
            "veridger_pytest",
            f"--veridger-manifest={run_manifest}",
            f"--veridger-results={run_results}",
            f"--veridger-project-root={tmp_path}",
            "-o",
            "markers=smoke: smoke tests",
            str(suite_dir),
        ],
        cwd=str(tmp_path),
        env=env,
        capture_output=True,
        text=True,
        check=False,
        stdin=subprocess.DEVNULL,
    )
    assert run_proc.returncode == 1, run_proc.stdout + run_proc.stderr
    assert marker_file.exists()
    raw_results = run_results.read_text(encoding="utf-8")
    assert "ACME-I-0044" not in raw_results
    assert "project_id" not in raw_results

    r_by_ref = {row["test_ref"]: row for row in _read_ndjson(run_results)[1:]}
    assert r_by_ref["pkg.test_sample.test_pass"]["outcome"] == "PASS"
    assert r_by_ref["pkg.test_sample.test_fail"]["outcome"] == "FAIL"
    assert "[id]" in r_by_ref["pkg.test_sample.test_fail"]["message"]
    assert r_by_ref["pkg.test_sample.test_setup_error"]["outcome"] == "ERROR"
    assert r_by_ref["pkg.test_sample.test_disabled"]["outcome"] == "SKIP"
    assert r_by_ref["pkg.test_sample.test_runtime_skip"]["outcome"] == "SKIP"
    assert r_by_ref["pkg.test_sample.test_param"]["outcome"] == "PASS"
    assert r_by_ref["pkg.test_sample.test_param"]["attempts"] == 2


def test_write_ndjson_atomically_skips_unlink_after_move_and_preserves_primary_error(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    unlink_calls: list[Path] = []
    real_unlink = Path.unlink

    def tracking_unlink(self: Path, missing_ok: bool = False) -> None:
        unlink_calls.append(self)
        real_unlink(self, missing_ok=missing_ok)

    monkeypatch.setattr(Path, "unlink", tracking_unlink)
    target = tmp_path / "clean.ndjson"
    vp.write_ndjson_atomically(str(target), [vp.format_header_line()])
    assert target.is_file()
    assert unlink_calls == []

    def fail_replace(src: Path, dst: Path) -> None:
        # the temporary file is written beside the target, so replacing it is a rename within one directory
        assert (Path(dst).name, Path(src).parent) == ("failed.ndjson", Path(dst).parent)
        raise OSError("primary replace failure")

    def fail_unlink(self: Path, missing_ok: bool = False) -> None:
        # the cleanup must tolerate a temporary file that is already gone
        assert missing_ok
        unlink_calls.append(self)
        raise OSError("cleanup unlink ebusy")

    monkeypatch.setattr(vp.os, "replace", fail_replace)
    monkeypatch.setattr(Path, "unlink", fail_unlink)
    failed_target = tmp_path / "failed.ndjson"
    with pytest.raises(OSError, match="primary replace failure"):
        vp.write_ndjson_atomically(str(failed_target), [vp.format_header_line()])
    assert len(unlink_calls) == 1
    # Clean up the leftover temp file after monkeypatch restored by fixture
    monkeypatch.setattr(Path, "unlink", real_unlink)
    for leftover in unlink_calls:
        leftover.unlink(missing_ok=True)


def test_veridger_sdk_decorator_integrates_with_pytest_and_rejects_ledger_ids(tmp_path: Path) -> None:
    import veridger_sdk

    assert veridger_sdk.SDK_VERSION == PACKAGE_VERSION
    with pytest.raises(ValueError, match="ledger ID"):
        veridger_sdk.veridger_case(test_ref="PRJ-I-0001")
    with pytest.raises(ValueError, match="ledger ID"):
        veridger_sdk.veridger_case(test_ref="PRJ-TC-UNIT-0001")
    with pytest.raises(ValueError, match="case_kind"):
        veridger_sdk.veridger_case(kind="unit")
    with pytest.raises(ValueError, match="priority"):
        veridger_sdk.veridger_case(priority="P9")

    pkg = tmp_path / "pkg"
    pkg.mkdir()
    test_file = pkg / "test_sdk_sample.py"
    test_file.write_text(
        "import unittest\n"
        "import pytest\n"
        "from veridger_sdk import veridger_case\n\n"
        "@veridger_case(kind='SEC', priority='P2', tags=['suite'])\n"
        "class TestAuth:\n"
        "    @veridger_case(\n"
        "        test_ref='auth.login.stable',\n"
        "        title='Stable login (PRJ-S-0001)',\n"
        "        purpose='Verify login flow for PRJ-S-0001',\n"
        "        preconditions='User registered',\n"
        "        steps='1. Submit credentials',\n"
        "        expected_result='200 OK',\n"
        "        priority='P1',\n"
        "        tags=['security'],\n"
        "    )\n"
        "    def test_renamed(self):\n"
        "        '''Ignored docstring because explicit purpose wins.'''\n"
        "        assert True\n\n"
        "    @pytest.mark.parametrize('val', ['a', 'b'])\n"
        "    @veridger_case(kind='INT', test_ref='auth.matrix', tags=['param'])\n"
        "    def test_param(self, val):\n"
        "        '''Docstring purpose for matrix case.'''\n"
        "        assert val in ('a', 'b')\n\n"
        "class TestUnittestCompat(unittest.TestCase):\n"
        "    @veridger_case(test_ref='unittest.compat.one', title='Unittest compat', tags=['unit'])\n"
        "    def test_ok(self):\n"
        "        self.assertEqual(1 + 1, 2)\n\n"
        "@veridger_case(tags=['outer-tag'])\n"
        "class TestOuter:\n"
        "    @veridger_case(tags=['inner-tag'])\n"
        "    class TestInner:\n"
        "        @veridger_case(tags=['leaf-tag'])\n"
        "        def test_nested_tags(self):\n"
        "            assert True\n",
        encoding="utf-8",
    )

    manifest_out = tmp_path / "manifest.ndjson"
    results_out = tmp_path / "results.ndjson"
    exit_code = pytest.main(
        [
            str(test_file),
            f"--rootdir={tmp_path}",
            "-p",
            "veridger_pytest",
            f"--veridger-manifest={manifest_out}",
            f"--veridger-results={results_out}",
            f"--veridger-project-root={tmp_path}",
            "-q",
        ]
    )
    assert exit_code == 0

    m_lines = [json.loads(line) for line in manifest_out.read_text(encoding="utf-8").splitlines()]
    r_lines = [json.loads(line) for line in results_out.read_text(encoding="utf-8").splitlines()]
    m_by_ref = {row["test_ref"]: row for row in m_lines[1:]}
    r_by_ref = {row["test_ref"]: row for row in r_lines[1:]}

    login = m_by_ref["auth.login.stable"]
    assert login["case_kind"] == "SEC"
    assert login["title"] == "Stable login (PRJ-S-0001)"
    assert login["purpose"] == "Verify login flow for PRJ-S-0001"
    assert login["preconditions"] == "User registered"
    assert login["steps"] == "1. Submit credentials"
    assert login["expected_result"] == "200 OK"
    assert login["priority"] == "P1"
    assert login["tags"] == ["security", "suite"]
    assert r_by_ref["auth.login.stable"]["outcome"] == "PASS"

    assert "auth.matrix" in m_by_ref and not [ref for ref in m_by_ref if ref.startswith("auth.matrix[")]
    assert m_by_ref["auth.matrix"]["case_kind"] == "INT"
    assert m_by_ref["auth.matrix"]["priority"] == "P2"
    assert m_by_ref["auth.matrix"]["purpose"] == "Docstring purpose for matrix case."
    assert m_by_ref["auth.matrix"]["tags"] == ["param", "suite"]
    assert r_by_ref["auth.matrix"]["outcome"] == "PASS"

    assert m_by_ref["unittest.compat.one"]["case_kind"] == "UNIT"
    assert m_by_ref["unittest.compat.one"]["title"] == "Unittest compat"
    assert m_by_ref["unittest.compat.one"]["purpose"] == "Unittest compat"
    assert m_by_ref["unittest.compat.one"]["tags"] == ["unit"]
    assert r_by_ref["unittest.compat.one"]["outcome"] == "PASS"

    nested_ref = "pkg.test_sdk_sample.TestOuter.TestInner.test_nested_tags"
    assert m_by_ref[nested_ref]["tags"] == ["inner-tag", "leaf-tag", "outer-tag"]
    assert r_by_ref[nested_ref]["outcome"] == "PASS"


def test_distinct_tests_sharing_test_ref_give_one_result_that_never_hides_a_failure(
    tmp_path: Path,
) -> None:
    assert vp.nodeid_to_key("pkg/test_net.py::test_ip[fe80::1]") == "pkg.test_net.test_ip"
    assert vp.nodeid_to_key("pkg/test_net.py::Cls::test_ip[a::b]") == "pkg.test_net.Cls.test_ip"

    pkg = tmp_path / "pkg"
    pkg.mkdir()
    test_file = pkg / "test_collision.py"
    test_file.write_text(
        "import pytest\n"
        "from veridger_sdk import veridger_case\n\n"
        "@pytest.mark.parametrize('addr', ['fe80::1', 'fe80::2'])\n"
        "@veridger_case(test_ref='net.connect')\n"
        "def test_ipv6(addr):\n"
        "    assert addr != 'fe80::1'\n\n"
        "@veridger_case(test_ref='dup.ref')\n"
        "def test_dup_pass():\n"
        "    assert True\n\n"
        "@veridger_case(test_ref='dup.ref')\n"
        "def test_dup_fail():\n"
        "    assert False, 'boom'\n\n"
        "class BaseStore:\n"
        "    ok = True\n"
        "    @veridger_case(test_ref='store.roundtrip')\n"
        "    def test_rt(self):\n"
        "        assert self.ok\n\n"
        "class TestGoodStore(BaseStore):\n"
        "    ok = True\n\n"
        "class TestBadStore(BaseStore):\n"
        "    ok = False\n",
        encoding="utf-8",
    )

    manifest_out = tmp_path / "manifest.ndjson"
    results_out = tmp_path / "results.ndjson"
    exit_code = pytest.main(
        [
            str(test_file),
            f"--rootdir={tmp_path}",
            "-p",
            "veridger_pytest",
            f"--veridger-manifest={manifest_out}",
            f"--veridger-results={results_out}",
            f"--veridger-project-root={tmp_path}",
            "-q",
        ]
    )
    assert exit_code == 1

    r_lines = _read_ndjson(results_out)[1:]
    by_ref_list: dict[str, list[dict]] = {}
    for row in r_lines:
        by_ref_list.setdefault(row["test_ref"], []).append(row)

    # One result line per test_ref (the server refuses a ref listed twice), and a failing invocation or a failing
    # test that shares the ref makes it FAIL, never a flaky PASS
    assert all(len(rows) == 1 for rows in by_ref_list.values()), by_ref_list
    for ref in ("net.connect", "dup.ref", "store.roundtrip"):
        assert by_ref_list[ref][0]["outcome"] == "FAIL", ref
        assert not by_ref_list[ref][0].get("flaky"), ref
        assert by_ref_list[ref][0]["attempts"] == 2, ref


def test_teardown_error_promotion_setup_rerun_max_cases_and_keyword_skipif(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    # 1) Teardown failure promotes PASS/SKIP to ERROR, and setup rerun records ERROR
    manifest_out = tmp_path / "m.ndjson"
    results_out = tmp_path / "r.ndjson"
    plugin = vp.VeridgerPytestPlugin(
        manifest_out=str(manifest_out),
        results_out=str(results_out),
        project_root=tmp_path,
    )
    plugin.pytest_runtest_logreport(SimpleNamespace(nodeid="a/test_td.py::test_pass_then_td_fail", when="setup", outcome="passed", duration=0.01))
    plugin.pytest_runtest_logreport(SimpleNamespace(nodeid="a/test_td.py::test_pass_then_td_fail", when="call", outcome="passed", duration=0.01))
    plugin.pytest_runtest_logreport(SimpleNamespace(nodeid="a/test_td.py::test_pass_then_td_fail", when="teardown", outcome="failed", duration=0.01, longreprtext="E   RuntimeError: teardown boom"))

    plugin.pytest_runtest_logreport(SimpleNamespace(nodeid="a/test_td.py::test_setup_rerun", when="setup", outcome="rerun", duration=0.02, longreprtext="E   ConnectionError: fixture unavailable"))
    plugin.pytest_runtest_logreport(SimpleNamespace(nodeid="a/test_td.py::test_setup_rerun", when="setup", outcome="failed", duration=0.02, longreprtext="E   ConnectionError: still unavailable"))
    plugin.pytest_runtest_logreport(SimpleNamespace(nodeid="a/test_td.py::test_setup_rerun", when="teardown", outcome="passed", duration=0.0))

    plugin.pytest_sessionfinish(SimpleNamespace(config=SimpleNamespace(option=SimpleNamespace(collectonly=False))))
    by_ref = {r["test_ref"]: r for r in _read_ndjson(results_out)[1:]}
    assert by_ref["a.test_td.test_pass_then_td_fail"]["outcome"] == "ERROR"
    assert "teardown boom" in by_ref["a.test_td.test_pass_then_td_fail"]["message"]
    assert by_ref["a.test_td.test_setup_rerun"]["outcome"] == "ERROR"
    assert by_ref["a.test_td.test_setup_rerun"]["attempts"] == 2

    # a setup that failed and is run again is an ERROR of that attempt, and a skipped test whose teardown fails is one too
    lone = vp.VeridgerPytestPlugin(manifest_out=None, results_out=str(tmp_path / "lone.ndjson"), project_root=tmp_path)
    lone.pytest_runtest_logreport(SimpleNamespace(nodeid="a/test_td.py::test_only_rerun", when="setup", outcome="rerun", duration=0.0, longreprtext="E   OSError: no fixture"))
    lone.pytest_runtest_logreport(SimpleNamespace(nodeid="a/test_td.py::test_skip_td", when="setup", outcome="skipped", duration=0.0, longrepr=("f", 1, "Skipped: later")))
    lone.pytest_runtest_logreport(SimpleNamespace(nodeid="a/test_td.py::test_skip_td", when="teardown", outcome="failed", duration=0.0, longreprtext="E   RuntimeError: cleanup"))
    lone.pytest_sessionfinish(SimpleNamespace(config=SimpleNamespace(option=SimpleNamespace(collectonly=False))))
    lone_by_ref = {r["test_ref"]: r for r in _read_ndjson(tmp_path / "lone.ndjson")[1:]}
    assert lone_by_ref["a.test_td.test_only_rerun"]["outcome"] == "ERROR"
    assert lone_by_ref["a.test_td.test_skip_td"]["outcome"] == "ERROR"
    assert "cleanup" in lone_by_ref["a.test_td.test_skip_td"]["message"]

    # 2) MAX_CASES cap enforced cleanly
    monkeypatch.setattr(vp, "MAX_CASES", 1)
    capped = vp.VeridgerPytestPlugin(manifest_out=str(tmp_path / "cap-m.ndjson"), results_out=None, project_root=tmp_path)
    capped.pytest_runtest_logreport(SimpleNamespace(nodeid="a/test_cap.py::test_one", when="call", outcome="passed", duration=0.0))
    with pytest.raises(RuntimeError, match="exceeds limit 1"):
        capped.pytest_runtest_logreport(SimpleNamespace(nodeid="a/test_cap.py::test_two", when="call", outcome="passed", duration=0.0))
    # the same limit holds for a case collected, a case handed over by a worker, and a result of a second test of a case
    registering = vp.VeridgerPytestPlugin(manifest_out=str(tmp_path / "cap-r.ndjson"), results_out=None, project_root=tmp_path)

    def _item(name: str) -> SimpleNamespace:
        def _fn() -> None:
            pass
        return SimpleNamespace(nodeid=f"a/test_cap.py::{name}", name=name, obj=_fn, function=_fn, cls=None, parent=None,
                               path=None, fspath=None, user_properties=[], get_closest_marker=lambda _n: None,
                               iter_markers=lambda *_a: [])

    registering.pytest_collection_modifyitems([_item("test_one")])
    with pytest.raises(RuntimeError, match="exceeds limit 1"):
        registering.pytest_collection_modifyitems([_item("test_two")])
    hydrating = vp.VeridgerPytestPlugin(manifest_out=str(tmp_path / "cap-h.ndjson"), results_out=None, project_root=tmp_path)
    for ref in ("cap.one", "cap.two"):
        meta = json.dumps({"test_ref": ref, "case_kind": "UNIT", "title": ref, "tags": []})
        report = SimpleNamespace(nodeid=f"a/test_cap.py::{ref}", when="call", outcome="passed", duration=0.0,
                                 user_properties=[("_veridger_meta", meta)])
        if ref == "cap.one":
            hydrating.pytest_runtest_logreport(report)
        else:
            with pytest.raises(RuntimeError, match="exceeds limit 1"):
                hydrating.pytest_runtest_logreport(report)
    folding = vp.VeridgerPytestPlugin(manifest_out=None, results_out=str(tmp_path / "cap-f.ndjson"), project_root=tmp_path)
    folding._record_attempt("a/test_cap.py::test_x[1]", "a.test_cap.test_x", "PASS", 0, None)
    with pytest.raises(RuntimeError, match="test result count exceeds limit 1"):
        folding._record_attempt("a/test_cap.py::test_x[2]", "a.test_cap.test_x", "PASS", 0, None)

    # 3) @pytest.mark.skipif(condition=True, reason=...) keyword argument sets disabled=True
    monkeypatch.setattr(vp, "MAX_CASES", 100_000)
    kw_file = tmp_path / "test_kw_skipif.py"
    kw_file.write_text(
        "import pytest\n\n"
        "@pytest.mark.skipif(condition=True, reason='kw static skip')\n"
        "def test_kw_skipif():\n"
        "    assert True\n",
        encoding="utf-8",
    )
    kw_manifest = tmp_path / "kw-m.ndjson"
    pytest.main([str(kw_file), f"--rootdir={tmp_path}", "-p", "veridger_pytest", f"--veridger-manifest={kw_manifest}", f"--veridger-project-root={tmp_path}", "--collect-only", "-q"])
    kw_cases = {c["test_ref"]: c for c in _read_ndjson(kw_manifest)[1:]}
    assert kw_cases["test_kw_skipif.test_kw_skipif"]["disabled"] is True


def test_xdist_worker_controller_handoff_path_cache_and_cleanup_note(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    # 1) xdist worker attaches SDK metadata via user_properties and never writes files; controller hydrates & writes
    m_out = tmp_path / "xdist-m.ndjson"
    r_out = tmp_path / "xdist-r.ndjson"
    worker = vp.VeridgerPytestPlugin(manifest_out=str(m_out), results_out=str(r_out), project_root=tmp_path, is_xdist_worker=True)
    controller = vp.VeridgerPytestPlugin(manifest_out=str(m_out), results_out=str(r_out), project_root=tmp_path, is_xdist_worker=False)

    def _fn() -> None:
        """Docstring purpose."""

    _fn.__veridger_case__ = {"kind": "SEC", "test_ref": "xdist.auth.guard", "title": "Auth guard", "priority": "P1", "tags": ["sec"]}
    fake_file = tmp_path / "pkg" / "test_x.py"
    fake_file.parent.mkdir(parents=True, exist_ok=True)
    fake_file.write_text("# stub\n", encoding="utf-8")
    fake_item = SimpleNamespace(
        nodeid="pkg/test_x.py::test_guard",
        name="test_guard",
        obj=_fn,
        function=_fn,
        cls=None,
        parent=None,
        path=fake_file,
        user_properties=[],
        get_closest_marker=lambda _name: None,
        iter_markers=lambda *_a: [],
    )
    worker.pytest_collection_modifyitems([fake_item])
    # a worker never writes and never records: its reports go to the controller
    worker.pytest_runtest_logreport(SimpleNamespace(nodeid="pkg/test_x.py::test_guard", when="teardown", outcome="passed", duration=0.0))
    worker.pytest_collectreport(SimpleNamespace(nodeid="pkg/test_bad.py", failed=True, longreprtext="E   ImportError: no"))
    worker.pytest_sessionfinish(SimpleNamespace(config=SimpleNamespace(option=SimpleNamespace(collectonly=False))))
    assert not m_out.exists()
    assert not r_out.exists()
    assert not worker._folds
    assert not [ref for ref in worker._cases if "test_bad" in ref], "a worker hands a collection error to the controller"
    assert any(k == "_veridger_meta" for k, _ in fake_item.user_properties)
    controller_item = SimpleNamespace(**{**vars(fake_item), "user_properties": []})
    controller.pytest_collection_modifyitems([controller_item])
    assert controller_item.user_properties == [], "only a worker hands the case over in the report"
    controller._cases.clear()
    controller._nodeid_refs.clear()

    # Path cache reuses resolved relative path across repeated items in the same file
    assert worker._sanitize_item_path(fake_file) == "pkg/test_x.py"
    assert str(fake_file) in worker._path_cache

    # Controller receives xdist report carrying user_properties and writes exact SDK metadata
    controller.pytest_runtest_logreport(SimpleNamespace(nodeid="pkg/test_x.py::test_guard", when="call", outcome="passed", duration=0.01, user_properties=list(fake_item.user_properties)))
    controller.pytest_runtest_logreport(SimpleNamespace(nodeid="pkg/test_x.py::test_guard", when="teardown", outcome="passed", duration=0.0, user_properties=list(fake_item.user_properties)))
    controller.pytest_sessionfinish(SimpleNamespace(config=SimpleNamespace(option=SimpleNamespace(collectonly=False))))
    c_rows = _read_ndjson(m_out)[1:]
    r_rows = _read_ndjson(r_out)[1:]
    assert c_rows[0]["test_ref"] == "xdist.auth.guard"
    assert c_rows[0]["case_kind"] == "SEC"
    assert c_rows[0]["priority"] == "P1"
    assert c_rows[0]["purpose"] == "Docstring purpose."
    assert r_rows[0]["test_ref"] == "xdist.auth.guard"
    assert r_rows[0]["outcome"] == "PASS"

    # 2) write_ndjson_atomically attaches temp cleanup failure as a note on primary error
    orig_replace = os.replace
    orig_unlink = Path.unlink
    leaked: list[Path] = []

    def fail_replace(src: Any, dst: Any) -> None:
        assert Path(dst).name == "fail.ndjson"
        leaked.append(Path(src))
        raise OSError("simulated rename failure")

    def fail_unlink(self: Path, missing_ok: bool = False) -> None:
        if self in leaked:
            raise OSError("simulated unlink failure")
        orig_unlink(self, missing_ok=missing_ok)

    monkeypatch.setattr(os, "replace", fail_replace)
    monkeypatch.setattr(Path, "unlink", fail_unlink)
    try:
        with pytest.raises(OSError, match="simulated rename failure") as exc_info:
            vp.write_ndjson_atomically(str(tmp_path / "fail.ndjson"), [vp.format_header_line()])
        notes = getattr(exc_info.value, "__notes__", [])
        assert any("simulated unlink failure" in n for n in notes)
    finally:
        monkeypatch.setattr(os, "replace", orig_replace)
        monkeypatch.setattr(Path, "unlink", orig_unlink)
        for p in leaked:
            p.unlink(missing_ok=True)


def test_shared_contract_vectors_kind_map_and_limits() -> None:
    vectors = json.loads((ADAPTER_DIR.parent / "contract" / "manifest-vectors.json").read_text(encoding="utf-8"))
    kind_map = vectors["kindMap"]
    assert vp.TEST_KIND_MAP_FILE == kind_map["fileName"]
    checked = 0
    for case_map in kind_map["valid"]:
        kinds = vp.parse_test_kind_map(case_map["text"])
        for case in case_map["cases"]:
            assert kinds.kind_of(case["path"]) == case["kind"], (case_map["name"], case["path"])
            checked += 1
    for bad in kind_map["invalid"]:
        with pytest.raises(ValueError):
            vp.parse_test_kind_map(bad["text"])
        checked += 1
    assert checked >= 29
    assert vp.parse_test_kind_map("** = INT\n").kind_of(None) == kind_map["fallback"]

    limits = vectors["limits"]
    assert vp.FORMAT_VERSION == limits["formatVersion"]
    assert vp.MAX_KEY_BYTES == limits["maxKeyBytes"]
    assert vp.MAX_TITLE_CHARS == limits["maxTitleChars"]
    assert vp.MAX_PURPOSE_CHARS == limits["maxPurposeChars"]
    assert vp.MAX_PRECONDITIONS_CHARS == limits["maxPreconditionsChars"]
    assert vp.MAX_STEPS_CHARS == limits["maxStepsChars"]
    assert vp.MAX_EXPECTED_RESULT_CHARS == limits["maxExpectedResultChars"]
    assert vp.MAX_PATH_CHARS == limits["maxPathChars"]
    assert vp.MAX_TAG_COUNT == limits["maxTagCount"]
    assert vp.MAX_TAGS_JOINED_CHARS == limits["maxTagsJoinedChars"]
    assert vp.MAX_FRAMEWORK_CHARS == limits["maxFrameworkChars"]
    assert vp.MAX_MESSAGE_CHARS == limits["maxMessageChars"]
    assert len(vp.normalize_test_ref("k" * limits["maxKeyBytes"])) == limits["maxKeyBytes"]
    with pytest.raises(ValueError):
        vp.normalize_test_ref("k" * (limits["maxKeyBytes"] + 1))


def _expand_vector_text(value: Any) -> Any:
    if value is None:
        return None
    if isinstance(value, str):
        return value
    return str(value.get("before", "")) + str(value["repeat"]) * int(value["count"]) + str(value.get("then", ""))


def test_shared_contract_vectors_case_text() -> None:
    vectors = json.loads((ADAPTER_DIR.parent / "contract" / "manifest-vectors.json").read_text(encoding="utf-8"))
    case_text = vectors["caseText"]
    limits = vectors["limits"]
    for entry in case_text["fields"]:
        field = entry["field"]
        raw = _expand_vector_text(entry["input"])
        expected = None if entry["expect"] is None else _expand_vector_text(entry["expect"])
        if field == "title":
            actual = vp.sanitize_qa_single_line(raw, limits["maxTitleChars"])
        elif field == "purpose":
            actual = vp.sanitize_qa_multi_line(raw, limits["maxPurposeChars"])
        elif field == "path":
            actual = vp.sanitize_path(raw)
        else:
            raise AssertionError(f"unexpected contract field: {field}")
        assert actual == expected, (entry["name"], field)
    for entry in case_text["tags"]:
        assert vp.normalize_tags([_expand_vector_text(t) for t in entry["tags"]]) == [
            _expand_vector_text(t) for t in entry["expect"]
        ], entry["name"]
    for entry in case_text["invalidTags"]:
        with pytest.raises(ValueError):
            vp.normalize_tags([_expand_vector_text(t) for t in entry["tags"]])
    for entry in case_text["invalidTagValues"]:
        with pytest.raises(ValueError, match="must be a list"):
            vp.normalize_tags(entry["tags"])
    for entry in case_text["priorities"]:
        assert vp.normalize_priority(entry["input"]) == entry["expect"], entry["name"]
    for entry in case_text["invalidPriorities"]:
        with pytest.raises(ValueError):
            vp.normalize_priority(entry["input"])
    assert case_text["invalidTagValues"] and case_text["priorities"] and case_text["invalidPriorities"]


def test_kind_map_file_rules_and_fail_closed_plugin(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    declared = vp.parse_test_kind_map("** = UNIT\n")
    assert declared.resolve(" SEC ", "tests/test_a.py") == "SEC"
    assert declared.resolve(None, "tests/test_a.py") == "UNIT"

    bare = tmp_path / "bare"
    bare.mkdir()
    map_file = bare / vp.TEST_KIND_MAP_FILE
    with pytest.raises(ValueError, match="is missing"):
        vp.load_test_kind_map(bare)
    map_file.mkdir()
    with pytest.raises(ValueError, match="not a regular file"):
        vp.load_test_kind_map(bare)
    map_file.rmdir()
    map_file.write_bytes(b"** = \xff\n")
    with pytest.raises(ValueError, match="UTF-8"):
        vp.load_test_kind_map(bare)
    map_file.write_text("#" * 65537, encoding="utf-8")
    with pytest.raises(ValueError, match="larger than"):
        vp.load_test_kind_map(bare)
    map_file.write_text("** = bad\n", encoding="utf-8")
    with pytest.raises(ValueError, match="line 1"):
        vp.load_test_kind_map(bare)
    map_file.write_text("** = UNIT\n", encoding="utf-8")
    real_fstat = vp.os.fstat

    def swapped_fstat(fd: int) -> os.stat_result:
        real = real_fstat(fd)
        return os.stat_result((real.st_mode, real.st_ino + 1, real.st_dev, real.st_nlink, real.st_uid,
                               real.st_gid, real.st_size, real.st_atime, real.st_mtime, real.st_ctime))

    monkeypatch.setattr(vp.os, "fstat", swapped_fstat)
    with pytest.raises(ValueError, match="changed while it was read"):
        vp.load_test_kind_map(bare)
    monkeypatch.setattr(vp.os, "fstat", real_fstat)
    map_file.unlink()

    with pytest.raises(ValueError, match="is missing"):
        vp.VeridgerPytestPlugin(manifest_out=str(tmp_path / "m.ndjson"), results_out=None, project_root=bare)

    suite = bare / "test_one.py"
    suite.write_text("def test_one():\n    pass\n", encoding="utf-8")
    manifest_out = tmp_path / "no-map.ndjson"
    env = dict(os.environ)
    env["PYTHONPATH"] = str(ADAPTER_DIR) + os.pathsep + env.get("PYTHONPATH", "")
    proc = subprocess.run(
        [sys.executable, "-B", "-m", "pytest", "-p", "veridger_pytest", "--collect-only",
         f"--veridger-manifest={manifest_out}", f"--veridger-project-root={bare}", str(suite)],
        cwd=str(bare), env=env, capture_output=True, text=True, check=False,
        stdin=subprocess.DEVNULL,
    )
    assert proc.returncode != 0
    assert "veridger:" in proc.stdout + proc.stderr
    assert "is missing" in proc.stdout + proc.stderr
    assert not manifest_out.exists()


def test_combine_invocations_keeps_the_worst_and_a_real_retry() -> None:
    def entry(outcome: str, flaky: bool = False, attempts: int = 1, message: str | None = None) -> vp.ResultEntry:
        return vp.ResultEntry(test_ref="t", outcome=outcome, flaky=flaky, attempts=attempts, duration_ms=5, message=message)

    error = vp.combine_invocations("t", [entry("FAIL", message="f"), entry("ERROR", message="e"), entry("PASS")])
    assert (error.outcome, error.message, error.attempts, error.duration_ms) == ("ERROR", "e", 3, 15)
    retried = vp.combine_invocations("t", [entry("PASS"), entry("PASS", flaky=True, attempts=2, message="first try")])
    assert (retried.outcome, retried.flaky, retried.attempts, retried.message) == ("PASS", True, 3, "first try")
    clean = vp.combine_invocations("t", [entry("PASS"), entry("SKIP", message="no db")])
    assert (clean.outcome, clean.flaky, clean.message) == ("PASS", False, None)
    skipped = vp.combine_invocations("t", [entry("SKIP"), entry("SKIP", message="no db")])
    assert (skipped.outcome, skipped.message) == ("SKIP", "no db")


_PARITY_SOURCE = """\
import unittest

import pytest
from veridger_sdk import veridger_case

pytestmark = pytest.mark.module_tag

\"\"\"
def test_inside_docstring():
    pass
\"\"\"


@pytest.mark.slow
def test_top_level():
    \"\"\"Checks the top level.

    In two paragraphs.\"\"\"

    def test_nested_helper():
        pass


@pytest.mark.skipif(True, reason="off")
def test_skipped_by_literal():
    pass


@pytest.mark.skipif(condition=True, reason="off")
def test_skipped_by_keyword():
    pass


@pytest.mark.parametrize("n", [1, 2])
def test_rows(n):
    pass


@veridger_case(kind="SEC", tags=["class-tag"], priority="P2")
class TestCheckout:
    pytestmark = [pytest.mark.checkout]

    @veridger_case(test_ref="py.checkout.ok", title="Checkout succeeds", tags=("payments", "fast"),
                   preconditions="A cart", steps="1. Pay", expected_result="Paid")
    def test_succeeds(self):
        pass

    @pytest.mark.skip(reason="wip")
    def test_wip(self):
        pass

    class TestNested:
        @veridger_case(kind="INT")
        def test_inner(self):
            pass


class BaseStore:
    def test_round_trip(self):
        pass


class TestGoodStore(BaseStore):
    pass


class TestWithInit:
    def __init__(self):
        pass

    def test_never_collected(self):
        pass


class AccountTests(unittest.TestCase):
    def test_opens(self):
        pass

    @unittest.skip("later")
    def test_closes(self):
        pass

    @unittest.skipIf(condition=True, reason="never here")
    def test_kw_skip(self):
        pass
"""


def test_a_module_that_cannot_be_collected_tests_that_share_a_ref_and_a_skipped_test_on_a_worker(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    (tmp_path / "test_broken.py").write_text("import no_such_module_anywhere\n\ndef test_never():\n    pass\n",
                                             encoding="utf-8")
    (tmp_path / "test_shared.py").write_text(
        "import pytest\n"
        "from veridger_sdk import veridger_case\n\n"
        "@pytest.mark.first\n"
        "@veridger_case(test_ref='shared.ref')\n"
        "def test_a():\n    pass\n\n"
        "@pytest.mark.second\n"
        "@veridger_case(test_ref='shared.ref')\n"
        "def test_b():\n    pass\n\n"
        "@pytest.mark.skip(reason='later')\n"
        "@veridger_case(test_ref='auth.skipped', kind='SEC', tags=['sec'])\n"
        "def test_skipped():\n    pass\n",
        encoding="utf-8",
    )
    manifest_out = tmp_path / "m.ndjson"
    results_out = tmp_path / "r.ndjson"
    common = [f"--rootdir={tmp_path}", "-p", "veridger_pytest", f"--veridger-project-root={tmp_path}", "-q",
              "-o", "markers=first second"]
    # pytest stops the run at a collection error: the module that could not be collected is an ERROR in the results
    exit_code = pytest.main([str(tmp_path), *common, f"--veridger-manifest={manifest_out}",
                             f"--veridger-results={results_out}"])
    assert exit_code == 2, "a collection error fails the run"
    results = {r["test_ref"]: r for r in _read_ndjson(results_out)[1:]}
    assert results["test_broken.py"]["outcome"] == "ERROR"
    assert "no_such_module_anywhere" in results["test_broken.py"]["message"]
    cases = {c["test_ref"]: c for c in _read_ndjson(manifest_out)[1:]}
    assert cases["test_broken.py"]["title"] == "collection of test_broken.py"
    shared_manifest = tmp_path / "shared-m.ndjson"
    pytest.main([str(tmp_path / "test_shared.py"), *common, f"--veridger-manifest={shared_manifest}", "--collect-only"])
    shared = {c["test_ref"]: c for c in _read_ndjson(shared_manifest)[1:]}
    assert shared["shared.ref"]["tags"] == ["first", "second"], "a case carries the tags of every test that shares it"

    # a test that a marker skips never reaches a setup hook: its report still carries the case from a worker
    class Recorder:
        def __init__(self) -> None:
            self.seen: list[list[Any]] = []

        def pytest_runtest_logreport(self, report: Any) -> None:
            if report.when == "setup" and report.nodeid.endswith("test_skipped"):
                self.seen.append(list(report.user_properties))

    recorder = Recorder()
    monkeypatch.setenv("PYTEST_XDIST_WORKER", "gw0")
    pytest.main([str(tmp_path / "test_shared.py"), *common, f"--veridger-manifest={tmp_path / 'w.ndjson'}"],
                plugins=[recorder])
    assert not (tmp_path / "w.ndjson").exists(), "a worker writes nothing"
    handed = [json.loads(value) for props in recorder.seen for key, value in props if key == "_veridger_meta"]
    assert len(handed) == 1, recorder.seen
    assert handed[0]["test_ref"] == "auth.skipped"
    assert handed[0]["case_kind"] == "SEC"
    assert handed[0]["tags"] == ["sec"]
    assert handed[0]["disabled"] is True


def test_xdist_multi_worker_simulation_preserves_controller_files_and_merges_outcomes(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    m_out = tmp_path / "mw-m.ndjson"
    r_out = tmp_path / "mw-r.ndjson"
    sentinel_manifest = "SENTINEL-MANIFEST\n"
    sentinel_results = "SENTINEL-RESULTS\n"
    m_out.write_text(sentinel_manifest, encoding="utf-8")
    r_out.write_text(sentinel_results, encoding="utf-8")

    def make_config(worker_input: dict[str, str] | None = None) -> tuple[Any, list[tuple[Any, str]]]:
        registered: list[tuple[Any, str]] = []
        opts = {
            "veridger_manifest": str(m_out),
            "veridger_results": str(r_out),
            "veridger_project_root": str(tmp_path),
            "veridger_framework": None,
        }
        attrs: dict[str, Any] = {
            "getoption": lambda name: opts.get(name),
            "rootpath": tmp_path,
            "pluginmanager": SimpleNamespace(register=lambda plugin, name: registered.append((plugin, name))),
        }
        if worker_input is not None:
            attrs["workerinput"] = worker_input
        return SimpleNamespace(**attrs), registered

    monkeypatch.setenv("PYTEST_XDIST_WORKER", "gw0")
    cfg_gw0, reg_gw0 = make_config()
    vp.pytest_configure(cfg_gw0)
    gw0 = reg_gw0[0][0]
    assert gw0.is_xdist_worker is True

    monkeypatch.setenv("PYTEST_XDIST_WORKER", "gw1")
    cfg_gw1, reg_gw1 = make_config()
    vp.pytest_configure(cfg_gw1)
    gw1 = reg_gw1[0][0]
    assert gw1.is_xdist_worker is True

    monkeypatch.delenv("PYTEST_XDIST_WORKER", raising=False)
    cfg_workerinput, reg_workerinput = make_config(worker_input={"workerid": "gw2"})
    vp.pytest_configure(cfg_workerinput)
    assert reg_workerinput[0][0].is_xdist_worker is True

    cfg_ctrl, reg_ctrl = make_config()
    vp.pytest_configure(cfg_ctrl)
    controller = reg_ctrl[0][0]
    assert controller.is_xdist_worker is False

    test_file = tmp_path / "pkg" / "test_mw.py"
    test_file.parent.mkdir(parents=True, exist_ok=True)
    test_file.write_text("# stub\n", encoding="utf-8")

    def make_item(nodeid: str, name: str, meta: dict[str, Any] | None, *, skip_marker: bool = False) -> Any:
        def _fn() -> None:
            """Worker test purpose."""

        if meta is not None:
            _fn.__veridger_case__ = meta
        return SimpleNamespace(
            nodeid=nodeid,
            name=name,
            originalname=name,
            obj=_fn,
            function=_fn,
            cls=None,
            parent=None,
            path=test_file,
            user_properties=[],
            get_closest_marker=lambda marker_name: object() if (skip_marker and marker_name == "skip") else None,
            iter_markers=lambda *_a: [],
        )

    shared_a = make_item(
        "pkg/test_mw.py::test_shared[1]",
        "test_shared",
        {"kind": "INT", "test_ref": "xdist.shared", "title": "Shared matrix", "tags": ["gw0-tag"]},
    )
    skipped_item = make_item(
        "pkg/test_mw.py::test_skipped",
        "test_skipped",
        {"kind": "SEC", "test_ref": "xdist.skipped", "title": "Skipped guard", "priority": "P1", "tags": ["sec"]},
        skip_marker=True,
    )
    flaky_item = make_item(
        "pkg/test_mw.py::test_flaky",
        "test_flaky",
        {"test_ref": "xdist.flaky", "title": "Flaky case"},
    )
    shared_b = make_item(
        "pkg/test_mw.py::test_shared[2]",
        "test_shared",
        {"kind": "INT", "test_ref": "xdist.shared", "title": "Shared matrix", "tags": ["gw1-tag"]},
        skip_marker=True,
    )
    plain_item = make_item("pkg/test_mw.py::test_plain", "test_plain", None)

    gw0.pytest_collection_modifyitems([shared_a, skipped_item, flaky_item])
    gw1.pytest_collection_modifyitems([shared_b, plain_item])

    # Workers ignore logreport/collectreport and never write or clobber controller output files.
    gw0.pytest_runtest_logreport(SimpleNamespace(nodeid=shared_a.nodeid, when="teardown", outcome="passed", duration=0.0))
    gw0.pytest_collectreport(SimpleNamespace(nodeid="pkg/test_bad.py", failed=True, longreprtext="E   ImportError: no"))
    gw1.pytest_runtest_logreport(SimpleNamespace(nodeid=plain_item.nodeid, when="teardown", outcome="passed", duration=0.0))
    finish_session = SimpleNamespace(config=SimpleNamespace(option=SimpleNamespace(collectonly=False)))
    gw0.pytest_sessionfinish(finish_session)
    gw1.pytest_sessionfinish(finish_session)

    assert m_out.read_text(encoding="utf-8") == sentinel_manifest
    assert r_out.read_text(encoding="utf-8") == sentinel_results
    assert not gw0._folds
    assert not gw1._folds
    assert not [ref for ref in gw0._cases if "test_bad" in ref]

    gw0_props = {item.nodeid: list(item.user_properties) for item in (shared_a, skipped_item, flaky_item)}
    # Simulate execnet serialization turning tuples into lists for gw1.
    gw1_props = {item.nodeid: [list(pair) for pair in item.user_properties] for item in (shared_b, plain_item)}

    # Deliver interleaved reports from both workers plus a controller collection error.
    interleaved = [
        SimpleNamespace(nodeid=shared_a.nodeid, when="setup", outcome="passed", duration=0.005, user_properties=gw0_props[shared_a.nodeid]),
        SimpleNamespace(nodeid=shared_b.nodeid, when="setup", outcome="passed", duration=0.005, user_properties=gw1_props[shared_b.nodeid]),
        SimpleNamespace(nodeid=skipped_item.nodeid, when="setup", outcome="skipped", duration=0.0, longrepr=("pkg/test_mw.py", 12, "Skipped: no db"), user_properties=gw0_props[skipped_item.nodeid]),
        SimpleNamespace(nodeid=flaky_item.nodeid, when="call", outcome="rerun", duration=0.01, longreprtext="E   RuntimeError: transient", user_properties=gw0_props[flaky_item.nodeid]),
        SimpleNamespace(nodeid=shared_a.nodeid, when="call", outcome="passed", duration=0.01, user_properties=gw0_props[shared_a.nodeid]),
        SimpleNamespace(nodeid=shared_b.nodeid, when="call", outcome="failed", duration=0.02, longreprtext="E   AssertionError: gw1 broke", user_properties=gw1_props[shared_b.nodeid]),
        SimpleNamespace(nodeid=plain_item.nodeid, when="call", outcome="passed", duration=0.004, user_properties=gw1_props[plain_item.nodeid]),
        SimpleNamespace(nodeid=flaky_item.nodeid, when="call", outcome="passed", duration=0.01, user_properties=gw0_props[flaky_item.nodeid]),
        SimpleNamespace(nodeid=shared_a.nodeid, when="teardown", outcome="passed", duration=0.005, user_properties=gw0_props[shared_a.nodeid]),
        SimpleNamespace(nodeid=shared_b.nodeid, when="teardown", outcome="passed", duration=0.005, user_properties=gw1_props[shared_b.nodeid]),
        SimpleNamespace(nodeid=skipped_item.nodeid, when="teardown", outcome="passed", duration=0.0, user_properties=gw0_props[skipped_item.nodeid]),
        SimpleNamespace(nodeid=flaky_item.nodeid, when="teardown", outcome="passed", duration=0.0, user_properties=gw0_props[flaky_item.nodeid]),
        SimpleNamespace(nodeid=plain_item.nodeid, when="teardown", outcome="passed", duration=0.0, user_properties=gw1_props[plain_item.nodeid]),
    ]
    for report in interleaved:
        controller.pytest_runtest_logreport(report)
    controller.pytest_collectreport(SimpleNamespace(nodeid="pkg/test_broken_xdist.py", failed=True, longreprtext="E   ImportError: missing dep"))
    controller.pytest_sessionfinish(finish_session)

    cases = {c["test_ref"]: c for c in _read_ndjson(m_out)[1:]}
    results = {r["test_ref"]: r for r in _read_ndjson(r_out)[1:]}

    assert cases["xdist.shared"]["case_kind"] == "INT"
    assert cases["xdist.shared"]["tags"] == ["gw0-tag", "gw1-tag"]
    assert cases["xdist.shared"]["disabled"] is True
    assert cases["xdist.skipped"]["case_kind"] == "SEC"
    assert cases["xdist.skipped"]["priority"] == "P1"
    assert cases["xdist.skipped"]["tags"] == ["sec"]
    assert cases["xdist.skipped"]["disabled"] is True
    assert cases["pkg/test_broken_xdist.py"]["title"] == "collection of pkg/test_broken_xdist.py"

    assert results["xdist.shared"]["outcome"] == "FAIL"
    assert "flaky" not in results["xdist.shared"]
    assert results["xdist.shared"]["attempts"] == 2
    assert results["xdist.shared"]["duration_ms"] == 50
    assert results["xdist.shared"]["message"] == "AssertionError: gw1 broke"
    assert results["xdist.skipped"]["outcome"] == "SKIP"
    assert results["xdist.skipped"]["message"] == "no db"
    assert results["xdist.flaky"]["outcome"] == "PASS"
    assert results["xdist.flaky"]["flaky"] is True
    assert results["xdist.flaky"]["attempts"] == 2
    assert results["xdist.flaky"]["message"] == "RuntimeError: transient"
    assert results["pkg.test_mw.test_plain"]["outcome"] == "PASS"
    assert results["pkg/test_broken_xdist.py"]["outcome"] == "ERROR"
    assert "ImportError: missing dep" in results["pkg/test_broken_xdist.py"]["message"]


def test_a_result_without_a_collected_case_and_the_path_cache(tmp_path: Path) -> None:
    plugin = vp.VeridgerPytestPlugin(manifest_out=str(tmp_path / "m.ndjson"), results_out=None, project_root=tmp_path)
    plugin.pytest_runtest_logreport(SimpleNamespace(nodeid="a/test_p.py::Cls::test_ip[fe80::1]", when="call",
                                                    outcome="passed", duration=0.0))
    plugin.pytest_runtest_logreport(SimpleNamespace(nodeid="a/test_p.py::test_plain[x]extra", when="call",
                                                    outcome="passed", duration=0.0))
    titles = {c.test_ref: c.title for c in plugin._cases.values()}
    assert titles["a.test_p.Cls.test_ip"] == "test_ip", "a parameter that holds :: is no part of the name"
    assert titles["a.test_p.test_plain"] == "test_plain", "nothing after a '[' is part of a Python name"

    # the cache of the relative paths gives what the uncached check gives, for a file inside the root and for one
    # reached through a link out of it
    outside = tmp_path / "outside"
    outside.mkdir()
    project = tmp_path / "project"
    (project / "pkg").mkdir(parents=True)
    _link_or_junction(project / "linked", outside)
    cached = vp.VeridgerPytestPlugin(manifest_out=str(tmp_path / "c.ndjson"), results_out=None, project_root=project,
                                     kinds=vp.parse_test_kind_map("** = UNIT\n"))
    parent_outside = project / ".." / "outside" / "test_c.py"
    for path in (project / "pkg" / "test_a.py", project / "linked" / "test_b.py", parent_outside, project / "pkg" / "test_a.py"):
        assert cached._sanitize_item_path(path) == vp.sanitize_path(path, project), path
    assert cached._sanitize_item_path(project / "linked" / "test_b.py") == "test_b.py"
    assert cached._sanitize_item_path(parent_outside) == "test_c.py"


def test_static_discovery_writes_the_case_lines_of_the_runtime_plugin(tmp_path: Path) -> None:
    (tmp_path / vp.TEST_KIND_MAP_FILE).write_text("tests/** = CLI\n", encoding="utf-8")
    tests_dir = tmp_path / "tests"
    tests_dir.mkdir()
    suite = tests_dir / "test_parity.py"
    suite.write_text(_PARITY_SOURCE, encoding="utf-8")

    runtime_rows, static_rows = _collect_runtime_and_static(tmp_path, suite, "slow module_tag checkout")
    runtime = sorted(runtime_rows, key=lambda c: c["test_ref"])
    static = sorted(static_rows, key=lambda c: c["test_ref"])
    assert static == runtime
    refs = [c["test_ref"] for c in static]
    assert "tests.test_parity.TestGoodStore.test_round_trip" in refs
    assert "tests.test_parity.test_rows" in refs
    assert not [r for r in refs if "never_collected" in r or "inside_docstring" in r or "nested_helper" in r]
    by_ref = {c["test_ref"]: c for c in static}
    assert by_ref["py.checkout.ok"]["case_kind"] == "SEC"
    assert by_ref["tests.test_parity.TestCheckout.TestNested.test_inner"]["case_kind"] == "INT"
    assert by_ref["tests.test_parity.test_top_level"]["case_kind"] == "CLI"
    # a nested class gets the markers and @veridger_case tags of the surrounding classes, at runtime and statically
    assert by_ref["tests.test_parity.TestCheckout.TestNested.test_inner"]["tags"] == ["checkout", "class-tag", "module_tag"]
    assert by_ref["tests.test_parity.TestCheckout.test_wip"]["disabled"] is True
    assert by_ref["tests.test_parity.test_skipped_by_keyword"]["disabled"] is True
    assert by_ref["tests.test_parity.AccountTests.test_closes"]["disabled"] is True
    assert by_ref["tests.test_parity.AccountTests.test_kw_skip"]["disabled"] is True


def test_static_discovery_refuses_what_it_cannot_read_as_python_reads_it(tmp_path: Path) -> None:
    (tmp_path / vp.TEST_KIND_MAP_FILE).write_text("** = UNIT\n", encoding="utf-8")
    cases = {
        "test_syntax.py": ("def test_x(:\n    pass\n", "test_syntax.py:1: Python cannot parse it"),
        "test_escape.py": ('def test_x():\n    """bad \\x escape"""\n', "test_escape.py:"),
        "test_dynamic.py": ("from veridger_sdk import veridger_case\nTAG = 'a'\n@veridger_case(tags=[TAG])\n"
                            "def test_x():\n    pass\n", "test_dynamic.py:3: @veridger_case(tags=...) must be a literal"),
        "test_unknown.py": ("from veridger_sdk import veridger_case\n@veridger_case(name='old')\n"
                            "def test_x():\n    pass\n", "test_unknown.py:2: @veridger_case: unknown arguments: name"),
        "test_ledger_id.py": ("from veridger_sdk import veridger_case\n@veridger_case(test_ref='ACME-I-0001')\n"
                              "def test_x():\n    pass\n", "ledger ID"),
    }
    for name, (source, expected) in cases.items():
        source_file = tmp_path / name
        source_file.write_text(source, encoding="utf-8")
        out = tmp_path / f"{name}.ndjson"
        proc = subprocess.run(
            [sys.executable, "-I", "-B", str(ADAPTER_DIR / "veridger_discover.py"), f"--out={out}",
             f"--root={tmp_path}", str(source_file)],
            cwd=str(tmp_path), capture_output=True, text=True, check=False,
            stdin=subprocess.DEVNULL,
        )
        assert proc.returncode == 2, (name, proc.stdout, proc.stderr)
        assert expected in proc.stderr, (name, proc.stderr)
        assert not out.exists(), name


def _link_or_junction(link: Path, target: Path) -> None:
    """Links ``link`` to the folder ``target``: a symbolic link, or a junction where the user may make no symbolic link."""
    try:
        os.symlink(target, link, target_is_directory=True)
    except OSError:
        import _winapi

        _winapi.CreateJunction(str(target), str(link))


def test_static_discovery_never_reads_through_a_link_or_a_device_name(tmp_path: Path) -> None:
    (tmp_path / vp.TEST_KIND_MAP_FILE).write_text("** = UNIT\n", encoding="utf-8")
    outside = tmp_path / "outside"
    outside.mkdir()
    (outside / vp.TEST_KIND_MAP_FILE).write_text("** = UNIT\n", encoding="utf-8")
    (outside / "test_secret.py").write_text("def test_secret():\n    pass\n", encoding="utf-8")
    project = tmp_path / "project"
    project.mkdir()
    (project / vp.TEST_KIND_MAP_FILE).write_text("** = UNIT\n", encoding="utf-8")
    (project / "test_own.py").write_text("def test_own():\n    pass\n", encoding="utf-8")
    _link_or_junction(project / "linked", outside)
    listing = project / "files.txt"
    listing.write_text(str(project / "linked" / "test_secret.py") + "\n", encoding="utf-8")

    def discover(*cli_args: str) -> subprocess.CompletedProcess[str]:
        return subprocess.run([sys.executable, "-I", "-B", str(ADAPTER_DIR / "veridger_discover.py"),
                               f"--out={tmp_path / 'out.ndjson'}", *cli_args],
                              cwd=str(project), capture_output=True, text=True, check=False, stdin=subprocess.DEVNULL)

    refusals = {
        "a root reached through a link": (f"--root={project / 'linked'}", str(project / "test_own.py")),
        "an input under a link": (f"--root={project}", str(project / "linked" / "test_secret.py")),
        "a listed input under a link": (f"--root={project}", f"--files-from={listing}"),
        "a device name": (f"--root={project}", str(project / "CONIN$")),
        "a data stream": (f"--root={project}", str(project / "test_own.py") + ":stream"),
        "a UNC root": ("--root=\\\\host\\share", str(project / "test_own.py")),
    }
    for name, args in refusals.items():
        proc = discover(*args)
        assert proc.returncode == 2, (name, proc.stdout, proc.stderr)
        assert "test_secret" not in proc.stdout, name
        assert not (tmp_path / "out.ndjson").exists(), name

    proc = discover(f"--root={project}", str(project / "test_own.py"))
    assert proc.returncode == 0, proc.stdout + proc.stderr
    assert [c["test_ref"] for c in _read_ndjson(tmp_path / "out.ndjson")[1:]] == ["test_own.test_own"]


def test_an_installed_package_loads_the_plugin_once_whether_or_not_it_is_named(tmp_path: Path) -> None:
    """The package as pip installs it (the modules and the entry points of pyproject.toml in a .dist-info): pytest loads
    the plugin by its entry point, and naming it again with -p does not register it a second time."""
    project = tomllib.loads((ADAPTER_DIR / "pyproject.toml").read_text(encoding="utf-8"))
    name, version = project["project"]["name"], project["project"]["version"]
    site = tmp_path / "site"
    dist_info = site / f"{name.replace('-', '_')}-{version}.dist-info"
    dist_info.mkdir(parents=True)
    (dist_info / "METADATA").write_text(f"Metadata-Version: 2.1\nName: {name}\nVersion: {version}\n", encoding="utf-8")
    entry_points = project["project"]["entry-points"]["pytest11"]
    (dist_info / "entry_points.txt").write_text(
        "[pytest11]\n" + "".join(f"{key} = {target}\n" for key, target in entry_points.items()), encoding="utf-8")
    for module in project["tool"]["setuptools"]["py-modules"]:
        shutil.copyfile(ADAPTER_DIR / f"{module}.py", site / f"{module}.py")
    suite = tmp_path / "test_installed.py"
    suite.write_text("def test_one():\n    pass\n", encoding="utf-8")
    env = {key: value for key, value in os.environ.items()
           if key not in ("PYTHONPATH", "PYTEST_ADDOPTS", "PYTEST_PLUGINS", "PYTEST_DISABLE_PLUGIN_AUTOLOAD")}
    env["PYTHONPATH"] = str(site)
    for named in ([], ["-p", "veridger_pytest"]):
        manifest_out = tmp_path / f"installed-{len(named)}.ndjson"
        proc = subprocess.run(
            [sys.executable, "-B", "-m", "pytest", *named, "-p", "no:cacheprovider", "--collect-only", "-q",
             f"--rootdir={tmp_path}", f"--veridger-manifest={manifest_out}", f"--veridger-project-root={tmp_path}",
             str(suite)],
            cwd=str(tmp_path), env=env, capture_output=True, text=True, check=False,
            stdin=subprocess.DEVNULL,
        )
        assert proc.returncode == 0, (named, proc.stdout, proc.stderr)
        assert [c["test_ref"] for c in _read_ndjson(manifest_out)[1:]] == ["test_installed.test_one"], named


def test_a_teardown_that_fails_makes_the_test_an_error_also_after_a_failed_call(tmp_path: Path) -> None:
    plugin = vp.VeridgerPytestPlugin(manifest_out=None, results_out=str(tmp_path / "r.ndjson"), project_root=tmp_path)
    steps = {
        "a/test_t.py::test_call_and_teardown": (("setup", "passed", None), ("call", "failed", "E   AssertionError: call"),
                                                ("teardown", "failed", "E   RuntimeError: teardown")),
        "a/test_t.py::test_setup_and_teardown": (("setup", "failed", "E   OSError: setup"),
                                                 ("teardown", "failed", "E   RuntimeError: teardown")),
    }
    for nodeid, reports in steps.items():
        for when, outcome, text in reports:
            plugin.pytest_runtest_logreport(SimpleNamespace(nodeid=nodeid, when=when, outcome=outcome, duration=0.0,
                                                            longreprtext=text))
    plugin.pytest_sessionfinish(SimpleNamespace(config=SimpleNamespace(option=SimpleNamespace(collectonly=False))))
    by_ref = {r["test_ref"]: r for r in _read_ndjson(tmp_path / "r.ndjson")[1:]}
    assert (by_ref["a.test_t.test_call_and_teardown"]["outcome"],
            by_ref["a.test_t.test_call_and_teardown"]["message"]) == ("ERROR", "RuntimeError: teardown")
    assert (by_ref["a.test_t.test_setup_and_teardown"]["outcome"],
            by_ref["a.test_t.test_setup_and_teardown"]["message"]) == ("ERROR", "OSError: setup")


class NoNotes(OSError):
    """An error without add_note, as every exception is on Python 3.10."""

    def __getattribute__(self, name: str) -> Any:
        if name == "add_note":
            raise AttributeError(name)
        return super().__getattribute__(name)


def test_a_cleanup_failure_is_said_when_the_error_cannot_carry_a_note(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch, capsys: pytest.CaptureFixture[str]
) -> None:
    real_unlink = Path.unlink
    leaked: list[Path] = []

    def fail_replace(src: Any, _dst: Any) -> None:
        leaked.append(Path(src))
        raise NoNotes("rename refused")

    def fail_unlink(self: Path, missing_ok: bool = False) -> None:
        if self in leaked:
            raise OSError("unlink refused")
        real_unlink(self, missing_ok=missing_ok)

    monkeypatch.setattr(vp.os, "replace", fail_replace)
    monkeypatch.setattr(Path, "unlink", fail_unlink)
    try:
        with pytest.raises(NoNotes, match="rename refused"):
            vp.write_ndjson_atomically(str(tmp_path / "out.ndjson"), [vp.format_header_line()])
    finally:
        monkeypatch.setattr(Path, "unlink", real_unlink)
        for path in leaked:
            path.unlink(missing_ok=True)
    said = capsys.readouterr().err
    assert "failed to remove temporary file" in said and "unlink refused" in said, said


def test_the_joined_tags_are_measured_in_code_points_as_the_server_measures_them() -> None:
    import veridger_sdk

    emoji = "\U0001F600"
    # 509 code points joined, though 1009 UTF-16 code units: the column of the server counts characters
    wide = [emoji * 100 + letter for letter in "abcde"]
    assert vp.normalize_tags(wide) == wide
    assert veridger_sdk.veridger_case(tags=wide) is not None
    many = ["a" * 99 + digit for digit in "0123456789"]
    with pytest.raises(ValueError, match="joined tags exceed 1000"):
        vp.normalize_tags(many)
    with pytest.raises(ValueError, match="joined tags exceed 1000"):
        veridger_sdk.veridger_case(tags=many)


def test_the_plugin_and_the_sdk_share_one_rule_for_priorities_and_qa_prose() -> None:
    import veridger_sdk

    assert vp.normalize_priority is veridger_sdk.validate_priority
    assert vp.sanitize_qa_single_line is veridger_sdk.sanitize_qa_single_line
    assert vp.sanitize_qa_multi_line is veridger_sdk.sanitize_qa_multi_line


_PYTESTMARK_SOURCE = """\
import pytest

pytestmark = pytest.mark.first_mod
pytestmark = [pytest.mark.second_mod]
pytestmark += [pytest.mark.third_mod]


def test_module_level():
    pass


class TestMarked:
    pytestmark = [pytest.mark.first_cls]
    pytestmark: list = [pytest.mark.second_cls]

    def test_in_class(self):
        pass
"""


def test_static_discovery_reads_the_pytestmark_that_python_leaves(tmp_path: Path) -> None:
    suite = tmp_path / "test_marks.py"
    suite.write_text(_PYTESTMARK_SOURCE, encoding="utf-8")
    runtime_rows, static_rows = _collect_runtime_and_static(
        tmp_path, suite, "first_mod second_mod third_mod first_cls second_cls"
    )
    static = {c["test_ref"]: c["tags"] for c in static_rows}
    runtime = {c["test_ref"]: c["tags"] for c in runtime_rows}
    assert static == runtime
    assert static == {
        "test_marks.test_module_level": ["second_mod", "third_mod"],
        "test_marks.TestMarked.test_in_class": ["second_cls", "second_mod", "third_mod"],
    }


def test_static_discovery_reads_the_nul_ended_list_that_tests_scan_writes(tmp_path: Path) -> None:
    """ledger-cli tests-scan hands the files over as a list of paths each ended by a NUL byte (--files0-from), the same
    list for every discoverer: each entry is a path exactly as written, and an empty entry is skipped."""
    first = tmp_path / "test_first.py"
    first.write_text("def test_one():\n    pass\n", encoding="utf-8")
    second = tmp_path / "test_second.py"
    second.write_text("def test_two():\n    pass\n", encoding="utf-8")
    listing = tmp_path / "files.list"
    listing.write_bytes(f"{first}\0\0{second}\0".encode("utf-8"))
    out = tmp_path / "static.ndjson"
    discovered = subprocess.run(
        [sys.executable, "-I", "-B", str(ADAPTER_DIR / "veridger_discover.py"), f"--out={out}",
         f"--root={tmp_path}", f"--files0-from={listing}"],
        cwd=str(tmp_path), capture_output=True, text=True, check=False,
        stdin=subprocess.DEVNULL,
    )
    assert discovered.returncode == 0, discovered.stdout + discovered.stderr
    assert sorted(c["test_ref"] for c in _read_ndjson(out)[1:]) == ["test_first.test_one", "test_second.test_two"]

    listing.write_bytes(b"\xff\0")
    refused = subprocess.run(
        [sys.executable, "-I", "-B", str(ADAPTER_DIR / "veridger_discover.py"), f"--out={out}",
         f"--root={tmp_path}", f"--files0-from={listing}"],
        cwd=str(tmp_path), capture_output=True, text=True, check=False,
        stdin=subprocess.DEVNULL,
    )
    assert refused.returncode != 0
    assert "not UTF-8" in refused.stderr


def test_static_discovery_sanitizes_tool_option(tmp_path: Path) -> None:
    import veridger_discover as vd

    suite = tmp_path / "test_tool.py"
    suite.write_text("def test_one():\n    pass\n", encoding="utf-8")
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


def _static_cases(root: Path, *files: Path) -> list[dict[str, Any]]:
    """What the static discovery writes for ``files``."""
    import veridger_discover as vd

    out = root / "static-cases.ndjson"
    vd.run([f"--out={out}", f"--root={root}", *(str(f) for f in files)])
    return _read_ndjson(out)[1:]


def _run_pytest(root: Path, *args: str) -> subprocess.CompletedProcess[str]:
    env = dict(os.environ)
    env["PYTHONPATH"] = str(ADAPTER_DIR) + os.pathsep + env.get("PYTHONPATH", "")
    return subprocess.run(
        [sys.executable, "-B", "-m", "pytest", "-p", "veridger_pytest", "-p", "no:cacheprovider", f"--rootdir={root}",
         "--import-mode=importlib", *args],
        cwd=str(root), env=env, capture_output=True, encoding="utf-8", errors="replace", check=False,
        stdin=subprocess.DEVNULL,
    )


def test_a_kind_map_glob_with_any_number_of_stars_is_matched_in_polynomial_time_and_as_its_definition_says() -> None:
    for count in (14, 40, 200):
        deep = "/".join(["a"] * count) + "/end.py"
        started = time.process_time()  # other work of the machine does not use it up
        for glob, path, kind in (
            ("**/" * count + "x", deep, "UNIT"), ("**/" * count + "end.py", deep, "INT"), ("**/a/" * count + "x", deep, "UNIT"),
            ("*a" * count + "*b", "a" * (count * 4), "UNIT"), ("*a" * count + "*", "a" * (count * 4), "INT"),
        ):
            assert vp.parse_test_kind_map(f"{glob} = INT\n").kind_of(path) == kind, glob
        assert time.process_time() - started < 5, count

    def matches(wanted: tuple[str, ...], given: tuple[str, ...]) -> bool:
        """The definition written down as it reads."""
        if not wanted:
            return not given
        if wanted[0] == "**":
            return matches(wanted[1:], given) or (bool(given) and matches(wanted, given[1:]))
        return bool(given) and wanted[0] in ("*", given[0]) and matches(wanted[1:], given[1:])

    def words(letters: tuple[str, ...]) -> list[tuple[str, ...]]:
        return [word for size in range(1, 5) for word in itertools.product(letters, repeat=size)]

    for pattern in words(("**", "*", "a", "b")):
        kinds = vp.parse_test_kind_map(f"{'/'.join(pattern)} = INT\n")
        for parts in words(("a", "b")):
            assert (kinds.kind_of("/".join(parts)) == "INT") == matches(pattern, parts), (pattern, parts)
    # a line break is a character like any other in a name, and '?' is one character, however wide
    assert vp.parse_test_kind_map("a?b = INT\n").kind_of("a\nb") == "INT"
    assert vp.parse_test_kind_map("? = INT\n").kind_of("\U0001F600") == "INT"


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
    (tmp_path / "plain.txt").write_text("x", encoding="utf-8")
    with pytest.raises(OSError, match="step back over a file"):
        vp.validate_output_path(f"{tmp_path / 'plain.txt'}{os.sep}..{os.sep}out.ndjson")

    # a folder whose name starts with two dots is a folder like any other
    dotted = tmp_path / "..dir" / "test_d.py"
    dotted.parent.mkdir()
    dotted.write_text("def test_d():\n    pass\n", encoding="utf-8")
    assert vp.sanitize_path(dotted, tmp_path) == "..dir/test_d.py"
    assert _static_cases(tmp_path, dotted)[0]["path"] == "..dir/test_d.py"

    # the project root may be no link, else the kind map would be read from wherever it leads
    linked = tmp_path / "linked-root"
    real = tmp_path / "real-root"
    real.mkdir()
    (real / vp.TEST_KIND_MAP_FILE).write_text("** = SEC\n", encoding="utf-8")
    _link_or_junction(linked, real)
    with pytest.raises(ValueError, match="symlink or reparse point"):
        vp.load_test_kind_map(linked)
    for kinds in (None, vp.parse_test_kind_map("** = UNIT\n")):
        with pytest.raises((OSError, ValueError), match="symlink or reparse point"):
            vp.VeridgerPytestPlugin(manifest_out=str(tmp_path / "m.ndjson"), results_out=None, project_root=linked, kinds=kinds)

    # pytest says so before it runs a test, and as an error of its usage
    ran = tmp_path / "ran.txt"
    suite = tmp_path / "test_usage.py"
    suite.write_text(f"def test_one():\n    open({str(ran)!r}, 'w').close()\n", encoding="utf-8")
    for args in ((f"--veridger-project-root={linked}", f"--veridger-results={tmp_path / 'r.ndjson'}"),
                 (f"--veridger-project-root={tmp_path}", f"--veridger-results={tmp_path / 'NUL.ndjson'}")):
        proc = _run_pytest(tmp_path, *args, str(suite))
        assert proc.returncode == 4, proc.stdout + proc.stderr
        assert "veridger:" in proc.stderr and "INTERNALERROR" not in proc.stdout + proc.stderr
        assert not ran.exists()


def test_a_folder_swapped_for_a_link_after_the_check_never_gives_a_file_from_outside(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    import veridger_discover as vd

    outside = tmp_path / "outside"
    outside.mkdir()
    (outside / "test_t.py").write_text("def test_LEAKED_SECRET():\n    pass\n", encoding="utf-8")
    (outside / vp.TEST_KIND_MAP_FILE).write_text("** = SEC\n", encoding="utf-8")
    real_open = os.open

    # the folder "sub" is swapped when the file of the named folder is about to be opened
    for trigger in ("first", "sub"):
        project = tmp_path / f"project-{trigger}"
        for folder in ("first", "sub"):
            (project / folder).mkdir(parents=True)
            (project / folder / "test_t.py").write_text(f"def test_{folder}():\n    pass\n", encoding="utf-8")
        (project / vp.TEST_KIND_MAP_FILE).write_text("** = UNIT\n", encoding="utf-8")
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


def test_what_fails_afterwards_never_replaces_the_first_error(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    class BrokenStream:
        def write(self, _text: str) -> int:
            raise RuntimeError("the stream is gone")

    real_unlink = Path.unlink

    def fail_replace(_src: Any, _dst: Any) -> None:
        raise NoNotes("rename refused")

    def fail_unlink(self: Path, missing_ok: bool = False) -> None:
        real_unlink(self, missing_ok=missing_ok)
        raise OSError("unlink refused")

    for stream in (BrokenStream(), None):
        with monkeypatch.context() as patched:
            patched.setattr(vp.os, "replace", fail_replace)
            patched.setattr(Path, "unlink", fail_unlink)
            patched.setattr(sys, "stderr", stream)
            with pytest.raises(NoNotes, match="rename refused"):
                vp.write_ndjson_atomically(str(tmp_path / "out.ndjson"), [vp.format_header_line()])
            assert vp.derived_test_ref(f"fix ACME-I-0001 {type(stream).__name__}").startswith("fix [id] ")

    class FailingHandle:
        def __init__(self, fd: int) -> None:
            self.fd = fd

        def fileno(self) -> int:
            return self.fd

        def read(self, _size: int) -> bytes:
            raise OSError("read refused")

        def close(self) -> None:
            os.close(self.fd)
            raise OSError("close refused")

    plain = tmp_path / "plain.txt"
    plain.write_text("abc", encoding="utf-8")
    with monkeypatch.context() as patched:
        patched.setattr(vp.os, "fdopen", lambda fd, _mode: FailingHandle(fd))
        with pytest.raises(OSError, match="read refused"):
            vp.read_plain_file(plain, 10)


def test_a_name_that_no_test_ref_could_hold_never_costs_the_output(tmp_path: Path) -> None:
    long_name = "test_" + "\u00e9" * 300
    folder = tmp_path / "ACME-I-0001"
    folder.mkdir()
    (folder / "test_bad.py").write_text("raise RuntimeError('no import')\n", encoding="utf-8")
    ok = folder / "test_ok.py"
    ok.write_text(f"def test_ok():\n    pass\n\n\ndef {long_name}():\n    pass\n\n\ndef {long_name}_b():\n    pass\n", encoding="utf-8")
    manifest_out, results_out = tmp_path / "m.ndjson", tmp_path / "r.ndjson"
    proc = _run_pytest(tmp_path, "--continue-on-collection-errors", f"--veridger-manifest={manifest_out}",
                       f"--veridger-results={results_out}", str(folder))
    assert "INTERNALERROR" not in proc.stdout + proc.stderr
    assert proc.returncode == 1, proc.stdout + proc.stderr
    outcomes = {r["test_ref"]: r["outcome"] for r in _read_ndjson(results_out)[1:]}
    assert outcomes["[id]/test_bad.py"] == "ERROR"
    assert outcomes["[id].test_ok.test_ok"] == "PASS"
    assert len(outcomes) == 4, "two long names stay two"
    statics = {c["test_ref"]: c for c in _static_cases(tmp_path, ok)}
    assert statics == {c["test_ref"]: c for c in _read_ndjson(manifest_out)[1:] if c["test_ref"] != "[id]/test_bad.py"}
    # the same rule, to the byte, as the JavaScript adapters
    shortened = vp.derived_test_ref("\u00e9" * 300 + " end")
    assert len(shortened.encode("utf-8")) <= vp.MAX_KEY_BYTES
    assert shortened.startswith("\u00e9" * 240) and shortened[-17] == "~"
    assert vp.derived_test_ref("k" * 512) == "k" * 512
    assert vp.derived_test_ref("a\tb\nc\u202e") == "a b c"
    assert vp.derived_test_ref("\u3164 ") == "(unnamed test)"


def test_the_file_of_a_nodeid_comes_off_before_the_parameters_do(tmp_path: Path) -> None:
    for nodeid, expected in {
        "pkg/route[v1]/test_api.py::test_get": "pkg.route[v1].test_api.test_get",
        "pkg/route[v1]/test_api.py::test_post[a]": "pkg.route[v1].test_api.test_post",
        "a/test_p.py::test_ip[fe80::1]": "a.test_p.test_ip",
        "a/test_p.py::test_x[a]extra": "a.test_p.test_x",
        "a/test_p.py::TestCls[1]::test_m": "a.test_p.TestCls.test_m",
        "a/test_p.py::TestCls[1]::test_m[x::y]": "a.test_p.TestCls.test_m",
        "a/test_p.py::test_x[b.py::c]": "a.test_p.test_x",
        "a/test_p.py::test_x[[1]]": "a.test_p.test_x",
        "data/case[1].yaml::step[2]": "data/case[1].yaml::step",
        "data/case[1].yaml": "data/case[1].yaml",
    }.items():
        assert vp.nodeid_to_key(nodeid) == expected, nodeid

    folder = tmp_path / "route[v1]"
    folder.mkdir()
    suite = folder / "test_api.py"
    suite.write_text("import pytest\n\n\n@pytest.mark.parametrize('ip', ['fe80::1', 'a]::b', '[1]::c'])\ndef test_get(ip):\n    pass\n\n\n"
                     "def test_post():\n    pass\n", encoding="utf-8")
    results_out = tmp_path / "r.ndjson"
    # pytest takes no '[' in an argument, but it collects such a folder
    proc = _run_pytest(tmp_path, f"--veridger-results={results_out}", str(tmp_path))
    assert proc.returncode == 0, proc.stdout + proc.stderr
    assert sorted(r["test_ref"] for r in _read_ndjson(results_out)[1:]) == [
        "route[v1].test_api.test_get", "route[v1].test_api.test_post"]
    assert sorted(c["test_ref"] for c in _static_cases(tmp_path, suite)) == [
        "route[v1].test_api.test_get", "route[v1].test_api.test_post"]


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
}


def test_static_discovery_and_a_run_agree_on_what_a_literal_condition_disables(tmp_path: Path) -> None:
    suite = tmp_path / "test_conditions.py"
    functions = "".join(f"@{decorator}\ndef test_f{i}():\n    pass\n\n\n" for i, decorator in enumerate(_DISABLED))
    methods = "".join(f"@{decorator}\nclass TestC{i}(unittest.TestCase):\n    def test_m(self):\n        pass\n\n\n"
                      for i, decorator in enumerate(_DISABLED))
    suite.write_text(f"import unittest\n\nimport pytest\n\nnamed_skip = pytest.mark.skipif(True, reason='r')\n\n\n{functions}{methods}",
                     encoding="utf-8")
    runtime, static = _collect_runtime_and_static(tmp_path, suite, "x")
    for rows in (runtime, static):
        disabled = {row["test_ref"]: row.get("disabled", False) for row in rows}
        for i, (decorator, expected) in enumerate(_DISABLED.items()):
            assert disabled[f"test_conditions.test_f{i}"] is expected, decorator
            assert disabled[f"test_conditions.TestC{i}.test_m"] is expected, decorator


_MARKS_READ = {
    "pytestmark = [mark.a] + [mark.b]": ["a", "b"],
    "pytestmark = mark.a\npytestmark = [mark.b]": ["b"],
    "pytestmark = [mark.a]\npytestmark = pytestmark + [mark.b]": ["a", "b"],
    "pytestmark = [mark.a]\npytestmark = [*pytestmark, mark.b]": ["a", "b"],
    "pytestmark = [mark.a]\npytestmark += (mark.b,)": ["a", "b"],
    "pytestmark = [*(mark.a, mark.b), mark.c]": ["a", "b", "c"],
    "pytestmark = [mark.a]\ndel pytestmark": [],
    "pytestmark = [mark.a]\ndel pytestmark\npytestmark = mark.b": ["b"],
    "pytestmark = []": [],
    "pytestmark: list = [mark.a('x', y=1)]": ["a"],
    "other = pytestmark = [mark.a]": ["a"],
}
_MARKS_REFUSED_BY_PYTHON = (
    "pytestmark = mark.a\npytestmark += [mark.b]", "pytestmark = [mark.a]\npytestmark += mark.b", "pytestmark = (mark.a, mark.b)",
    "pytestmark = [mark.a] + (mark.b,)", "pytestmark = [[mark.a]]", "pytestmark = [*mark.a]", "pytestmark += [mark.a]",
    "del pytestmark", "pytestmark = [*pytestmark]",
)
_MARKS_ONLY_A_RUN_TELLS = (
    "if True:\n    pytestmark = [mark.a]", "pytestmark = [mark.a]\npytestmark.append(mark.b)", "pytestmark = [mark.a][:1]",
    "pytestmark = [mark.a] if True else []", "pytestmark = list((mark.a,))", "pytestmark = [m for m in (mark.a,)]",
    "for pytestmark in ([mark.a],):\n    pass", "pytestmark = [mark.a]\npytestmark[0] = mark.b", "pytestmark = [mark.a] * 1",
    "pytestmark, other = [mark.a], 1", "def fill():\n    global pytestmark\n    pytestmark = [mark.a]\n\n\nfill()",
    "try:\n    pytestmark = [mark.a]\nfinally:\n    pass", "import pytest as pytestmark\npytestmark = [mark.a]",
)


def test_static_discovery_reads_pytestmark_as_pytest_does_or_says_that_it_cannot(tmp_path: Path) -> None:
    import veridger_discover as vd

    def module(statements: str) -> str:
        return f"from pytest import mark\n\n{statements}\n\n\ndef test_one():\n    pass\n"

    def in_class(statements: str) -> str:
        body = "".join(f"    {line}\n" if line else "\n" for line in statements.split("\n"))
        return f"from pytest import mark\n\n\nclass TestOne:\n{body}\n    def test_one(self):\n        pass\n"

    shapes = {"module": module, "class": in_class}
    read = tmp_path / "read"
    read.mkdir()
    expected = {}
    for (shape, build), (i, (level, tags)) in itertools.product(shapes.items(), enumerate(_MARKS_READ.items())):
        (read / f"test_{shape}_{i}.py").write_text(build(level), encoding="utf-8")
        expected[f"read/test_{shape}_{i}.py"] = (level, tags)
    (read / "test_mixed.py").write_text(
        "import pytest\nfrom pytest import mark\nfrom veridger_sdk import veridger_case\n\nslow = pytest.mark.slow\n"
        "pytestmark = [mark.first]\n\n\n@slow\nclass TestReadsTheModule:\n    pytestmark = [*pytestmark, mark.b]\n\n"
        "    def test_one(self):\n        pass\n\n\npytestmark = [slow]\n\n\n@mark.a\n@veridger_case(kind='SEC', tags='solo')\n"
        "class Base:\n    pytestmark = mark.b\n\n    def test_base(self):\n        pass\n\n\nclass Left(Base):\n    pass\n\n\n"
        "class Right(Base):\n    pytestmark = [mark.c]\n\n    def test_base(self):\n        \"\"\"Of the right.\"\"\"\n\n\n"
        "class TestDiamond(Left, Right):\n    pass\n\n\nclass WithInit:\n    def __init__(self):\n        pass\n\n"
        "    def test_never(self):\n        pass\n\n\nclass TestInheritsInit(WithInit):\n    pass\n", encoding="utf-8")
    files = sorted(read.glob("test_*.py"))
    runtime, static = _collect_runtime_and_static(tmp_path, files, "a b c first slow")

    def by_ref(rows: list[dict[str, Any]]) -> dict[str, dict[str, Any]]:
        return {case["test_ref"]: case for case in rows}

    assert by_ref(static) == by_ref(runtime)
    for row in static:
        if row["path"] in expected:
            level, tags = expected[row["path"]]
            assert row.get("tags", []) == tags, (row["path"], level)
    diamond = by_ref(static)["read.test_mixed.TestDiamond.test_base"]
    assert (diamond["tags"], diamond["case_kind"], diamond["purpose"]) == (["a", "b", "c", "slow", "solo"], "SEC", "Of the right.")

    # what Python or pytest refuses is an error in both; what only a run tells is an error of the static discovery alone
    for name, levels in (("refused", _MARKS_REFUSED_BY_PYTHON), ("unknown", _MARKS_ONLY_A_RUN_TELLS)):
        folder = tmp_path / name
        folder.mkdir()
        for (shape, build), (i, level) in itertools.product(shapes.items(), enumerate(levels)):
            suite = folder / f"test_{shape}_{i}.py"
            suite.write_text(build(level), encoding="utf-8")
            with pytest.raises(vd.DiscoveryError, match=rf"^{name}/test_{shape}_{i}\.py:\d+: pytestmark cannot be read"):
                _static_cases(tmp_path, suite)
    proc = _run_pytest(tmp_path, "--collect-only", "-q", f"--veridger-manifest={tmp_path / 'refused.ndjson'}", str(tmp_path / "refused"))
    assert proc.returncode == 2, proc.stdout + proc.stderr
    assert [row for row in _read_ndjson(tmp_path / "refused.ndjson")[1:] if row["test_ref"].endswith("test_one")] == []
    # a function that only reads the name of its own scope says nothing of the module
    harmless = tmp_path / "test_harmless.py"
    harmless.write_text("def helper(pytestmark):\n    return pytestmark\n\n\ndef test_one():\n    pytestmark = 1\n    assert pytestmark\n",
                        encoding="utf-8")
    assert [c["test_ref"] for c in _static_cases(tmp_path, harmless)] == ["test_harmless.test_one"]


def test_the_sources_of_the_contract_vectors_get_the_test_ref_and_the_kind_the_contract_names(tmp_path: Path) -> None:
    vectors = json.loads((ADAPTER_DIR.parent / "contract" / "manifest-vectors.json").read_text(encoding="utf-8"))["testRefs"]
    assert vectors["python"]
    for i, entry in enumerate(vectors["python"]):
        root = tmp_path / f"vector-{i}"
        suite = root / entry["path"]
        suite.parent.mkdir(parents=True)
        suite.write_text(entry["source"], encoding="utf-8")
        (root / vp.TEST_KIND_MAP_FILE).write_text(vectors["kindMap"], encoding="utf-8")
        expected = sorted((case["testRef"], case["kind"]) for case in entry["cases"])
        for rows in _collect_runtime_and_static(root, suite, "x"):
            assert sorted((row["test_ref"], row["case_kind"]) for row in rows) == expected, entry["name"]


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
    results_out = tmp_path / "r.ndjson"
    plugin = vp.VeridgerPytestPlugin(manifest_out=None, results_out=str(results_out), project_root=tmp_path)
    for name, (reports, _expected) in runs.items():
        for when, outcome in reports:
            plugin.pytest_runtest_logreport(SimpleNamespace(nodeid=f"test_r.py::{name}", when=when, outcome=outcome,
                                                            duration=0.0, longreprtext=f"E   AssertionError: {when}"))
    plugin.pytest_sessionfinish(SimpleNamespace(config=SimpleNamespace(option=SimpleNamespace(collectonly=False))))
    by_ref = {r["test_ref"]: (r["outcome"], r.get("flaky", False), r.get("attempts", 1)) for r in _read_ndjson(results_out)[1:]}
    assert by_ref == {f"test_r.{name}": expected for name, (_reports, expected) in runs.items()}


def test_a_declared_tag_may_be_one_text_and_what_is_no_list_is_refused() -> None:
    import veridger_sdk

    assert veridger_sdk.case_meta(tags="solo")["tags"] == ("solo",)
    for wrong in (5, True, {"smoke": True}, b"smoke"):
        with pytest.raises(ValueError, match="must be a list"):
            veridger_sdk.case_meta(tags=wrong)
    # the order of the Java and JavaScript adapters: by UTF-16 code units
    assert vp.normalize_tags(["\uff21", "\U0001F600", "a"]) == ["a", "\U0001F600", "\uff21"]
