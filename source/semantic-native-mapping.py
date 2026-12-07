"""Prepare a metadata-only native p2 repository with immutable release URLs."""
import pathlib
import sys
import xml.etree.ElementTree as ET
import zipfile

repo = pathlib.Path(sys.argv[1])
tag = sys.argv[2]
if not tag.startswith("v") or not all(c.isalnum() or c in ".-" for c in tag):
    raise ValueError("Expected versioned release tag")
artifacts = repo / "artifacts.xml"
if not artifacts.exists():
    with zipfile.ZipFile(repo / "artifacts.jar") as archive:
        artifacts.write_bytes(archive.read("artifacts.xml"))
tree = ET.parse(artifacts)
mapping = tree.getroot().find("mappings")
if mapping is None:
    raise ValueError("Missing artifact mappings")
for rule in list(mapping):
    if "classifier=osgi.bundle" in rule.attrib["filter"] or "classifier=org.eclipse.update.feature" in rule.attrib["filter"]:
        rule.set("output", f"https://github.com/DitriXNew/EDT-MCP/releases/download/{tag}/${{id}}_${{version}}.jar")
    elif "classifier=binary" in rule.attrib["filter"]:
        if any(a.attrib.get("classifier") == "binary" for a in tree.getroot().find("artifacts")):
            raise ValueError("Unexpected binary artifact in native channel")
        mapping.remove(rule)
    else:
        raise ValueError(f"Unexpected artifact mapping {rule.attrib['filter']}")
mapping.set("size", str(len(mapping)))
tree.write(artifacts, encoding="UTF-8", xml_declaration=True)
for name in ("artifacts.jar", "artifacts.xml.xz"):
    (repo / name).unlink(missing_ok=True)
index = repo / "p2.index"
lines = index.read_text(encoding="UTF-8").splitlines()
lines = [
    "artifact.repository.factory.order=artifacts.xml,\\!" if line.startswith("artifact.repository.factory.order=") else line
    for line in lines
]
index.write_text("\n".join(lines) + "\n", encoding="UTF-8")
