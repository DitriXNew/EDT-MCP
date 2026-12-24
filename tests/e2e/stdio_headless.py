"""Display-free host acceptance. Run only on a provisioned Linux EDT runner."""

import json
import os
from pathlib import Path
import shutil
import subprocess
import time

from stdio_client import StdioClient, discover
from harness import (ALLOWED_ROOTS_ENV, BUILDING_RETRY_TIMEOUT, Result, _is_transient_building, declared,
                     project_ready_timeout)
from read_host_contracts import MOVED_TOOLS, run_contracts, run_runtime_preconditions
from headless_development_contracts import (READ_TOOLS, WRITE_TOOLS, run_metadata_writes, seed_and_read_modules,
                                           run_designer_writes, run_additional_reads,
                                           prepare_quick_fix_fixture, run_quick_fix,
                                           run_adoption, run_auxiliary_writes, run_registration_writes,
                                           failure_details)

# A headless host boots EDT and imports its projects before it is ready; its local default stays as it was.
HEADLESS_READY_DEFAULT_S = 1200


APPLICATION = "com.ditrix.edt.mcp.server.stdioHost"
# The opening sentence of StartupCoordinator.CONNECTING, EDT's answer while the bridge still attaches (that it opens
# with this is checked by runner_tests/test_stdio_headless.py ConnectingTextTest).
CONNECTING = declared("protocol/McpConstants.java", "EDT_CONNECTING")


def launch_command(java, install, workspace):
    launchers = list((install / "plugins").glob("org.eclipse.equinox.launcher_*.jar"))
    if len(launchers) != 1:
        raise AssertionError("Expected one installed Equinox launcher")
    return [str(java), "-Xmx4g", "-XX:-OmitStackTraceInFastThrow", "-Djava.awt.headless=true", "-Dedt.mcp.stdioOnly=true",
            "-Dedt.mcp.headlessIdleMinutes=1", "-Dorg.osgi.framework.bundle.parent=ext",
            "-Dosgi.module.lock.timeout=240", "--add-modules=ALL-SYSTEM",
            *["--add-opens=java.base/" + package + "=ALL-UNNAMED" for package in
              ("java.lang", "java.lang.constant", "java.lang.ref", "java.nio", "java.time", "sun.nio.ch", "java.net")],
            "-jar", str(launchers[0]), "-application", APPLICATION, "-data", str(workspace),
            "-install", str(install), "-nosplash", "-consoleLog"]


def host_environment(project):
    environment = os.environ.copy()
    for name in ("DISPLAY", "WAYLAND_DISPLAY", "EDT_MCP_DESTRUCTIVE_CONSENT"):
        environment.pop(name, None)
    environment["EDT_MCP_IMPORT_PROJECTS"] = str(project)
    # Prove stdioOnly wins even over the explicit HTTP override.
    environment["EDT_MCP_AUTO_START"] = "true"
    environment["EDT_MCP_TOOL_PRESET"] = "analysis-only"
    return environment


def call(client, name, arguments):
    # A write's background checks can start after list_projects said ready; that refusal has no side effect.
    deadline = time.monotonic() + BUILDING_RETRY_TIMEOUT
    response = client.request("tools/call", {"name": name, "arguments": arguments})
    while _is_transient_building(Result(response)) and time.monotonic() < deadline:
        time.sleep(2)
        response = client.request("tools/call", {"name": name, "arguments": arguments})
    if "error" in response or response.get("result", {}).get("isError"):
        raise AssertionError("Headless call failed: " + name + "\n" + failure_details(Result(response)))
    return response["result"]


def bootstrap_runtime(jar):
    """Resolve the ABI-1 launcher runtime through its stable legacy pointer.

    ABI-1 keeps ``current``; pointers belonging to other launcher ABIs are unrelated.
    """
    directory = Path(jar).parent
    return directory / directory.joinpath("current").read_text(encoding="utf-8").strip()


def dump_threads(java, host, target):
    """Write the threads of a host that is still running to `target`; the reason it did not exit is only there."""
    if host.poll() is not None:
        return "the host has exited since"
    try:
        dump = subprocess.run([str(Path(java).parent / "jcmd"), str(host.pid), "Thread.print", "-l"],
                              stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=60)
        target.write_bytes(dump.stdout)
    except (OSError, subprocess.TimeoutExpired) as error:
        return "no thread dump: " + type(error).__name__
    return "thread dump: " + target.name


def run_command_stop(java, install, root):
    """The external stop command against its own real host: the wrapper's exact call.

    A second host and workspace, because the first one has already saved and stopped. Exit 0 is the
    only code that says the workspace was closed cleanly, so a kill or a timeout must not pass.
    """
    workspace = root / "command-stop-workspace"
    workspace.mkdir()
    log = root / "command-stop.log"
    environment = host_environment(root / "project")
    platform_home = root / "command-stop-home"
    platform_home.mkdir()
    environment["HOME"] = str(platform_home)
    with log.open("wb") as output:
        host = subprocess.Popen(launch_command(java, install, workspace), env=environment,
                                stdin=subprocess.DEVNULL, stdout=output, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + project_ready_timeout(HEADLESS_READY_DEFAULT_S)
            while True:
                if host.poll() is not None:
                    raise AssertionError("Command-stop host exited before IPC; inspect " + str(log))
                try:
                    jar, _ = discover(workspace)
                    break
                except (AssertionError, OSError):
                    if time.monotonic() >= deadline:
                        raise AssertionError("Command-stop host did not publish IPC; inspect " + str(log)) from None
                    time.sleep(1)
            runtime = bootstrap_runtime(jar)
            # Invoke the CLI synchronously. Do not poll or reap the host until it returns:
            # Linux keeps the exited host's PID as a zombie, which must not block clean stop.
            stop = subprocess.run(
                [str(java), "-cp", str(runtime), "com.ditrix.edt.mcp.server.ipc.HostShutdownClient",
                 "-data", str(workspace), "-timeout", "180"],
                stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE,
                text=True, timeout=300,
            )
            if stop.returncode != 0:
                raise AssertionError(
                    "The stop command must succeed before the parent reaps the host: exit "
                    + str(stop.returncode) + " stderr=" + stop.stderr.strip() + "; "
                    + dump_threads(java, host, root / "command-stop-threads.txt"))
            # Check that the host already exited when the CLI returned, without reaping it yet.
            status = os.waitid(os.P_PID, host.pid, os.WEXITED | os.WNOHANG | os.WNOWAIT)
            assert status is not None, "The stop command returned before the host exited"
            assert host.wait(timeout=5) == 0, "An accepted stop must be a clean exit, not a kill"
            command_log = (workspace / ".metadata/.log").read_text(encoding="utf-8", errors="replace")
            assert "EDT MCP headless workspace saved" in command_log, "The stop command must save the workspace"
        finally:
            if host.poll() is None:
                host.kill()
                host.wait(timeout=60)


def main():
    if os.name != "posix":
        raise AssertionError("This acceptance starts a Linux host directly; Windows cold start is a separate live check")
    install = Path(os.environ["EDT_MCP_EDT_INSTALL"]).resolve(strict=True)
    java = Path(os.environ["JAVA_HOME"]) / "bin/java"
    root = Path(os.environ["RUNNER_TEMP"]) / "stdio-headless"
    root.mkdir(exist_ok=False)
    workspace = root / "workspace"
    workspace.mkdir()
    project = root / "project"
    shutil.copytree(Path(__file__).resolve().parents[1] / "SupportedConfiguration", project)
    read_project = root / "read-project"
    shutil.copytree(Path(__file__).resolve().parents[1] / "TestConfiguration", read_project)
    prepare_quick_fix_fixture(read_project)
    extension = root / "extension"
    shutil.copytree(Path(__file__).resolve().parents[1] / "tests", extension)
    log = root / "host.log"
    # The host and this driver read the same Allowed roots; the scratch folder is one of them.
    os.environ.setdefault(ALLOWED_ROOTS_ENV, "headless=" + str(root))
    with log.open("wb") as output:
        environment = host_environment(project)
        platform_home = root / "platform-home"
        platform_home.mkdir()
        environment["HOME"] = str(platform_home)
        environment["EDT_MCP_IMPORT_PROJECTS"] += os.pathsep + str(read_project)
        environment["EDT_MCP_IMPORT_PROJECTS"] += os.pathsep + str(extension)
        host = subprocess.Popen(launch_command(java, install, workspace), env=environment,
                                stdin=subprocess.DEVNULL, stdout=output, stderr=subprocess.STDOUT)
        client = None
        try:
            deadline = time.monotonic() + project_ready_timeout(HEADLESS_READY_DEFAULT_S)
            while True:
                if host.poll() is not None:
                    raise AssertionError("Headless host exited before IPC readiness; inspect " + str(log))
                try:
                    jar, identity = discover(workspace)
                    break
                except (AssertionError, OSError):
                    if time.monotonic() >= deadline:
                        raise AssertionError("Headless host did not publish IPC; inspect " + str(log)) from None
                    time.sleep(1)
            client = StdioClient([str(java), "-jar", str(jar), "-install", str(install),
                                  "-data", str(workspace), "-headless"])
            client.initialize()
            offline = client.request("tools/list")["result"]["tools"]
            assert {"git", "create_metadata", "delete_metadata", "rename_metadata_object"} <= {tool["name"] for tool in offline}
            assert set(WRITE_TOOLS) <= {tool["name"] for tool in offline}
            while True:
                response = client.request("tools/call", {"name": "get_server_status", "arguments": {}})
                result = response.get("result", {})
                if "error" not in response and not result.get("isError"):
                    break
                # A call the bridge cannot pass on yet is refused in the form every transport uses for a call
                # that ended without its result: the message is the text of an isError result.
                if not Result(response).text.startswith(CONNECTING):
                    raise AssertionError("Headless status failed: " + json.dumps(response))
                if host.poll() is not None or time.monotonic() >= deadline:
                    raise AssertionError("Headless host did not finish connecting; inspect " + str(log))
                time.sleep(1)
            status = result["structuredContent"]
            assert status["hostKind"] == "HEADLESS"
            assert status["transports"] == {"http": False, "ipc": True}
            live = client.request("tools/list")["result"]["tools"]
            assert set(MOVED_TOOLS) <= {tool["name"] for tool in live}
            assert set(READ_TOOLS) <= {tool["name"] for tool in live}
            assert set(WRITE_TOOLS) <= {tool["name"] for tool in live}
            while True:
                projects = call(client, "list_projects", {"format": "json"})["structuredContent"]["projects"]
                ready = {p["name"] for p in projects if p["state"] == "ready"}
                if {"SupportedConfiguration", "TestConfiguration", "TestConfiguration.tests"} <= ready:
                    break
                if time.monotonic() >= deadline:
                    raise AssertionError("Headless project context did not become ready")
                time.sleep(2)
            read = call(client, "list_common_pictures", {"projectName": "SupportedConfiguration"})
            content = read.get("content", [])
            rendered = "\n".join(part.get("text", part.get("resource", {}).get("text", "")) for part in content)
            assert "No common pictures found." in rendered, "Unexpected BM result for the small fixture"
            invoke = lambda name, arguments: Result({"result": call(client, name, arguments)})
            run_contracts(invoke, "HEADLESS")
            run_metadata_writes(invoke, read_project, extension)
            seed_and_read_modules(invoke, read_project)
            run_designer_writes(invoke, read_project)
            run_additional_reads(invoke)
            run_quick_fix(invoke, read_project)
            run_adoption(invoke, read_project, extension)
            run_auxiliary_writes(invoke, read_project, workspace, root)
            run_registration_writes(invoke, workspace, platform_home / ".1C/1cestart/ibases.v8i")
            def invoke_runtime(name, arguments):
                response = client.request("tools/call", {"name": name, "arguments": arguments})
                if "error" in response:
                    raise AssertionError("Runtime contract RPC failed: " + json.dumps(response))
                return Result(response)
            run_runtime_preconditions(invoke_runtime)
            refused = client.request("tools/call", {"name": "open_editor", "arguments": {}})["result"]
            assert refused["isError"] is True and "Remove -headless" in json.dumps(refused)
            client.close()
            client = None
            assert host.poll() is None, "EOF must leave the shared host running until idle expiry"
            assert discover(workspace)[1] == identity
            assert host.wait(timeout=150) == 0, "Idle shutdown must be clean"
            workspace_log = (workspace / ".metadata/.log").read_text(encoding="utf-8", errors="replace")
            assert "EDT MCP headless workspace saved" in workspace_log
            assert "EDT MCP headless host failed" not in workspace_log
            assert "Failed to auto-start MCP Server" not in workspace_log
            assert "MCP Server auto-started on port" not in workspace_log
            run_command_stop(java, install, root)
            print("stdio headless: real BSL/BM reads, confirmed writes checked on disk, read-only preset bypass, UI refusal, pure stdout, idle save, command stop with clean save PASS")
        finally:
            if client is not None:
                client.close()
            # Idle expiry owns host shutdown, including on a failed acceptance run.


if __name__ == "__main__":
    main()
