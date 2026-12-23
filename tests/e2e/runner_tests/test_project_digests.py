"""project_digests ignores the order inside Configuration.mdo's lists of top objects and nothing else."""
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import harness

A, B = b"  <catalogs>Catalog.A</catalogs>\n", b"  <catalogs>Catalog.B</catalogs>\n"


ROLES = b"  <roles>Role.A</roles>\n"


class ProjectDigestsTest(unittest.TestCase):
    def digests(self, root, files):
        for name, content in files.items():
            path = Path(root) / "P" / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(content)
        with mock.patch.object(harness, "REPO_ROOT", root):
            return harness.project_digests("P")

    def test_only_the_order_of_configuration_lines_is_ignored(self):
        with tempfile.TemporaryDirectory() as root:
            before = self.digests(root, {"src/Configuration.mdo": B + A, "src/A.mdo": A + B})
            self.assertEqual(before, self.digests(root, {"src/Configuration.mdo": A + B}))
            for changed in (A, A + B + B, A + ROLES + B, A + B.replace(b"B<", b"C<")):
                self.assertNotEqual(before, self.digests(root, {"src/Configuration.mdo": changed}))
            self.digests(root, {"src/Configuration.mdo": A + B})
            self.assertNotEqual(before, self.digests(root, {"src/A.mdo": B + A}), "another file keeps its order")
            self.digests(root, {"src/A.mdo": A + B})
            self.assertNotEqual(before, self.digests(root, {"src/New.mdo": A}), "a new file")

    def test_lines_that_move_between_elements_are_a_change(self):
        synonym = b"  <synonym>\n    <key>%s</key>\n    <value>%s</value>\n  </synonym>\n"
        roles = b"  <defaultRoles>Role.%s</defaultRoles>\n"
        with tempfile.TemporaryDirectory() as root:
            for first, second in ((synonym % (b"en", b"One") + synonym % (b"ru", b"Two"),
                                   synonym % (b"en", b"Two") + synonym % (b"ru", b"One")),
                                  (roles % b"A" + roles % b"B", roles % b"B" + roles % b"A")):
                self.assertNotEqual(self.digests(root, {"src/Configuration.mdo": first}),
                                    self.digests(root, {"src/Configuration.mdo": second}))


if __name__ == "__main__":
    unittest.main()
