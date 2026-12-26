"""Plugin releases and their installation into a copy of EDT. No GitHub token needed."""

from __future__ import annotations

import hashlib
import io
import os
import platform
import re
import shutil
import signal
import subprocess
import tarfile
import time
import urllib.error
import urllib.request
import zipfile
from pathlib import Path

from .edt import launcher

REPO = "https://github.com/DitriXNew/EDT-MCP"
PARTS = ("mcp/bundles/com.ditrix.edt.mcp.server/src/", "mcp/bundles/com.ditrix.edt.mcp.server/guides/", "tests/e2e/tools/", "docs/")
FEATURE = "com.ditrix.edt.mcp.server.feature.feature.group,com.ditrix.edt.mcp.server.semantic.feature.feature.group"
ECLIPSE = "https://archive.eclipse.org/eclipse/downloads/drops4/R-4.38-202512010920/eclipse-platform-4.38-linux-gtk-x86_64.tar.gz"
ECLIPSE_SHA512 = "e498da6b1203409a9902760d29d6d91f37fa0fa2622cb3b75af517c21ab8dec191439868a4da6a00e6c4829aba9c4f65ef61a6f629dd75e258f609e0de6ead7c"
# The same components that the project CI installs.
CHANNELS = {"29": "2027.1", "28": "2026.2", "27": "2026.1"}
IUS = ",".join(f"com._1c.g5.v8.dt.{x}" for x in ("feature.feature.group", "platform.support_v8.5.1.feature.feature.group", "profiling.feature.feature.group", "bsl.extension", "extension.feature.group", "bp.scheme.feature.feature.group")) + ",com.e1c.v8codestyle.feature.feature.group"


def repos(channel: str) -> list[str]:
    return [f"https://edt.1c.ru/downloads/releases/ruby/{channel}/", "https://download.eclipse.org/releases/2025-12/",
            "https://download.eclipse.org/tools/orbit/downloads/drops/R20211213173813/repository/", "https://download.eclipse.org/tools/orbit/simrel/orbit-aggregation/release/4.38.0/"]


def fetch(url: str) -> bytes:
    with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "edt-mcp-release-scan"}), timeout=280) as r:
        return r.read()


def vkey(v: str) -> tuple[int, ...]:
    return tuple(int(x) for x in re.findall(r"\d+", v)[:3])


def published(below: str | None = None) -> str:
    """The latest release with an attached archive; below means strictly earlier than this version."""
    text = fetch(f"{REPO}.git/info/refs?service=git-upload-pack").decode("utf-8", "replace")
    for v in reversed([v for v in sorted(set(re.findall(r"refs/tags/v(\d+\.\d+\.\d+)(?=[\n^])", text)), key=vkey) if below is None or vkey(v) < vkey(below)][-12:]):
        try:
            fetch(f"{REPO}/releases/download/v{v}/SHA256SUMS")
            return v
        except urllib.error.HTTPError as e:
            if e.code != 404:
                raise
    raise SystemExit("No release with a ready archive was found.")


def site(version: str, cache: Path) -> Path:
    """The unpacked plugin update archive, verified against SHA256SUMS."""
    dest = cache / f"plugin-{version}"
    if (dest / "p2.index").is_file() or (dest / "content.jar").is_file():
        return dest
    base, name = f"{REPO}/releases/download/v{version}/", f"MCP-EDT.v{version}.zip"
    print(f"  downloading {base}{name}", flush=True)
    data, sums = fetch(base + name), fetch(base + "SHA256SUMS").decode()
    want = next((line.split()[0] for line in sums.splitlines() if line.endswith(name)), "")
    if hashlib.sha256(data).hexdigest() != want:
        raise SystemExit(f"The checksum of {name} does not match SHA256SUMS.")
    part = dest.with_suffix(".part")
    shutil.rmtree(part, ignore_errors=True)
    zipfile.ZipFile(io.BytesIO(data)).extractall(part)
    part.rename(dest)
    return dest


def source(version: str, cache: Path) -> Path:
    """Release sources: only what the report needs."""
    dest = cache / f"source-{version}"
    if dest.is_dir():
        return dest
    url = f"https://codeload.github.com/DitriXNew/EDT-MCP/tar.gz/refs/tags/v{version}"
    print(f"  downloading {url}", flush=True)
    part = dest.with_suffix(".part")
    shutil.rmtree(part, ignore_errors=True)
    with tarfile.open(fileobj=io.BytesIO(fetch(url)), mode="r:gz") as tar:
        for m in tar:
            rel = m.name.partition("/")[2]
            if m.isfile() and rel.startswith(PARTS) and ".." not in rel.split("/"):
                p = part / rel
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_bytes(tar.extractfile(m).read())  # type: ignore[union-attr]
    part.rename(dest)
    return dest


def run_limited(cmd: list[str], out: object, limit: float) -> int | None:
    """Runs a command with all it starts (EDT, its Java, the virtual display); None if it ran past the limit and was stopped."""
    p = subprocess.Popen(cmd, stdin=subprocess.DEVNULL, stdout=out, stderr=subprocess.STDOUT, start_new_session=os.name != "nt")  # type: ignore[arg-type]
    try:
        return p.wait(limit)
    except subprocess.TimeoutExpired:
        if os.name == "nt":
            subprocess.run(["taskkill", "/T", "/F", "/PID", str(p.pid)], capture_output=True)
        else:
            try:
                os.killpg(p.pid, signal.SIGKILL)
            except (ProcessLookupError, PermissionError):
                pass
        try:
            p.wait(30)
        except subprocess.TimeoutExpired:
            pass
        return None


INSTALL_LIMIT = 20 * 60  # seconds for one p2 director run; a normal one takes a few minutes


def director(home: Path, java: Path | None, sites: list[str], ius: str, log: Path, tries: int = 3) -> None:
    """Installs components with EDT itself (p2 director). The 1C site refuses requests at times, hence several attempts."""
    exe = launcher(home)
    cmd = [str(exe), *(["-vm", str(java / "bin" / ("java.exe" if os.name == "nt" else "java"))] if java else []), "-nosplash", "-consoleLog", "-application", "org.eclipse.equinox.p2.director", "-repository", ",".join(sites), "-installIU", ius,
           "-destination", str(home), "-profileProperties", "org.eclipse.update.install.features=true", "-tag", "edt-mcp-release-scan", "-vmargs", "-Declipse.p2.mirrors=false", "-Dorg.eclipse.equinox.p2.transport.ecf.retry=5"]
    if platform.system() == "Linux" and not os.environ.get("DISPLAY") and shutil.which("xvfb-run"):
        cmd = ["xvfb-run", "-a", *cmd]
    for n in range(tries):
        with open(log, "wb") as out:
            code = run_limited(cmd, out, INSTALL_LIMIT)
        if code == 0:
            return
        if code is None:
            print(f"  installation did not end in {INSTALL_LIMIT // 60} minutes", flush=True)
        print(f"  installation failed, attempt {n + 1} of {tries}", flush=True)
        time.sleep(15)
    raise SystemExit("Could not install components into EDT. End of the log:\n" + "\n".join(log.read_text(encoding="utf-8", errors="replace").splitlines()[-12:]))


def base(channel: str, java: Path | None, cache: Path) -> Path:
    """1C:EDT from the public update site on top of Eclipse, as in the project CI. Linux x86_64 only."""
    dest = cache / f"edt-{channel}"
    if (dest / "ready").is_file():
        return dest / "eclipse"
    if platform.system() != "Linux" or platform.machine() != "x86_64":
        raise SystemExit("Specify an installed EDT: --edt DIR. The scanner can download it only on Linux x86_64.")
    if not java:
        raise SystemExit("EDT needs Java 25: specify --java JDK_DIR.")
    print(f"Installing 1C:EDT {channel} from edt.1c.ru, about 1.2 GB. This is needed only once.", flush=True)
    data = fetch(ECLIPSE)
    if hashlib.sha512(data).hexdigest() != ECLIPSE_SHA512:
        raise SystemExit("The Eclipse checksum does not match.")
    shutil.rmtree(dest, ignore_errors=True)
    dest.mkdir(parents=True)
    with tarfile.open(fileobj=io.BytesIO(data), mode="r:gz") as tar:
        tar.extractall(dest, **({"filter": "tar"} if hasattr(tarfile, "tar_filter") else {}))
    director(dest / "eclipse", java, repos(channel), IUS, dest / "install.log", 5)
    (dest / "ready").write_text(channel, encoding="utf-8")
    return dest / "eclipse"


def channel_of(home: Path, default: str) -> str:
    """The EDT version by its folder: the update site depends on it."""
    for p in sorted((home / "plugins").glob("com._1c.g5.v8.dt.core_*")):
        return CHANNELS.get(p.name.split("_")[-1].split(".")[0], default)
    return default


def with_plugin(home: Path, channel: str, plugin: Path, name: str, java: Path | None, cache: Path) -> Path:
    """A copy of EDT with the required plugin version. The original EDT is not changed."""
    dest = cache / f"{name}-on-{channel}"
    if (dest / "ready").is_file():
        return dest / "edt"
    print(f"  installing plugin {name} into a copy of EDT {channel}", flush=True)
    shutil.rmtree(dest, ignore_errors=True)
    shutil.copytree(home, dest / "edt", symlinks=True)
    for ini in (dest / "edt").glob("*.ini"):  # a relative path to Java would stop working in the copy
        lines = ini.read_text(encoding="utf-8", errors="surrogateescape").splitlines()
        for i, line in enumerate(lines[:-1]):
            if line.strip() == "-vm" and not Path(lines[i + 1].strip()).is_absolute() and (home / lines[i + 1].strip()).exists():
                lines[i + 1] = str((home / lines[i + 1].strip()).resolve())
                ini.write_text("\n".join(lines) + "\n", encoding="utf-8", errors="surrogateescape")
    director(dest / "edt", java, [plugin.resolve().as_uri(), *repos(channel)], FEATURE, dest / "install.log")
    (dest / "ready").write_text(name, encoding="utf-8")
    return dest / "edt"
