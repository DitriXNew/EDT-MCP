"""Regression tests for the static OSGi check; no EDT, JVM or filesystem fixtures."""

import importlib.util
from pathlib import Path
from types import SimpleNamespace
import unittest
from unittest.mock import patch


SPEC = importlib.util.spec_from_file_location(
    "edt_visibility", Path(__file__).resolve().parents[1] / "source/check-edt-visibility.py")
CHECK = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(CHECK)
STYLE = "com._1c.g5.v8.dt.style.model"


class EdtVisibilityTest(unittest.TestCase):
    def test_folded_headers_preserve_quoted_version_ranges(self):
        headers = CHECK.manifest(b'Import-Package: com._1c.a;version="[1.0,2.0)",\r\n com.e1c.b\r\n\r\n')
        self.assertEqual([("com._1c.a", {"version": "[1.0,2.0)"}), ("com.e1c.b", {})],
                         list(CHECK.clauses(headers["Import-Package"])))
        self.assertTrue(CHECK.matches("1.9.0.qualifier", "[1.0,2.0)"))
        self.assertFalse(CHECK.matches("2.0.0", "[1.0,2.0)"))

    def test_constant_pool_includes_reflection_descriptors_and_nested_classes(self):
        output = """
   #1 = Utf8 com/_1c/g5/v8/dt/mcore/McorePackage$Literals
   #2 = Utf8 (Lcom/e1c/g5/v8/dt/check/ICheck;)V
   #3 = Utf8 Ljava/util/List<Lcom/_1c/g5/v8/dt/mcore/Field;>;
   #4 = Utf8 com._1c.g5.v8.dt.style.model.StylePackage
   #5 = Utf8 com._1c.g5.v8.bm.core.internal.containment.ContainedObjectPathResolver
   #6 = Utf8 http://www.1c.ru/com._1c.g5.v8.dt.mcore.model.standard.mcore
"""
        with patch.object(CHECK.subprocess, "run", return_value=SimpleNamespace(stdout=output)):
            names = CHECK.references("javap", [Path("Example.class")])
        self.assertEqual({"com._1c.g5.v8.dt.mcore.McorePackage$Literals", "com.e1c.g5.v8.dt.check.ICheck",
                          "com._1c.g5.v8.dt.mcore.Field", STYLE + ".StylePackage",
                          "com._1c.g5.v8.bm.core.internal.containment.ContainedObjectPathResolver"}, names)

    def test_a_fragment_import_does_not_make_production_code_visible(self):
        provider = {"name": "style", "version": "1.0.2302"}
        exporters = {STYLE: [(provider, {"version": "1.0.2300"})]}
        host = {"Import-Package": "com._1c.g5.v8.dt.mcore"}
        fragment = {"Import-Package": STYLE + ';version="[1.0.2300,2.0.0)"'}
        self.assertEqual([], CHECK.providers(STYLE, host, {}, exporters))
        self.assertEqual(exporters[STYLE], CHECK.providers(STYLE, fragment, {}, exporters))
        fragment["Import-Package"] = STYLE + ';version="[2.0.0,3.0.0)"'
        self.assertEqual([], CHECK.providers(STYLE, fragment, {}, exporters))

    def test_required_bundle_only_exposes_exports_and_reexports(self):
        def bundle(name, exported, required=""):
            return {"name": name, "version": "1.0.0", "headers": {
                "Export-Package": exported, "Require-Bundle": required}}

        bundles = {
            "root": [bundle("root", "com._1c.api", 'public;visibility:=reexport,private')],
            "public": [bundle("public", "com._1c.reexported")],
            "private": [bundle("private", "com._1c.private")],
        }
        headers = {"Require-Bundle": 'root;bundle-version="[1.0.0,2.0.0)"'}
        self.assertEqual({"com._1c.api", "com._1c.reexported"}, set(CHECK.required_exports(headers, bundles)))
        self.assertEqual([], CHECK.providers("com._1c.internal", headers, bundles, {}))

    def test_optional_missing_bundles_are_allowed_but_required_missing_bundles_fail(self):
        self.assertEqual({}, CHECK.required_exports({"Require-Bundle": "absent;resolution:=optional"}, {}))
        with self.assertRaisesRegex(ValueError, "Required bundle absent"):
            CHECK.required_exports({"Require-Bundle": "absent"}, {"absent": []})


if __name__ == "__main__":
    unittest.main()
