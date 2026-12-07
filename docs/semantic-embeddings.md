# Built-in semantic embeddings

The semantic search feature is optional and requires EDT 2026.2+. Its keyword
index and OpenAI-compatible provider do not require native code. The built-in
engine additionally requires the optional native feature for Windows x86_64
or Linux x86_64. On macOS and when that fragment is absent, search stays
keyword-only unless an embeddings server is configured.

## Model and settings

The default model is PruhaNLP/USER2-1C-code, upstream revision
`b587ab2eaf543f8c2e6bdb6a795d656feaf16ca4`, rowwise int8 ONNX and 256 output
components. Java applies the document/query templates. The CPU engine uses
512 tokens and singleton inference.

| Environment variable | Default / meaning |
| --- | --- |
| `EDT_MCP_SEMANTIC_PROVIDER` | `builtin`; use `openai` for an embeddings server, `none` for keyword only |
| `EDT_MCP_SEMANTIC_MODEL_DIR` | Self-provided model directory; never downloaded or modified by the plugin |
| `EDT_MCP_SEMANTIC_MODEL_MIRROR` | Base URL of the pinned release semantic-model-user2-1c-onnx-int8-1.0.0 |
| `EDT_MCP_SEMANTIC_BULK_SESSIONS` | min(4, max(1, CPU logical cores / 2)) |
| `EDT_MCP_SEMANTIC_INTRA_THREADS` | 2 (1 on a single-core host) |
| `EDT_MCP_SEMANTIC_IDLE_MINUTES` | 10 |
| `EDT_MCP_SEMANTIC_TRUNCATE_DIM` | 256 |

Settings also accept JVM properties after `-vmargs` in `1cedt.ini`; see the
[complete settings table](../README.md) for spellings and precedence. Each bulk
session loads its own model instance; higher concurrency increases memory usage
and may slow EDT during indexing. Reduce sessions or threads if needed.

The managed model directory is
`<user>/.edt-mcp/models/user2-1c-onnx/<revision>/`. A self-provided directory
uses the same flat layout:

    model-int8.onnx
    tokenizer.json
    tokenizer_config.json
    special_tokens_map.json
    config.json
    modules.json
    1_Pooling/config.json

The mirror serves each file as a separate asset (the pooling config is named
`1_Pooling-config.json`). Each managed asset has a pinned size and SHA-256.
The first explicit indexing request downloads missing files under a
cross-process lock; partial files ending in `.part` are resumed via HTTP
Range, verified and atomically renamed. Status reports download progress
and the failure reason. No implicit download occurs on incremental indexing
or search. Eclipse proxy settings and the JVM truststore apply; an HTTPS proxy
requiring Basic authentication needs
`-Djdk.http.auth.tunneling.disabledSchemes=` at JVM startup.

If the pinned model release or an asset returns HTTP 404, point to the exported
model folder or configure a verified mirror. A missing or failed model does not prevent
keyword indexing. Use `EDT_MCP_SEMANTIC_PROVIDER=openai` to select a compatible
embeddings server instead.
Publishing the model requires the Apache-2.0 license text and a NOTICE
identifying the authors, source repository and pinned revision and stating
that the model was modified by conversion to ONNX int8.

The engine runs separate bulk and query sidecars, unloaded after the idle
interval. The query process has one session and at most two threads. A query
that exhausts its budget waiting for a cold start falls back to BM25 while the
sidecar continues starting for subsequent queries. Three
sidecar failures within five minutes open the breaker for the remaining
session. Windows requires the VC++ x64 redistributable and DirectML.dll;
corporate AV or AppLocker/WDAC can block unsigned binaries. Linux requires
glibc 2.28 or newer.

## Native build (developer, not enabled in CI)

The ordinary build and release ZIP contain no native payload. To build the
native feature and its separate p2 repository, provide unpacked inputs:

    <native-root>/win32.x86_64/
        rcore-sidecar.exe
        DirectML.dll
        THIRD-PARTY-NOTICES
        onnxruntime-licenses/{LICENSE,ThirdPartyNotices.txt}
        directml-licenses/{LICENSE.txt,LICENSE-CODE.txt,ThirdPartyNotices.txt}
    <native-root>/linux.x86_64/
        rcore-sidecar
        libonnxruntime.so.1.24.2
        libonnxruntime.so.1
        THIRD-PARTY-NOTICES
        onnxruntime-licenses/{LICENSE,ThirdPartyNotices.txt}

Use the extracted archives from the in-repository sidecar workflow, or copy
the listed files and directories from a local build of
[native/embed-sidecar](../native/embed-sidecar/README.md) including the
generated notices and licenses. The Linux fragment materializes the SONAME
alias from the versioned library as a regular file; unrelated Cargo files
are not included.

Run from `mcp/`: `mvn clean verify -Dsemantic.native=<native-root>`.
For a local Windows-only fragment build, use
`mvn clean verify -Dsemantic.native.win=<windows-release-directory>`
(e.g. the absolute path to the staged `target/x86_64-pc-windows-msvc/release`).

To reproduce release packaging, download the two workflow artifacts into
`native-artifacts/sidecar-windows/` and `native-artifacts/sidecar-linux/`
and run `bash source/semantic-native-release.sh native-artifacts`. Both
archives are SHA-256 verified before either is extracted.

The native feature and repository are separate from the main site. The
release and deployment gates are off unless the repository variable
`SEMANTIC_NATIVE_RELEASE` is set to `true`. When enabled, the release calls
the sidecar workflow at the same ref, publishes the native JARs as product
release assets and deploys native p2 metadata under `_site/native/`.
Model release tags never trigger product update-site deployment.
