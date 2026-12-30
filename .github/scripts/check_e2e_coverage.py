# SPDX-License-Identifier: AGPL-3.0-or-later
"""Fail when a shard of the E2E run sent no JaCoCo data.

usage: check_e2e_coverage.py <e2e-tests.yml> <directory with the downloaded .exec files>
A shard whose dump failed leaves no file, and jacococli merges whatever is there without a word: the
analysis would then report lines as uncovered only because a quarter of the suite is missing.
"""

import json
from pathlib import Path
import re
import sys


def expected_shards(workflow):
    """The core shards every caller gets by default, plus the dedicated semantic runner."""
    found = re.search(r"^      shards:\n(?:        .*\n|\n)*?        default: [\"'](\[[^\]]*\])[\"']", workflow, re.MULTILINE)
    if not found:
        raise SystemExit("::error::no default of the shards input in the E2E workflow")
    return [str(shard) for shard in json.loads(found.group(1))] + ["semantic"]


def missing_shards(workflow, folder):
    files = {shard: Path(folder, "e2e-jacoco-%s.exec" % shard) for shard in expected_shards(workflow)}
    return [shard for shard, file in files.items() if not file.is_file() or file.stat().st_size == 0]


def main(workflow, folder):
    missing = missing_shards(Path(workflow).read_text(encoding="utf-8"), folder)
    if missing:
        print("::error title=Coverage::no JaCoCo data from E2E shard(s) %s; the analysis would show the lines only "
              "they cover as uncovered. See the step 'Coverage \u00b7 dump JaCoCo exec' of those shards."
              % ", ".join(missing))
        return 1
    print("JaCoCo data of every E2E shard arrived")
    return 0


if __name__ == "__main__":
    sys.exit(main(*sys.argv[1:]))
