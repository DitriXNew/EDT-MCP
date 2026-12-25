"""Starts its own EDT on a separate workspace. The user's workspaces and settings are not touched."""

from __future__ import annotations

import http.client
import os
import platform
import re
import shutil
import signal
import socket
import subprocess
import time
import urllib.error
from pathlib import Path

from .client import OPENER, Client, within

WIN = platform.system() == "Windows"
# Same as in 1cedt.ini: without these options the EDT index is not built. Needed only if EDT is built on top of plain Eclipse.
OPENS = ["java.lang", "java.lang.constant", "java.lang.ref", "java.nio", "java.time", "java.net"]
VMARGS = ["-Xmx4g", "-XX:-OmitStackTraceInFastThrow", "-Dorg.osgi.framework.bundle.parent=ext", "-Dosgi.module.lock.timeout=240", "-Dlog4j.formatMsgNoLookups=true", "-Dlog4j2.formatMsgNoLookups=true",
          "--add-modules=ALL-SYSTEM", *[f"--add-opens=java.base/{p}=ALL-UNNAMED" for p in OPENS], "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED"]
PREFS = "eclipse.preferences.version=1\nmcpDisabledTools=ask_workmate\nmcpToolPrefsMigration=15\n"


class NoServer(Exception):
    """EDT did not start the MCP server: a failure of the build under test, not of the scanner."""


def launcher(home: Path) -> Path:
    """The launcher inside the EDT folder."""
    for name in ("1cedt.exe", "eclipsec.exe", "eclipse.exe") if WIN else ("1cedt", "eclipse", "Contents/MacOS/1cedt", "1cedt.app/Contents/MacOS/1cedt"):
        if (home / name).is_file():
            return home / name
    raise SystemExit(f"No 1cedt or eclipse in {home}. Specify the folder that contains the program itself.")


def free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


class Edt:
    def __init__(self, home: Path, ws: Path, java: Path | None = None):
        self.home, self.ws, self.port, self.log = home, ws, free_port(), ws.parent / (ws.name + ".log")
        self.files = ws.parent / (ws.name + "-files")  # the allowed folder 'scan': dumps, logs, repository
        self.files.mkdir(parents=True, exist_ok=True)
        prefs = ws / ".metadata/.plugins/org.eclipse.core.runtime/.settings"
        prefs.mkdir(parents=True, exist_ok=True)
        (prefs / "com.ditrix.edt.mcp.server.prefs").write_text(PREFS, encoding="utf-8")
        exe = launcher(home)
        cmd = [str(exe), *(["-vm", str(java / "bin" / ("java.exe" if WIN else "java"))] if java else []), "-data", str(ws), "-nosplash", "-consoleLog", "--launcher.suppressErrors"]
        if exe.name.startswith("eclipse"):
            cmd += ["-vmargs", *VMARGS, f"-Dosgi.requiredJavaVersion={25 if java else 21}"]
        env = {k: v for k, v in os.environ.items() if not k.startswith(("EDT_MCP_", "GIT_")) and k != "XDG_CONFIG_HOME"}
        env.update(GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_SYSTEM=os.devnull, GIT_CONFIG_NOSYSTEM="1")  # git tools answer the same on any machine
        # its own home folder: the user's 1C infobase list and settings are not touched
        box = ws.parent / (ws.name + "-home")
        box.mkdir(exist_ok=True)
        env.update({k: str(box) for k in ("HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA")}, JAVA_TOOL_OPTIONS=(env.get("JAVA_TOOL_OPTIONS", "") + f" -Duser.home={box}").strip())
        env.update(EDT_MCP_AUTO_START="true", EDT_MCP_PORT=str(self.port), EDT_MCP_DESTRUCTIVE_CONSENT="allow", EDT_MCP_SEMANTIC_PROVIDER="none", EDT_MCP_PROGRESSIVE_DISCLOSURE="false", EDT_MCP_ALLOWED_ROOTS=f"scan={self.files}")
        if platform.system() == "Linux":
            env.update(LANG="C.UTF-8", LC_ALL="C.UTF-8")  # otherwise Java cannot open files with Russian names
            if not env.get("DISPLAY"):
                if not shutil.which("xvfb-run"):
                    raise SystemExit("No display and no xvfb-run: install the xvfb package.")
                cmd = ["xvfb-run", "-a", "-s", "-screen 0 1920x1080x24", *cmd]
        with open(self.log, "wb") as out:
            self.proc = subprocess.Popen(cmd, stdin=subprocess.DEVNULL, stdout=out, stderr=subprocess.STDOUT, env=env, cwd=box, start_new_session=not WIN)
        self.client = Client(self.port)

    def wait(self, seconds: float = 420) -> Client:
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            try:
                with within(3), OPENER.open(f"http://127.0.0.1:{self.port}/health", timeout=3) as r:
                    up = r.status == 200
                if up:
                    self.client.open()
                    return self.client
            except (urllib.error.URLError, OSError, http.client.HTTPException):
                pass
            if self.proc.poll() is not None:
                break
            time.sleep(0.5)
        tail = self.log.read_text(encoding="utf-8", errors="replace").splitlines()[-15:]
        self.stop()
        raise NoServer("EDT did not start the MCP server. Check that the EDT MCP Server plugin is installed. End of the log:\n" + "\n".join(tail))

    def port_taken(self) -> bool:
        """The server could not listen on the chosen port: another process took it after free_port()."""
        logs = (self.log, self.ws / ".metadata/.log")
        text = "".join(p.read_text(encoding="utf-8", errors="replace") for p in logs if p.is_file())
        return "BindException" in text or "Address already in use" in text

    def alive(self, limit: float = 10) -> bool:
        try:
            with within(limit), OPENER.open(f"http://127.0.0.1:{self.port}/health", timeout=limit) as r:
                return r.status == 200
        except (urllib.error.URLError, OSError, http.client.HTTPException):
            return False

    def errors(self) -> list[str]:
        """Exceptions inside the plugin itself, from the EDT log."""
        text = (self.ws / ".metadata/.log")
        body = text.read_text(encoding="utf-8", errors="replace") if text.is_file() else ""
        out = []
        for entry in body.split("!ENTRY ")[1:]:
            if entry.startswith("com.ditrix.edt.mcp.server 4") and "!STACK" in entry:
                m = re.search(r"!STACK \d+\s*\n(\S[^\n]*)", entry)
                own = re.findall(r"\tat (com\.ditrix\S+)", entry)[:2]
                out.append(" ← ".join([(m[1] if m else entry.split("\n")[1])[:200], *own]))
        return out

    def stop(self) -> None:
        if WIN:
            subprocess.run(["taskkill", "/T", "/F", "/PID", str(self.proc.pid)], capture_output=True)
        else:  # the whole group: EDT, its Java and the virtual display
            for sig, seconds in ((signal.SIGTERM, 15), (signal.SIGKILL, 5)):
                try:
                    os.killpg(self.proc.pid, sig)
                except (ProcessLookupError, PermissionError):
                    break
                try:
                    self.proc.wait(seconds)
                except subprocess.TimeoutExpired:
                    pass
        try:
            self.proc.wait(20)
        except subprocess.TimeoutExpired:
            pass
