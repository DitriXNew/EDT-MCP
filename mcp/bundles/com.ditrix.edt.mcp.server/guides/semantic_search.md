## Usage

Requires optional semantic-search in EDT 2026.2+. Searches the workspace index; optional `projects` limits hits to named indexed projects. An empty list searches all projects.
Check coverage for partial results and unsupported scopes.

## What is indexed

Each method's call path (`Module.Method`), name split into words, signature and documentation comment
(description, parameters, return). Method bodies are NOT indexed.
Default scope: exported methods of common, manager, object and other modules (forms off).

Phrase the query like the first line of the desired method's doc comment, in an indexed project's code language
(reported in coverage): "Returns the value of an object's attribute by reference" /
"Возвращает значение реквизита объекта по ссылке".
For exact text in code use `search_in_code`; for a method's callers `get_method_call_hierarchy`;
for usages of a metadata object `find_references`.

- `sources`: `methods`, `documentation`, `tests` (all by default).
- `moduleKinds`: `common`, `manager`, `object`, `other`, `form` (indexed scope by default).
- `visibility` (default `exported`) and `moduleKinds` filter methods, not documentation or tests.
- `includeDeprecated`: deprecated methods included and flagged by default.
- `hybrid` (false): results rank by meaning only. Set it only when the user asks for hybrid search;
  it also ranks by the query's words when the query is in the code language.
- `limit` (10, max 50), `offset` (0): page hits.

Use the method locator with `read_method_source` for unique method names or
`read_module_source` with the indicated line range for duplicated declarations.
If source has moved, re-search or re-index. Documentation hits include an excerpt of up to 600 characters. A test hit
holds a scenario's title, tags, description and comments, not its steps: read the file at its line range.

Act on the `Index:` line at the top of Coverage. `needs indexing` or `not indexed`: call
`semantic_index action=start` and poll `get_job_status` with its job ID. `indexing now`: results come
from the last published index; wait on the given job ID instead of starting another pass.
