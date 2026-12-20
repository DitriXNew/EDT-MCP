---
name: edt-run-and-debug
description: Load before launching a 1C application, updating an infobase, debugging with breakpoints, or running YAXUnit tests through this server.
metadata:
  edt-mcp-tools: get_applications list_configurations update_database infobase_sessions launch set_breakpoint remove_breakpoint list_breakpoints set_error_breakpoint wait_for_break debug_pause get_variables set_variable step resume evaluate_expression run_yaxunit_tests debug_status terminate_launch
---
# Run, debug and test

- `get_applications` (projectName) lists a project's infobases; `list_configurations` lists the launch configurations.
- `update_database` applies the configuration to an infobase. Run it only on the user's explicit request: preview without `confirm`, then `confirm=true`. Check `infobase_sessions` first. `launch` and `run_yaxunit_tests` usually update the database first unless `updateBeforeLaunch=false`; the launch guide names the launch kinds that do not.
- `launch` (projectName and applicationId, or launchConfigurationName; mode `debug` or `run`). A running session is not relaunched; `restartIfRunning=true` terminates it first.
- Debug: `set_breakpoint` (projectName, `fqn` and `moduleType` of the module, lineNumber, optional condition), make the code run, then `wait_for_break`. Inspect with `get_variables`, step with `step` (threadId, kind `over`, `into` or `out`), continue with `resume`. `evaluate_expression` and `set_variable` run code in the application and can change its data.
- Tests: `run_yaxunit_tests` returns a JUnit report or a jobId to poll; with `debug=true` breakpoints fire and it returns a launch handle instead.
- `debug_status` shows the sessions; `terminate_launch` stops one immediately.
