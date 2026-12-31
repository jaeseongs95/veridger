# SPDX-License-Identifier: AGPL-3.0-or-later
"""Runs the tests in a random order, so that a test that starts from what another one left fails in some run."""

import os
import random

SEED = int(os.environ.get("VERIDGER_TEST_SEED") or random.randrange(2**32))


def pytest_collection_modifyitems(items):
    random.Random(SEED).shuffle(items)


def pytest_terminal_summary(terminalreporter):
    terminalreporter.write_line(f"test order seed {SEED} (run this order again with VERIDGER_TEST_SEED={SEED})")
