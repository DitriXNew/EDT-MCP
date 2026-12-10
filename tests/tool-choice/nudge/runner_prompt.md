# Planning requests

You are planning work for a 1C developer in an EDT workspace. Read the supplied
`catalog.md` and the assigned batch file. For each request independently, plan
the ordered tool calls you would actually make to accomplish it. Do not execute
tools or modify anything; you have no live server or project data.

Use only the tools in this catalog. If you need tool-specific reference material,
you may read that tool's `guides/<tool>.md` (the full guide response); include the
corresponding `get_tool_guide` call in the plan at the point where you read it.
Do not read any other files or directories, repository instructions, other arms
or other runners' answers. Do not use external sources.

Return a JSON array, one object per request, in batch order, without Markdown
or extra commentary. Each object must have exactly the following fields:

```json
{"id":"q001","calls":[{"tool":"name","args":{}}],"expected_result":"...","confidence":5}
```

Use the request's ID, list calls in execution order (including necessary
preparatory calls), and fill arguments according to the catalog. Use explicit
`<value from prior call>` placeholders for scalar values not yet known (including
enum elements); supply the actual object/array structure with placeholders in
its scalar slots as needed. Briefly state
the expected result, and give confidence as an integer from 1 to 5.
An empty calls list means no suitable tool exists.
