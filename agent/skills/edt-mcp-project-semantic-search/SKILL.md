---
name: edt-mcp-project-semantic-search
description: Find existing 1C methods, project documentation, or Gherkin tests by meaning with EDT-MCP semantic_search, read its evidence correctly, and decide reuse or absence. Read-only; not for exact text, callers, or usages.
---

# EDT-MCP semantic search

## Purpose and trigger

Use this skill before writing new BSL code ("is there already a function that
does X?"), when looking for the project's documentation or acceptance tests on a
topic, or when an earlier search answer has to be confirmed. It turns a
semantic search into an evidence-backed reuse or absence statement.

## Operating rule

Read and apply [the common operating rules](../COMMON.md) before this workflow.

## Task boundary

Keep the task read-only. For exact text use `search_in_code`; for callers use
`get_method_call_hierarchy`; for object usages use `find_references`. Route an
implementation that follows a search to `edt-mcp-project-local-fix` or the
matching skill.

## What the index holds

- A method is indexed by its call path, name words, signature, and doc comment.
  Its BODY is not indexed: a search cannot see what a method actually does.
- The default scope is exported methods of common, manager, object, and other
  modules. Form modules and non-exported methods are outside it unless the
  Coverage table says otherwise.
- Documentation hits are Markdown chunks; test hits are a scenario's title,
  tags, description, and comments. Scenario steps are not indexed.
- Every result starts with Coverage. Follow its `Index:` line first: when the
  index is missing or stale, start indexing with `semantic_index` and poll
  `get_job_status`, or ask the user to start it from the indicator when that
  tool is unavailable.

## Primary workflow

1. Write the query the way the wanted method's doc comment would be written:
   object plus operation, in the code language named in `Code language`. An
   identifier alone pins exact-name matches; for those, `search_in_code` is
   often enough.
2. Call `semantic_search`. Keep the default `top` (20) for a reuse question;
   raise it to 50-100 only for an absence check. Set `hybrid` true when the
   query is in the code language and word confirmation is wanted. Narrow with
   `sources`, `projects`, `moduleKinds`, or `visibility` when the target is
   known.
3. Read the first lines before the table:
   - `Hybrid (RRF)`, `Dense (KNN)`, or `Keyword-only (BM25)` is the route that
     actually ran; a `hybrid not applied` line says why the requested one did
     not.
   - `Found` counts exact-name matches plus at most `top` ranked candidates. It
     is not a count of relevant hits, and a full page is not a signal.
4. Read each row's evidence:
   - `exact-name match`: the identifier exists. Check the module: one name can
     live in several modules (`read with read_module_source` marks duplicates).
   - `hybrid: keyword #k, meaning #m`: both rankings found this hit. A hit high
     in both is the strongest candidate the search can give. `meaning #m` with
     `keyword not in top 100` is topical closeness only; the reverse is shared
     words only.
   - `KNN score`: only orders the hits of this one query. Never compare it
     with another query's scores or with a fixed number, and never treat a low
     score as "unrelated" or a high one as "correct".
   - The same `hash` in two modules means the same indexed signature and
     comment, not the same body.
5. Before recommending a method for reuse, read it with `read_method_source`
   (or `read_module_source` at the given lines for a duplicate name). Confirm
   parameters, return value, side effects, and preconditions. A method can be
   a stub, raise for a missing setting, or do only part of the request.
   Documentation and test paths are absolute file paths: read them with a file
   tool at the given lines.
6. Before stating that nothing exists, run the absence protocol:
   - rephrase the query in the code language, and once in the other language;
   - repeat with `hybrid` true and `top` 100;
   - widen `visibility` to `all` and add `form` to `moduleKinds` when the
     functionality could be private or form-level;
   - run `search_in_code` for the two or three most likely identifier
     fragments, in both English and Russian spellings.
   Even then, report "not found by these searches", never "does not exist".
   Mention a platform built-in when one covers the request.

## Authority rule

Search and reading are read-only. Starting indexing changes only the index;
writing code after a search needs its own authorization and skill.

## Stop rule

Stop when Coverage reports the index unavailable and it cannot be started,
when the needed source is outside the indexed scope and cannot be widened, or
when a candidate cannot be read.

## Completion signal

Return the queries and routes used; for each recommended candidate, its module,
method, signature, and what reading it confirmed or contradicted; for an
absence, the searches that came back empty and any related partial
functionality; and any remaining uncertainty.
