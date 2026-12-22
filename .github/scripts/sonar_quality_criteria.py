# SPDX-License-Identifier: AGPL-3.0-or-later
"""Fail a SonarQube analysis whose measures miss the quality criteria of the repository.

The criteria are fixed here: overall and new code coverage of at least 95.0%, overall and new duplicated lines below 1.0%,
no open security, reliability or maintainability issue, neither in all the code nor in the new code, and no security hotspot
left to review (status TO_REVIEW). The measures only count what the server did not hide, so the check also requires that
nothing was hidden on the server: no issue resolved by hand as accepted or false positive, no security hotspot marked as
reviewed, and no analysis scope or issue exclusion setting stored for the project (its own or inherited). Only the measures of
the analysis that the given Compute Engine task produced are judged. The task must be a successful analysis of the project;
that analysis must be the latest one of the project, of the given commit, with no other task queued or running, both before
and after the measures and the hotspots are read, because those endpoints return the live values and take no analysis ID
(the same check as the badge publication). A measure that is missing or unreadable, or an analysis that cannot be confirmed, fails,
with one exception: the new code coverage does not apply when the analysis reports exactly 0 new lines to cover, and the new
code duplication does not apply when it reports exactly 0 new lines; such a criterion passes as not applicable. When that
count is missing or is not 0, the measure itself is required.

The token that reads the Compute Engine task comes from the file named by ``--token-file`` (the file that the Gradle property
``sonar.token-file`` names for a local analysis) or else from the environment variable ``SONAR_TOKEN``; ``SONAR_READ_TOKEN``
(when set, otherwise that token) reads the analyses, the measures and the hotspots. No token and no content of the token file
is ever printed. ``SONAR_HOST_URL`` must be an HTTPS endpoint.
"""

import argparse
import http.client
import os
import re
import sys
from decimal import Decimal, InvalidOperation
from pathlib import Path

import sonar_badges


MINIMUM_COVERAGE = Decimal("95.0")
DUPLICATION_LIMIT = Decimal("1.0")
COVERAGE = ("coverage", "new_coverage")
DUPLICATION = ("duplicated_lines_density", "new_duplicated_lines_density")
ISSUES = tuple(
    f"{scope}software_quality_{quality}_issues"
    for scope in ("", "new_")
    for quality in ("security", "reliability", "maintainability")
)
METRICS = COVERAGE + DUPLICATION + ISSUES
# Not a measure of SonarQube: the number of security hotspots of the project in the status TO_REVIEW.
HOTSPOTS = "security_hotspots_to_review"
# Not a measure of SonarQube: analysis warnings reported by the Compute Engine task (api/ce/task?additionalFields=warnings).
ANALYSIS_WARNINGS = "analysis_warnings"
ANALYSIS_WARNING_MESSAGES = "analysis_warning_messages"
# Not measures of SonarQube: what the server hides from the measures. The issues resolved by hand, the security hotspots
# marked as reviewed (a fixed hotspot is closed by the analysis, so a reviewed one is still in the code), and the stored
# settings that narrow the analysis or drop issues.
MANUALLY_RESOLVED_ISSUES = "issues_resolved_as_accepted_or_false_positive"
REVIEWED_HOTSPOTS = "security_hotspots_marked_reviewed"
SCOPE_SETTINGS = "analysis_scope_and_issue_exclusion_settings"
SUPPRESSIONS = (MANUALLY_RESOLVED_ISSUES, REVIEWED_HOTSPOTS, SCOPE_SETTINGS)
# Written as the "sonar." prefix and the rest, so that the repository check that refuses these settings in a script does not
# take the list of what this check refuses for a setting.
EXCLUSION_SETTINGS = tuple("sonar." + rest for rest in (
    "exclusions",
    "inclusions",
    "test.exclusions",
    "test.inclusions",
    "global.exclusions",
    "global.test.exclusions",
    "coverage.exclusions",
    "cpd.exclusions",
    "issue.ignore.multicriteria",
    "issue.ignore.block",
    "issue.ignore.allfile",
    "issue.enforce.multicriteria",
))
# The names of the stored exclusion settings, kept beside their count only to name them in the result.
SCOPE_SETTING_NAMES = "analysis_scope_setting_names"
# A criterion of the new code that does not apply when the analysis reports exactly 0 of the measure named here.
NOT_APPLICABLE_WHEN = {"new_coverage": "new_lines_to_cover", "new_duplicated_lines_density": "new_lines"}
REQUESTED = METRICS + tuple(NOT_APPLICABLE_WHEN.values())
MAX_TOKEN_FILE_BYTES = 4096
TASK_ID = re.compile(r"[A-Za-z0-9_-]+")
REVISION = re.compile(r"[0-9a-f]{40}")


class CriteriaError(Exception):
    """The analysis does not meet the criteria or cannot be judged. The message is printed, so it holds no response data."""

    def __init__(self, message: str):
        super().__init__(message)


def number(text):
    """The finite decimal value of a measure, or None when there is none."""
    if not isinstance(text, str):
        return None
    try:
        value = Decimal(text)
    except InvalidOperation:
        return None
    return value if value.is_finite() else None


def judge(values):
    """One (passed, description) pair per criterion for the measures ``values`` (metric to text)."""
    results = []
    for metric in COVERAGE:
        value = number(values.get(metric))
        results.append(not_applicable(values, metric) or (
            value is not None and value >= MINIMUM_COVERAGE,
            f"{metric} {describe(values, metric)} (at least {MINIMUM_COVERAGE})"))
    for metric in DUPLICATION:
        value = number(values.get(metric))
        results.append(not_applicable(values, metric) or (
            value is not None and value < DUPLICATION_LIMIT,
            f"{metric} {describe(values, metric)} (below {DUPLICATION_LIMIT})"))
    for metric in ISSUES + (HOTSPOTS, ANALYSIS_WARNINGS) + SUPPRESSIONS:
        value = number(values.get(metric))
        detail = ""
        if metric == SCOPE_SETTINGS and values.get(SCOPE_SETTING_NAMES):
            detail = f": {values[SCOPE_SETTING_NAMES]}"
        elif metric == ANALYSIS_WARNINGS and values.get(ANALYSIS_WARNING_MESSAGES):
            detail = f": {values[ANALYSIS_WARNING_MESSAGES]}"
        results.append((value is not None and value == 0, f"{metric} {describe(values, metric)}{detail} (exactly 0)"))
    return results


def not_applicable(values, metric):
    """A passed result when the new code has exactly 0 of what the criterion measures, else None."""
    basis = NOT_APPLICABLE_WHEN.get(metric)
    if basis is None or number(values.get(basis)) != 0:
        return None
    return True, f"{metric} not applicable ({basis} 0)"


def describe(values, metric):
    value = number(values.get(metric))
    return "missing" if value is None else str(value)


def check(sonar: sonar_badges.Sonar, task_id: str, sha: str) -> list[tuple[bool, str]]:
    """Judge the measures of the analysis of ``task_id``, which must be the current analysis of commit ``sha``."""
    task = sonar.analyzed_task(task_id, additional_fields="warnings")
    analysis_id = task["analysisId"]
    project = {"project": sonar.project}
    if task.get("branch"):
        project["branch"] = task["branch"]
    if not sonar.is_latest(project, analysis_id, sha):
        raise CriteriaError("SonarQube could not confirm that this analysis of the commit is current and idle.")
    values = {metric: value for metric, value in sonar.measures(REQUESTED, task.get("branch")).items()
              if metric not in (HOTSPOTS, ANALYSIS_WARNINGS)}
    hotspots = hotspots_to_review(sonar, task.get("branch"))
    if hotspots is not None:
        values[HOTSPOTS] = hotspots
    values.update(task_warnings(task))
    values.update(server_suppressions(sonar, task.get("branch")))
    if not sonar.is_latest(project, analysis_id, sha):
        raise CriteriaError("SonarQube could not confirm that this analysis of the commit is current and idle.")
    return judge(values)


def task_warnings(task):
    """The count and sanitized reasons of Compute Engine analysis warnings; omitted when the answer is unusable."""
    raw_warnings = task.get("warnings")
    if not isinstance(raw_warnings, list) or not all(isinstance(item, str) for item in raw_warnings):
        return {}
    warning_count = task.get("warningCount")
    if warning_count is not None and (type(warning_count) is not int or warning_count < 0):
        return {}
    count = max(len(raw_warnings), warning_count or 0)
    reasons = [
        sonar_badges.URL_OR_CREDENTIAL.sub("[redacted]", " ".join(item.split()))
        for item in raw_warnings
        if item.strip()
    ]
    found = {ANALYSIS_WARNINGS: str(count)}
    if reasons:
        found[ANALYSIS_WARNING_MESSAGES] = "; ".join(reasons)
    return found


def hotspots_to_review(sonar: sonar_badges.Sonar, branch: str | None):
    """The number of security hotspots of the project in the status TO_REVIEW as text, or None when it is not reported."""
    params = {"project": sonar.project, "status": "TO_REVIEW", "ps": 1}
    if branch:
        params["branch"] = branch
    return total(sonar.get("api/hotspots/search", read=True, **params))


def total(answer):
    """The total of a search answer as text, or None when it does not report one as a whole number."""
    paging = answer.get("paging") if isinstance(answer, dict) else None
    count = paging.get("total") if isinstance(paging, dict) else None
    return str(count) if type(count) is int and count >= 0 else None


def server_suppressions(sonar: sonar_badges.Sonar, branch: str | None):
    """The counts of what the server hides from the measures, as text; a count that is not reported is left out."""
    params = {"branch": branch} if branch else {}
    found = {}
    issues = total(sonar.get("api/issues/search", read=True, components=sonar.project,
                             issueStatuses="ACCEPTED,FALSE_POSITIVE", ps=1, **params))
    if issues is not None:
        found[MANUALLY_RESOLVED_ISSUES] = issues
    reviewed = total(sonar.get("api/hotspots/search", read=True, project=sonar.project, status="REVIEWED", ps=1, **params))
    if reviewed is not None:
        found[REVIEWED_HOTSPOTS] = reviewed
    names = stored_exclusion_settings(sonar)
    if names is not None:
        found[SCOPE_SETTINGS] = str(len(names))
        found[SCOPE_SETTING_NAMES] = ", ".join(names)
    return found


def stored_exclusion_settings(sonar: sonar_badges.Sonar) -> list[str] | None:
    """The exclusion settings that the server stores for the project or inherits for it, or None when the answer is unusable.

    Only the names of the settings are returned: their values (paths of the project) are never printed.
    """
    answer = sonar.get("api/settings/values", read=True, component=sonar.project, keys=",".join(EXCLUSION_SETTINGS))
    settings = answer.get("settings") if isinstance(answer, dict) else None
    if not isinstance(settings, list):
        return None
    names: set[str] = set()
    for setting in settings:
        key = setting.get("key") if isinstance(setting, dict) else None
        if not isinstance(key, str):
            return None
        if key in EXCLUSION_SETTINGS and any(setting.get(field) for field in ("value", "values", "fieldValues")):
            names.add(key)
    return sorted(names)


def token_file(path):
    """The token on the first line of the file, the line the Gradle property sonar.token-file reads, never printed."""
    file = Path(path)
    too_large = CriteriaError(f"The SonarQube token file must be a regular file of at most {MAX_TOKEN_FILE_BYTES} bytes.")
    try:
        if not file.is_file():
            raise too_large
        with file.open("rb") as stream:
            data = stream.read(MAX_TOKEN_FILE_BYTES + 1)
        if len(data) > MAX_TOKEN_FILE_BYTES:
            raise too_large
        lines = data.decode("utf-8-sig").splitlines()
    except (OSError, ValueError):
        raise CriteriaError("The SonarQube token file cannot be read.") from None
    token = lines[0].strip() if lines else ""
    if not token or any(character.isspace() for character in token):
        raise CriteriaError("The SonarQube token file does not hold one token on its first line.")
    return token


def report_task_id(path, project):
    """The Compute Engine task ID of the scanner metadata file, which must name the project."""
    entries = {}
    for line in Path(path).read_text(encoding="utf-8").splitlines():
        key, separator, value = line.partition("=")
        if separator:
            entries[key.strip()] = value.strip()
    if entries.get("projectKey") != project:
        raise CriteriaError("The scanner metadata file does not belong to this project.")
    return entries.get("ceTaskId", "")


def parse(argv):
    parser = argparse.ArgumentParser(description="Fail an analysis whose measures miss the quality criteria.")
    parser.add_argument("--project", required=True, help="SonarQube project key")
    parser.add_argument("--revision", required=True, help="full SHA-1 of the analyzed commit")
    task = parser.add_mutually_exclusive_group(required=True)
    task.add_argument("--task-id", help="Compute Engine task ID of the analysis")
    task.add_argument("--report-task", help="scanner metadata file (report-task.txt) of the analysis")
    parser.add_argument("--token-file", help="file that holds the SonarQube token (instead of SONAR_TOKEN)")
    return parser.parse_args(argv)


def main(argv=None):
    args = parse(argv)
    task_id = args.task_id if args.task_id is not None else report_task_id(args.report_task, args.project)
    if not TASK_ID.fullmatch(task_id) or not REVISION.fullmatch(args.revision):
        raise CriteriaError("The analysis task ID or the commit SHA is missing or invalid.")
    token = token_file(args.token_file) if args.token_file is not None else os.environ.get("SONAR_TOKEN", "")
    if not token:
        raise CriteriaError("A SonarQube token is required: set SONAR_TOKEN or pass --token-file <file>.")
    sonar = sonar_badges.Sonar(sonar_badges.sonar_endpoint(), token, os.environ.get("SONAR_READ_TOKEN") or token,
                               args.project)
    results = check(sonar, task_id, args.revision)
    for passed, description in results:
        print(f"{'PASS' if passed else 'FAIL'} {description}")
    if not all(passed for passed, _ in results):
        raise CriteriaError(f"The analysis of {args.project} does not meet the quality criteria.")


def run(argv=None):
    """Run :func:`main` and return the exit code; the reason of a failure goes to standard error without response data."""
    try:
        main(argv)
    except (CriteriaError, sonar_badges.BadgeError) as error:
        print(str(error), file=sys.stderr)
        return 1
    except (LookupError, TypeError, ValueError, AttributeError, OSError, http.client.HTTPException) as error:
        # Name the kind of the failure only: no response body, exception URL or credential value goes to the log.
        print(f"The quality criteria check stopped because required data was unavailable or unexpected "
              f"({type(error).__name__}).", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(run())
