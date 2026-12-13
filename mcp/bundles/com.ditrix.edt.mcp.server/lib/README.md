# Bundled libraries

The hashes in [SHA256SUMS](SHA256SUMS) cover these Maven Central artifacts.

| Local file | Maven Central coordinates |
| --- | --- |
| copy-down-1.1.jar | [io.github.furstenheim:copy_down:1.1](https://repo.maven.apache.org/maven2/io/github/furstenheim/copy_down/1.1/copy_down-1.1.jar) |
| jsoup-1.17.2.jar | [org.jsoup:jsoup:1.17.2](https://repo.maven.apache.org/maven2/org/jsoup/jsoup/1.17.2/jsoup-1.17.2.jar) |
| snakeyaml-2.2.jar | [org.yaml:snakeyaml:2.2](https://repo.maven.apache.org/maven2/org/yaml/snakeyaml/2.2/snakeyaml-2.2.jar) |

When changing a library, check the upstream signature and bytes, update the manifest
and coordinates, then run `python .github/scripts/test_release_workflows.py` from the repository root.
