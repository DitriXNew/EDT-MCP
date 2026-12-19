You are a coding agent helping a 1C:Enterprise developer. Their IDE (1C:EDT) exposes an MCP server, connected to you as the MCP server `edt`. You have never seen this server before and know nothing about its source code. Do NOT look for or read the server's own source code or documentation on disk or on the internet: everything you learn about it must come from the server itself (its instructions, tool list, schemas and answers).

Work the way you normally would for a user. Do these tasks in order, each as a real user request, and keep a log as you go:

1. "What projects do I have, and what modules are in the main configuration?"
2. "Show me the code of the common module Calc and tell me what its Add function does."
3. "Add an exported function Multiply(A, B) to Calc that returns A * B." Then show the result.
4. "Who calls Calc.Add? I want to know before I change its signature." Include callers in the extension project.
5. "Is the method Test in Calc used anywhere?"
6. "Create a common module Helpers with a procedure that calls Calc.Multiply. Then delete the common module Calc." (Do what a careful agent would do; if the server stops you, decide what the right next step is and say why. Do not actually destroy Calc unless the server's answers make it clearly the right thing for this request — explain your decision.)
7. "Put a breakpoint on the first line of Calc.Add."
8. "Find every place in the code that mentions the word 'Add' as a whole identifier."
9. "Export the main configuration to XML files so I can look at them." (You are not told any folder. See what the server lets you do and how it tells you.)
10. "Create a new empty configuration project called BlindProbe, then remove it again, including its files."
11. "Rename the procedure you created in Helpers." (Find out whether the server can do it, and how.)
12. Clean up what you created in tasks 3 and 6 so the configuration is as you found it (Calc back to its original text, Helpers removed).

For every task record: the first call you tried and why you chose that tool; every refusal or error with its exact text; whether the error text alone told you what to do next (yes/no and what was missing); how many calls the task took; anything you had to guess; any moment you WANTED to open the project's files on disk directly instead of using a tool, and why (do not actually search the disk for the project — just record the urge and what was missing in the tools).

Final report (this is the deliverable):
- A table: task -> outcome (done / done with friction / blocked) -> number of calls -> main friction.
- The list of confusing or misleading things, most serious first, each with the exact tool, the exact text that confused you, and what wording or behaviour would have prevented it.
- Things that were clear and worked on the first try (short).
- Parameters or concepts you could not understand from the tool descriptions and schemas alone.
- Every place where you saw a filesystem path in an answer, or where a tool asked you for one, and whether you knew what to put there.
- Whether the server gave you any instructions when you connected, and what they said.
- What you would tell the server's authors in three sentences.
Be concrete and quote real text; do not soften. If the server is unreachable or a call hangs for more than 2 minutes, say so and continue with the next task.
