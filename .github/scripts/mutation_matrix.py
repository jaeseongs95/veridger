#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Shares the classes of the commit that is checked out to the jobs of the workflow mutation-tests.yml.

It prints one line of JSON, the matrix of the jobs: each has a name, a module and its classes. A module takes part when its build
applies the plugin veridger.mutation-tests. Names of modules as arguments leave the others out.
"""

import json
import re
import sys
from pathlib import Path

# GitHub starts no more jobs from one matrix.
MOST_JOBS = 256
# Classes for each job: few where a mutant is run by slow tests (browser, database, processes).
CLASSES_OF_A_JOB = {
    "ledger-admin-web": 5,
    "ledger-application": 3,
    "ledger-client-commands": 10,
    "ledger-client-resident": 8,
    "ledger-database": 6,
    "ledger-hook-client": 6,
    "ledger-mcp-server": 6,
    "ledger-server-tool": 8,
}
CLASSES_OF_ANOTHER_JOB = 60


PLUGIN = 'id("veridger.mutation-tests")'
DEPENDENCY = re.compile(r'^\s*(\w+)\((?:testFixtures\()?project\(":([a-z-]+)"\)', re.MULTILINE)


def users(root: Path, module: str) -> list[str]:
    """The modules whose tests can reach the classes of the module, the nearest first."""
    uses = {build.parent.name: DEPENDENCY.findall(build.read_text(encoding="utf-8"))
            for build in sorted(root.glob("*/build.gradle.kts")) if PLUGIN in build.read_text(encoding="utf-8")}
    found = []
    reached = [module]
    while reached:
        # a dependency of the tests of a module does not reach the modules that use it
        nearest = {user: {scope for scope, used in dependencies if used in reached} for user, dependencies in uses.items()}
        nearest = {user: scopes for user, scopes in nearest.items() if scopes and user != module and user not in found}
        found += sorted(nearest)
        reached = [user for user, scopes in nearest.items() if scopes & {"api", "implementation", "runtimeOnly"}]
    return found


def jobs(root: Path, chosen: list[str]) -> list[dict[str, str]]:
    found = []
    modules = set()
    for build in sorted(root.glob("*/build.gradle.kts")):
        if PLUGIN not in build.read_text(encoding="utf-8"):
            continue
        module = build.parent.name
        modules.add(module)
        if chosen and module not in chosen:
            continue
        sources = build.parent / "src/main/java"
        # the largest classes go to different jobs
        files = sorted((file for file in sources.rglob("*.java") if not file.name.endswith("-info.java")),
                       key=lambda file: (-file.stat().st_size, file.as_posix()))
        count = -(-len(files) // CLASSES_OF_A_JOB.get(module, CLASSES_OF_ANOTHER_JOB))
        for number in range(count):
            names = sorted(".".join(file.relative_to(sources).with_suffix("").parts) for file in files[number::count])
            found.append({"name": f"{module} {number + 1} of {count}", "module": module, "classes": " ".join(names)})
    if unknown := set(chosen) - modules:
        raise SystemExit(f"no modules with mutation tests: {sorted(unknown)}")
    return found


def main() -> None:
    found = jobs(Path.cwd(), sys.argv[1:])
    if not 0 < len(found) <= MOST_JOBS:
        raise SystemExit(f"GitHub starts 1 to {MOST_JOBS} jobs from one matrix, and these are {len(found)}")
    print(json.dumps({"include": found}))


if __name__ == "__main__":
    main()
