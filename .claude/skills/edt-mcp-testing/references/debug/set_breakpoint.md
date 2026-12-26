# set_breakpoint — how to test

**Purpose.** Place a line breakpoint on a BSL module addressed by `fqn` (the owner object) + `moduleType` (omit when the owner has one module).

**Precondition.** A live EDT + an open project. Code to stop on for the full cycle — see [SETUP](SETUP.md); breakpoint resolution itself is verified even without a launch.

**Call:**
```
set_breakpoint(projectName="TestConfiguration",
               fqn="Configuration", moduleType="ManagedApplicationModule",
               lineNumber=7)
```

**Expected result:**
```json
{"success":true,"breakpointId":1863,
 "fqn":"Configuration","moduleType":"ManagedApplicationModule",
 "lineNumber":7,"action":"created"}
```
The key check is that the answer names the module by its canonical pair (no file path). Also check `fqn="CommonModule.Error", lineNumber=1`.

**Gotchas.**
- With `fqn="CommonModule.Calc", lineNumber=999` expect `lineNumber 999 is past the end of CommonModule.Calc Module (totalLines: 7). Choose an executable line with read_module_source. No breakpoint changed.` Verify `list_breakpoints` is unchanged.
- `projectName` is required. The owner is resolved by its programmatic Name in the project's model; an unknown owner or a kind it lacks is refused, naming the owner's kinds; no breakpoint is created. A retired `modulePath` is refused as an unknown argument.
- TYPE and kind tokens accept Russian (`ОбщийМодуль.Error`); the answer is canonical English.
- A breakpoint can be placed even if the line never executes; it fires only when execution reaches it (a trigger is needed — see SETUP).
