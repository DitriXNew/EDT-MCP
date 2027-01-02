"""CI jobs stop at a bound of their own, and the stdio check is paid once per run.

Two contracts of the long-running workflows, neither of which any suite would notice breaking:

* a job without `timeout-minutes` runs until GitHub's own six-hour ceiling, so one hung EDT or
  Maven holds a concurrent runner for six hours while the pull request waits for a check that
  fails anyway (#1709);
* `Verify stdio attach transport` does not depend on the shard it runs on, so running it on every
  core shard adds ~2 min per extra shard and proves nothing the first run did not (#1710) - while
  dropping it everywhere would lose the only live coverage of the stdio transport.
"""

import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]

# Every job of these starts EDT or Maven, or reports for one that did. The floor is a sanity bound,
# not the budget: it only catches a value typed small enough to kill a healthy run.
BOUNDED_WORKFLOWS = ("e2e-tests.yml", "build.yml", "conformance.yml", "coverage.yml")
MINIMUM_MINUTES = 15
# Below GitHub's six-hour ceiling by enough that the bound is the one that fires.
MAXIMUM_MINUTES = 180
# The longest regular E2E shard measured ~74 min (#1678); its bound must sit clearly above that.
E2E_SHARD_MINIMUM_MINUTES = 100

E2E = ROOT / ".github/workflows/e2e-tests.yml"
STDIO_CONDITION = "matrix.shard == fromJSON(inputs.shards)[0]"


def jobs(workflow):
    """job id -> its block, from the text after the top-level `jobs:` key."""
    text = (ROOT / ".github/workflows" / workflow).read_text(encoding="utf-8")
    body = text.split("\njobs:\n", 1)
    if len(body) != 2:
        raise AssertionError("%s has no top-level jobs: key" % workflow)
    found = dict(re.findall(r"^  ([\w-]+):\n(.*?)(?=^  [\w-]+:|\Z)", body[1], re.MULTILINE | re.DOTALL))
    if not found:
        raise AssertionError("%s declares no job" % workflow)
    return found


class JobTimeoutTest(unittest.TestCase):
    def test_every_job_of_a_long_workflow_is_bounded(self):
        for workflow in BOUNDED_WORKFLOWS:
            for name, block in sorted(jobs(workflow).items()):
                with self.subTest(workflow=workflow, job=name):
                    # Four spaces: a job-level key. A `timeout-minutes` nested under a step bounds
                    # that step alone and leaves the job free to hang in any other one.
                    values = re.findall(r"^    timeout-minutes: (\d+)$", block, re.MULTILINE)
                    self.assertEqual(1, len(values),
                                     "%s job %s needs exactly one job-level timeout-minutes" % (workflow, name))
                    minutes = int(values[0])
                    self.assertGreaterEqual(minutes, MINIMUM_MINUTES)
                    self.assertLessEqual(minutes, MAXIMUM_MINUTES)

    def test_the_e2e_shard_bound_clears_its_longest_healthy_run(self):
        block = jobs("e2e-tests.yml")["e2e"]
        bound = re.search(r"^    timeout-minutes: (\d+)$", block, re.MULTILINE)
        self.assertIsNotNone(bound, "the e2e shard job must carry a job-level timeout-minutes")
        self.assertGreaterEqual(int(bound.group(1)), E2E_SHARD_MINIMUM_MINUTES)


class StdioShardTest(unittest.TestCase):
    def setUp(self):
        self.workflow = E2E.read_text(encoding="utf-8")

    def test_the_stdio_check_runs_on_exactly_one_shard(self):
        step = re.search(r"^      - name: Verify stdio attach transport\n(.*?)(?=^      - name: )",
                         self.workflow, re.MULTILINE | re.DOTALL)
        self.assertIsNotNone(step, "the stdio attach step must not disappear from the gate")
        body = step.group(1)
        condition = re.search(r"^        if: (.+)$", body, re.MULTILINE)
        self.assertIsNotNone(condition, "the stdio attach step must be pinned to one shard")
        self.assertIn(STDIO_CONDITION, condition.group(1))
        # The whole point of the step: it still runs both live stdio acceptances, and still fails the
        # shard when one of them fails (no continue-on-error, no `|| true`).
        self.assertIn("python -u tests/e2e/stdio_transport.py", body)
        self.assertIn("python -u tests/e2e/stdio_headless.py", body)
        self.assertNotIn("continue-on-error", body)
        self.assertNotIn("|| true", body)

    def test_the_chosen_shard_is_a_core_shard_that_exists(self):
        # fromJSON(inputs.shards)[0] is a shard only while the default list is non-empty and holds no
        # 'semantic' - the semantic runner comes from the matrix `include` and runs a different suite.
        default = re.search(r'^        default: "(\[[^"]*\])"$', self.workflow, re.MULTILINE)
        self.assertIsNotNone(default)
        shards = [part.strip() for part in default.group(1).strip("[]").split(",") if part.strip()]
        self.assertTrue(shards)
        self.assertNotIn("semantic", shards)
        self.assertIn("shard: ${{ fromJSON(inputs.shards) }}", self.workflow)

    def test_the_headless_logs_follow_the_step_that_writes_them(self):
        upload = re.search(r"^      - name: Upload stdio headless host logs\n(.*?)(?=^      - name: )",
                           self.workflow, re.MULTILINE | re.DOTALL).group(1)
        self.assertIn(STDIO_CONDITION, upload)
        self.assertIn("always()", upload)


if __name__ == "__main__":
    unittest.main()
