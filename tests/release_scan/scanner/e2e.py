"""The MCP client of the e2e suite. The scan has no client of its own: sessions, envelopes, busy projects, background
jobs and output schemas are read by tests/e2e/harness.py, and the EDT log by the suite's log ratchet.

harness.py reads its address, timeouts and Allowed roots from the environment when it is imported, so only the
worker process (observe.py) and the tests import this module.
"""

import importlib.util
import sys
from pathlib import Path

SUITE = Path(__file__).resolve().parents[2] / "e2e"
RATCHET = SUITE / "tools" / "test_edt_log_ratchet.py"
if str(SUITE) not in sys.path:
    sys.path.insert(0, str(SUITE))

import harness  # noqa: E402

_spec = importlib.util.spec_from_file_location("release_scan_log_ratchet", RATCHET)
ratchet = importlib.util.module_from_spec(_spec)
_registered = list(harness.REGISTRY)
_spec.loader.exec_module(ratchet)
harness.REGISTRY[:] = _registered  # the ratchet's own tests are not run here
