## Usage

Requires the optional semantic-search feature in EDT 2026.2 or later.
Search a configuration and its extensions with a natural-language query or identifier.
Check coverage: indexing may return only partial results, and unsupported scopes are reported.

## What is indexed

Each method's call path (`Module.Method`), name split into words, signature and documentation comment
(description, parameters, return). Method bodies are NOT indexed.
Default scope: exported methods of common, manager, object and other modules (forms off).

Phrase the query like the first line of the desired method's doc comment, in the configuration's code language
(reported in coverage): "Returns the value of an object's attribute by reference" /
"Возвращает значение реквизита объекта по ссылке".
For exact text or lines in code use `search_in_code`; for callers or usages use `find_references`.

- `sources`: `methods`, `documentation`, `tests` (all by default).
- `moduleKinds`: `common`, `manager`, `object`, `other`, `form` (indexed scope by default).
- `visibility` and `moduleKinds` filter methods, not documentation or tests.
- Deprecated methods are included and flagged by default.

Use the method locator with `read_method_source` for unique method names or
`read_module_source` with the indicated line range for duplicated declarations.
If source has moved, re-search or re-index. Documentation and test hits include their text.

Use `semantic_index action=status` to inspect readiness; start indexing with
`semantic_index action=start` or the indicator.
