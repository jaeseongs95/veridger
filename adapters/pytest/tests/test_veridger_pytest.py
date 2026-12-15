# SPDX-License-Identifier: AGPL-3.0-or-later
"""Unit and integration tests for the Veridger file-only pytest adapter."""

from __future__ import annotations

import json
import os
import subprocess
import sys
from pathlib import Path
from types import SimpleNamespace

import pytest

ADAPTER_DIR = Path(__file__).resolve().parent.parent
if str(ADAPTER_DIR) not in sys.path:
    sys.path.insert(0, str(ADAPTER_DIR))

import veridger_pytest as vp


def _read_ndjson(path: Path) -> list[dict]:
    text = path.read_text(encoding="utf-8")
    assert text.endswith("\n")
    assert "\r\n" not in text
    return [json.loads(line) for line in text.splitlines() if line.strip()]


def test_key_normalization_ledger_id_hygiene_and_sanitization() -> None:
    assert vp.normalize_key("  cafe\u0301.test  ") == "caf\u00e9.test"
    assert vp.nodeid_to_key("pkg/test_cart.py::TestCart::test_add[1-2]") == "pkg.test_cart.TestCart.test_add[1-2]"
    assert vp.nodeid_to_key("pkg/test_cart.py::test_simple") == "pkg.test_cart.test_simple"

    assert len(vp.normalize_key("a" * 512)) == 512
    with pytest.raises(ValueError):
        vp.normalize_key("a" * 513)
    with pytest.raises(ValueError):
        vp.normalize_key("\u00e9" * 257)
    with pytest.raises(ValueError):
        vp.normalize_key("   ")
    with pytest.raises(ValueError):
        vp.normalize_key("bad\u202ebidi")
    with pytest.raises(ValueError):
        vp.normalize_key("pkg.test_cart.ACME-T-0001")
    with pytest.raises(ValueError):
        vp.normalize_key("pkg.test_cart.test_case[ACME-T-0001]")

    assert vp.mask_ledger_ids("failed on ACME-I-0007 and STUDIO-ADR-0002") == "failed on [id] and [id]"
    assert (
        vp.sanitize_message("\n\x1b[31mAssertionError: bad value ACME-I-0009\x1b[0m\ntraceback line")
        == "AssertionError: bad value [id]"
    )
    assert len(vp.sanitize_message("x" * 2500) or "") == 2000
    assert vp.normalize_tags(["slow", "api", "slow", "  "]) == ["api", "slow"]
    with pytest.raises(ValueError):
        vp.normalize_tags(["a,b"])
    with pytest.raises(ValueError):
        vp.normalize_tags(["ACME-T-0005"])


def test_safe_atomic_writer_rejects_unc_reserved_names_and_links(tmp_path: Path) -> None:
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
    ]:
        with pytest.raises(OSError):
            vp.validate_output_path(bad)

    real_dir = tmp_path / "real"
    real_dir.mkdir()
    link_dir = tmp_path / "linked"
    try:
        os.symlink(real_dir, link_dir, target_is_directory=True)
    except OSError:
        subprocess.run(
            ["cmd.exe", "/d", "/c", "mklink", "/J", str(link_dir), str(real_dir)],
            capture_output=True,
            text=True,
            check=True,
        )

    with pytest.raises(OSError):
        vp.write_ndjson_atomically(str(link_dir / "escaped.ndjson"), [vp.format_header_line()])
    assert not (real_dir / "escaped.ndjson").exists()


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
    plugin.pytest_sessionfinish(session, 1)

    rows = _read_ndjson(results_out)
    by_key = {r["key"]: r for r in rows[1:]}
    assert by_key["pkg.test_flaky.test_retries"] == {
        "format_version": 1,
        "kind": "result",
        "key": "pkg.test_flaky.test_retries",
        "outcome": "PASS",
        "flaky": True,
        "attempts": 2,
        "duration_ms": 90,
        "message": "AssertionError: attempt 1 failed for [id]",
    }
    assert by_key["pkg.test_flaky.test_always_fails"]["outcome"] == "FAIL"
    assert "flaky" not in by_key["pkg.test_flaky.test_always_fails"]
    assert by_key["pkg.test_flaky.test_always_fails"]["attempts"] == 2


def test_real_pytest_collect_only_and_execution(tmp_path: Path) -> None:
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
    )
    assert collect_proc.returncode == 0, collect_proc.stdout + collect_proc.stderr
    assert not marker_file.exists(), "--collect-only must not execute tests"
    assert collect_manifest.is_file()
    assert not collect_results.exists(), "--collect-only must not emit results file"

    collected = _read_ndjson(collect_manifest)
    assert collected[0]["format_version"] == 1
    assert collected[0]["kind"] == "header"
    assert collected[0]["tool"] == "veridger-pytest-plugin"
    assert collected[0]["tool_version"] == vp.DEFAULT_TOOL_VERSION
    c_by_key = {row["key"]: row for row in collected[1:]}
    assert c_by_key["pkg.test_sample.test_pass"]["tags"] == ["smoke"]
    assert c_by_key["pkg.test_sample.test_pass"]["path"] == "pkg/test_sample.py"
    assert "disabled" not in c_by_key["pkg.test_sample.test_pass"]
    assert c_by_key["pkg.test_sample.test_disabled"]["disabled"] is True
    assert c_by_key["pkg.test_sample.test_static_skipif"]["disabled"] is True
    assert "disabled" not in c_by_key["pkg.test_sample.test_runtime_skip"]
    assert "pkg.test_sample.test_param[1]" in c_by_key
    assert "pkg.test_sample.test_param[2]" in c_by_key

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
    )
    assert run_proc.returncode == 1, run_proc.stdout + run_proc.stderr
    assert marker_file.exists()
    raw_results = run_results.read_text(encoding="utf-8")
    assert "ACME-I-0044" not in raw_results
    assert "project_id" not in raw_results

    r_by_key = {row["key"]: row for row in _read_ndjson(run_results)[1:]}
    assert r_by_key["pkg.test_sample.test_pass"]["outcome"] == "PASS"
    assert r_by_key["pkg.test_sample.test_fail"]["outcome"] == "FAIL"
    assert "[id]" in r_by_key["pkg.test_sample.test_fail"]["message"]
    assert r_by_key["pkg.test_sample.test_setup_error"]["outcome"] == "ERROR"
    assert r_by_key["pkg.test_sample.test_disabled"]["outcome"] == "SKIP"
    assert r_by_key["pkg.test_sample.test_runtime_skip"]["outcome"] == "SKIP"
    assert r_by_key["pkg.test_sample.test_param[1]"]["outcome"] == "PASS"
    assert r_by_key["pkg.test_sample.test_param[2]"]["outcome"] == "PASS"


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
        raise OSError("primary replace failure")

    def fail_unlink(self: Path, missing_ok: bool = False) -> None:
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

    with pytest.raises(ValueError, match="ledger ID"):
        veridger_sdk.veridger_case(key="PRJ-I-0001")

    pkg = tmp_path / "pkg"
    pkg.mkdir()
    test_file = pkg / "test_sdk_sample.py"
    test_file.write_text(
        "import unittest\n"
        "import pytest\n"
        "from veridger_sdk import veridger_case\n\n"
        "@veridger_case(tags=['suite'])\n"
        "class TestAuth:\n"
        "    @veridger_case(key='auth.login.stable', name='Stable login', tags=['security'])\n"
        "    def test_renamed(self):\n"
        "        assert True\n\n"
        "    @pytest.mark.parametrize('val', ['a', 'b'])\n"
        "    @veridger_case(key='auth.matrix', tags=['param'])\n"
        "    def test_param(self, val):\n"
        "        assert val in ('a', 'b')\n\n"
        "class TestUnittestCompat(unittest.TestCase):\n"
        "    @veridger_case(key='unittest.compat.one', name='Unittest compat', tags=['unit'])\n"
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
    m_by_key = {row["key"]: row for row in m_lines[1:]}
    r_by_key = {row["key"]: row for row in r_lines[1:]}

    assert m_by_key["auth.login.stable"]["name"] == "Stable login"
    assert m_by_key["auth.login.stable"]["tags"] == ["security", "suite"]
    assert r_by_key["auth.login.stable"]["outcome"] == "PASS"

    assert "auth.matrix[a]" in m_by_key and "auth.matrix[b]" in m_by_key
    assert m_by_key["auth.matrix[a]"]["tags"] == ["param", "suite"]
    assert r_by_key["auth.matrix[a]"]["outcome"] == "PASS"
    assert r_by_key["auth.matrix[b]"]["outcome"] == "PASS"

    assert m_by_key["unittest.compat.one"]["name"] == "Unittest compat"
    assert m_by_key["unittest.compat.one"]["tags"] == ["unit"]
    assert r_by_key["unittest.compat.one"]["outcome"] == "PASS"

    nested_key = "pkg.test_sdk_sample.TestOuter.TestInner.test_nested_tags"
    assert m_by_key[nested_key]["tags"] == ["inner-tag", "leaf-tag", "outer-tag"]
    assert r_by_key[nested_key]["outcome"] == "PASS"

