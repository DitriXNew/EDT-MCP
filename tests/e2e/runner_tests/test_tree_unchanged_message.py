"""assert_tree_unchanged names the changed diff lines, bounded, and stays silent for an equal tree."""
import os
import sys
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import harness

OLD = "   <documents>Document.QueryOrder</documents>"
NEW = "+  <documents>Document.E2ENew</documents>"
HEAD = "@@ -53,6 +53,7 @@"


def tree(diff):
    return {"status": " M Configuration.mdo", "diff": diff, "untracked": {}}


class TreeUnchangedMessageTest(unittest.TestCase):
    def message(self, before, after):
        with mock.patch.object(harness, "tree_snapshot", return_value=tree(after)):
            with self.assertRaises(harness.E2EAssertion) as raised:
                harness.assert_tree_unchanged(tree(before), "ctx")
        return str(raised.exception)

    def test_a_moved_line_is_shown_with_both_places(self):
        text = self.message("\n".join([HEAD, OLD, NEW, " </mdclass:Configuration>"]),
                            "\n".join([HEAD, "   <catalogs/>", NEW, OLD]))
        self.assertIn("tracked diff changed (before ", text)
        lines = text.splitlines()
        for expected in ("+   <catalogs/>", "- </mdclass:Configuration>"):
            self.assertIn(expected, lines)
        self.assertTrue(any(line[1:] in (OLD, NEW) for line in lines), text)
        self.assertFalse(any(line.startswith(("---", "+++", "@@")) for line in lines), text)

    def test_the_lines_are_bounded_in_count_and_width(self):
        text = self.message("", "\n".join("+line %02d" % i for i in range(25)))
        self.assertIn("++line 19", text)
        self.assertNotIn("++line 20", text)
        self.assertIn("... 5 more changed line(s)", text)
        self.assertLess(len(self.message("", "+" + "x" * 100000)), 1000)

    def test_an_equal_tree_passes(self):
        with mock.patch.object(harness, "tree_snapshot", return_value=tree("+a")):
            harness.assert_tree_unchanged(tree("+a"))


if __name__ == "__main__":
    unittest.main()
