# SPDX-License-Identifier: AGPL-3.0-or-later
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "native/embed-sidecar/tools"))
from smoke_sidecar import verify_windows_modules


class WindowsSmokeTest(unittest.TestCase):
    def test_system_crt_is_not_accepted_even_if_present_locally(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            archive = root / "archive"
            system = root / "System32"
            archive.mkdir()
            system.mkdir()
            imports = ["VCRUNTIME140.dll", "MSVCP140_1.dll", "DirectML.dll"]
            for name in imports:
                (archive / name).touch()
            modules = [archive / name for name in imports]
            verify_windows_modules(archive, imports, modules)
            verify_windows_modules(archive, imports, modules[:-1])  # delayed DirectML
            with self.assertRaises(ValueError):
                verify_windows_modules(archive, imports, [system / imports[0], *modules[1:]])
            with self.assertRaises(ValueError):
                verify_windows_modules(archive, imports, modules[:-1] + [system / imports[-1]])
            with self.assertRaises(ValueError):
                verify_windows_modules(archive, imports, modules[1:])
            (archive / imports[-1]).unlink()
            with self.assertRaises(ValueError):
                verify_windows_modules(archive, imports, modules[:-1])
