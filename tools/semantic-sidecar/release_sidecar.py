# SPDX-License-Identifier: AGPL-3.0-or-later
"""Verify CI sidecar archives and pins; only explicitly create a draft release."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tarfile
import zipfile

ROOT = Path(__file__).resolve().parents[2]
STORE = "mcp/bundles/com.ditrix.edt.mcp.server.semantic/src/com/ditrix/edt/mcp/server/semantic/SidecarStore.java"
ASSETS = ("rcore-sidecar-windows-x86_64.zip", "rcore-sidecar-linux-x86_64.tar.gz")
REPO = "DitriXNew/EDT-MCP"


def build_info(path):
    # Read only the bounded, regular root entry; never extract an archive here.
    if path.suffix == ".zip":
        with zipfile.ZipFile(path) as archive:
            entries = [e for e in archive.infolist() if e.filename == "BUILD-INFO"]
            if len(entries) != 1 or entries[0].is_dir() or entries[0].file_size > 4096:
                raise ValueError(f"Missing or invalid BUILD-INFO: {path.name}")
            data = archive.read(entries[0])
    else:
        with tarfile.open(path, "r:gz") as archive:
            entries = [e for e in archive if e.name == "BUILD-INFO"]
            if len(entries) != 1 or not entries[0].isfile() or entries[0].size > 4096:
                raise ValueError(f"Missing or invalid BUILD-INFO: {path.name}")
            with archive.extractfile(entries[0]) as source:
                data = source.read()
    lines = data.decode("ascii").splitlines()
    if len(lines) != 3 or not all("=" in line for line in lines):
        raise ValueError(f"Invalid BUILD-INFO: {path.name}")
    info = dict(line.split("=", 1) for line in lines)
    if (set(info) != {"commit", "workflow_run_id", "ort_version"}
            or not re.fullmatch(r"[0-9a-f]{40}", info["commit"])
            or not re.fullmatch(r"[1-9][0-9]*", info["workflow_run_id"])
            or not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", info["ort_version"])):
        raise ValueError(f"Invalid BUILD-INFO: {path.name}")
    return info


def stage(directory, target=None):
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
        info = build_info(path)
        print(f"{name} BUILD-INFO: {json.dumps(info, sort_keys=True)}")
        if target and info["commit"] != target.lower():
            raise ValueError(f"BUILD-INFO commit differs from --target: {name}")
        rows.append((name, path.stat().st_size, sha))
        paths.extend((path, checksum))
    return rows, paths


def java_rows(rows):
    return ",\n".join(f'        new ModelStore.Asset("{name}", {size}, "{sha}")' for name, size, sha in rows)


def check_java(rows, tag, pins, target):
    ancestry = subprocess.run(["git", "merge-base", "--is-ancestor", target.lower(), pins],
                              cwd=ROOT, capture_output=True, encoding="utf-8")
    if ancestry.returncode != 0:
        shallow = subprocess.run(["git", "rev-parse", "--is-shallow-repository"],
                                 cwd=ROOT, capture_output=True, encoding="utf-8")
        hint = "; shallow clone: run git fetch --unshallow and retry" if (
            shallow.returncode == 0 and shallow.stdout.strip() == "true") else ""
        stderr = ancestry.stderr.strip()
        if ancestry.returncode != 1:
            raise ValueError(f"git merge-base --is-ancestor failed (exit {ancestry.returncode}): "
                             f"{stderr}{hint}")
        if hint:
            raise ValueError(f"Cannot establish ancestry of {target} and {pins}{hint}"
                             + (f"; git stderr: {stderr}" if stderr else ""))
        raise ValueError(f"Build commit {target} must be an ancestor of pins commit {pins}; "
                         "use artifacts from a push or workflow_dispatch run"
                         + (f"; git stderr: {stderr}" if stderr else ""))
    branches = subprocess.run(["git", "for-each-ref", "--contains", target.lower(), "--format=%(refname)",
                               "refs/heads", "refs/remotes"], cwd=ROOT, capture_output=True,
                              encoding="utf-8", check=True)
    if not branches.stdout.strip():
        raise ValueError(f"Build commit {target} is not reachable from any branch; "
                         "use artifacts from a push or workflow_dispatch run, not a pull_request merge commit")
    text = subprocess.run(["git", "show", f"{pins}:{STORE}"], cwd=ROOT,
                          check=True, capture_output=True, encoding="utf-8").stdout
    tags = re.findall(r'(?m)^\s*static final String SIDECAR_RELEASE_TAG\s*=\s*"([^"]+)";', text)
    if tags != [tag]:
        raise ValueError(f"SidecarStore in {pins} does not pin {tag}")
    versions = re.findall(r'(?m)^\s*static final String VERSION\s*=\s*"([^"]+)";', text)
    if versions != [tag.removeprefix("semantic-sidecar-rcore-")]:
        raise ValueError(f"SidecarStore version directory differs from {tag}")
    commits = re.findall(r'(?m)^\s*static final String SIDECAR_BUILD_COMMIT\s*=\s*"([^"]+)";', text)
    if commits != [target.lower()]:
        raise ValueError(f"SidecarStore in {pins} does not pin build commit {target}")
    block = text.split("ASSETS = List.of(", 1)[1].split(");", 1)[0]
    expected = [(name, int(size), sha) for name, size, sha in re.findall(
        r'new ModelStore.Asset\("([^"]+)",\s*(\d+),\s*"([0-9a-f]{64})"\)', block)]
    if expected != rows or block.count("new ModelStore.Asset(") != len(rows):
        raise ValueError("CI archives differ from SidecarStore.ASSETS")
    print(f"Exact SidecarStore pins at {pins} match build {target}")


def verify_published(tag, rows, target):
    def gh_json(*args):
        return json.loads(subprocess.run(["gh", *args], check=True, capture_output=True,
                                         encoding="utf-8").stdout)
    release = gh_json("api", f"repos/{REPO}/releases/tags/{tag}")
    if release["tag_name"] != tag or release["draft"]:
        raise ValueError(f"Publish {tag} before shipping the pins")
    if release.get("target_commitish") != target.lower():
        raise ValueError(f"Published release target_commitish differs from pinned build commit: {tag}")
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
    p.add_argument("--target", help="explicit EDT-MCP build commit SHA (from BUILD-INFO)")
    p.add_argument("--pins-commit", default="HEAD", help="commit containing SidecarStore pins (default HEAD)")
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
    rows, paths = stage(args.artifacts, args.target)
    print("SidecarStore.ASSETS entries:\n" + java_rows(rows))
    if args.target:
        check_java(rows, tag, args.pins_commit, args.target)
    if args.create_draft:
        subprocess.run(["gh", "release", "create", tag, "--repo", REPO, "--draft",
                        "--latest=false", "--target", args.target.lower(), "--title", f"Embedding sidecar {args.version}",
                        "--notes", "Pinned Windows DirectML and Linux CPU sidecar archives.",
                        *(str(path) for path in paths)], check=True)
    elif args.verify_published:
        verify_published(tag, rows, args.target)


if __name__ == "__main__":
    main()
