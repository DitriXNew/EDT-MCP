# Versioned USER2-1C model releases

The model is released separately from the native executable. This tooling
does not alter Java pins or publish automatically. The model license is
Apache-2.0, separate from the AGPL-licensed tools.

## Reproduce the rowwise int8 export

Use Python 3.12 with the pinned conversion and measurement dependencies
in requirements.txt. Obtain a local snapshot of PruhaNLP/USER2-1C-code at
revision b587ab2eaf543f8c2e6bdb6a795d656feaf16ca4. The export itself uses
only local files. From the repository root:

```sh
python -m pip install -r tools/semantic-model/requirements.txt
python native/embed-sidecar/tools/export_modernbert.py <snapshot-dir> <new-output-dir> --source-id PruhaNLP/USER2-1C-code --revision b587ab2eaf543f8c2e6bdb6a795d656feaf16ca4
```

The export creates a self-contained opset-17 FP32 ONNX then converts it
using quantize_rowwise.py (rowwise symmetric U8 activations, reduced-range
per-column signed int8 MatMul weights and per-row int8 embedding weights).
The model is retained for its size, not a speed advantage. The manifest
records the source, versions and exact file digests. Only the rowwise
int8 graph and runtime configs are model assets; the FP32 and experimental
alternative graphs are not shipped. See the crate's tools/MEASUREMENTS.md
for original parity and throughput evidence.

## The GPU (fp16) graph

DirectML cannot run the int8 graph, so GPU indexing uses an fp16 conversion of the same
FP32 export. `--fp16` adds `model-fp16.onnx` to the export and records the conversion in the
manifest:

```sh
python native/embed-sidecar/tools/export_modernbert.py <snapshot-dir> <new-output-dir> --source-id PruhaNLP/USER2-1C-code --revision b587ab2eaf543f8c2e6bdb6a795d656feaf16ca4 --fp16
```

It is released as its own tag, semantic-model-user2-1c-onnx-fp16-<version>, with the same
tokenizer and config assets: pass `--variant fp16` to every release_model.py command below.
Java pins it as `GPU_MODEL_RELEASE_TAG` and `GPU_MODEL_ASSET`; the other six rows are shared
with `ASSETS`.

## Stage and check

```sh
python tools/semantic-model/release_model.py <model-dir> <new-stage-dir> --version 1.0.0 --dry-run --check-model-store
```

The script validates every runtime file against export_manifest.json,
prints the seven Java Asset rows (local names, exact byte lengths and
SHA-256), compares them and the release tag with ModelStore when requested
(from the working tree, or the explicit commit given by --target), stages only
the runtime model files plus LICENSE, NOTICE, export_manifest.json and
SHA256SUMS, and writes release-notes.md. GitHub release names must be
flat: 1_Pooling/config.json is uploaded as 1_Pooling-config.json; Java
downloads the flat asset to the original nested path. All other runtime
asset names are identical.

## Create a draft (manual, authorized release operator only)

After checking the staged files and pinning the intended model version
in Java, use a fresh staging directory:

```sh
python tools/semantic-model/release_model.py <model-dir> <new-stage-dir> --version 1.0.0 --create-draft --target <full-EDT-MCP-commit-SHA>
```

Draft creation always verifies the release tag and all seven asset rows in
ModelStore.java at --target (using git show, not the working tree), even
without --check-model-store. A mismatch prevents staging and creation.
This invokes gh release create with --draft --latest=false in DitriXNew/EDT-MCP using the
tag semantic-model-user2-1c-onnx-int8-1.0.0, the generated title/notes,
and the staged assets. It does not publish the draft.

Release checklist (authorized release operator only):

1. Inspect the draft and staged assets. Publish explicitly without marking
   the model as Latest:
   ```sh
   gh release edit semantic-model-user2-1c-onnx-int8-1.0.0 --draft=false --latest=false --repo DitriXNew/EDT-MCP
   ```
2. Verify the published tag and Latest status with a fresh staging directory:
   ```sh
   python tools/semantic-model/release_model.py <model-dir> <new-stage-dir> --version 1.0.0 --verify-published --target <full-EDT-MCP-commit-SHA>
   ```
   This is read-only on GitHub; it fails if the release is still a draft,
   missing, or marked Latest.
3. Only after this succeeds, ship any product release whose ModelStore pins
   this tag. Otherwise its default model download cannot work.

Never overwrite an existing version or asset; rebuilds require
a new version and new Java SHA-256/size pins. ModelStore pins this versioned
tag now. To validate the exact commit without creating a draft, pass
`--dry-run --check-model-store --target <full-commit-SHA>`.
