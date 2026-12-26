#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Runs PIT for classes of one module, for a job of the workflow mutation-tests.yml.

A promise of a module may be kept by a test of a module that uses it. So the tests of the module itself run first, and then the
tests of its users, for the classes that still have a change which no test noticed. The reports are joined into one file: a change
is noticed when the tests of one module notice it.
"""

import argparse
import os
import shutil
import subprocess
import xml.etree.ElementTree as ElementTree
from pathlib import Path

from mutation_matrix import users

NOTICED = {"KILLED", "TIMED_OUT"}
IDENTITY = ("mutatedClass", "mutatedMethod", "methodDescription", "mutator")


def identity(mutation: ElementTree.Element) -> tuple[str, ...]:
    indexes = ",".join(index.text or "" for index in mutation.iter("index"))
    return *(mutation.findtext(name) or "" for name in IDENTITY), indexes


def join(joined: dict[tuple[str, ...], ElementTree.Element], report: Path) -> None:
    for mutation in ElementTree.parse(report).getroot().iter("mutation"):
        known = joined.get(identity(mutation))
        if known is None or known.get("status") not in NOTICED and mutation.get("status") in NOTICED:
            joined[identity(mutation)] = mutation


def unnoticed(joined: dict[tuple[str, ...], ElementTree.Element]) -> list[str]:
    """The classes to go on with, each by the name of its file."""
    return sorted({key[0].split("$")[0] for key, mutation in joined.items() if mutation.get("status") not in NOTICED})


def run(tests_of: str, module: str, classes: list[str], options: list[str]) -> Path:
    reports = Path(tests_of, "build/reports/pitest")
    report = reports / "mutations.xml"
    report.unlink(missing_ok=True)
    # a class and the classes nested in it
    targets = ",".join(f"{name},{name}$*" for name in classes)
    gradle = str(Path("gradlew.bat" if shutil.which("cmd") else "gradlew").absolute())
    subprocess.run([gradle, "--no-daemon", "--console=plain", f":{tests_of}:pitest", f"-PpitestModule={module}",
                    f"-PpitestClasses={targets}", *options], check=True)
    return report


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--module", required=True)
    parser.add_argument("--classes", required=True, help="names, separated with spaces")
    parser.add_argument("--out", required=True, type=Path)
    arguments, options = parser.parse_known_args()
    os.makedirs(arguments.out.parent, exist_ok=True)
    joined: dict[tuple[str, ...], ElementTree.Element] = {}
    classes = arguments.classes.split()
    for tests_of in [arguments.module, *users(Path.cwd(), arguments.module)]:
        report = run(tests_of, arguments.module, classes, options)
        if report.exists():
            join(joined, report)
        # after each module, so that a failure in a later one leaves what is known
        root = ElementTree.Element("mutations")
        root.extend(joined.values())
        ElementTree.ElementTree(root).write(arguments.out, encoding="utf-8", xml_declaration=True)
        classes = unnoticed(joined)
        print(f"{tests_of}: {len(joined)} changes, {len(classes)} classes with one that no test noticed", flush=True)
        if not classes:
            break


if __name__ == "__main__":
    main()
