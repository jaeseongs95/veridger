# SPDX-License-Identifier: AGPL-3.0-or-later

import base64
import contextlib
import http.client
import inspect
import io
import json
import os
import runpy
import sys
import tempfile
import unittest
import urllib.error
import urllib.parse
import urllib.request
from email.message import Message
from pathlib import Path
from unittest.mock import Mock, patch

import sonar_badges as badges
from ledger_cases import veridger_case, veridger_kind


VALUES = ("passed", "A", "B", "C", "91.3%", "0%", "38k")
MEASURES = ("OK", "1.0", "2.0", "3.0", "91.3", "0.0", "38945")
SHA = "a" * 40
BASE = "c" * 40
PROJECT = "veridger-release"


def svg(name, anchor=None):
    index = list(badges.BADGES).index(name)
    label = badges.BADGES[name][1]
    text = f'<text text-anchor="{anchor}">' if anchor else "<text>"
    return f'<svg xmlns="http://www.w3.org/2000/svg">{text}{label}</text>{text}{VALUES[index]}</text></svg>'.encode()


@veridger_kind("UNIT")
class PublicationTest(unittest.TestCase):
    def setUp(self):
        temporary = self.enterContext(tempfile.TemporaryDirectory())
        self.checkout = Path(temporary) / "badges"
        self.checkout.mkdir()
        self.staging = Path(temporary)
        self.enterContext(patch.object(badges, "BADGE_DIR", self.checkout))
        self.enterContext(patch.object(badges, "readme_additions", return_value=[]))
        self.github = Mock()
        self.github.head.return_value = BASE
        self.github.publish.return_value = True
        self.sonar = badges.Sonar(
            urllib.parse.urlsplit("https://sonar.example.invalid"), "analysis-token", "read-token", PROJECT,
        )
        self.request = self.enterContext(patch.object(badges, "request", side_effect=self.response))
        self.latest = [{"key": "analysis", "revision": SHA}]
        self.gate = "OK"
        self.task_changes: dict[str, object] = {}
        self.failure_metric = None
        self.anchor = None
        self.queue = []
        self.current = {"id": "task", "analysisId": "analysis", "status": "SUCCESS"}
        self.measures = [
            {"metric": metric[0], "value": value}
            for metric, value in zip(badges.BADGES.values(), MEASURES, strict=True)
        ]

    def task(self) -> dict[str, object]:
        """The analysis task that api/ce/task returns, with the fields a test changes."""
        return {
            "id": "task", "type": "REPORT", "analysisId": "analysis", "status": "SUCCESS", "componentKey": PROJECT,
            **self.task_changes,
        }

    def response(self, base, path, token, *, params, accept="application/json"):
        self.assertEqual(self.sonar.base, base)
        match path:
            case "api/ce/task":
                self.assertEqual(token, "analysis-token")
                self.assertEqual(params, {"id": "task"})
                return {"task": self.task()}
            case "api/qualitygates/project_status":
                self.assertEqual(params, {"analysisId": "analysis"})
                return {"projectStatus": {"status": self.gate}}
            case "api/project_analyses/search":
                self.assertEqual(token, "read-token")
                return {"analyses": self.latest}
            case "api/ce/component":
                self.assertEqual(token, "read-token")
                self.assertEqual(params, {"component": PROJECT})
                return {"queue": self.queue, "current": self.current}
            case "api/measures/component":
                self.assertEqual(token, "read-token")
                self.assertEqual(params["component"], PROJECT)
                self.assertEqual(params["metricKeys"].split(","), [item[0] for item in badges.BADGES.values()])
                return {"component": {"key": PROJECT, "measures": self.measures}}
            case "api/project_badges/token":
                self.assertEqual(token, "read-token")
                return {"token": "badge-token"}
            case "api/project_badges/measure":
                self.assertEqual(accept, "image/svg+xml")
                self.assertEqual(params["token"], "badge-token")
                name = next(name for name, metric in badges.BADGES.items() if metric[0] == params["metric"])
                if name == self.failure_metric:
                    raise badges.BadgeError("Download failed.")
                return svg(name, self.anchor)
            case _:
                raise self.failureException("Unexpected endpoint")

    def refresh(self):
        badges.refresh(self.sonar, self.github, "task", SHA, BASE, self.staging)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8222")
    def test_all_seven_badges_in_one_commit(self):
        self.refresh()
        self.github.publish.assert_called_once()
        parent, additions = self.github.publish.call_args.args
        self.assertEqual(parent, BASE, "the commit goes on the develop commit that was compared, not on the analyzed one")
        self.assertEqual(len(additions), 7)
        for name, addition in zip(badges.BADGES, additions, strict=True):
            self.assertEqual(Path(addition["path"]).name, f"{name}.svg")
            self.assertEqual(base64.b64decode(addition["contents"]), svg(name))
        self.assertEqual(list(self.checkout.iterdir()), [])

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8223")
    def test_text_anchor_left_is_stored_as_start(self):
        self.anchor = "left"
        self.refresh()
        _, additions = self.github.publish.call_args.args
        self.assertEqual(len(additions), 7)
        for addition in additions:
            stored = base64.b64decode(addition["contents"])
            self.assertIn(b'text-anchor="start"', stored)
            self.assertNotIn(b"left", stored)
        for name in badges.BADGES:
            (self.checkout / f"{name}.svg").write_bytes(svg(name, "start"))
        self.github.publish.reset_mock()
        self.refresh()
        self.github.publish.assert_not_called()

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8224")
    def test_only_changed_badge_is_published(self):
        for name in badges.BADGES:
            (self.checkout / f"{name}.svg").write_bytes(svg(name))
        (self.checkout / "coverage.svg").write_bytes(b"old")
        self.refresh()
        _, additions = self.github.publish.call_args.args
        self.assertEqual([Path(a["path"]).name for a in additions], ["coverage.svg"])

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8225")
    def test_no_change_makes_no_commit(self):
        for name in badges.BADGES:
            (self.checkout / f"{name}.svg").write_bytes(svg(name))
        self.refresh()
        self.github.publish.assert_not_called()

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8226")
    def test_gate_failure_preserves_badges(self):
        path = self.checkout / "coverage.svg"
        path.write_bytes(b"old")
        self.gate = "ERROR"
        with self.assertRaisesRegex(badges.BadgeError, "Quality Gate"):
            self.refresh()
        self.github.publish.assert_not_called()
        self.assertEqual(path.read_bytes(), b"old")
        self.assertEqual(self.request.call_count, 2)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8227")
    def test_analysis_of_another_project_is_rejected(self):
        self.request.side_effect = None
        self.request.return_value = {"task": {"status": "SUCCESS", "componentKey": "different-project"}}
        with self.assertRaisesRegex(badges.BadgeError, "this project"):
            self.refresh()
        self.github.publish.assert_not_called()

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8228")
    def test_stale_sonar_snapshot_skips_badge_download(self):
        self.latest = []
        self.refresh()
        self.github.publish.assert_not_called()
        self.assertEqual(self.request.call_count, 3)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8229")
    def test_missing_or_incomplete_analysis_preserves_badges(self):
        path = self.checkout / "coverage.svg"
        path.write_bytes(b"old")
        for changes in ({"analysisId": ""}, {"status": "IN_PROGRESS"}, {"id": "another-task"}, {"type": "OTHER"}):
            with self.subTest(changes=changes):
                self.request.reset_mock()
                self.request.side_effect = None
                self.request.return_value = {"task": {**self.task(), **changes}}
                with self.assertRaises(badges.BadgeError):
                    self.refresh()
                self.request.assert_called_once()
                self.github.publish.assert_not_called()
                self.assertEqual(path.read_bytes(), b"old")

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8230")
    def test_same_commit_with_different_analysis_and_same_analysis_with_wrong_commit_are_rejected(self):
        for latest in ({"key": "another-analysis", "revision": SHA}, {"key": "analysis", "revision": "b" * 40}):
            with self.subTest(latest=latest):
                self.request.reset_mock()
                self.latest = [latest]
                self.refresh()
                self.github.publish.assert_not_called()
                self.assertEqual(self.request.call_count, 3)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8231")
    def test_missing_or_mismatched_measures_preserve_badges(self):
        path = self.checkout / "coverage.svg"
        path.write_bytes(b"old")
        for value in (None, "87.5"):
            with self.subTest(value=value):
                coverage = {"metric": "coverage"}
                if value is not None:
                    coverage["value"] = value
                self.measures[4] = coverage
                with self.assertRaisesRegex(badges.BadgeError, "analysis measures"):
                    self.refresh()
                self.github.publish.assert_not_called()
                self.assertEqual(path.read_bytes(), b"old")

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8232")
    def test_empty_badge_token_fails_before_download(self):
        def response(*args, **kwargs):
            if args[1] == "api/project_badges/token":
                return {"token": ""}
            return self.response(*args, **kwargs)

        self.request.side_effect = response
        with self.assertRaisesRegex(badges.BadgeError, "did not return a project badge token"):
            self.refresh()
        self.github.publish.assert_not_called()

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8233")
    def test_download_failure_preserves_existing_badges(self):
        path = self.checkout / "coverage.svg"
        path.write_bytes(b"old")
        self.failure_metric = "lines-of-code"
        with self.assertRaisesRegex(badges.BadgeError, "Download failed"):
            self.refresh()
        self.github.publish.assert_not_called()
        self.assertEqual(path.read_bytes(), b"old")
        self.assertEqual(list(self.staging.iterdir()), [self.checkout])

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8234")
    def test_missing_browse_token_preserves_badges(self):
        self.sonar.read_token = ""
        with self.assertRaisesRegex(badges.BadgeError, "badge read credential"):
            self.refresh()
        self.github.publish.assert_not_called()

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8235")
    def test_stale_branch_skips_download(self):
        self.github.head.return_value = "b" * 40
        self.refresh()
        self.request.assert_not_called()
        self.github.publish.assert_not_called()

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8236")
    def test_branch_advance_during_publication_preserves_existing_badges(self):
        self.github.publish.return_value = False
        with contextlib.redirect_stdout(io.StringIO()) as output:
            self.refresh()
        self.assertIn("Existing badges preserved", output.getvalue())
        self.assertEqual(list(self.checkout.iterdir()), [])

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8237")
    def test_analysis_changed_during_download(self):
        def response(*args, **kwargs):
            value = self.response(*args, **kwargs)
            if args[1] == "api/project_badges/measure" and kwargs["params"]["metric"] == "ncloc":
                self.latest = [{"key": "newer", "revision": SHA}]
            return value

        self.request.side_effect = response
        self.refresh()
        self.github.publish.assert_not_called()

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8238")
    def test_active_analysis_preserves_badges_even_when_latest_id_has_not_changed(self):
        def response(*args, **kwargs):
            value = self.response(*args, **kwargs)
            if args[1] == "api/project_badges/measure" and kwargs["params"]["metric"] == "ncloc":
                self.queue = [{"id": "next-task", "status": "IN_PROGRESS"}]
            return value

        self.request.side_effect = response
        self.refresh()
        self.github.publish.assert_not_called()

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8239")
    def test_another_task_completed_even_when_latest_id_has_not_changed(self):
        self.current = {"analysisId": "different-analysis", "status": "SUCCESS"}
        self.refresh()
        self.github.publish.assert_not_called()

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8240")
    def test_current_task_is_the_idle_successful_analysis_of_the_merged_commit(self):
        self.assertEqual(self.sonar.current_task(SHA), "task")

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8241")
    def test_current_task_of_a_branch_analysis_checks_the_latest_analysis_of_that_branch(self):
        def response(*args, **kwargs):
            if args[1] == "api/project_analyses/search":
                self.assertEqual(kwargs["params"]["branch"], "retained")
            return self.response(*args, **kwargs)

        self.task_changes = {"branch": "retained"}
        self.request.side_effect = response
        self.assertEqual(self.sonar.current_task(SHA), "task")
        searched = [call for call in self.request.call_args_list if call.args[1] == "api/project_analyses/search"]
        self.assertEqual(len(searched), 1)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8242")
    def test_current_task_is_none_unless_sonarqube_confirms_the_merged_commit(self):
        cases = (
            ("another commit", {}, [{"key": "analysis", "revision": "b" * 40}], []),
            ("a queued task", {}, None, [{"id": "next-task", "status": "PENDING"}]),
            ("a failed task", {"status": "FAILED"}, None, []),
            ("no task id", {"id": None}, None, []),
            ("an invalid task id", {"id": "task/../x"}, None, []),
        )
        for name, current, latest, queue in cases:
            with self.subTest(case=name):
                self.request.reset_mock()
                self.current = {"id": "task", "analysisId": "analysis", "status": "SUCCESS", **current}
                self.latest = latest if latest is not None else [{"key": "analysis", "revision": SHA}]
                self.queue = queue
                self.assertIsNone(self.sonar.current_task(SHA))
        self.current = {}
        self.assertIsNone(self.sonar.current_task(SHA))

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8243")
    def test_branch_and_analysis_id_are_both_checked(self):
        def response(*args, **kwargs):
            if args[1] in ("api/project_analyses/search", "api/project_badges/measure", "api/measures/component"):
                self.assertEqual(kwargs["params"]["branch"], "retained")
            return self.response(*args, **kwargs)

        self.task_changes = {"branch": "retained"}
        self.request.side_effect = response
        self.refresh()
        self.github.publish.assert_called_once()


@veridger_kind("UNIT")
class ValidationTest(unittest.TestCase):
    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8244")
    def test_badge_error_active_content_and_credentials(self):
        good = svg("coverage")
        corruptions = [
            b'<svg xmlns="http://www.w3.org/2000/svg"><!-- ERROR --><text>Project not found</text></svg>',
            good.replace(b"<text>", b'<a href="https://outside.invalid"/><text>', 1),
            good.replace(b"<text>", b'<script/><text>', 1),
            good.replace(b"<text>", b'<text data-url="sonar.example.invalid">', 1),
            good.replace(b"<text>", b'<text id="sonar&#46;example&#46;invalid">', 1),
            good.replace(b"<text>", b'<text id="badge-token">', 1),
            good.replace(b"<svg ", b'<html ').replace(b"</svg>", b"</html>"),
            good.replace(b"<text>", b'<text fill="url(https://outside.invalid)">', 1),
            good.replace(b"</text>", b"</text>unexpected", 1),
            good.replace(b"91.3%", b"not a percentage"),
            b'<!DOCTYPE svg [<!ENTITY value "91.3%">]>' + good,
        ]
        for invalid in corruptions:
            with self.subTest(case=invalid), self.assertRaises(badges.BadgeError):
                badges.validate_svg("coverage", invalid, ("sonar.example.invalid", "badge-token"))

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8245")
    def test_github_race_and_rejection(self):
        github = badges.GitHub("owner/repo", "release/v1.2.3", "actions-token")
        with patch.object(badges, "request", return_value={"errors": [{"message": "sensitive details"}]}) as request:
            with patch.object(github, "head", return_value="b" * 40):
                self.assertFalse(github.publish(SHA, []))
            self.assertEqual(request.call_args.kwargs["payload"]["variables"]["input"]["expectedHeadOid"], SHA)
            with patch.object(github, "head", return_value=SHA):
                with self.assertRaisesRegex(badges.BadgeError, "GitHub rejected the signed badge commit"):
                    github.publish(SHA, [])

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8246")
    def test_github_ref_and_successful_update(self):
        github = badges.GitHub("owner/repo", "release/v1.2.3", "actions-token")
        with patch.object(badges, "request") as request:
            request.return_value = {"object": {"sha": SHA}}
            self.assertEqual(github.head(), SHA)
            request.assert_called_once_with(
                "https://api.github.com", "repos/owner/repo/git/ref/heads/release/v1.2.3", "actions-token",
            )
            request.return_value = {"data": {"createCommitOnBranch": {"commit": {"oid": "b" * 40}}}}
            self.assertTrue(github.publish(SHA, [{"path": "docs/badges/coverage.svg", "contents": "c3Zn"}]))

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8247")
    def test_first_publication_adds_both_readmes_and_later_runs_preserve_them(self):
        directory = self.enterContext(tempfile.TemporaryDirectory())
        path = Path(directory) / "README.md"
        path.write_text("# Veridger\n\nBody\n", encoding="utf-8")
        labels = badges.README_LABELS["README.md"]
        with patch.object(badges, "README_LABELS", {str(path): labels}):
            additions = badges.readme_additions()
            self.assertEqual(len(additions), 1)
            content = base64.b64decode(additions[0]["contents"]).decode()
            self.assertTrue(content.startswith("# Veridger\n\n![Quality Gate](docs/badges/quality-gate.svg)\n"))
            self.assertEqual(content.count("](docs/badges/"), 7)
            self.assertTrue(content.endswith("\n\nBody\n"))
            path.write_text(content, encoding="utf-8")
            self.assertEqual(badges.readme_additions(), [])
            path.write_text("# Unexpected heading\n\nBody\n", encoding="utf-8")
            with self.assertRaisesRegex(badges.BadgeError, "beneath the README title"):
                badges.readme_additions()


class FakeResponse(io.BytesIO):
    """The part of an HTTP response that ``request`` reads: a status, headers and a body."""

    def __init__(self, content_type: str, content: bytes):
        super().__init__(content)
        self.status = 200
        self.headers = Message()
        self.headers["Content-Type"] = content_type


@veridger_kind("UNIT")
class HttpRequestTest(unittest.TestCase):
    BASE = "https://sonar.example.invalid"

    @staticmethod
    def response(content_type: str, content: bytes) -> FakeResponse:
        return FakeResponse(content_type, content)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8248")
    def test_json_post_encodes_payload_and_sends_authorization_header(self):
        response = self.response("application/json; charset=utf-8", b'{"ok":true}')
        with patch.object(badges.HTTP, "open", return_value=response) as open_request:
            self.assertEqual(
                badges.request(self.BASE, "api/task", "test-token", params={"id": "a/b"}, payload={"x": 1}),
                {"ok": True},
            )
        request = open_request.call_args.args[0]
        self.assertEqual(request.full_url, f"{self.BASE}/api/task?id=a%2Fb")
        self.assertEqual(request.get_header("Authorization"), "Bearer test-token")
        self.assertEqual(json.loads(request.data), {"x": 1})

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8249")
    def test_svg_download_is_bounded(self):
        with patch.object(badges.HTTP, "open", return_value=self.response("image/svg+xml", b"<svg/>")):
            self.assertEqual(badges.request(self.BASE, "api/badge", None, accept="image/svg+xml"), b"<svg/>")
        response = self.response("image/svg+xml", b"x" * (badges.MAX_SVG_BYTES + 1))
        with patch.object(badges.HTTP, "open", return_value=response):
            with self.assertRaisesRegex(badges.BadgeError, "size limit"):
                badges.request(self.BASE, "api/badge", None, accept="image/svg+xml")

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8250")
    def test_invalid_response_and_connection_errors_have_no_sensitive_details(self):
        with patch.object(badges.HTTP, "open", return_value=self.response("text/html", b"private body")):
            with self.assertRaisesRegex(badges.BadgeError, r"^api returned an unexpected response\.$"):
                badges.request(self.BASE, "api/task", "test-token")
        for failure, message in (
            (urllib.error.HTTPError(self.BASE, 403, "sensitive response", Message(), None), "api request failed (HTTP 403)."),
            (urllib.error.URLError("sensitive URL"), "api request could not be completed."),
            (http.client.IncompleteRead(b"private body"), "api request could not be completed."),
        ):
            with self.subTest(failure=type(failure)), patch.object(badges.HTTP, "open", side_effect=failure):
                with self.assertRaises(badges.BadgeError) as error:
                    badges.request(self.BASE, "api/task", "test-token")
                self.assertEqual(str(error.exception), message)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8251")
    def test_redirects_are_not_followed(self):
        request = urllib.request.Request(f"{self.BASE}/api/task")
        headers = http.client.HTTPMessage()
        headers["Location"] = "https://other.invalid"
        for status in (301, 302, 303, 307, 308):
            with self.subTest(status=status), self.assertRaises(urllib.error.HTTPError) as refused:
                badges.HTTP.error("https", request, io.BytesIO(), status, "Found", headers)
            self.assertEqual(refused.exception.code, status)
            refused.exception.close()


@veridger_kind("UNIT")
class CliTest(unittest.TestCase):
    def setUp(self):
        self.env = {
            "SONAR_HOST_URL": "https://sonar.example.invalid:9443/base",
            "GITHUB_REF": "refs/heads/main",
            "SONAR_PROJECT_KEY": PROJECT,
            "SONAR_TOKEN": "test-token",
            "SONAR_BADGE_READ_TOKEN": "read-token",
            "GITHUB_REPOSITORY": "owner/repo",
            "GH_TOKEN": "gh-token",
            "SONAR_CE_TASK_ID": "ce-task",
            "GITHUB_SHA": "d" * 40,
            "RELEASE_SHA": SHA,
            "BADGE_BASE_SHA": BASE,
            "RUNNER_TEMP": "temporary",
        }

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8252")
    def test_masks_endpoint_and_hostname(self):
        with patch.dict(os.environ, self.env), patch.object(sys, "argv", ["script", "mask-host"]):
            with contextlib.redirect_stdout(io.StringIO()) as output:
                badges.main()
        self.assertCountEqual(output.getvalue().splitlines(), (
            "::add-mask::sonar.example.invalid",
            "::add-mask::sonar.example.invalid:9443",
        ))

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8253")
    def test_publish_runs_on_main_and_commits_the_merged_release_badges_to_develop(self):
        with patch.dict(os.environ, self.env), patch.object(sys, "argv", ["script", "publish"]):
            with patch.object(badges, "refresh") as refresh:
                badges.main()
        sonar, github, task, sha, base, staging = refresh.call_args.args
        self.assertEqual((task, sha, base, staging), ("ce-task", SHA, BASE, "temporary"))
        self.assertEqual(sonar.project, PROJECT)
        self.assertEqual(github.branch, "develop")
        self.assertNotEqual(github.branch, "main")

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8254")
    def test_release_task_writes_the_task_and_the_revision_of_the_merged_release(self):
        directory = self.enterContext(tempfile.TemporaryDirectory())
        output = Path(directory) / "output"
        output.write_text("earlier=1\n", encoding="utf-8")
        env = self.env | {"GITHUB_OUTPUT": str(output)}
        with patch.dict(os.environ, env), patch.object(sys, "argv", ["script", "release-task", SHA]):
            with patch.object(badges.Sonar, "current_task", return_value="ce-task") as current:
                badges.main()
        current.assert_called_once_with(SHA)
        self.assertEqual(output.read_text(encoding="utf-8"), f"earlier=1\ntask-id=ce-task\nrevision={SHA}\n")

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8255")
    def test_release_task_writes_nothing_without_a_confirmed_release_analysis(self):
        directory = self.enterContext(tempfile.TemporaryDirectory())
        output = Path(directory) / "output"
        env = self.env | {"GITHUB_OUTPUT": str(output)}
        for merged, task in (("", "ce-task"), ("not-a-sha", "ce-task"), (SHA, None)):
            with self.subTest(merged=merged, task=task), patch.dict(os.environ, env):
                with patch.object(sys, "argv", ["script", "release-task", merged]):
                    with patch.object(badges.Sonar, "current_task", return_value=task) as current:
                        with contextlib.redirect_stdout(io.StringIO()) as printed:
                            badges.main()
                self.assertFalse(output.exists())
                self.assertIn("Existing badges preserved", printed.getvalue())
                if merged != SHA:
                    current.assert_not_called()
        for ref in ("refs/heads/release/v1.2.3", "refs/heads/develop"):
            with self.subTest(ref=ref), patch.dict(os.environ, env | {"GITHUB_REF": ref}):
                with patch.object(sys, "argv", ["script", "release-task", SHA]):
                    with patch.object(badges.Sonar, "current_task") as current:
                        with self.assertRaisesRegex(badges.BadgeError, "only on main"):
                            badges.main()
                current.assert_not_called()
                self.assertFalse(output.exists())

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8256")
    def test_invalid_arguments_and_configuration_exit_safely(self):
        cases = [
            (self.env, "invalid", "Expected mask-host, release-task <commit> or publish."),
            (self.env | {"GITHUB_REF": "refs/heads/release/v1.2.3"}, "publish", "Badge publication runs only on main, after a release is merged."),
            (self.env | {"GITHUB_REF": "refs/heads/develop"}, "publish", "Badge publication runs only on main, after a release is merged."),
            (self.env, "release-task", "Expected mask-host, release-task <commit> or publish."),
            (self.env | {"RELEASE_SHA": "a" * 39}, "publish", "The merged release commit or the develop commit is invalid."),
            (self.env | {"BADGE_BASE_SHA": "A" * 40}, "publish", "The merged release commit or the develop commit is invalid."),
            (self.env | {"SONAR_HOST_URL": "http://private.invalid"}, "publish", "SonarQube requires a valid HTTPS endpoint."),
            ({}, "publish", "Badge publication stopped because required data was unavailable."),
        ]
        for env, action, message in cases:
            with self.subTest(message=message), patch.dict(os.environ, env, clear=True):
                with patch.object(sys, "argv", ["script", action]), self.assertRaises(SystemExit) as error:
                    runpy.run_path(inspect.getfile(badges), run_name="__main__")
                self.assertEqual(error.exception.code, message)
