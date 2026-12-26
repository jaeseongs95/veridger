#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Names the classes that changed since a commit and shares them out to the jobs of the workflow mutation-tests.yml.

It prints one line of JSON, the matrix of the jobs: each has a name, a module and its classes. A module takes part when its build
applies the plugin veridger.mutation-tests.
"""

import argparse
import json
import subprocess
from pathlib import Path

SOURCES = "/src/main/java/"
# GitHub starts no more jobs from one matrix.
MOST_JOBS = 256
# Classes for each job: few where a mutant is run by slow tests (browser, database, processes).
CLASSES_OF_A_JOB = {
    "ledger-admin-web": 2,
    "ledger-application": 3,
    "ledger-client-resident": 4,
    "ledger-database": 2,
    "ledger-hook-client": 4,
    "ledger-mcp-server": 3,
}
CLASSES_OF_ANOTHER_JOB = 10


def changed_files(root: Path, since: str) -> list[str]:
    commit = subprocess.run(["git", "rev-parse", "--verify", "--end-of-options", since + "^{commit}"], cwd=root, check=True,
                            capture_output=True, text=True).stdout.strip()
    return subprocess.run(["git", "diff", "--name-only", "--diff-filter=d", commit, "HEAD", "--", "*.java"], cwd=root, check=True,
                          capture_output=True, text=True).stdout.splitlines()


def jobs(root: Path, files: list[str]) -> list[dict[str, str]]:
    modules: dict[str, list[str]] = {}
    for file in files:
        module, separator, source = file.partition(SOURCES)
        build = root / module / "build.gradle.kts"
        if separator and not source.endswith("-info.java") and build.is_file() \
                and 'id("veridger.mutation-tests")' in build.read_text(encoding="utf-8"):
            modules.setdefault(module, []).append(file)
    found = []
    for module, sources in sorted(modules.items()):
        # the largest classes go to different jobs
        sources.sort(key=lambda file: (-(root / file).stat().st_size, file))
        count = -(-len(sources) // CLASSES_OF_A_JOB.get(module, CLASSES_OF_ANOTHER_JOB))
        for number in range(count):
            names = sorted(file.partition(SOURCES)[2].removesuffix(".java").replace("/", ".") for file in sources[number::count])
            found.append({"name": f"{module} {number + 1} of {count}", "module": module, "classes": " ".join(names)})
    return found


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--since", required=True, help="the commit or tag that the classes are compared with")
    since = parser.parse_args().since
    root = Path.cwd()
    found = jobs(root, changed_files(root, since))
    if not found:
        raise SystemExit(f"no class of a module with mutation tests changed since {since}")
    if len(found) > MOST_JOBS:
        raise SystemExit(f"{len(found)} jobs are more than the {MOST_JOBS} that GitHub starts: compare with a later commit")
    print(json.dumps({"include": found}))


if __name__ == "__main__":
    main()
