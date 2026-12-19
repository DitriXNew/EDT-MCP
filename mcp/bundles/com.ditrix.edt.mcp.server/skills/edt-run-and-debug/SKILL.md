---
name: edt-run-and-debug
description: Load before launching a 1C application, updating an infobase, debugging with breakpoints, or running YAXUnit tests through this server.
---
# Run, debug and test

- `get_applications` (projectName) lists a project's infobases; `list_configurations` lists the launch configurations.
- `update_database` applies the configuration to an infobase. Run it only on the user's explicit request: preview without `confirm`, then `confirm=true`. Check `infobase_sessions` first. `launch` and `run_yaxunit_tests` usually update the database first unless `updateBeforeLaunch=false`; the launch guide names the launch kinds that do not.
- `launch` (projectName and applicationId, or launchConfigurationName; mode `debug` or `run`). A running session is not relaunched; `restartIfRunning=true` terminates it first.
- Debug: `set_breakpoint` (projectName, the module address, lineNumber, optional condition), make the code run, then `wait_for_break`. Inspect with `get_variables`, step with `step` (threadId, kind `over`, `into` or `out`), continue with `resume`. `evaluate_expression` runs code in the application and can change its data.
- Tests: `run_yaxunit_tests` returns a JUnit report or a jobId to poll; with `debug=true` breakpoints fire and it returns a launch handle instead.
- `debug_status` shows the sessions; `terminate_launch` stops one immediately.
