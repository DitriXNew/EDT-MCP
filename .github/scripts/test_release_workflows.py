# SPDX-License-Identifier: AGPL-3.0-or-later
"""Offline release/deployment contracts, using the real scripts and p2 ZIP shapes."""
import hashlib
import json
import lzma
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "source/semantic-native-site.py"
SELECT = ROOT / ".github/scripts/select-product-release.sh"
TAG = "v1.2.3"
URL = "https://ditrixnew.github.io/EDT-MCP/native/"
NATIVE = "com.ditrix.edt.mcp.server.semantic.native"
HEADER = b"<?xml version='1.0' encoding='UTF-8'?>\n<?metadataRepository version='1.2.0'?>\n"


def write_content(directory, root):
    content = HEADER + ET.tostring(root)
    with zipfile.ZipFile(directory / "content.jar", "w") as jar:
        jar.writestr("content.xml", content)
    (directory / "content.xml.xz").write_bytes(lzma.compress(content))


def read_content(directory):
    with zipfile.ZipFile(directory / "content.jar") as jar:
        data = jar.read("content.xml")
    assert data == lzma.decompress((directory / "content.xml.xz").read_bytes())
    return ET.fromstring(data)


class NativeSiteTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.site = self.root / "_site"
        self.site.mkdir()
        self.assets = self.root / "assets"
        self.assets.mkdir()
        self.ordinary = ET.fromstring('<repository><units size="1"><unit id="ordinary"/></units></repository>')
        write_content(self.site, self.ordinary)

    def build_native(self):
        metadata = self.root / "metadata"
        metadata.mkdir()
        content = ET.fromstring('<repository type="org.eclipse.equinox.internal.p2.metadata.repository.LocalMetadataRepository"><units/></repository>')
        units = content.find("units")
        artifact_repository = ET.Element("repository", type="org.eclipse.equinox.p2.artifact.repository.simpleRepository")
        mappings = ET.SubElement(artifact_repository, "mappings", size="2")
        base = "https://github.com/DitriXNew/EDT-MCP/releases/download/" + TAG + "/${id}_${version}.jar"
        for classifier in ("osgi.bundle", "org.eclipse.update.feature"):
            ET.SubElement(mappings, "rule", filter=f"(& (classifier={classifier}))", output=base)
        artifacts = ET.SubElement(artifact_repository, "artifacts", size="3")
        for suffix, classifier in (("", "org.eclipse.update.feature"), (".win32.x86_64", "osgi.bundle"),
                                   (".linux.x86_64", "osgi.bundle")):
            ident = NATIVE + suffix
            key = dict(id=ident, version="1.2.3.20260101", classifier=classifier)
            jar = self.assets / f"{ident}_{key['version']}.jar"
            with zipfile.ZipFile(jar, "w") as archive:
                archive.writestr("payload", ident)
            unit = ET.SubElement(units, "unit", id=ident if suffix else ident + ".feature.jar",
                                 version=key["version"])
            ET.SubElement(ET.SubElement(unit, "artifacts", size="1"), "artifact", **key)
            props = ET.SubElement(ET.SubElement(artifacts, "artifact", **key), "properties", size="2")
            ET.SubElement(props, "property", name="download.size", value=str(jar.stat().st_size))
            ET.SubElement(props, "property", name="download.checksum.sha-256",
                          value=hashlib.sha256(jar.read_bytes()).hexdigest())
        ET.SubElement(units, "unit", id=NATIVE + ".feature.group", version="1.2.3.20260101")
        write_content(metadata, content)
        (metadata / "artifacts.xml").write_bytes(b"<?xml version='1.0' encoding='UTF-8'?>\n"
            b"<?artifactRepository version='1.1.0'?>\n" + ET.tostring(artifact_repository))
        (metadata / "p2.index").write_text("version=1\nartifact.repository.factory.order=artifacts.xml,\\!\n"
            "metadata.repository.factory.order=content.xml.xz,content.xml,\\!\n", encoding="utf-8")
        self.pack_native(metadata)
        return metadata

    def pack_native(self, metadata):
        with zipfile.ZipFile(self.assets / "native-p2-metadata.zip", "w") as archive:
            for path in metadata.iterdir():
                archive.write(path, path.name)

    def invoke(self, command="deploy", tag=TAG):
        args = [sys.executable, "-I", str(SCRIPT), command, tag, str(self.assets)]
        if command == "deploy":
            args.append(str(self.site))
        return subprocess.run(args, capture_output=True, text=True)

    def test_native_success_attaches_metadata_and_artifact_references(self):
        self.build_native()
        self.assertEqual(self.invoke("verify").returncode, 0)
        result = self.invoke()
        self.assertEqual(result.returncode, 0, result.stderr)
        root = read_content(self.site)
        refs = root.findall("./references/repository")
        self.assertEqual({(r.get("uri"), r.get("type"), r.get("options")) for r in refs},
                         {(URL, "0", "1"), (URL, "1", "1")})
        self.assertEqual(ET.tostring(root.find("units")), ET.tostring(self.ordinary.find("units")))
        self.assertEqual({p.name for p in (self.site / "native").iterdir()},
            {"content.jar", "content.xml.xz", "p2.index", "artifacts.xml"})

    def test_native_disappears_between_releases_but_repository_url_stays_loadable(self):
        # Release N advertised native; EDT now remembers the native URL.
        self.build_native()
        result = self.invoke()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue(read_content(self.site).findall("./references/repository"))
        previous = self.site.rename(self.root / "previous")
        self.assertTrue((previous / "native" / "content.jar").is_file())

        # Pages replaces the whole site with release N+1's ordinary archive.
        self.site.mkdir()
        write_content(self.site, self.ordinary)
        self.assets.rename(self.root / "previous-assets")
        self.assets.mkdir()
        original = {p.name: p.read_bytes() for p in self.site.iterdir()}
        preflight = subprocess.run([sys.executable, "-I", str(SCRIPT), "ordinary", str(self.site)],
                                   capture_output=True, text=True)
        self.assertEqual(preflight.returncode, 0, preflight.stderr)
        result = self.invoke(tag="v1.2.4")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual({p.name: p.read_bytes() for p in self.site.iterdir() if p.is_file()}, original)
        self.assertIsNone(read_content(self.site).find("references"))
        native = self.site / "native"
        self.assertTrue(native.is_dir(), "Previously discovered native/ URL must still exist")
        self.assertEqual({p.name for p in native.iterdir()}, {"content.xml", "artifacts.xml", "p2.index"})
        for filename, pi, repository_type, entries in (
            ("content.xml", "<?metadataRepository version='1.2.0'?>",
             "org.eclipse.equinox.internal.p2.metadata.repository.LocalMetadataRepository", "units"),
            ("artifacts.xml", "<?artifactRepository version='1.1.0'?>",
             "org.eclipse.equinox.p2.artifact.repository.simpleRepository", "artifacts"),
        ):
            data = (native / filename).read_text(encoding="utf-8")
            self.assertIn(pi, data)
            root = ET.fromstring(data)
            self.assertEqual(root.tag, "repository")
            self.assertEqual(root.get("type"), repository_type)
            self.assertEqual(root.get("version"), "1")
            self.assertIsNone(root.find("references"))
            self.assertIsNone(root.find("children"))
            self.assertEqual(root.find(entries).get("size"), "0")
            self.assertEqual(len(root.find(entries)), 0)
        self.assertEqual((native / "p2.index").read_text(encoding="utf-8").splitlines(),
                         ["version=1", r"artifact.repository.factory.order=artifacts.xml,\!",
                          r"metadata.repository.factory.order=content.xml,\!"])

    def test_legacy_reference_without_metadata_fails(self):
        refs = ET.SubElement(self.ordinary, "references", size="1")
        ET.SubElement(refs, "repository", uri=URL, type="0", options="1")
        write_content(self.site, self.ordinary)
        preflight = subprocess.run([sys.executable, "-I", str(SCRIPT), "ordinary", str(self.site)],
                                   capture_output=True, text=True)
        self.assertNotEqual(preflight.returncode, 0)
        self.assertIn("must not reference native/", preflight.stderr)
        result = self.invoke()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("native release metadata is missing", result.stderr)
        self.assertFalse((self.site / "native").exists())

    def test_missing_or_corrupt_asset_blocks_deployment(self):
        self.build_native()
        jar = next(self.assets.glob("*.jar"))
        data = jar.read_bytes()
        jar.unlink()
        result = self.invoke()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Missing release asset", result.stderr)
        jar.write_bytes(bytes([data[0] ^ 1]) + data[1:])
        result = self.invoke()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Wrong asset SHA-256", result.stderr)
        self.assertFalse((self.site / "native").exists())
        self.assertIsNone(read_content(self.site).find("references"))

    def test_wrong_tag_mapping_is_rejected(self):
        self.build_native()
        result = self.invoke(tag="v9.9.9")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("immutable assets", result.stderr)
        self.assertFalse((self.site / "native").exists())

    def test_bad_metadata_zip_is_rejected(self):
        self.build_native()
        (self.assets / "native-p2-metadata.zip").write_bytes(b"broken")
        self.assertNotEqual(self.invoke().returncode, 0)
        self.assertFalse((self.site / "native").exists())


class ReleaseSelectionTests(unittest.TestCase):
    @staticmethod
    def release(tag, draft=False, prerelease=False):
        return {"tag_name": tag, "draft": draft, "prerelease": prerelease}

    def select(self, pages, gh_exit=0):
        # Real gh --paginate emits sequential JSON arrays, not one combined array.
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp)
            fixture = path / "pages"
            fixture.write_text("\n".join(json.dumps(page) for page in pages), encoding="utf-8")
            fake = path / "gh"
            fake.write_text('#!/usr/bin/env bash\n'
                            'touch "$(dirname "$FIXTURE")/invoked"\n'
                            'cat "$FIXTURE"\n'
                            'if [[ "$GH_EXIT" != 0 ]]; then echo "simulated pagination failure" >&2; fi\n'
                            'exit "$GH_EXIT"\n', encoding="utf-8", newline="\n")
            fake.chmod(0o755)
            # Git Bash does not normalize Windows paths supplied in environment
            # variables. Convert before dirname/PATH, and verify the fake gh is
            # selected so offline tests can never accidentally call live GitHub.
            env = dict(os.environ, FIXTURE=str(fixture), GH_EXIT=str(gh_exit),
                       GITHUB_REPOSITORY="test/repo")
            result = subprocess.run(["bash", "-c",
                'set -e; if command -v cygpath >/dev/null; then '
                'export FIXTURE="$(cygpath -u "$FIXTURE")"; fi; '
                'export PATH="$(dirname "$FIXTURE"):$PATH"; '
                'test "$(command -v gh)" = "$(dirname "$FIXTURE")/gh"; bash "$1"', "_", str(SELECT)],
                env=env, capture_output=True, text=True)
            self.assertTrue((path / "invoked").is_file(), f"Fake gh was not invoked: {result.stderr}")
            return result

    def test_pagination_ignores_newest_model_and_drafts(self):
        result = self.select([[self.release("semantic-model-1.0.0"), self.release("v9.9.9", draft=True)],
                              [self.release("v1.0.0"), self.release("v2.3.4")]])
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), "v2.3.4")

    def test_highest_stable_version_across_pages(self):
        result = self.select([[self.release("v2.9.9"), self.release("v99.0.0", prerelease=True),
                               self.release("v100.0.0-rc1"), self.release("vbroken"),
                               self.release("v99.02.3"), self.release("v99.0"),
                               self.release("v99.0.0\n")],
                              [self.release("v.2.10.0"), self.release("v2.9.100")]])
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), "v.2.10.0")

    def test_version_components_are_compared_without_rounding(self):
        result = self.select([[self.release("v9007199254740992.0.0"),
                               self.release("v9007199254740993.0.0")]])
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), "v9007199254740993.0.0")

    def test_empty_or_nonproduct_fails(self):
        for pages in ([[]], [[self.release("semantic-model-1.0.0")]],
                      [[self.release("v9.9.9", draft=True)]],
                      [[self.release("v9.9.9", prerelease=True)]],
                      [[self.release("v9.9"), {"tag_name": "v1.2.3", "draft": False}]]):
            with self.subTest(pages=pages):
                result = self.select(pages)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("No published EDT-MCP product release found", result.stderr)

    def test_failed_pagination_cannot_select_from_partial_data(self):
        result = self.select([[self.release("v1.2.3")]], gh_exit=1)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(result.stdout, "")
        self.assertIn("simulated pagination failure", result.stderr)
        self.assertIn("Failed to fetch all GitHub release pages", result.stderr)


if __name__ == "__main__":
    unittest.main()
