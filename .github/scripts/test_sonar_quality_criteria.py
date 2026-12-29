# SPDX-License-Identifier: AGPL-3.0-or-later
"""Unit tests for ``sonar_quality_criteria.py``."""

import contextlib
import http.client
import io
import os
import tempfile
import unittest
import urllib.parse
from pathlib import Path
from unittest.mock import patch

import sonar_badges
import sonar_quality_criteria as criteria
from ledger_cases import veridger_case, veridger_kind


SHA = "a" * 40
PROJECT = "veridger-release"
PASSING = {
    "coverage": "95.0",
    "new_coverage": "99.6",
    "duplicated_lines_density": "0.9",
    "new_duplicated_lines_density": "0.0",
    "software_quality_security_issues": "0",
    "software_quality_reliability_issues": "0",
    "software_quality_maintainability_issues": "0",
    "new_software_quality_security_issues": "0",
    "new_software_quality_reliability_issues": "0",
    "new_software_quality_maintainability_issues": "0",
    "security_hotspots_to_review": "0",
    "analysis_warnings": "0",
    "issues_resolved_as_accepted_or_false_positive": "0",
    "security_hotspots_marked_reviewed": "0",
    "analysis_scope_and_issue_exclusion_settings": "0",
}


def setting(rest):
    """The name of a SonarQube setting, written in two parts as in the checked script."""
    return "sonar." + rest


MEASURES = {metric: value for metric, value in PASSING.items()
            if metric not in (criteria.HOTSPOTS, criteria.ANALYSIS_WARNINGS) + criteria.SUPPRESSIONS}


def failures(results):
    """The descriptions of the criteria that failed; a measure that is only shown (None) is not one of them."""
    return [description for passed, description in results if passed is False]


@veridger_kind("UNIT")
class JudgeTest(unittest.TestCase):
    @staticmethod
    def failed(**changes):
        return failures(criteria.judge({**PASSING, **changes}))

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8257")
    def test_every_criterion_at_its_passing_bound_passes(self):
        results = criteria.judge(PASSING)
        self.assertEqual(len(criteria.METRICS) + 2 + 3, len(results))
        self.assertEqual([], failures(results))
        self.assertEqual(len(results) - len(criteria.COVERAGE), sum(passed is True for passed, _ in results))

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8258")
    def test_coverage_is_shown_and_never_fails(self):
        for overall, new, shown in (("41.5", "0.0", ("41.5", "0.0")), ("", None, ("missing", "missing"))):
            with self.subTest(overall=overall, new=new):
                results = criteria.judge({**PASSING, "coverage": overall, "new_coverage": new})
                self.assertEqual([], failures(results))
                self.assertEqual([(None, f"coverage {shown[0]} (not judged)"), (None, f"new_coverage {shown[1]} (not judged)")],
                                 results[:2])

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8259")
    def test_duplication_of_1_fails_and_below_passes(self):
        self.assertEqual(["duplicated_lines_density 1.0 (below 1.0)"], self.failed(duplicated_lines_density="1.0"))
        self.assertEqual(["new_duplicated_lines_density 1 (below 1.0)"], self.failed(new_duplicated_lines_density="1"))
        self.assertEqual([], self.failed(duplicated_lines_density="0.9", new_duplicated_lines_density="0.99"))

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8260")
    def test_one_issue_of_any_quality_in_all_or_new_code_fails(self):
        for metric in criteria.ISSUES:
            with self.subTest(metric=metric):
                self.assertEqual([f"{metric} 1 (exactly 0)"], self.failed(**{metric: "1"}))
        self.assertEqual(6, len(criteria.ISSUES))
        self.assertEqual(
            {"security", "reliability", "maintainability"},
            {metric.split("_")[-2] for metric in criteria.ISSUES},
        )
        self.assertEqual(3, sum(metric.startswith("new_") for metric in criteria.ISSUES))

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8261")
    def test_one_security_hotspot_to_review_fails(self):
        self.assertEqual(["security_hotspots_to_review 1 (exactly 0)"], self.failed(security_hotspots_to_review="1"))

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8262")
    def test_analysis_warnings_fail_with_reasons(self):
        self.assertEqual(
            ["analysis_warnings 2: Missing JaCoCo report; Shallow clone detected (exactly 0)"],
            self.failed(analysis_warnings="2", analysis_warning_messages="Missing JaCoCo report; Shallow clone detected"),
        )
        self.assertEqual(["analysis_warnings 1 (exactly 0)"], self.failed(analysis_warnings="1"))
        self.assertEqual([], self.failed(analysis_warning_messages=""))

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8263")
    def test_anything_hidden_on_the_server_fails_and_is_named(self):
        for metric in criteria.SUPPRESSIONS:
            with self.subTest(metric=metric):
                self.assertEqual([f"{metric} 1 (exactly 0)"], self.failed(**{metric: "1"}))
        self.assertEqual(
            [f"analysis_scope_and_issue_exclusion_settings 2: {setting('coverage.exclusions')}, {setting('exclusions')} (exactly 0)"],
            self.failed(analysis_scope_and_issue_exclusion_settings="2",
                        analysis_scope_setting_names=f"{setting('coverage.exclusions')}, {setting('exclusions')}"),
        )
        self.assertEqual([], self.failed(analysis_scope_setting_names=""))

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8264")
    def test_a_missing_or_unreadable_measure_fails(self):
        judged = criteria.DUPLICATION + criteria.ISSUES + (criteria.HOTSPOTS, criteria.ANALYSIS_WARNINGS) + criteria.SUPPRESSIONS
        for metric in judged:
            with self.subTest(metric=metric):
                values = dict(PASSING)
                del values[metric]
                failed = failures(criteria.judge(values))
                self.assertEqual(1, len(failed))
                self.assertTrue(failed[0].startswith(f"{metric} missing ("), failed)
        for text in ("", "NaN", "Infinity", "n/a", None, 95):
            with self.subTest(text=text):
                self.assertEqual(["duplicated_lines_density missing (below 1.0)"], self.failed(duplicated_lines_density=text))

    @staticmethod
    def without(*metrics, **changes):
        values = {**PASSING, **changes}
        for metric in metrics:
            del values[metric]
        return criteria.judge(values)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8265")
    def test_new_code_without_lines_passes_new_duplication_as_not_applicable(self):
        results = self.without("new_duplicated_lines_density", new_lines="0")
        self.assertIn((True, "new_duplicated_lines_density not applicable (new_lines 0)"), results)
        self.assertEqual([], failures(results))
        # an explicit 0 also stands when SonarQube reports a duplication of the empty new code
        self.assertIn((True, "new_duplicated_lines_density not applicable (new_lines 0)"),
                      criteria.judge({**PASSING, "new_lines": "0", "new_duplicated_lines_density": "3.0"}))

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8266")
    def test_new_duplication_is_required_when_the_count_is_missing_unreadable_or_not_0(self):
        for changes in ({}, {"new_lines": ""}, {"new_lines": "3"}):
            with self.subTest(changes=changes):
                failed = failures(self.without("new_duplicated_lines_density", **changes))
                self.assertEqual(["new_duplicated_lines_density missing (below 1.0)"], failed)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8267")
    def test_no_count_exempts_the_overall_duplication(self):
        self.assertEqual(["duplicated_lines_density missing (below 1.0)"],
                         failures(self.without("duplicated_lines_density", new_lines="0")))


@veridger_kind("UNIT")
class CheckTest(unittest.TestCase):
    def setUp(self):
        self.sonar = sonar_badges.Sonar(
            urllib.parse.urlsplit("https://sonar.example.invalid"), "analysis-token", "read-token", PROJECT,
        )
        self.request = self.enterContext(patch.object(sonar_badges, "request", side_effect=self.response))
        self.task: dict[str, object] = {
            "id": "task", "type": "REPORT", "analysisId": "analysis", "status": "SUCCESS",
            "componentKey": PROJECT, "warningCount": 0, "warnings": [],
        }
        self.latest = [[{"key": "analysis", "revision": SHA}]]
        self.queue = []
        self.measures = [{"metric": metric, "value": value} for metric, value in MEASURES.items()]
        self.hotspots = {"paging": {"pageIndex": 1, "pageSize": 1, "total": 0}, "hotspots": []}
        self.reviewed = {"paging": {"pageIndex": 1, "pageSize": 1, "total": 0}, "hotspots": []}
        self.resolved = {"total": 0, "paging": {"pageIndex": 1, "pageSize": 1, "total": 0}, "issues": []}
        self.settings = {"settings": [], "setSecuredSettings": []}
        self.calls = []

    def response(self, base, path, token, *, params, accept="application/json"):
        self.assertEqual(("https://sonar.example.invalid", "application/json"), (base, accept))
        self.calls.append(path)
        match path:
            case "api/ce/task":
                self.assertEqual(("analysis-token", {"id": "task", "additionalFields": "warnings"}), (token, params))
                return {"task": self.task}
            case "api/project_analyses/search":
                self.assertEqual("read-token", token)
                self.assertEqual({"project": PROJECT, "ps": 1}, params)
                return {"analyses": self.latest[0] if len(self.latest) == 1 else self.latest.pop(0)}
            case "api/ce/component":
                self.assertEqual(("read-token", {"component": PROJECT}), (token, params))
                return {"queue": self.queue, "current": {"analysisId": "analysis", "status": "SUCCESS"}}
            case "api/measures/component":
                self.assertEqual("read-token", token)
                self.assertEqual(list(criteria.METRICS) + ["new_lines"],
                                 params["metricKeys"].split(","))
                return {"component": {"key": PROJECT, "measures": self.measures}}
            case "api/hotspots/search" if params.get("status") == "REVIEWED":
                self.assertEqual(("read-token", {"project": PROJECT, "status": "REVIEWED", "ps": 1}), (token, params))
                return self.reviewed
            case "api/hotspots/search":
                self.assertEqual(("read-token", {"project": PROJECT, "status": "TO_REVIEW", "ps": 1}), (token, params))
                return self.hotspots
            case "api/issues/search":
                self.assertEqual(
                    ("read-token", {"components": PROJECT, "issueStatuses": "ACCEPTED,FALSE_POSITIVE", "ps": 1}),
                    (token, params),
                )
                return self.resolved
            case "api/settings/values":
                self.assertEqual("read-token", token)
                self.assertEqual(PROJECT, params["component"])
                self.assertEqual(list(criteria.EXCLUSION_SETTINGS), params["keys"].split(","))
                return self.settings
            case _:
                raise self.failureException(f"Unexpected endpoint {path}")

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8268")
    def test_the_measures_of_the_current_analysis_are_judged_between_two_confirmations(self):
        results = criteria.check(self.sonar, "task", SHA)
        self.assertEqual([], failures(results))
        self.assertEqual(
            ["api/ce/task", "api/project_analyses/search", "api/ce/component", "api/measures/component",
             "api/hotspots/search", "api/issues/search", "api/hotspots/search", "api/settings/values",
             "api/project_analyses/search", "api/ce/component"],
            self.calls,
        )
        self.assertIn((True, "issues_resolved_as_accepted_or_false_positive 0 (exactly 0)"), results)
        self.assertIn((True, "analysis_warnings 0 (exactly 0)"), results)
        self.assertIn((True, "security_hotspots_marked_reviewed 0 (exactly 0)"), results)
        self.assertIn((True, "analysis_scope_and_issue_exclusion_settings 0 (exactly 0)"), results)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8269")
    def test_analysis_warnings_fail_and_redact_sensitive_urls(self):
        self.task["warnings"] = [
            "No coverage information will be saved\n  for JaCoCo.",
            "Could not reach https://sonar.example.invalid/internal with squ_secret123",
        ]
        self.task["warningCount"] = 2
        failed = self.failed_check()
        self.assertEqual(1, len(failed))
        self.assertIn("analysis_warnings 2:", failed[0])
        self.assertIn("No coverage information will be saved for JaCoCo.", failed[0])
        self.assertIn("[redacted]", failed[0])
        self.assertNotIn("https://sonar.example.invalid", failed[0])
        self.assertNotIn("squ_secret123", failed[0])

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8270")
    def test_nonzero_warning_count_with_empty_warning_list_fails(self):
        self.task["warnings"] = []
        self.task["warningCount"] = 1
        self.assertEqual(["analysis_warnings 1 (exactly 0)"], self.failed_check())

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8271")
    def test_missing_or_malformed_warnings_field_fails_as_missing(self):
        for changes in (
            {"warnings": None},
            {"warnings": "not-a-list"},
            {"warnings": [123]},
            {"warningCount": -1},
            {"warningCount": False},
            {"warningCount": "0"},
        ):
            with self.subTest(changes=changes):
                self.setUp()
                self.measures.append({"metric": criteria.ANALYSIS_WARNINGS, "value": "0"})
                self.task.update(changes)
                self.assertEqual(["analysis_warnings missing (exactly 0)"], self.failed_check())
        self.setUp()
        self.measures.append({"metric": criteria.ANALYSIS_WARNINGS, "value": "0"})
        del self.task["warnings"]
        self.assertEqual(["analysis_warnings missing (exactly 0)"], self.failed_check())

    def failed_check(self):
        return failures(criteria.check(self.sonar, "task", SHA))

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8272")
    def test_issues_resolved_by_hand_fail(self):
        self.resolved = {"total": 3, "paging": {"pageIndex": 1, "pageSize": 1, "total": 3}, "issues": [{"key": "i"}]}
        self.assertEqual(["issues_resolved_as_accepted_or_false_positive 3 (exactly 0)"], self.failed_check())

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8273")
    def test_hotspots_marked_reviewed_fail(self):
        self.reviewed = {"paging": {"pageIndex": 1, "pageSize": 1, "total": 1}, "hotspots": [{"key": "h"}]}
        self.assertEqual(["security_hotspots_marked_reviewed 1 (exactly 0)"], self.failed_check())

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8274")
    def test_every_stored_exclusion_setting_fails_by_name_and_without_its_value(self):
        # the settings that narrow the analysis or drop issues on the server, written out so that none can be dropped
        self.assertEqual(
            {setting("exclusions"), setting("inclusions"), setting("test.exclusions"), setting("test.inclusions"),
             setting("global.exclusions"), setting("global.test.exclusions"), setting("coverage.exclusions"), setting("cpd.exclusions"),
             setting("issue.ignore.multicriteria"), setting("issue.ignore.block"), setting("issue.ignore.allfile"),
             setting("issue.enforce.multicriteria")},
            set(criteria.EXCLUSION_SETTINGS),
        )
        for key in criteria.EXCLUSION_SETTINGS:
            for field, value in (("value", "secret/path/**"), ("values", ["secret/path/**"]),
                                 ("fieldValues", [{"ruleKey": "*", "resourceKey": "secret/path/**"}])):
                with self.subTest(key=key, field=field):
                    self.settings = {"settings": [{"key": key, field: value, "inherited": field == "values"}]}
                    failed = self.failed_check()
                    self.assertEqual([f"analysis_scope_and_issue_exclusion_settings 1: {key} (exactly 0)"], failed)
                    self.assertNotIn("secret", failed[0])
        self.settings = {"settings": [
            {"key": setting("exclusions"), "values": ["a/**"]}, {"key": setting("cpd.exclusions"), "value": "b/**"},
            {"key": setting("exclusions"), "values": ["c/**"]},
        ]}
        self.assertEqual(
            [f"analysis_scope_and_issue_exclusion_settings 2: {setting('cpd.exclusions')}, {setting('exclusions')} (exactly 0)"],
            self.failed_check(),
        )

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8275")
    def test_empty_or_unrequested_settings_pass(self):
        self.settings = {"settings": [
            {"key": setting("exclusions"), "value": ""}, {"key": setting("coverage.exclusions"), "values": []},
            {"key": setting("issue.ignore.multicriteria"), "fieldValues": []}, {"key": "sonar.links.homepage", "value": "x"},
        ]}
        self.assertEqual([], self.failed_check())

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8276")
    def test_an_unusable_answer_about_the_server_fails_as_missing(self):
        cases = {
            "settings": ({}, {"settings": None}, {"settings": {}}, {"settings": [setting("exclusions")]},
                         {"settings": [{"value": "x"}]}, {"settings": [{"key": 1, "value": "x"}]}, []),
            "resolved": ({}, {"paging": None}, {"paging": {"total": "0"}}, {"paging": {"total": False}},
                         {"paging": {"total": -1}}, {"total": 0}),
            "reviewed": ({}, {"paging": {}}, {"paging": {"total": 0.0}}),
        }
        names = {"settings": "analysis_scope_and_issue_exclusion_settings",
                 "resolved": "issues_resolved_as_accepted_or_false_positive",
                 "reviewed": "security_hotspots_marked_reviewed"}
        for attribute, answers in cases.items():
            for answer in answers:
                with self.subTest(attribute=attribute, answer=answer):
                    self.setUp()
                    setattr(self, attribute, answer)
                    self.assertEqual([f"{names[attribute]} missing (exactly 0)"], self.failed_check())

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8277")
    def test_a_refused_suppression_query_stops_the_check(self):
        def refused(base, path, token, *, params, accept="application/json"):
            if path == "api/settings/values":
                raise sonar_badges.BadgeError("api request could not be completed.")
            return self.response(base, path, token, params=params, accept=accept)

        self.request.side_effect = refused
        with self.assertRaisesRegex(sonar_badges.BadgeError, "could not be completed"):
            criteria.check(self.sonar, "task", SHA)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8278")
    def test_new_code_measures_are_read_from_their_period(self):
        self.measures = [
            {"metric": metric, "period": {"index": 1, "value": "1.5" if metric == "new_duplicated_lines_density" else value}}
            if metric.startswith("new_") else {"metric": metric, "value": value}
            for metric, value in MEASURES.items()
        ]
        self.measures.append({"metric": "new_lines", "periods": [{"index": 1, "value": "12"}]})
        self.measures.append({"metric": "ncloc"})
        results = criteria.check(self.sonar, "task", SHA)
        self.assertEqual(["new_duplicated_lines_density 1.5 (below 1.0)"], failures(results))
        self.assertIn((None, "new_coverage 99.6 (not judged)"), results)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8279")
    def test_empty_new_code_reported_by_period_passes_as_not_applicable(self):
        self.measures = [m for m in self.measures if m["metric"] != "new_duplicated_lines_density"]
        self.measures.append({"metric": "new_lines", "period": {"index": 1, "value": "0"}})
        results = criteria.check(self.sonar, "task", SHA)
        self.assertEqual([], failures(results))
        self.assertIn((True, "new_duplicated_lines_density not applicable (new_lines 0)"), results)

        self.measures[-1] = {"metric": "new_lines", "period": {"index": 1, "value": "1"}}
        self.assertEqual(["new_duplicated_lines_density missing (below 1.0)"],
                         failures(criteria.check(self.sonar, "task", SHA)))

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8280")
    def test_security_hotspots_to_review_are_counted_for_the_project(self):
        self.hotspots = {"paging": {"pageIndex": 1, "pageSize": 1, "total": 2}, "hotspots": [{"key": "h"}]}
        failed = failures(criteria.check(self.sonar, "task", SHA))
        self.assertEqual(["security_hotspots_to_review 2 (exactly 0)"], failed)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8281")
    def test_an_unreported_hotspot_count_fails_and_no_measure_stands_in_for_it(self):
        self.measures.append({"metric": criteria.HOTSPOTS, "value": "0"})
        for answer in ({}, {"paging": None}, {"paging": {}}, {"paging": {"total": "0"}}, {"paging": {"total": False}}):
            with self.subTest(answer=answer):
                self.hotspots = answer
                failed = failures(criteria.check(self.sonar, "task", SHA))
                self.assertEqual(["security_hotspots_to_review missing (exactly 0)"], failed)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8282")
    def test_a_task_of_another_project_or_without_an_analysis_fails(self):
        analysis = dict(self.task)
        for change in ({"componentKey": "veridger"}, {"status": "FAILED"}, {"analysisId": None}, {"type": "ISSUE_SYNC"}):
            with self.subTest(change=change):
                self.task = {**analysis, **change}
                self.calls.clear()
                with self.assertRaisesRegex(sonar_badges.BadgeError, "did not successfully analyze"):
                    criteria.check(self.sonar, "task", SHA)
                self.assertEqual(["api/ce/task"], self.calls)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8283")
    def test_another_latest_analysis_or_commit_fails_before_the_measures_are_read(self):
        for latest in ([{"key": "other-analysis", "revision": SHA}], [{"key": "analysis", "revision": "b" * 40}], []):
            with self.subTest(latest=latest):
                self.latest = [latest]
                self.calls.clear()
                with self.assertRaisesRegex(criteria.CriteriaError, "current and idle"):
                    criteria.check(self.sonar, "task", SHA)
                self.assertNotIn("api/measures/component", self.calls)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8284")
    def test_a_queued_task_fails(self):
        self.queue = [{"id": "next", "status": "PENDING"}]
        with self.assertRaisesRegex(criteria.CriteriaError, "current and idle"):
            criteria.check(self.sonar, "task", SHA)
        self.assertNotIn("api/measures/component", self.calls)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8285")
    def test_an_analysis_that_is_replaced_while_the_measures_are_read_fails(self):
        self.latest = [[{"key": "analysis", "revision": SHA}], [{"key": "later", "revision": SHA}]]
        with self.assertRaisesRegex(criteria.CriteriaError, "current and idle"):
            criteria.check(self.sonar, "task", SHA)
        self.assertIn("api/measures/component", self.calls)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8286")
    def test_the_branch_of_the_task_is_used(self):
        self.task = {**self.task, "branch": "release/v1.0.0"}
        seen = []

        def response(base, path, token, *, params, accept="application/json"):
            seen.append((path, params.get("branch")))
            return self.response(base, path, token, params={k: v for k, v in params.items() if k != "branch"},
                                 accept=accept)

        self.request.side_effect = response
        criteria.check(self.sonar, "task", SHA)
        self.assertEqual(
            {"release/v1.0.0"},
            {branch for path, branch in seen
             if path in ("api/project_analyses/search", "api/measures/component", "api/hotspots/search",
                         "api/issues/search")},
        )
        self.assertIn(("api/settings/values", None), seen)


@veridger_kind("UNIT")
class CommandTest(unittest.TestCase):
    def setUp(self):
        self.environment = self.enterContext(patch.dict(os.environ, {
            "SONAR_HOST_URL": "https://sonar.example.invalid",
            "SONAR_TOKEN": "analysis-token",
        }, clear=False))
        os.environ.pop("SONAR_READ_TOKEN", None)
        self.results = [(None, "coverage 41.5 (not judged)"), (True, "duplicated_lines_density 0.4 (below 1.0)")]
        self.check = self.enterContext(patch.object(criteria, "check", side_effect=lambda *args: self.results))

    @staticmethod
    def run_command(*argv):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            code = criteria.run(list(argv))
        return code, out.getvalue(), err.getvalue()

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8287")
    def test_passing_measures_exit_0_and_are_listed(self):
        code, out, err = self.run_command("--project", PROJECT, "--task-id", "task-1", "--revision", SHA)
        self.assertEqual((0, "INFO coverage 41.5 (not judged)\nPASS duplicated_lines_density 0.4 (below 1.0)\n", ""),
                         (code, out, err))
        sonar, task_id, sha = self.check.call_args.args
        self.assertEqual(("task-1", SHA, PROJECT), (task_id, sha, sonar.project))
        self.assertEqual(("analysis-token", "analysis-token"), (sonar.analysis_token, sonar.read_token))

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8288")
    def test_a_failing_criterion_exits_1_and_names_it(self):
        os.environ["SONAR_READ_TOKEN"] = "read-token"
        self.results = [(None, "coverage 41.5 (not judged)"), (False, "duplicated_lines_density 1.5 (below 1.0)")]
        code, out, err = self.run_command("--project", PROJECT, "--task-id", "task-1", "--revision", SHA)
        self.assertEqual(1, code)
        self.assertIn("FAIL duplicated_lines_density 1.5 (below 1.0)", out)
        self.assertIn("does not meet the quality criteria", err)
        self.assertEqual("read-token", self.check.call_args.args[0].read_token)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8289")
    def test_the_task_id_comes_from_the_scanner_metadata_of_the_project(self):
        with tempfile.TemporaryDirectory() as directory:
            report = Path(directory) / "report-task.txt"
            report.write_text(f"# written by the scanner\nprojectKey={PROJECT}\nserverUrl=https://sonar.example.invalid\nceTaskId=AZ-task_1\n",
                              encoding="utf-8")
            code, _, _ = self.run_command("--project", PROJECT, "--report-task", str(report), "--revision", SHA)
            self.assertEqual(0, code)
            self.assertEqual("AZ-task_1", self.check.call_args.args[1])

            report.write_text("projectKey=veridger\nceTaskId=AZ-task_1\n", encoding="utf-8")
            code, _, err = self.run_command("--project", PROJECT, "--report-task", str(report), "--revision", SHA)
            self.assertEqual((1, "The scanner metadata file does not belong to this project.\n"), (code, err))

            code, _, err = self.run_command("--project", PROJECT, "--report-task", str(Path(directory) / "missing.txt"),
                                            "--revision", SHA)
            self.assertEqual(1, code)
            self.assertIn("required data was unavailable or unexpected (FileNotFoundError)", err)

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8290")
    def test_an_invalid_task_id_or_revision_and_a_missing_credential_fail_before_any_request(self):
        for argv in (("--task-id", "task 1", "--revision", SHA), ("--task-id", "", "--revision", SHA),
                     ("--task-id", "task", "--revision", "HEAD"), ("--task-id", "task", "--revision", SHA.upper())):
            with self.subTest(argv=argv):
                code, _, err = self.run_command("--project", PROJECT, *argv)
                self.assertEqual((1, "The analysis task ID or the commit SHA is missing or invalid.\n"), (code, err))
        required = "A SonarQube token is required: set SONAR_TOKEN or pass --token-file <file>.\n"
        os.environ["SONAR_TOKEN"] = ""
        self.assertEqual((1, "", required), self.run_command("--project", PROJECT, "--task-id", "task", "--revision", SHA))
        del os.environ["SONAR_TOKEN"]
        self.assertEqual((1, "", required), self.run_command("--project", PROJECT, "--task-id", "task", "--revision", SHA))
        self.check.assert_not_called()

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8291")
    def test_the_token_can_come_from_a_file_that_is_never_printed(self):
        secret = "squ_file-token-1234"
        with tempfile.TemporaryDirectory() as directory:
            file = Path(directory) / "sonar.token"
            file.write_text(f"{secret}\r\n", encoding="utf-8")
            argv = ("--project", PROJECT, "--task-id", "task", "--revision", SHA, "--token-file", str(file))
            code, out, err = self.run_command(*argv)
            self.assertEqual(0, code)
            self.assertNotIn(secret, out + err, "a token read from the file is never printed")
            sonar = self.check.call_args.args[0]
            self.assertEqual((secret, secret), (sonar.analysis_token, sonar.read_token), "the file wins over SONAR_TOKEN")
            del os.environ["SONAR_TOKEN"]
            code, out, err = self.run_command(*argv)
            self.assertEqual(0, code)
            self.assertNotIn(secret, out + err)

            # The first line holds the token, as the Gradle property sonar.token-file reads it; a byte order mark is not part of it.
            for content in (f"{secret}\nsecond line\n", f"﻿{secret}\n", f"  {secret}  \r\n\r\n"):
                with self.subTest(content=content):
                    file.write_text(content, encoding="utf-8")
                    code, out, err = self.run_command(*argv)
                    self.assertEqual(0, code)
                    self.assertEqual(secret, self.check.call_args.args[0].analysis_token)
                    self.assertNotIn(secret, out + err)

            refused = "The SonarQube token file does not hold one token on its first line.\n"
            cases = {
                "": refused,
                "  \n": refused,
                f"{secret} {secret}\n": refused,
                f"\n{secret}\n": refused,
            }
            for content, message in cases.items():
                with self.subTest(content=content):
                    file.write_text(content, encoding="utf-8")
                    self.assertEqual((1, "", message), self.run_command(*argv))
            file.write_bytes(b"\xff\xfe" + secret.encode())
            self.assertEqual((1, "", "The SonarQube token file cannot be read.\n"), self.run_command(*argv))
            file.write_text("x" * 4097, encoding="utf-8")
            too_large = "The SonarQube token file must be a regular file of at most 4096 bytes.\n"
            self.assertEqual((1, "", too_large), self.run_command(*argv))
            for other in (Path(directory) / "missing.token", Path(directory)):
                with self.subTest(other=other):
                    code, out, err = self.run_command("--project", PROJECT, "--task-id", "task", "--revision", SHA,
                                                      "--token-file", str(other))
                    self.assertEqual((1, "", too_large), (code, out, err))

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8292")
    def test_a_plain_http_endpoint_fails(self):
        os.environ["SONAR_HOST_URL"] = "http://sonar.example.invalid"
        code, _, err = self.run_command("--project", PROJECT, "--task-id", "task", "--revision", SHA)
        self.assertEqual((1, "SonarQube requires a valid HTTPS endpoint.\n"), (code, err))
        self.check.assert_not_called()

    @veridger_case("PG_LEDGER_MCP-TC-UNIT-8293")
    def test_an_unconfirmed_analysis_exits_1_without_response_data(self):
        self.check.side_effect = criteria.CriteriaError("SonarQube could not confirm that this analysis is current.")
        code, out, err = self.run_command("--project", PROJECT, "--task-id", "task", "--revision", SHA)
        self.assertEqual((1, "", "SonarQube could not confirm that this analysis is current.\n"), (code, out, err))
        for failure in (KeyError("body"), AttributeError("body"), http.client.IncompleteRead(b"body"), IndexError("body")):
            with self.subTest(failure=type(failure).__name__):
                self.check.side_effect = failure
                code, out, err = self.run_command("--project", PROJECT, "--task-id", "task", "--revision", SHA)
                self.assertEqual((1, ""), (code, out))
                self.assertEqual("The quality criteria check stopped because required data was unavailable or unexpected "
                                 f"({type(failure).__name__}).\n", err)


if __name__ == "__main__":
    unittest.main()
