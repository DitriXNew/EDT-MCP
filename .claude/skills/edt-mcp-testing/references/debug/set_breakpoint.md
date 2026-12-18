# set_breakpoint — how to test

**Purpose.** Place a line breakpoint on a BSL module (by its path relative to the project's `src/` folder).

**Precondition.** A live EDT + an open project. Code to stop on for the full cycle — see [SETUP](SETUP.md); but breakpoint resolution itself is verified even without a launch.

**Call (real):**
```
set_breakpoint(projectName="TestConfiguration",
               modulePath="Configuration/ManagedApplicationModule.bsl",
               lineNumber=5)
```

**Expected result:**
```json
{"breakpointId":1863,"success":true,
 "modulePath":"Configuration/ManagedApplicationModule.bsl",
 "module":"Configuration/ManagedApplicationModule.bsl","lineNumber":5,
 "resolvedFile":"/TestConfiguration/src/Configuration/ManagedApplicationModule.bsl"}
```
The key check is that `resolvedFile` points into `src/<module>` (the source-folder resolver). Also verified on `modulePath="CommonModules/Error/Module.bsl", lineNumber=1` → `resolvedFile:"/TestConfiguration/src/CommonModules/Error/Module.bsl"`.

**Gotchas.**
- `modulePath` is relative to `src/` and `projectName` is required. An absolute path, a network share, a device path or a `..` segment is refused by its spelling, at once, naming the value and `list_modules`; no breakpoint is created.
- The file is resolved through the shared `BslModuleFiles.resolveModuleFile` (first `src/`, then a fallback over other top-level folders); a module reached through a link or junction leading out of the project is refused.
- A breakpoint can be placed even if the line never executes; it "fires" only when execution actually reaches it (a trigger is needed — see SETUP).
