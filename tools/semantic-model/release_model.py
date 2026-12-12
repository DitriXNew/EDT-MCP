# SPDX-License-Identifier: AGPL-3.0-or-later
"""Stage immutable USER2 release files; create a draft only on explicit request."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess

HERE = Path(__file__).resolve().parent
INT8_NOTICE = b"applying rowwise int8 quantization"
FP16_NOTICE = b"converting its FP32 weights to float16"
ROOT = HERE.parents[1]
ASSETS = {
    "model-int8.onnx": "model-int8.onnx",
    "tokenizer.json": "tokenizer.json",
    "tokenizer_config.json": "tokenizer_config.json",
    "special_tokens_map.json": "special_tokens_map.json",
    "config.json": "config.json",
    "modules.json": "modules.json",
    "1_Pooling/config.json": "1_Pooling-config.json",
}
# The GPU (DirectML) release swaps the graph and shares every other file with the int8 release.
GPU_ASSETS = {("model-fp16.onnx" if name == "model-int8.onnx" else name): flat for name, flat in ASSETS.items()}
GPU_ASSETS["model-fp16.onnx"] = "model-fp16.onnx"
VARIANTS = {"int8": ASSETS, "fp16": GPU_ASSETS}
SOURCE = "PruhaNLP/USER2-1C-code"
MODEL_STORE = "mcp/bundles/com.ditrix.edt.mcp.server.semantic/src/com/ditrix/edt/mcp/server/semantic/ModelStore.java"


def sha256(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


def java_rows(rows):
    return ",\n".join(
        f'        new Asset({("MODEL" if name == "model-int8.onnx" else json.dumps(name))}, {size}, "{sha}")'
        for name, size, sha in rows)


def check_java(rows, tag, target=None, variant="int8"):
    if target:
        text = subprocess.run(
            ["git", "show", f"{target}:{MODEL_STORE}"], cwd=ROOT,
            check=True, capture_output=True, encoding="utf-8").stdout
    else:
        text = (ROOT / MODEL_STORE).read_text(encoding="utf-8")
    source = target or "working tree"
    prefix = "GPU_" if variant == "fp16" else ""
    tags = re.findall(r'(?m)^\s*static final String (?:UNPUBLISHED_)?' + prefix + r'MODEL_RELEASE_TAG\s*=\s*"([^"]+)";', text)
    if len(tags) != 1:
        raise ValueError(f"Cannot resolve ModelStore release-tag constant in {source}")
    if tags[0] != tag:
        raise ValueError(f"ModelStore in {source} pins {tags[0]!r}, but requested release tag is {tag!r}")
    block = text.split("ASSETS = List.of(", 1)[1].split(");", 1)[0]
    model = re.search(r'Static final String MODEL\s*=\s*"([^"]+)";', text, re.IGNORECASE)
    if model is None:
        raise ValueError("Cannot resolve ModelStore.MODEL")
    expected = [(name or model.group(1), int(size), sha) for name, size, sha in
                re.findall(r'new Asset\((?:"([^"]+)"|MODEL),\s*(\d+),\s*"([0-9a-f]{64})"\)', block)]
    count = block.count("new Asset(")
    if variant == "fp16":
        gpu = re.findall(r'static final Asset GPU_MODEL_ASSET\s*=\s*new Asset\(GPU_MODEL,\s*(\d+),\s*"([0-9a-f]{64})"\)', text)
        gpu_name = re.search(r'static final String GPU_MODEL\s*=\s*"([^"]+)";', text)
        if len(gpu) != 1 or gpu_name is None:
            raise ValueError("Cannot resolve ModelStore.GPU_MODEL_ASSET")
        # The pinned graph must also be the one GPU_ASSETS ships, beside the shared int8 rows.
        # Comments are dropped so only the active declaration counts (string literals here hold no "/*" or "//" before it).
        code = re.sub(r'/\*.*?\*/|(?<!:)//[^\n]*', '', text, flags=re.S)
        if len(re.findall(r'\bGPU_ASSETS\s*=', code)) != 1 or re.search(
                r'static final List<Asset> GPU_ASSETS\s*=\s*java\.util\.stream\.Stream\.concat\(\s*'
                r'java\.util\.stream\.Stream\.of\(GPU_MODEL_ASSET\),\s*'
                r'ASSETS\.stream\(\)\.filter\(a -> !a\.name\(\)\.equals\(MODEL\)\)\)\.toList\(\);', code) is None:
            raise ValueError("ModelStore.GPU_ASSETS is not GPU_MODEL_ASSET plus the shared ASSETS rows")
        expected = [(gpu_name.group(1), int(gpu[0][0]), gpu[0][1])] + [r for r in expected if r[0] != model.group(1)]
    if expected != rows or count != len(rows):
        raise ValueError("Staged size/SHA-256 table differs from ModelStore.ASSETS")
    print(f"Exact ModelStore release tag and ASSETS match in {source} (all seven entries).")


def stage(model, output, version, compare_java, target=None, variant="int8"):
    assets = VARIANTS[variant]
    tag = f"semantic-model-user2-1c-onnx-{variant}-{version}"
    manifest = json.loads((model / "export_manifest.json").read_text(encoding="utf-8"))
    revision = manifest["revision"]
    if manifest["source"] != SOURCE or not re.fullmatch(r"[0-9a-f]{40}", revision):
        raise ValueError("Expected a pinned USER2 source revision")
    if manifest["opset"] != 17 or not manifest["quantization"].startswith("rowwise symmetric U8"):
        raise ValueError("Expected the rowwise int8 export manifest")
    if variant == "fp16" and not manifest.get("fp16", "").startswith("model-fp16.onnx"):
        raise ValueError("Expected an export manifest with the fp16 graph (export_modernbert.py --fp16)")
    rows = []
    for name in assets:
        path = model / name
        size, sha = path.stat().st_size, sha256(path)
        if manifest["files"][name] != {"size": size, "sha256": sha}:
            raise ValueError(f"Export manifest mismatch: {name}")
        rows.append((name, size, sha))
    print("ModelStore.ASSETS entries:\n" + java_rows(rows))
    if compare_java:
        check_java(rows, tag, target, variant)
    output.mkdir(parents=True, exist_ok=False)
    files = []
    for name, size, sha in rows:
        dest = output / assets[name]
        shutil.copyfile(model / name, dest)
        if dest.stat().st_size != size or sha256(dest) != sha:
            raise ValueError(f"Staged file mismatch: {dest}")
        files.append(dest)
    for name in ("LICENSE", "NOTICE"):
        dest = output / name
        shutil.copyfile(HERE / name, dest)
        files.append(dest)
    if variant == "fp16":
        # The fp16 graph is converted from FP32, not quantized.
        notice = (output / "NOTICE").read_bytes()
        if notice.count(INT8_NOTICE) != 1:
            raise ValueError("NOTICE no longer describes the int8 conversion; update the fp16 wording in release_model.py")
        (output / "NOTICE").write_bytes(notice.replace(INT8_NOTICE, FP16_NOTICE))
    dest = output / "export_manifest.json"
    shutil.copyfile(model / dest.name, dest)
    files.append(dest)
    checksums = output / "SHA256SUMS"
    # LF on every OS: `sha256sum -c` reads a CR as part of the file name.
    checksums.write_text("".join(f"{sha256(f)}  {f.name}\n" for f in files), encoding="utf-8", newline="\n")
    files.append(checksums)
    notes = output / "release-notes.md"
    table = "\n".join(f"| {name} | {assets[name]} | {size} | {sha} |" for name, size, sha in rows)
    packages = ", ".join(f"{k}=={v}" for k, v in manifest["packages"].items())
    title = release_title(variant, version)
    conversion = f"Conversion: {manifest['fp16']}" if variant == "fp16" else f"Quantization: {manifest['quantization']}"
    graph = ("A machine whose device setting selects a GPU (DirectML) uses the FP16 graph for indexing\nand for "
             "its CPU queries alike. It shares the tokenizer and configs with the rowwise int8\nrelease, which "
             "CPU-only machines use."
             if variant == "fp16" else "Rowwise int8 is selected for\nmodel size, not a promised speedup.")
    notes.write_text(f"""# {title}

Base model: [{SOURCE}](https://huggingface.co/{SOURCE}/tree/{revision})
(revision `{revision}`). Apache-2.0; see the LICENSE and NOTICE assets.

Export: `python native/embed-sidecar/tools/export_modernbert.py <snapshot> <output> --source-id {SOURCE} --revision {revision}{" --fp16" if variant == "fp16" else ""}`
using opset 17 and local-only snapshot files. {conversion}.
Export packages: {packages}. See the export_manifest.json asset and the repository's
tools/semantic-model/requirements.txt for the recipe. {graph}

| Local model path | Release asset | Bytes | SHA-256 |
|---|---|---:|---|
{table}

The pooling asset is flat on GitHub; restore it to `1_Pooling/config.json`.
""", encoding="utf-8", newline="\n")
    return tag, notes, files


def release_title(variant, version):
    return f"USER2-1C ONNX {'fp16' if variant == 'fp16' else 'rowwise int8'} {version}"


def verify_published(tag):
    """Read-only check after the authorized operator publishes the model."""
    def gh_json(*args):
        return json.loads(subprocess.run(["gh", *args], check=True, capture_output=True,
                                         encoding="utf-8").stdout)

    model = gh_json("release", "view", tag, "--repo", "DitriXNew/EDT-MCP",
                    "--json", "tagName,isDraft")
    if model["tagName"] != tag or model["isDraft"]:
        raise ValueError(f"Publish {tag} before shipping a product that pins it")
    latest = gh_json("api", "repos/DitriXNew/EDT-MCP/releases/latest")
    if latest["tag_name"] == tag:
        raise ValueError(f"{tag} is marked latest; use gh release edit {tag} --latest=false")
    print(f"Verified published model {tag}; latest release is {latest['tag_name']}.")


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("model_dir", type=Path)
    p.add_argument("stage_dir", type=Path, help="must not already exist")
    p.add_argument("--version", default="1.0.0")
    p.add_argument("--variant", choices=sorted(VARIANTS), default="int8",
                   help="int8 for CPU inference, fp16 for GPU (DirectML) indexing")
    p.add_argument("--check-model-store", action="store_true")
    mode = p.add_mutually_exclusive_group(required=True)
    mode.add_argument("--dry-run", action="store_true")
    mode.add_argument("--create-draft", action="store_true")
    mode.add_argument("--verify-published", action="store_true", help="stage and check the published model is not latest")
    p.add_argument("--target", help="explicit EDT-MCP commit SHA for the draft tag")
    args = p.parse_args()
    if not re.fullmatch(r"(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)", args.version):
        p.error("version must be major.minor.patch")
    if args.create_draft and not re.fullmatch(r"[0-9a-fA-F]{40}", args.target or ""):
        p.error("--create-draft requires --target with an explicit commit SHA")
    if args.target and not re.fullmatch(r"[0-9a-fA-F]{40}", args.target):
        p.error("--target must be an explicit commit SHA")
    tag, notes, files = stage(args.model_dir, args.stage_dir, args.version,
                              args.create_draft or args.verify_published or args.check_model_store, args.target,
                              args.variant)
    print(f"Staged {len(files)} assets for {tag}")
    if args.create_draft:
        subprocess.run(["gh", "release", "create", tag, "--repo", "DitriXNew/EDT-MCP",
                        "--draft", "--latest=false", "--target", args.target, "--title",
                        release_title(args.variant, args.version), "--notes-file", str(notes),
                        *(str(file) for file in files)], check=True)
    elif args.verify_published:
        verify_published(tag)
    else:
        print("Dry run: no GitHub changes.")


if __name__ == "__main__":
    main()
