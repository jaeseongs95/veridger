# SPDX-License-Identifier: AGPL-3.0-or-later
"""Unit tests for ``commit_hygiene.py``."""

from __future__ import annotations

import io
import os
import subprocess
import tempfile
import unittest
from contextlib import redirect_stderr
from pathlib import Path
from unittest import mock

import commit_hygiene
from ledger_cases import veridger_case, veridger_kind


@veridger_kind("UNIT")
class CommitHygieneTest(unittest.TestCase):
    def setUp(self) -> None:
        # git reads nothing of the machine or of a hook that runs the tests: no signing, hooks or other repository
        self.enterContext(mock.patch.dict(os.environ, {"GIT_CONFIG_GLOBAL": os.devnull, "GIT_CONFIG_NOSYSTEM": "1"}))
        for name in ("GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE"):
            os.environ.pop(name, None)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8178")
    def test_clean_conventional_commits_pass(self) -> None:
        clean_messages = [
            "fix(deploy): invoke System32 absolute paths in Windows installer batch scripts\n\nUse absolute paths.",
            "feat(admin-web): exclude inactive projects from filter, version, and grant-add selectors",
            "chore(docs): refresh SonarQube quality badges",
            "Merge branch 'fix/hardening' into develop",
            "release: prepare Veridger v12.3.0\n\nSchema V30, V31, CVE-2026-0001 verified; SHA-256 and UTF-8 checked.",
            "docs: document https://example.com/home/docs and /etc/veridger defaults",
            "fix(admin-web): keep the audit of V27, SHA-256, ISO-8601 and a microwave3 as they are",
        ]
        for msg in clean_messages:
            self.assertEqual([], commit_hygiene.check_message(msg), msg)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8179")
    def test_detects_prohibited_categories(self) -> None:
        samples = [
            ("internal ledger item ID", "fix: resolve PG_LEDGER_MCP-I-0148"),
            ("internal ledger item ID", "fix: resolve pg_ledger_mcp-i-0148"),
            ("internal ledger item ID", "feat: finish AGS3-T-0012"),
            ("internal ledger item ID", "test: cover PG_LEDGER_MCP-TC-UNIT-0467"),
            ("internal ledger item ID", "docs: follow PG_LEDGER_MCP-ADR-0062"),
            ("internal ledger trailer", "Ledger-Issue: something"),
            ("internal tracking ID", "fix: track I-0149 and S-0008"),
            ("internal tracking ID", "fix: track i-0149 and t-0012"),
            ("internal tracking ID", "test: cover TC-INT-8434"),
            ("internal tracking ID", "docs: follow adr-0062"),
            ("internal tracking ID", "docs: meet C-0001"),
            ("internal tracking ID", "docs: record VER-0223"),
            ("internal ledger item ID", "docs: meet PG_LEDGER_MCP-C-0001"),
            ("internal ledger item ID", "docs: record PG_LEDGER_MCP-VER-0223"),
            ("internal audit marker", "fix: address SEC-01 from Wave 11"),
            ("internal audit marker", "fix: address sec-01 from wave 11"),
            ("test-catalogue ID", "test: cover INS-054 and W7-ADM-01"),
            ("test-catalogue ID", "test: cover W11-01 and w11-01"),
            ("test-catalogue ID", "chore: reword comments for ARC-1X-03"),
            *(
                ("internal audit marker", f"fix: {token}")
                for token in ("SEC-7", "SEC-0001", "AUD-1", "R9-D0065", "R5-F2", "R2-BLOCKING-1", "I0130-01", "AGS-3446",
                              "BLOCKING-L3", "audit F4", "audit f4", "R3 F1", "r3 f1", "Wave3", "fix_SEC-001", "fix_Wave3")
            ),
            *(
                ("test-catalogue ID", f"fix: {token}")
                for token in ("BLD-01", "CMP-01", "DOM-01", "REL-01", "SFR-01", "SPL-01", "TDB-01", "UPG-01", "VRF-01",
                              "UNIT-6077", "E2E-0041", "CLI-1340", "fix_UNIT-6077")
            ),
            *(
                ("static-analysis marker", f"chore: drop {token}")
                for token in ("eslint-" + "disable", "@ts-" + "ignore", "#" + " noqa", "@Suppress" + "(x)", "no" + "inspection")
            ),
            ("static-analysis marker", "chore: clear java:S1523 and " + "NO" + "SONAR or @SuppressWarnings"),
            ("static-analysis marker", "ci: clear python:S1234 and kotlin:S100"),
            ("static-analysis marker", "ci: drop " + "sonar." + "exclusions and " + "sonar.issue." + "ignore"),
            ("internal hostname", "ci: point at sonar.jaeseong.dev"),
            ("workstation path", r"docs: C:\Users\Someone\repo and D:\gemini\work"),
            ("workstation path", r"docs: C:\home\alice\repo and D:\home\work"),
            ("workstation path", "docs: C:/Users/Alice/repo and D:/gemini/work"),
            ("workstation path", "docs: C:/home/alice/repo and D:/home/work"),
            ("workstation path", "docs: /Users/alice/repo and /home/bob/work"),
        ]
        for expected_category, message in samples:
            findings = commit_hygiene.check_message(message)
            self.assertTrue(
                any(f.category == expected_category for f in findings),
                f"Expected category {expected_category!r} in {findings!r} for {message!r}",
            )

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8180")
    def test_detects_host_paths_left_by_an_expanded_variable(self) -> None:
        samples = [
            # a shell expanded the system root variable inside a path (the published message this rule was added for)
            ("Default Invoke-Schtasks to Join-Path \\C:\\WINDOWS 'System32\\schtasks.exe'.", "\\C:\\WINDOWS"),
            ("Pin C:\\Windows\\System32\\schtasks.exe.", "C:\\Windows"),
            ("Pin c:/windows/system32/schtasks.exe.", "c:/windows"),
            ("Pin C:\\WINNT\\system32.", "C:\\WINNT"),
            # a drive path glued after a separator: a variable expanded inside a path
            ("Copy into $root\\D:\\work\\out.", "\\D:\\"),
            ("Copy into $root/E:/build.", "/E:/"),
            # the home folder of root and the temporary folder of macOS
            ("Read /root/.m2/settings.xml.", "/root/"),
            ("Wrote /var/folders/xy/T/report and /private/var/folders/ab/T/x.", "/var/folders/"),
        ]
        for message, token in samples:
            findings = commit_hygiene.check_message(message)
            self.assertIn(
                commit_hygiene.Finding(category="expanded host path", token=token),
                findings,
                f"{message!r} gave {findings!r}",
            )

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8181")
    def test_detects_workstation_folders_reached_through_a_drive_mount(self) -> None:
        samples = [
            # Git Bash and MSYS
            ("Ran in /d/gemini/work/repo.", "/d/gemini/"),
            ("Ran in /c/Users/alice/repo.", "/c/Users/"),
            # WSL
            ("Ran in /mnt/d/gemini/work.", "/mnt/d/gemini/"),
            ("Ran in /mnt/c/users/alice/repo.", "/mnt/c/users/"),
            ("Ran in /mnt/d/home/bob/repo.", "/mnt/d/home/"),
            # Cygwin
            ("Ran in /cygdrive/c/Users/alice/repo.", "/cygdrive/c/Users/"),
            ("Ran in /cygdrive/d/gemini/work.", "/cygdrive/d/gemini/"),
        ]
        for message, token in samples:
            findings = commit_hygiene.check_message(message)
            self.assertEqual(
                [commit_hygiene.Finding(category="workstation path", token=token)],
                findings,
                f"{message!r} gave {findings!r}",
            )
        for clean in ("docs: /mnt/data/gemini and /cygdrive/c/ProgramData/veridger are not profiles",
                      "docs: see https://example.com/d/gemini/guide and src/cygdrive/c/Users/x"):
            self.assertEqual([], commit_hygiene.check_message(clean), clean)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8182")
    def test_detects_any_drive_path_outside_the_documented_locations(self) -> None:
        samples = [
            # a working folder on a drive, whatever its name
            ("Checked out to D:\\agents\\audit\\repo.", "D:\\agents"),
            ("Built in D:\\builds\\veridger.", "D:\\builds"),
            ("Worktree D:\\project-wt\\ci-hygiene.", "D:\\project-wt"),
            ("Wrote E:\\work\\tmp\\x.", "E:\\work"),
            ("Used D:/builds/tools/jdk-25.0.5+8, then left.", "D:/builds"),
            # the same folders through a drive mount
            ("Ran in /d/agents/audit.", "/d/agents"),
            ("Ran in /mnt/d/agents/x.", "/mnt/d/agents"),
            ("Ran in /cygdrive/e/work/tmp.", "/cygdrive/e/work"),
        ]
        for message, token in samples:
            findings = commit_hygiene.check_message(message)
            self.assertEqual(
                [commit_hygiene.Finding(category="workstation path", token=token)],
                findings,
                f"{message!r} gave {findings!r}",
            )

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8183")
    def test_documented_drive_locations_and_non_paths_stay_clean(self) -> None:
        clean_messages = [
            "docs: the installer uses C:\\ProgramData\\<name> and C:/ProgramData/veridger/etc",
            "docs: accept C:\\Program Files (x86)\\Java\\jdk-25\\bin\\java.exe and C:\\Java\\jdk-25",
            "docs: /c/ProgramData/veridger, /mnt/c/Program Files and /cygdrive/c/Java are product folders",
            "docs: placeholders such as C:\\<name> and D:/<home> stay generic",
            "docs: see https://example.com/a/b and file names like a/b/c",
            "fix: TODO:/ and note:\\ are not drives; nor is an a:b ratio",
        ]
        for msg in clean_messages:
            self.assertEqual([], commit_hygiene.check_message(msg), msg)
        # a documented folder name does not admit a longer name that only starts with it
        self.assertEqual(
            [commit_hygiene.Finding(category="workstation path", token="C:\\ProgramData-old")],
            commit_hygiene.check_message("Moved C:\\ProgramData-old\\x."),
        )

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8184")
    def test_documented_locations_are_not_host_paths(self) -> None:
        clean_messages = [
            "fix(deploy): call %SystemRoot%\\System32\\schtasks.exe instead of a PATH lookup",
            "fix(deploy): call $env:SystemRoot\\System32\\WindowsPowerShell\\v1.0\\powershell.exe",
            "docs: settings live in C:/ProgramData/veridger/etc and /etc/veridger",
            "docs: the Windows runner and WindowsPowerShell stay supported",
            "docs: build/root/ and src/var/folders/ are relative folders",
            "docs: see https://example.com/root/docs and https://example.com/c/Users/guide",
            "fix(cli): accept C: and D:relative paths only after normalising them",
        ]
        for msg in clean_messages:
            self.assertEqual([], commit_hygiene.check_message(msg), msg)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8185")
    def test_published_exceptions_cover_exactly_what_the_rules_find(self) -> None:
        published = (
            "fix(deploy): pin System32 schtasks executable path in Windows hook installer\n\n"
            "Default Invoke-Schtasks to Join-Path \\C:\\WINDOWS 'System32\\schtasks.exe', route test sandboxing via "
            "VERIDGER_TEST_SCHTASKS, and verify PATH decoys are ignored.\n"
        )
        accepted = commit_hygiene.PUBLISHED_EXCEPTIONS["7565c9ebb2ed9e4fa4eee6637974c1723b274f6f"]
        found = {(f.category, f.token) for f in commit_hygiene.check_message(published)}
        self.assertEqual(found, set(accepted))
        for sha, findings in commit_hygiene.PUBLISHED_EXCEPTIONS.items():
            self.assertRegex(sha, r"^[0-9a-f]{40}$")
            self.assertTrue(findings, sha)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-NEWC07")
    def test_detects_a_broken_trailer(self) -> None:
        author = "Claude <noreply@anthropic.com>"
        session = "https://claude.ai/code/session_example"
        joined = (
            "refactor: keep the statements wholeCo-Authored-By:Claude<noreply@anthropic.com>"
            f"Claude-Session:{session}\n"
        )
        self.assertEqual(
            {("broken commit trailer", "Co-Authored-By:"), ("broken commit trailer", "Claude-Session:")},
            {(f.category, f.token) for f in commit_hygiene.check_message(joined)},
        )
        for broken in (
            f"fix: a thing\n\nThe reason. Co-Authored-By: {author}\n",
            f"fix: a thing\n\nCo-Authored-By:{author}\n",
            f"fix: a thing\n\nCo-Authored-By: {author}Claude-Session: {session}\n",
        ):
            self.assertTrue(commit_hygiene.check_message(broken), broken)
        for whole in (
            "fix: a thing",
            "fix: a thing\n\nA body that names the Co-Authored-By: trailer.\n",
            f"fix: a thing\n\nCo-Authored-By: {author}\nClaude-Session: {session}\n",
        ):
            self.assertEqual([], commit_hygiene.check_message(whole), whole)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8186")
    def test_strip_commit_comments_and_scissors(self) -> None:
        raw = (
            "fix(ui): show inactive display label\n"
            "# PG_LEDGER_MCP-I-0151\n"
            "# ------------------------ >8 ------------------------\n"
            "Diff line mentioning I-0151 below scissors\n"
        )
        self.assertEqual([], commit_hygiene.check_message(raw, strip_comments=True))
        self.assertTrue(commit_hygiene.check_message(raw, strip_comments=False))

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8187")
    def test_message_file_cli_and_missing_file(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            good = root / "good.txt"
            good.write_text("fix(cli): validate option values\n# I-0146\n", encoding="utf-8")
            bad = root / "bad.txt"
            bad.write_text("fix(cli): solve PG_LEDGER_MCP-I-0146\n", encoding="utf-8")

            self.assertEqual(0, commit_hygiene.main(["--message-file", str(good)]))

            stderr = io.StringIO()
            with redirect_stderr(stderr):
                rc = commit_hygiene.main(["--message-file", str(bad)])
            self.assertEqual(1, rc)
            self.assertIn("PG_LEDGER_MCP-I-0146", stderr.getvalue())

            stderr = io.StringIO()
            with redirect_stderr(stderr):
                rc_missing = commit_hygiene.main(["--message-file", str(root / "missing.txt")])
            self.assertEqual(1, rc_missing)
            self.assertIn("not found", stderr.getvalue())

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8188")
    def test_branch_name_cli(self) -> None:
        for name in ("release/v18.1.0", "feature/completion-policy", "develop", "fix/utf-8_names", "fix/abc-0001x"):
            self.assertEqual(0, commit_hygiene.main(["--branch", name]), name)

        for name, token in (
            ("fix/i-0149-wildcard-policy", "i-0149"),
            ("fix_I-1046", "I-1046"),
            ("fix/I-1046_hotfix", "I-1046"),
            ("fix_ADR-0059", "ADR-0059"),
            ("fix_TC-UNIT-0467_again", "TC-UNIT-0467"),
            ("fix/C-0001", "C-0001"),
            ("docs_ver-0223", "ver-0223"),
            ("fix_SEC-012_login", "SEC-012"),
            ("fix_INS-054_again", "INS-054"),
            ("fix_W7-ADM-01_again", "W7-ADM-01"),
        ):
            stderr = io.StringIO()
            with self.subTest(name), redirect_stderr(stderr):
                self.assertEqual(1, commit_hygiene.main(["--branch", name]))
                self.assertIn("] " + token + "\n", stderr.getvalue())

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8189")
    def test_git_range_and_exclude_ancestors(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)
            env = {
                **os.environ,
                "GIT_AUTHOR_NAME": "Test Author",
                "GIT_AUTHOR_EMAIL": "test@example.com",
                "GIT_COMMITTER_NAME": "Test Author",
                "GIT_COMMITTER_EMAIL": "test@example.com",
            }
            subprocess.run(["git", "init"], cwd=repo, env=env, check=True, capture_output=True)
            (repo / "a.txt").write_text("1\n", encoding="utf-8")
            subprocess.run(["git", "add", "a.txt"], cwd=repo, env=env, check=True, capture_output=True)
            subprocess.run(
                ["git", "commit", "-m", "chore: historical PG_LEDGER_MCP-I-0148 baseline"],
                cwd=repo,
                env=env,
                check=True,
                capture_output=True,
            )
            baseline = subprocess.run(
                ["git", "rev-parse", "HEAD"],
                cwd=repo,
                env=env,
                check=True,
                capture_output=True,
                text=True,
            ).stdout.strip()

            (repo / "a.txt").write_text("2\n", encoding="utf-8")
            subprocess.run(["git", "add", "a.txt"], cwd=repo, env=env, check=True, capture_output=True)
            subprocess.run(
                ["git", "commit", "-m", "fix(deploy): harden script invocation"],
                cwd=repo,
                env=env,
                check=True,
                capture_output=True,
            )

            self.assertEqual([], commit_hygiene.check_git_range(f"{baseline}..HEAD", exclude_ancestors=baseline, cwd=repo))
            # Even if range starts earlier, exclude_ancestors suppresses historical baseline commits.
            self.assertEqual([], commit_hygiene.check_git_range("HEAD", exclude_ancestors=baseline, cwd=repo))

            (repo / "a.txt").write_text("3\n", encoding="utf-8")
            subprocess.run(["git", "add", "a.txt"], cwd=repo, env=env, check=True, capture_output=True)
            subprocess.run(
                ["git", "commit", "-m", "fix(ui): address T-0065 feedback"],
                cwd=repo,
                env=env,
                check=True,
                capture_output=True,
            )
            violations = commit_hygiene.check_git_range("HEAD", exclude_ancestors=baseline, cwd=repo)
            self.assertEqual(1, len(violations))
            self.assertEqual("T-0065", violations[0][1][0].token)

            # a published commit keeps the findings it was accepted with; nothing else of it or of another commit is accepted
            messages = [
                "fix(deploy): pin schtasks to Join-Path \\C:\\WINDOWS 'System32' and cache /root/.m2",
                "fix(deploy): repeat Join-Path \\C:\\WINDOWS 'System32'",
            ]
            published: list[str] = []
            for number, message in enumerate(messages, start=4):
                (repo / "a.txt").write_text(f"{number}\n", encoding="utf-8")
                subprocess.run(["git", "add", "a.txt"], cwd=repo, env=env, check=True, capture_output=True)
                subprocess.run(["git", "commit", "-m", message], cwd=repo, env=env, check=True, capture_output=True)
                published.append(
                    subprocess.run(
                        ["git", "rev-parse", "HEAD"], cwd=repo, env=env, check=True, capture_output=True, text=True
                    ).stdout.strip()
                )
            accepted: dict[str, frozenset[tuple[str, str]]] = {
                published[0]: frozenset({("expanded host path", "\\C:\\WINDOWS")})
            }
            violations = commit_hygiene.check_git_range(
                "HEAD", exclude_ancestors=baseline, cwd=repo, published_exceptions=accepted
            )
            self.assertEqual(
                [
                    (published[1], ["\\C:\\WINDOWS"]),
                    (published[0], ["/root/"]),
                    (violations[2][0], ["T-0065"]),
                ],
                [(sha, [f.token for f in findings]) for sha, findings in violations],
            )
            self.assertEqual(
                3, len(commit_hygiene.check_git_range("HEAD", exclude_ancestors=baseline, cwd=repo, published_exceptions={}))
            )

            old_cwd = Path.cwd()
            try:
                os.chdir(repo)
                stderr = io.StringIO()
                with redirect_stderr(stderr):
                    self.assertEqual(1, commit_hygiene.main(["--range", f"{baseline}..HEAD"]))
                self.assertIn("T-0065", stderr.getvalue())
                self.assertEqual(0, commit_hygiene.main(["--range", f"{baseline}..{baseline}~0"]))

                stderr = io.StringIO()
                with redirect_stderr(stderr):
                    self.assertEqual(1, commit_hygiene.main(["--range", "nonexistent-ref..HEAD"]))
                self.assertIn("git failed", stderr.getvalue())
            finally:
                os.chdir(old_cwd)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8190")
    def test_git_range_uses_single_batch_git_log_for_multiline_and_empty_ranges(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)
            env = {
                **os.environ,
                "GIT_AUTHOR_NAME": "Test Author",
                "GIT_AUTHOR_EMAIL": "test@example.com",
                "GIT_COMMITTER_NAME": "Test Author",
                "GIT_COMMITTER_EMAIL": "test@example.com",
            }
            subprocess.run(["git", "init"], cwd=repo, env=env, check=True, capture_output=True)
            commit_messages = [
                "chore: initial clean commit\n\nParagraph one.\n\nParagraph two.",
                "fix(cli): clean multiline change\n\n- Keep exit codes stable\n- Preserve cause chain",
                "fix(cli): body leak\n\nDetails mentioning I-0499 in a later paragraph.\n\nFooter line.",
                "docs: clean docs update",
                "refactor(arch): subject leak SEC-42\n\nExtra line mentioning D:\\work\\scratch.",
            ]
            revisions: list[str] = []
            for idx, message in enumerate(commit_messages, start=1):
                (repo / "f.txt").write_text(f"{idx}\n", encoding="utf-8")
                subprocess.run(["git", "add", "f.txt"], cwd=repo, env=env, check=True, capture_output=True)
                subprocess.run(["git", "commit", "-m", message], cwd=repo, env=env, check=True, capture_output=True)
                revisions.append(
                    subprocess.run(
                        ["git", "rev-parse", "HEAD"], cwd=repo, env=env, check=True, capture_output=True, text=True
                    ).stdout.strip()
                )

            with mock.patch.object(commit_hygiene, "_git_output", wraps=commit_hygiene._git_output) as spy:
                violations = commit_hygiene.check_git_range("HEAD", cwd=repo, published_exceptions={})
                self.assertEqual(1, spy.call_count)

            self.assertEqual(
                [
                    (revisions[4], ["SEC-42", "D:\\work"]),
                    (revisions[2], ["I-0499"]),
                ],
                [(sha, [f.token for f in findings]) for sha, findings in violations],
            )

            with mock.patch.object(commit_hygiene, "_git_output", wraps=commit_hygiene._git_output) as spy:
                empty = commit_hygiene.check_git_range(f"{revisions[-1]}..{revisions[-1]}", cwd=repo, published_exceptions={})
                self.assertEqual([], empty)
                self.assertEqual(1, spy.call_count)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8191")
    def test_git_range_nul_delimiter_ignores_gs_and_rs_control_chars_in_commit_body(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)
            env = {
                **os.environ,
                "GIT_AUTHOR_NAME": "Test Author",
                "GIT_AUTHOR_EMAIL": "test@example.com",
                "GIT_COMMITTER_NAME": "Test Author",
                "GIT_COMMITTER_EMAIL": "test@example.com",
            }
            subprocess.run(["git", "init"], cwd=repo, env=env, check=True, capture_output=True)
            (repo / "f.txt").write_text("1\n", encoding="utf-8")
            subprocess.run(["git", "add", "f.txt"], cwd=repo, env=env, check=True, capture_output=True)
            msg_file = repo / "msg.txt"
            msg_file.write_text(
                "fix(cli): test separator resilience\n\nPrefix \x1d middle \x1e leak I-0499 after separators.\n",
                encoding="utf-8",
            )
            subprocess.run(["git", "commit", "-F", str(msg_file)], cwd=repo, env=env, check=True, capture_output=True)
            sha = subprocess.run(
                ["git", "rev-parse", "HEAD"], cwd=repo, env=env, check=True, capture_output=True, text=True
            ).stdout.strip()

            violations = commit_hygiene.check_git_range("HEAD", cwd=repo, published_exceptions={})
            self.assertEqual([(sha, ["I-0499"])], [(s, [f.token for f in fs]) for s, fs in violations])


if __name__ == "__main__":
    unittest.main()
