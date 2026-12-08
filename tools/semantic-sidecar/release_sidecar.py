# SPDX-License-Identifier: AGPL-3.0-or-later
"""Verify CI sidecar archives and pins; only explicitly create a draft release."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess

ROOT = Path(__file__).resolve().parents[2]
STORE = "mcp/bundles/com.ditrix.edt.mcp.server.semantic/src/com/ditrix/edt/mcp/server/semantic/SidecarStore.java"
ASSETS = ("rcore-sidecar-windows-x86_64.zip", "rcore-sidecar-linux-x86_64.tar.gz")
REPO = "DitriXNew/EDT-MCP"


def stage(directory):
    rows, paths = [], []
    for name in ASSETS:
        matches = list(directory.rglob(name))
        if len(matches) != 1:
            raise ValueError(f"Expected exactly one {name}")
        path = matches[0]
        checksum = path.with_name(name + ".sha256")
        with path.open("rb") as file:
            sha = hashlib.file_digest(file, "sha256").hexdigest()
        if checksum.read_text(encoding="ascii").strip() != f"{sha}  {name}":
            raise ValueError(f"Checksum mismatch: {name}")
        rows.append((name, path.stat().st_size, sha))
        paths.extend((path, checksum))
    return rows, paths


def java_rows(rows):
    return ",\n".join(f'        new ModelStore.Asset("{name}", {size}, "{sha}")' for name, size, sha in rows)


def check_java(rows, tag, target):
    text = subprocess.run(["git", "show", f"{target}:{STORE}"], cwd=ROOT,
                          check=True, capture_output=True, encoding="utf-8").stdout
    tags = re.findall(r'(?m)^\s*static final String SIDECAR_RELEASE_TAG\s*=\s*"([^"]+)";', text)
    if tags != [tag]:
        raise ValueError(f"SidecarStore in {target} does not pin {tag}")
    versions = re.findall(r'(?m)^\s*static final String VERSION\s*=\s*"([^"]+)";', text)
    if versions != [tag.removeprefix("semantic-sidecar-rcore-")]:
        raise ValueError(f"SidecarStore version directory differs from {tag}")
    block = text.split("ASSETS = List.of(", 1)[1].split(");", 1)[0]
    expected = [(name, int(size), sha) for name, size, sha in re.findall(
        r'new ModelStore.Asset\("([^"]+)",\s*(\d+),\s*"([0-9a-f]{64})"\)', block)]
    if expected != rows or block.count("new ModelStore.Asset(") != len(rows):
        raise ValueError("CI archives differ from SidecarStore.ASSETS")
    print(f"Exact SidecarStore pins match {target}")


def verify_published(tag, rows):
    def gh_json(*args):
        return json.loads(subprocess.run(["gh", *args], check=True, capture_output=True,
                                         encoding="utf-8").stdout)
    release = gh_json("api", f"repos/{REPO}/releases/tags/{tag}")
    if release["tag_name"] != tag or release["draft"]:
        raise ValueError(f"Publish {tag} before shipping the pins")
    assets = {a["name"]: a for a in release["assets"]}
    for name, size, sha in rows:
        asset = assets.get(name, {})
        if asset.get("size") != size or asset.get("digest") != "sha256:" + sha:
            raise ValueError(f"Published asset does not match pin: {name}")
    latest = gh_json("api", f"repos/{REPO}/releases/latest")
    if latest["tag_name"] == tag:
        raise ValueError(f"{tag} must not be marked latest")


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("artifacts", type=Path)
    p.add_argument("--version", default="0.1.0")
    p.add_argument("--target", help="explicit EDT-MCP commit SHA")
    mode = p.add_mutually_exclusive_group(required=True)
    mode.add_argument("--dry-run", action="store_true")
    mode.add_argument("--create-draft", action="store_true")
    mode.add_argument("--verify-published", action="store_true")
    args = p.parse_args()
    if not re.fullmatch(r"(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)", args.version):
        p.error("version must be major.minor.patch")
    if (args.target or not args.dry_run) and not re.fullmatch(r"[0-9a-fA-F]{40}", args.target or ""):
        p.error("--target requires an explicit commit SHA")
    tag = f"semantic-sidecar-rcore-{args.version}"
    rows, paths = stage(args.artifacts)
    print("SidecarStore.ASSETS entries:\n" + java_rows(rows))
    if args.target:
        check_java(rows, tag, args.target)
    if args.create_draft:
        subprocess.run(["gh", "release", "create", tag, "--repo", REPO, "--draft",
                        "--latest=false", "--target", args.target, "--title", f"Embedding sidecar {args.version}",
                        "--notes", "Pinned Windows DirectML and Linux CPU sidecar archives.",
                        *(str(path) for path in paths)], check=True)
    elif args.verify_published:
        verify_published(tag, rows)


if __name__ == "__main__":
    main()
