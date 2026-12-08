# SPDX-License-Identifier: AGPL-3.0-or-later
"""Validate native release assets; attach their p2 reference only at Pages deployment."""
import hashlib
import lzma
from pathlib import Path
import re
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile


NATIVE_URL = "https://ditrixnew.github.io/EDT-MCP/native/"
ASSET_URL = "https://github.com/DitriXNew/EDT-MCP/releases/download/"
NATIVE_ID = "com.ditrix.edt.mcp.server.semantic.native"
EXPECTED_ARTIFACTS = {
    ("org.eclipse.update.feature", NATIVE_ID),
    ("osgi.bundle", NATIVE_ID + ".win32.x86_64"),
    ("osgi.bundle", NATIVE_ID + ".linux.x86_64"),
}
METADATA_FILES = {"content.jar", "content.xml.xz", "artifacts.xml", "p2.index"}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def content_documents(directory):
    documents = {}
    for name in ("content.jar", "content.xml.xz", "content.xml"):
        path = directory / name
        if not path.exists():
            continue
        if name.endswith(".jar"):
            with zipfile.ZipFile(path) as archive:
                data = archive.read("content.xml")
        elif name.endswith(".xz"):
            data = lzma.decompress(path.read_bytes())
        else:
            data = path.read_bytes()
        documents[path] = data
    require(documents, "Missing p2 content metadata")
    roots = [ET.fromstring(data) for data in documents.values()]
    require(all(root.tag == "repository" and root.find("units") is not None for root in roots),
            "Invalid p2 content metadata")
    require(all(ET.tostring(root) == ET.tostring(roots[0]) for root in roots),
            "p2 content metadata variants disagree")
    return documents, roots[0]


def artifact_key(element):
    return tuple(element.attrib[key] for key in ("classifier", "id", "version"))


def validate_native(tag, assets, directory):
    """Extract only the expected metadata, then verify every advertised release JAR."""
    version = tag.removeprefix("v")
    require(re.fullmatch(r"v[0-9]+\.[0-9]+\.[0-9]+", tag), "Expected a product version tag")
    with zipfile.ZipFile(assets / "native-p2-metadata.zip") as archive:
        require(set(archive.namelist()) == METADATA_FILES and len(archive.namelist()) == len(METADATA_FILES),
                "Unexpected native p2 metadata ZIP inventory")
        directory.mkdir()
        for name in METADATA_FILES:
            (directory / name).write_bytes(archive.read(name))
    documents, content = content_documents(directory)
    require(content.get("type") == "org.eclipse.equinox.internal.p2.metadata.repository.LocalMetadataRepository"
            and all(b"<?metadataRepository " in data for data in documents.values()),
            "Invalid native p2 metadata repository type or processing instruction")
    artifact_data = (directory / "artifacts.xml").read_bytes()
    artifacts = ET.fromstring(artifact_data)
    require(artifacts.get("type") == "org.eclipse.equinox.p2.artifact.repository.simpleRepository",
            "Not a simple p2 artifact repository")
    require(b"<?artifactRepository " in artifact_data, "Missing p2 artifact repository processing instruction")
    index = dict(line.split("=", 1) for line in (directory / "p2.index").read_text().splitlines()
                 if line and not line.startswith("#"))
    require(index.get("version") == "1"
            and index.get("artifact.repository.factory.order") == r"artifacts.xml,\!"
            and index.get("metadata.repository.factory.order") == r"content.xml.xz,content.xml,\!",
            "Unexpected native p2 index")
    rules = artifacts.findall("./mappings/rule")
    expected_url = ASSET_URL + tag + "/${id}_${version}.jar"
    require(len(rules) == 2
            and {rule.get("filter") for rule in rules} ==
            {"(& (classifier=osgi.bundle))", "(& (classifier=org.eclipse.update.feature))"}
            and all(rule.get("output") == expected_url for rule in rules),
            "Native p2 mappings do not point to this release's immutable assets")
    entries = artifacts.findall("./artifacts/artifact")
    keys = {artifact_key(entry) for entry in entries}
    require(len(entries) == len(EXPECTED_ARTIFACTS)
            and {key[:2] for key in keys} == EXPECTED_ARTIFACTS
            and all(re.fullmatch(re.escape(version) + r"(?:\.[A-Za-z0-9_-]+)?", key[2]) for key in keys),
            "Unexpected native artifact identities or versions")
    require({artifact_key(entry) for entry in content.findall("./units/unit/artifacts/artifact")} == keys,
            "Native content and artifact metadata disagree")
    units = {unit.get("id") for unit in content.findall("./units/unit")}
    require({NATIVE_ID + suffix for suffix in (".feature.group", ".feature.jar", ".win32.x86_64",
                                               ".linux.x86_64")} <= units,
            "Missing native installable units")
    for entry in entries:
        _, ident, artifact_version = artifact_key(entry)
        jar = assets / f"{ident}_{artifact_version}.jar"
        properties = {p.get("name"): p.get("value") for p in entry.findall("./properties/property")}
        require(jar.is_file(), f"Missing release asset: {jar.name}")
        require(jar.stat().st_size == int(properties["download.size"]), f"Wrong asset size: {jar.name}")
        with jar.open("rb") as stream:
            digest = hashlib.file_digest(stream, "sha256").hexdigest()
        require(digest == properties["download.checksum.sha-256"], f"Wrong asset SHA-256: {jar.name}")
    print(f"Verified native p2 metadata and {len(entries)} release assets for {tag}")


def native_reference(element):
    return any(element.get(key, "").rstrip("/") in (NATIVE_URL.rstrip("/"), "native", "./native")
               for key in ("uri", "url"))


def verify_ordinary(site):
    _, root = content_documents(site)
    require(not any(native_reference(entry) for entry in root.findall("./references/repository")),
            "Ordinary release ZIP must not reference native/")
    require(not (site / "native").exists(), "Native site in ordinary release ZIP")
    print("Verified ordinary p2 metadata has no native repository reference")


def write_empty_native(directory):
    """Keep the URL loadable for clients that discovered an earlier native site."""
    directory.mkdir()
    (directory / "content.xml").write_text(
        "<?xml version='1.0' encoding='UTF-8'?>\n"
        "<?metadataRepository version='1.2.0'?>\n"
        '<repository name="EDT MCP native (empty)" '
        'type="org.eclipse.equinox.internal.p2.metadata.repository.LocalMetadataRepository" version="1">\n'
        '  <properties size="0"/>\n'
        '  <units size="0"/>\n'
        '</repository>\n', encoding="utf-8")
    (directory / "artifacts.xml").write_text(
        "<?xml version='1.0' encoding='UTF-8'?>\n"
        "<?artifactRepository version='1.1.0'?>\n"
        '<repository name="EDT MCP native (empty)" '
        'type="org.eclipse.equinox.p2.artifact.repository.simpleRepository" version="1">\n'
        '  <properties size="0"/>\n'
        '  <mappings size="0"/>\n'
        '  <artifacts size="0"/>\n'
        '</repository>\n', encoding="utf-8")
    (directory / "p2.index").write_text(
        "version=1\nartifact.repository.factory.order=artifacts.xml,\\!\n"
        "metadata.repository.factory.order=content.xml,\\!\n", encoding="utf-8")


def attach_reference(site, assets, tag):
    documents, root = content_documents(site)
    references = root.find("references")
    existing = [] if references is None else [entry for entry in references if native_reference(entry)]
    require(not (site / "native").exists(), "Ordinary release must not contain an embedded native site")
    if not (assets / "native-p2-metadata.zip").is_file():
        require(not existing, "Ordinary repository references native/ but native release metadata is missing")
        write_empty_native(site / "native")
        print(f"No native assets for {tag}; published empty native p2 repository, ordinary p2 metadata unchanged")
        return

    # Validate into a temporary sibling, not a publishable native directory.
    with tempfile.TemporaryDirectory(dir=site.parent) as scratch:
        native = Path(scratch) / "native"
        validate_native(tag, assets, native)
        # Match Equinox MetadataRepositoryIO.Writer: enabled metadata (0) and
        # artifact (1) references in a references element before units.
        if references is None:
            references = ET.Element("references")
            root.insert(list(root).index(root.find("units")), references)
        for entry in existing:
            references.remove(entry)
        for kind in ("0", "1"):
            ET.SubElement(references, "repository", uri=NATIVE_URL, url=NATIVE_URL, type=kind, options="1")
        references.set("size", str(len(references)))
        # Retain the p2 metadata-version PI (ElementTree drops top-level PIs).
        original = next(iter(documents.values()))
        pi = re.search(br"<\?metadataRepository [^?]+\?>", original)
        require(pi, "Missing p2 metadata repository processing instruction")
        updated = b"<?xml version='1.0' encoding='UTF-8'?>\n" + pi.group() + b"\n" + ET.tostring(root, encoding="utf-8")
        for path in documents:
            if path.suffix == ".jar":
                with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as archive:
                    archive.writestr("content.xml", updated)
            elif path.suffix == ".xz":
                path.write_bytes(lzma.compress(updated))
            else:
                path.write_bytes(updated)
        native.rename(site / "native")
    print(f"Attached verified native channel for {tag}")


def main():
    command, *args = sys.argv[1:]
    if command == "ordinary" and len(args) == 1:
        verify_ordinary(Path(args[0]))
    elif command == "verify" and len(args) == 2:
        tag, assets = args
        with tempfile.TemporaryDirectory() as scratch:
            validate_native(tag, Path(assets), Path(scratch) / "native")
    elif command == "deploy" and len(args) == 3:
        tag, assets, site = args
        attach_reference(Path(site), Path(assets), tag)
    else:
        raise ValueError("Usage: semantic-native-site.py ordinary SITE | verify TAG ASSETS | deploy TAG ASSETS SITE")


if __name__ == "__main__":
    main()
