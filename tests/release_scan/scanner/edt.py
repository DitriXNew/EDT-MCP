"""Starts an EDT of its own on a new workspace. The user's workspaces, settings and infobase list are not touched."""

from __future__ import annotations

import http.client
import os
import platform
import re
import shutil
import signal
import socket
import subprocess
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path

from .digest import digest

WIN = platform.system() == "Windows"
START = 420  # seconds for EDT to start answering on /health
# Same as in 1cedt.ini: without these options the EDT index is not built. Needed only if EDT is built on top of plain Eclipse.
OPENS = ["java.lang", "java.lang.constant", "java.lang.ref", "java.nio", "java.time", "java.net"]
VMARGS = ["-Xmx4g", "-XX:-OmitStackTraceInFastThrow", "-Dorg.osgi.framework.bundle.parent=ext", "-Dosgi.module.lock.timeout=240", "-Dlog4j.formatMsgNoLookups=true", "-Dlog4j2.formatMsgNoLookups=true",
          "--add-modules=ALL-SYSTEM", *[f"--add-opens=java.base/{p}=ALL-UNNAMED" for p in OPENS], "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED"]
PREFS = "eclipse.preferences.version=1\nmcpDisabledTools=ask_workmate\nmcpToolPrefsMigration=15\n"
LOCAL = urllib.request.build_opener(urllib.request.ProxyHandler({}))


class NoLauncher(Exception):
    """The folder holds no EDT."""


class NoServer(Exception):
    """EDT did not start answering on /health."""


def launcher(home: Path) -> Path:
    """The launcher inside the EDT folder."""
    for name in ("1cedt.exe", "eclipsec.exe", "eclipse.exe") if WIN else ("1cedt", "eclipse", "Contents/MacOS/1cedt", "1cedt.app/Contents/MacOS/1cedt"):
        if (home / name).is_file():
            return home / name
    raise NoLauncher


def build_of(home: Path) -> str:
    """The version of the installed EDT."""
    versions = sorted(p.name.removesuffix(".jar").rsplit("_", 1)[-1] for p in (home / "plugins").glob("com._1c.g5.v8.dt.core_*"))
    return versions[-1] if versions else "unknown"


def bundles_of(home: Path) -> str:
    """A digest of everything the EDT is made of. Two installs of one EDT version may differ: p2 picks third-party bundles anew each time."""
    listed = home / "configuration" / "org.eclipse.equinox.simpleconfigurator" / "bundles.info"
    names = [",".join(line.split(",")[:2]) for line in listed.read_text(encoding="utf-8", errors="replace").splitlines() if not line.startswith("#")] if listed.is_file() else []
    return digest("\n".join(sorted(names)))


def java_of(java: Path | None) -> str:
    """The major version of the given JDK; an EDT with its own launcher brings its own Java."""
    if java is None:
        return "bundled"
    release = java / "release"
    found = re.search(r'JAVA_VERSION="(\d+)', release.read_text(encoding="utf-8", errors="replace")) if release.is_file() else None
    return found[1] if found else "unknown"


def free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def stop_tree(proc: subprocess.Popen) -> None:
    """Ends a process started with its own session, with everything it started: EDT, its Java, the virtual display."""
    if WIN:
        subprocess.run(["taskkill", "/T", "/F", "/PID", str(proc.pid)], capture_output=True)
    else:
        for sig, seconds in ((signal.SIGTERM, 15), (signal.SIGKILL, 5)):
            try:
                os.killpg(proc.pid, sig)
            except (ProcessLookupError, PermissionError):
                break
            end = time.monotonic() + seconds
            while time.monotonic() < end and group_alive(proc):
                time.sleep(0.2)
    try:
        proc.wait(20)
    except subprocess.TimeoutExpired:
        pass


def group_alive(proc: subprocess.Popen) -> bool:
    """Whether anything of the group still runs: xvfb-run ends at once on SIGTERM and leaves EDT behind it."""
    proc.poll()  # a zombie of our own would keep the group alive
    try:
        os.killpg(proc.pid, 0)
    except (ProcessLookupError, PermissionError):
        return False
    return True


def healthy(port: int, limit: float) -> bool:
    """Whether the server on this port answers on /health within the limit, however slowly it sends."""
    answers = []

    def probe() -> None:
        try:
            with LOCAL.open(f"http://127.0.0.1:{port}/health", timeout=limit) as r:
                answers.append(r.status)
        except (urllib.error.URLError, OSError, http.client.HTTPException):
            pass
    asking = threading.Thread(target=probe, daemon=True)  # urlopen's own limit starts over with every byte
    asking.start()
    asking.join(limit)
    return answers == [200]


class Edt:
    """An EDT started in `box`: workspace box/ws, fixture and Allowed root box/files, its own home folder box/home."""

    def __init__(self, home: Path, box: Path, java: Path | None = None, only_initialize: bool = False):
        self.box, self.ws, self.files, self.log, self.port = box, box / "ws", box / "files", box / "edt.log", free_port()
        prefs = self.ws / ".metadata/.plugins/org.eclipse.core.runtime/.settings"
        for folder in (prefs, self.files, box / "home"):
            folder.mkdir(parents=True, exist_ok=True)
        (prefs / "com.ditrix.edt.mcp.server.prefs").write_text(PREFS, encoding="utf-8")
        exe = launcher(home)
        cmd = [str(exe), *(["-vm", str(java / "bin" / ("java.exe" if WIN else "java"))] if java else []), "-data", str(self.ws), "-nosplash", "-consoleLog", "--launcher.suppressErrors"]
        if only_initialize:
            cmd.append("-initialize")  # Eclipse resolves its bundles, saves that and ends
        if exe.name.startswith("eclipse"):
            cmd += ["-vmargs", *VMARGS, f"-Dosgi.requiredJavaVersion={java_of(java) if java_of(java).isdigit() else 21}"]
        # No EDT_MCP_DESTRUCTIVE_CONSENT: should a call of the scan ever turn out to destroy something, EDT refuses it.
        env = {k: v for k, v in os.environ.items() if not k.startswith(("EDT_MCP_", "GIT_", "MCP_")) and k not in ("XDG_CONFIG_HOME", "GH_TOKEN", "GITHUB_TOKEN")}
        env.update(GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_SYSTEM=os.devnull, GIT_CONFIG_NOSYSTEM="1")
        env.update({k: str(box / "home") for k in ("HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA")})
        # Without its cache the registry of extensions is built from the resolved bundles, in the same order in every start.
        env.update(JAVA_TOOL_OPTIONS=(env.get("JAVA_TOOL_OPTIONS", "") + f" -Duser.home={box / 'home'} -Declipse.noRegistryCache=true").strip())
        env.update(EDT_MCP_AUTO_START="true", EDT_MCP_PORT=str(self.port), EDT_MCP_SEMANTIC_PROVIDER="none", EDT_MCP_PROGRESSIVE_DISCLOSURE="false", EDT_MCP_ALLOWED_ROOTS=self.roots)
        if platform.system() == "Linux":
            env.update(LANG="C.UTF-8", LC_ALL="C.UTF-8")  # otherwise Java cannot open files with Russian names
            if not env.get("DISPLAY") and shutil.which("xvfb-run"):
                cmd = ["xvfb-run", "-a", "-s", "-screen 0 1920x1080x24", *cmd]
        with open(self.log, "wb") as out:
            self.proc = subprocess.Popen(cmd, stdin=subprocess.DEVNULL, stdout=out, stderr=subprocess.STDOUT, env=env, cwd=box / "home", start_new_session=not WIN)

    @property
    def roots(self) -> str:
        return f"scan={self.files}"

    def wait(self, seconds: float = START) -> None:
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            if self.alive(3):
                return
            if self.proc.poll() is not None:
                break
            time.sleep(0.5)
        raise NoServer

    def alive(self, limit: float = 10) -> bool:
        return healthy(self.port, limit)

    def port_taken(self) -> bool:
        """The server could not listen on the chosen port: another process took it after free_port()."""
        logs = (self.log, self.ws / ".metadata/.log")
        text = "".join(p.read_text(encoding="utf-8", errors="replace") for p in logs if p.is_file())
        return "BindException" in text or "Address already in use" in text

    def stop(self) -> None:
        stop_tree(self.proc)
