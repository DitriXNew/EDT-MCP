# SPDX-License-Identifier: AGPL-3.0-or-later
"""The coverage analysis must not run on the data of a part of the E2E shards."""
import contextlib
import importlib.util
import io
import re
import runpy
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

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
            with contextlib.redirect_stdout(io.StringIO()) as said:
                code = CHECK.main(E2E, folder)
            self.said = said.getvalue()
            return CHECK.missing_shards(E2E.read_text(encoding="utf-8"), folder), code

    def test_the_expected_shards_are_those_of_the_workflow(self):
        self.assertEqual("semantic", self.shards[-1])
        self.assertGreater(len(self.shards), 1)
        self.assertEqual([str(n) for n in range(1, len(self.shards))], self.shards[:-1])
        workflow = "on:\n  workflow_call:\n    inputs:\n      shards:\n        type: string\n        default: \"[7, 9]\"\n"
        self.assertEqual(["7", "9", "semantic"], CHECK.expected_shards(workflow))

    def test_coverage_reads_a_run_with_the_default_shards_and_one_dedicated_runner(self):
        """What the check expects holds only while these two do."""
        e2e = E2E.read_text(encoding="utf-8").replace("\r\n", "\n")
        self.assertIn("        shard: ${{ fromJSON(inputs.shards) }}\n        include:\n          - shard: semantic\n    permissions:\n", e2e)
        self.assertIn('    workflows: ["E2E 2027.1"]\n', (ROOT / ".github/workflows/coverage.yml").read_text(encoding="utf-8").replace("\r\n", "\n"))
        self.assertNotIn("shards:", (ROOT / ".github/workflows/e2e-2027.1.yml").read_text(encoding="utf-8"))

    def test_the_data_of_every_shard_passes(self):
        self.assertEqual(([], 0), self.result({shard: b"exec" for shard in self.shards}))

    def test_a_missing_or_empty_file_stops_the_analysis(self):
        data = {shard: b"exec" for shard in self.shards}
        del data[self.shards[0]]
        data[self.shards[1]] = b""
        self.assertEqual((self.shards[:2], 1), self.result(data))
        self.assertIn("::error title=Coverage::no JaCoCo data from E2E shard(s) %s; " % ", ".join(self.shards[:2]), self.said)

    def test_no_file_at_all_stops_the_analysis(self):
        self.assertEqual((self.shards, 1), self.result({}))
        self.assertIn("::error title=Coverage::no JaCoCo data from E2E shard(s) %s; " % ", ".join(self.shards), self.said)

    def test_a_failed_dump_is_a_warning_that_names_the_shard(self):
        text = E2E.read_text(encoding="utf-8").replace("\r\n", "\n")
        step = text.split('      - name: "Coverage \u00b7 dump JaCoCo exec from the EDT JVM"\n', 1)[1].split("\n      - ", 1)[0]
        lines = step.rstrip().splitlines()  # after a "\\", a blank or comment line is part of the command
        commands = [line.lstrip() for before, line in zip([""] + lines, lines) if before.endswith("\\") or line.strip() and not line.strip().startswith("#")]
        self.assertEqual(["if: always() && steps.jacoco-tools.outcome == 'success'", "shell: bash", "run: |", "set -uxo pipefail",
                          'java -jar "$JACOCO_CLI" dump \\', "--address 127.0.0.1 --port 6300 \\",
                          '--destfile "$RUNNER_TEMP/e2e-jacoco-${{ matrix.shard }}.exec" \\',
                          '|| echo "::warning title=Coverage::shard ${{ matrix.shard }}: JaCoCo dump failed (agent unreachable / EDT not up)"',
                          'ls -la "$RUNNER_TEMP/e2e-jacoco-${{ matrix.shard }}.exec" 2>/dev/null \\',
                          '|| echo "[coverage] no e2e exec produced"'], commands, "a warning, and the shard itself does not fail")

    def test_the_script_exits_with_the_result(self):
        script = ROOT / ".github/scripts/check_e2e_coverage.py"
        for files, code in (({}, 1), ({shard: b"exec" for shard in self.shards}, 0)):
            with self.subTest(code=code), tempfile.TemporaryDirectory() as folder, \
                    mock.patch.object(sys, "argv", [str(script), str(E2E), folder]):
                for shard, data in files.items():
                    Path(folder, "e2e-jacoco-%s.exec" % shard).write_bytes(data)
                with contextlib.redirect_stdout(io.StringIO()), self.assertRaises(SystemExit) as stopped:
                    runpy.run_path(str(script), run_name="__main__")
                self.assertEqual(code, stopped.exception.code)

    def test_coverage_checks_the_downloaded_files_before_it_merges_them(self):
        coverage = (ROOT / ".github/workflows/coverage.yml").read_text(encoding="utf-8").replace("\r\n", "\n")
        step = ("      - name: Check that every E2E shard sent its coverage\n"
                "        run: python3 .github/scripts/check_e2e_coverage.py .github/workflows/e2e-tests.yml coverage-execs\n")
        self.assertEqual(1, coverage.count(step))
        lines = coverage[coverage.index(step):].splitlines(keepends=True)
        written = [lines[0]]
        for line in lines[1:]:  # up to the next step: comments and blank lines inside a step are its own
            if re.match(r" {0,6}\S", line) and not line.lstrip().startswith("#"):
                break
            written.append(line)
        while not written[-1].strip() or written[-1].lstrip().startswith("#"):
            written.pop()
        self.assertEqual(step, "".join(written), "the check runs as written, with no condition and failing the job")
        self.assertNotRegex(coverage, r"(?m)^\s*continue-on-error\s*:", "no step and no job lets the check fail unseen")
        steps = ["path: coverage-execs", "check_e2e_coverage.py .github/workflows/e2e-tests.yml coverage-execs",
                 "Merge unit + e2e coverage"]
        self.assertEqual(steps, sorted((step for step in steps if step in coverage), key=coverage.index))


if __name__ == "__main__":
    unittest.main()
