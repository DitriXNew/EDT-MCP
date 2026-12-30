# SPDX-License-Identifier: AGPL-3.0-or-later
"""The coverage analysis must not run on the data of a part of the E2E shards."""
import importlib.util
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
E2E = ROOT / ".github/workflows/e2e-tests.yml"
SPEC = importlib.util.spec_from_file_location("check_e2e_coverage", ROOT / ".github/scripts/check_e2e_coverage.py")
CHECK = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(CHECK)


class E2eCoverageCompleteTest(unittest.TestCase):
    def setUp(self):
        self.shards = CHECK.expected_shards(E2E.read_text(encoding="utf-8"))

    def result(self, contents):
        with tempfile.TemporaryDirectory() as folder:
            for shard, data in contents.items():
                Path(folder, "e2e-jacoco-%s.exec" % shard).write_bytes(data)
            return CHECK.missing_shards(E2E.read_text(encoding="utf-8"), folder), CHECK.main(E2E, folder)

    def test_the_expected_shards_are_those_of_the_workflow(self):
        self.assertEqual("semantic", self.shards[-1])
        self.assertGreater(len(self.shards), 1)
        self.assertEqual([str(n) for n in range(1, len(self.shards))], self.shards[:-1])

    def test_the_data_of_every_shard_passes(self):
        self.assertEqual(([], 0), self.result({shard: b"exec" for shard in self.shards}))

    def test_a_missing_or_empty_file_stops_the_analysis(self):
        data = {shard: b"exec" for shard in self.shards}
        del data[self.shards[0]]
        data[self.shards[1]] = b""
        self.assertEqual((self.shards[:2], 1), self.result(data))

    def test_no_file_at_all_stops_the_analysis(self):
        self.assertEqual((self.shards, 1), self.result({}))

    def test_a_failed_dump_is_a_warning_that_names_the_shard(self):
        dump = E2E.read_text(encoding="utf-8").split('--destfile "$RUNNER_TEMP/e2e-jacoco-${{ matrix.shard }}.exec"', 1)[1]
        self.assertIn('|| echo "::warning title=Coverage::shard ${{ matrix.shard }}: ', "\n".join(dump.splitlines()[:2]))

    def test_coverage_checks_the_downloaded_files_before_it_merges_them(self):
        coverage = (ROOT / ".github/workflows/coverage.yml").read_text(encoding="utf-8")
        steps = ["path: coverage-execs", "check_e2e_coverage.py .github/workflows/e2e-tests.yml coverage-execs",
                 "Merge unit + e2e coverage"]
        self.assertEqual(steps, sorted((step for step in steps if step in coverage), key=coverage.index))


if __name__ == "__main__":
    unittest.main()
