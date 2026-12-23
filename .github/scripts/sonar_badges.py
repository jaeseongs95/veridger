# SPDX-License-Identifier: AGPL-3.0-or-later
"""Publish a verified SonarQube snapshot of a merged release to develop with a compare-and-swap branch update.

The badges are refreshed only after a release is merged to main: the commit goes to develop, never to the release branch
or to main, so it never changes the head of a pull request whose checks have already run. The badges reach main with the
next release, which is cut from develop.
"""

import base64
import http.client
import json
import os
import re
import sys
import tempfile
import urllib.error
import urllib.parse
import urllib.request
from xml.etree import ElementTree
from pathlib import Path


BADGES = {
    "quality-gate": ("alert_status", "quality gate", r"passed"),
    "security": ("security_rating", "security", r"[A-E]"),
    "reliability": ("reliability_rating", "reliability", r"[A-E]"),
    "maintainability": ("sqale_rating", "maintainability", r"[A-E]"),
    "coverage": ("coverage", "coverage", r"\d+(?:\.\d+)?%"),
    "duplicated-lines": ("duplicated_lines_density", "duplicated lines", r"\d+(?:\.\d+)?%"),
    "lines-of-code": ("ncloc", "lines of code", r"\d+(?:\.\d+)?[kmbt]?"),
}
BADGE_DIR = Path("docs/badges")
BADGE_BRANCH = "develop"
MAIN_REF = "refs/heads/main"
TASK_ID = re.compile(r"[A-Za-z0-9_-]+")
REVISION = re.compile(r"[0-9a-f]{40}")
README_LABELS = {
    "README.md": ("Quality Gate", "Security Rating", "Reliability Rating", "Maintainability Rating",
                  "Coverage", "Duplicated Lines", "Lines of Code"),
    "README.ko.md": ("품질 게이트", "보안 등급", "신뢰성 등급", "유지관리성 등급",
                     "커버리지", "중복 줄", "코드 줄 수"),
}
MAX_SVG_BYTES = 64 * 1024
SVG_NS = "{http://www.w3.org/2000/svg}"
SVG_TAGS = {"svg", "g", "linearGradient", "stop", "clipPath", "rect", "text", "path", "title", "desc", "defs"}
SVG_ATTRIBUTES = set(
    "role width height viewBox id x y x1 x2 y1 y2 offset stop-color stop-opacity rx ry "
    "fill fill-opacity clip-path font-family font-size text-anchor textLength d "
    "shape-rendering lengthAdjust".split()
)
URL_OR_CREDENTIAL = re.compile(
    r"https?://|(?:\d{1,3}\.){3}\d{1,3}|\b(?:sq[apub]_|gh[opsur]_|github_pat_)[a-z0-9_]+",
    re.IGNORECASE,
)
COMMIT = """
mutation ($input: CreateCommitOnBranchInput!) {
  createCommitOnBranch(input: $input) { commit { oid } }
}
"""


class BadgeError(Exception):
    """The badges cannot be published. The message is printed, so it never holds an address, a token or response data."""

    def __init__(self, message: str):
        super().__init__(message)


def https_opener() -> urllib.request.OpenerDirector:
    """An opener for HTTPS that follows no redirect: a token goes to the server that was named and to no other one."""
    opener = urllib.request.OpenerDirector()
    for handler in (urllib.request.ProxyHandler(), urllib.request.UnknownHandler(), urllib.request.HTTPSHandler(),
                    urllib.request.HTTPDefaultErrorHandler(), urllib.request.HTTPErrorProcessor()):
        opener.add_handler(handler)
    return opener


HTTP = https_opener()


def request(base, path, token, *, params=None, accept="application/json", payload=None):
    url = f"{base}/{path}"
    if params:
        url += "?" + urllib.parse.urlencode(params)
    headers = {"Accept": accept, "Cache-Control": "no-cache", "User-Agent": "veridger-sonar-badges"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    data = None
    if payload is not None:
        data = json.dumps(payload).encode()
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, headers=headers)
    try:
        with HTTP.open(req, timeout=25) as response:
            if response.status != 200 or response.headers.get_content_type() != accept:
                raise BadgeError(f"{path.split('/')[0]} returned an unexpected response.")
            if accept == "image/svg+xml":
                body = response.read(MAX_SVG_BYTES + 1)
                if len(body) > MAX_SVG_BYTES:
                    raise BadgeError("An SVG exceeded the badge size limit.")
                return body
            return json.load(response)
    except urllib.error.HTTPError as exc:
        exc.close()
        raise BadgeError(f"{path.split('/')[0]} request failed (HTTP {exc.code}).") from None
    except (OSError, ValueError, http.client.HTTPException):
        raise BadgeError(f"{path.split('/')[0]} request could not be completed.") from None


def sonar_endpoint():
    endpoint = urllib.parse.urlsplit(os.environ["SONAR_HOST_URL"].strip())
    if (endpoint.scheme != "https" or not endpoint.hostname or endpoint.username is not None
            or endpoint.query or endpoint.fragment):
        raise BadgeError("SonarQube requires a valid HTTPS endpoint.")
    return endpoint


def validate_svg(name, content, secrets):
    try:
        text = content.decode("utf-8")
        markup = re.sub(r"^\s*<\?xml [^?]*\?>", "", text)
        raw = markup.replace("<!-- SONARQUBE MEASURE -->", "")
        raw = raw.replace('xmlns="http://www.w3.org/2000/svg"', "")
        if "<?" in raw or "<!" in raw:
            raise ValueError
        values = [raw, text[:len(text) - len(markup)]]
        svg = ElementTree.fromstring(text)
        if svg.tag != SVG_NS + "svg":
            raise ValueError
        labels = set()
        for node in svg.iter():
            if not node.tag.startswith(SVG_NS) or node.tag[len(SVG_NS):] not in SVG_TAGS:
                raise ValueError
            if not node.attrib.keys() <= SVG_ATTRIBUTES:
                raise ValueError
            for attr in node.attrib.values():
                if "url(" in attr.lower() and not re.fullmatch(r"url\(#[a-zA-Z0-9_-]+\)", attr):
                    raise ValueError
                values.append(attr)
            if node.text and node.text.strip():
                labels.add(node.text.strip().lower())
                values.append(node.text)
            if node.tail and node.tail.strip():
                raise ValueError
        _, label, pattern = BADGES[name]
        allowed_values = labels - {label}
        if label not in labels or len(allowed_values) != 1:
            raise ValueError
        badge_value = next(iter(allowed_values))
        if not re.fullmatch(pattern, badge_value, re.IGNORECASE):
            raise ValueError
        for value in values:
            decoded = urllib.parse.unquote(value).lower()
            if URL_OR_CREDENTIAL.search(decoded) or any(secret.lower() in decoded for secret in secrets if secret):
                raise ValueError
    except (ValueError, ElementTree.ParseError):
        raise BadgeError(f"Invalid or sensitive content in {name}.svg.") from None
    return badge_value


# SonarQube writes text-anchor="left", which SVG does not define (start, middle or end); a renderer falls back to start.
TEXT_ANCHOR_LEFT = re.compile(rb"""text-anchor=(["'])left\1""")


def normalized_svg(content):
    """The badge with SonarQube's text-anchor="left" written as the valid "start" it renders as, so the stored files stay valid."""
    return TEXT_ANCHOR_LEFT.sub(rb"text-anchor=\1start\1", content)


def measure_value(metric, value):
    if metric == "alert_status":
        return {"OK": "passed"}[value]
    if metric.endswith("_rating"):
        return {1.0: "a", 2.0: "b", 3.0: "c", 4.0: "d", 5.0: "e"}[float(value)]
    if metric != "ncloc":
        return f"{float(value):.1f}".removesuffix(".0") + "%"
    # Match SonarQube's abbreviated counts and its four-character cutoff for fractions.
    count = int(value)
    scale = (len(str(count)) - 1) // 3
    number = f"{count / float(1000**scale):.1f}".removesuffix(".0")
    suffix = " kmbt"[scale]
    return ((number if len(number + suffix) <= 4 else number.partition(".")[0]) + suffix).strip()


class Sonar:
    def __init__(self, endpoint, analysis_token, read_token, project):
        self.endpoint = endpoint
        self.base = endpoint.geturl().rstrip("/")
        self.analysis_token = analysis_token
        self.read_token = read_token
        self.project = project

    def get(self, path, *, read=False, **params):
        return request(self.base, path, self.read_token if read else self.analysis_token, params=params)

    def analyzed_task(self, task_id, *, additional_fields=None):
        """The Compute Engine task, when it is a successful analysis of this project with an analysis ID."""
        params = {"id": task_id}
        if additional_fields:
            params["additionalFields"] = additional_fields
        task = self.get("api/ce/task", **params)["task"]
        if (task.get("status") != "SUCCESS" or task.get("componentKey") != self.project
                or task.get("id") != task_id or task.get("type") != "REPORT" or not task.get("analysisId")):
            raise BadgeError("SonarQube task did not successfully analyze this project.")
        return task

    def download(self, task_id, sha, directory):
        task = self.analyzed_task(task_id)
        analysis_id = task["analysisId"]
        status = self.get("api/qualitygates/project_status", analysisId=analysis_id)["projectStatus"]["status"]
        if status != "OK":
            raise BadgeError("The analyzed commit did not pass the Quality Gate.")
        project = {"project": self.project}
        if task.get("branch"):
            project["branch"] = task["branch"]
        if not self.read_token:
            raise BadgeError("The release badge read credential is missing.")
        if not self.is_latest(project, analysis_id, sha):
            return False
        measures = self.badge_measures(task.get("branch"))
        badge_token = self.get("api/project_badges/token", read=True, project=self.project)["token"]
        if not badge_token:
            raise BadgeError("SonarQube did not return a project badge token.")
        sensitive = (self.endpoint.hostname, self.endpoint.netloc, self.analysis_token, self.read_token, badge_token)
        for name, (metric, _, _) in BADGES.items():
            content = request(
                self.base, "api/project_badges/measure", None, accept="image/svg+xml",
                params={**project, "metric": metric, "token": badge_token},
            )
            if validate_svg(name, content, sensitive) != measures[metric]:
                raise BadgeError(f"{name}.svg does not match the analysis measures.")
            (directory / f"{name}.svg").write_bytes(normalized_svg(content))
        # Neither the measures nor the SVG endpoints accept an analysis ID.
        return self.is_latest(project, analysis_id, sha)

    def measures(self, metrics, branch):
        """The live values of the metrics as SonarQube reports them, by metric; a metric without a value is left out.

        The value of a metric of the new code is the value of its period (``period``, or the first of ``periods`` in older
        versions of the API).
        """
        params = {"component": self.project, "metricKeys": ",".join(metrics)}
        if branch:
            params["branch"] = branch
        component = self.get("api/measures/component", read=True, **params)["component"]
        values = {}
        for measure in component["measures"]:
            if "value" in measure:
                values[measure["metric"]] = measure["value"]
            elif "period" in measure:
                values[measure["metric"]] = measure["period"]["value"]
            elif measure.get("periods"):
                values[measure["metric"]] = measure["periods"][0]["value"]
        return values

    def badge_measures(self, branch):
        metrics = [metric for metric, _, _ in BADGES.values()]
        try:
            values = self.measures(metrics, branch)
            return {metric: measure_value(metric, values[metric]) for metric in metrics}
        except (IndexError, KeyError, TypeError, ValueError):
            raise BadgeError("SonarQube did not return all required analysis measures.") from None

    def current_task(self, sha):
        """The ID of the current task of the project when it is the idle, successful and latest analysis of ``sha``."""
        state = self.get("api/ce/component", read=True, component=self.project)
        current = state.get("current") or {}
        task_id = current.get("id")
        if (state.get("queue") or current.get("status") != "SUCCESS" or not isinstance(task_id, str)
                or not TASK_ID.fullmatch(task_id)):
            return None
        task = self.analyzed_task(task_id)
        project = {"project": self.project}
        if task.get("branch"):
            project["branch"] = task["branch"]
        return task_id if self.is_latest(project, task["analysisId"], sha) else None

    def is_latest(self, project, analysis_id, sha):
        analyses = self.get("api/project_analyses/search", read=True, **project, ps=1)["analyses"]
        if not analyses or analyses[0]["key"] != analysis_id or analyses[0].get("revision") != sha:
            return False
        # Live measures can change while another Compute Engine task is still processing.
        state = self.get("api/ce/component", read=True, component=self.project)
        current = state.get("current", {})
        return not state.get("queue") and current.get("analysisId") == analysis_id and current.get("status") == "SUCCESS"


class GitHub:
    def __init__(self, repository, branch, token):
        self.repository = repository
        self.branch = branch
        self.token = token
        self.base = "https://api.github.com"

    def head(self):
        ref = urllib.parse.quote(self.branch, safe="/")
        return request(self.base, f"repos/{self.repository}/git/ref/heads/{ref}", self.token)["object"]["sha"]

    def publish(self, sha, additions):
        payload = {
            "query": COMMIT,
            "variables": {"input": {
                "branch": {"repositoryNameWithOwner": self.repository, "branchName": self.branch},
                "message": {"headline": "chore(docs): refresh SonarQube quality badges"},
                "expectedHeadOid": sha,
                "fileChanges": {"additions": additions},
            }},
        }
        response = request(self.base, "graphql", self.token, payload=payload)
        if response.get("errors"):
            if self.head() != sha:
                return False
            raise BadgeError("GitHub rejected the signed badge commit. Check token permissions and branch rules.")
        oid = response["data"]["createCommitOnBranch"]["commit"]["oid"]
        print(f"Published SonarQube badges in {oid}.")
        return True


def file_addition(path, content):
    return {"path": path.as_posix(), "contents": base64.b64encode(content).decode("ascii")}


def readme_additions():
    additions = []
    for filename, labels in README_LABELS.items():
        path = Path(filename)
        title, _, rest = path.read_text(encoding="utf-8").partition("\n")
        lines = [
            f"![{label}]({(BADGE_DIR / (name + '.svg')).as_posix()})"
            for name, label in zip(BADGES, labels, strict=True)
        ]
        section = "\n" + "\n".join(lines) + "\n"
        if rest.startswith(section):
            continue
        if title != "# Veridger" or "docs/badges/" in rest:
            raise BadgeError("Could not install badge references beneath the README title.")
        additions.append(file_addition(path, (title + "\n" + section + rest).encode()))
    return additions


def refresh(sonar: Sonar, github: GitHub, task_id: str, sha: str, base: str, runner_temp: str) -> None:
    """Commit the badges of the analysis of ``sha`` on ``base``, the commit of the badge branch that the files were read from."""
    if github.head() != base:
        print("The badge branch advanced after it was read. Existing badges preserved.")
        return
    with tempfile.TemporaryDirectory(prefix="sonar-badges-", dir=runner_temp) as staging:
        directory = Path(staging)
        if not sonar.download(task_id, sha, directory):
            print("SonarQube could not confirm the snapshot is current and idle. Existing badges preserved.")
            return
        additions = []
        for name in BADGES:
            path = BADGE_DIR / f"{name}.svg"
            content = (directory / path.name).read_bytes()
            if not path.exists() or path.read_bytes() != content:
                additions.append(file_addition(path, content))
        if additions:
            if not github.publish(base, additions + readme_additions()):
                print("Branch advanced before publication. Existing badges preserved.")
        else:
            print("All seven SonarQube badges are unchanged.")


def main():
    endpoint = sonar_endpoint()
    if sys.argv[1:] == ["mask-host"]:
        for value in {endpoint.hostname, endpoint.netloc}:
            print(f"::add-mask::{value}")
        return
    action = sys.argv[1:2]
    if not (sys.argv[1:] == ["publish"] or (action == ["release-task"] and len(sys.argv) == 3)):
        raise BadgeError("Expected mask-host, release-task <commit> or publish.")
    if os.environ["GITHUB_REF"] != MAIN_REF:
        raise BadgeError("Badge publication runs only on main, after a release is merged.")
    sonar = Sonar(endpoint, os.environ["SONAR_TOKEN"], os.environ.get("SONAR_BADGE_READ_TOKEN"), os.environ["SONAR_PROJECT_KEY"])
    if action == ["release-task"]:
        release_task(sonar, sys.argv[2], os.environ["GITHUB_OUTPUT"])
        return
    sha, base = os.environ["RELEASE_SHA"], os.environ["BADGE_BASE_SHA"]
    if not REVISION.fullmatch(sha) or not REVISION.fullmatch(base):
        raise BadgeError("The merged release commit or the develop commit is invalid.")
    github = GitHub(os.environ["GITHUB_REPOSITORY"], BADGE_BRANCH, os.environ["GH_TOKEN"])
    refresh(sonar, github, os.environ["SONAR_CE_TASK_ID"], sha, base, os.environ["RUNNER_TEMP"])


def release_task(sonar, merged, output):
    """Write the task and the commit of the release analysis of ``merged`` as step outputs, or nothing when there is none.

    ``merged`` is the commit that the push to main merged (the second parent of the merge commit, empty when the push was
    no merge). Only a release candidate that the release workflow analyzed, and whose analysis is still the current one,
    gets badges.
    """
    task_id = sonar.current_task(merged) if REVISION.fullmatch(merged) else None
    if task_id is None:
        print("No current release analysis of the merged commit. Existing badges preserved.")
        return
    with open(output, "a", encoding="utf-8") as outputs:
        outputs.write(f"task-id={task_id}\nrevision={merged}\n")


if __name__ == "__main__":
    try:
        main()
    except BadgeError as error:
        sys.exit(str(error))
    except (KeyError, TypeError, ValueError, OSError):
        # Do not include response bodies, exception URLs or credential values in CI logs.
        sys.exit("Badge publication stopped because required data was unavailable.")
