# SPDX-License-Identifier: AGPL-3.0-or-later
"""The decorators of the pytest adapter for the tests of this folder, which also run without the adapter on the import path."""

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "adapters" / "pytest"))

from veridger_sdk import veridger_case, veridger_kind  # the folder above holds it

__all__ = ["veridger_case", "veridger_kind"]
