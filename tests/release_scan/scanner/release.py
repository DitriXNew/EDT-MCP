"""The builds the scan compares, and the EDT they are installed into. No GitHub token is needed."""

from __future__ import annotations

import hashlib
import http.client
import io
import json
import os
import platform
import re
import shutil
import subprocess
import tarfile
import time
import urllib.request
import zipfile
from pathlib import Path

from .edt import build_of, java_of, launcher, stop_tree

RELEASES = "https://github.com/DitriXNew/EDT-MCP/releases/download"
FEATURES = "com.ditrix.edt.mcp.server.feature.feature.group,com.ditrix.edt.mcp.server.semantic.feature.feature.group"
# The same base as the env of .github/workflows/e2e-tests.yml; test_workflows.py compares the two.
ECLIPSE = "https://archive.eclipse.org/eclipse/downloads/drops4/R-4.38-202512010920/eclipse-platform-4.38-linux-gtk-x86_64.tar.gz"
ECLIPSE_SHA512 = "e498da6b1203409a9902760d29d6d91f37fa0fa2622cb3b75af517c21ab8dec191439868a4da6a00e6c4829aba9c4f65ef61a6f629dd75e258f609e0de6ead7c"
CHANNELS = {"29": "2027.1", "28": "2026.2", "27": "2026.1"}
IUS = ["com._1c.g5.v8.dt.feature.feature.group", "com._1c.g5.v8.dt.platform.support_v8.5.1.feature.feature.group", "com._1c.g5.v8.dt.profiling.feature.feature.group",
       "com._1c.g5.v8.dt.bsl.extension", "com._1c.g5.v8.dt.extension.feature.group", "com._1c.g5.v8.dt.bp.scheme.feature.feature.group",
       "com.e1c.v8codestyle.feature.feature.group", "com._1c.g5.v8.dt.thirdparty.feature.group"]
INSTALL = 20 * 60  # seconds for one p2 director run; a normal one takes a few minutes


class Unavailable(Exception):
    """A build or an EDT that cannot be prepared; the argument is a reason code of scanner/publish.py."""


def repos(channel: str) -> list[str]:
    return [f"https://edt.1c.ru/downloads/releases/ruby/{channel}/", "https://download.eclipse.org/releases/2025-12/",
            "https://download.eclipse.org/tools/orbit/downloads/drops/R20211213173813/repository/", "https://download.eclipse.org/tools/orbit/simrel/orbit-aggregation/release/4.38.0/"]


def channel_of(home: Path) -> str:
    """The EDT line by its folder: the update site depends on it."""
    return CHANNELS.get(build_of(home).split(".")[0], "")


def fetch(url: str) -> bytes:
    with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "release-scan"}), timeout=280) as r:
        return r.read()


def plugin(spec: str, cache: Path) -> tuple[Path, str]:
    """(p2 folder, digest) of a build: X.Y.Z of a published release, or a p2 folder or zip of a build."""
    if re.fullmatch(r"v?\d+\.\d+\.\d+", spec):
        return released(spec.lstrip("v"), cache)
    path = Path(spec).resolve()
    if path.is_file():
        data = path.read_bytes()
        return unpacked(data, cache / f"build-{hashlib.sha256(data).hexdigest()[:16]}"), hashlib.sha256(data).hexdigest()
    if not any((path / name).is_file() for name in ("p2.index", "content.jar", "content.xml.xz")):
        raise Unavailable("build-not-found")
    h = hashlib.sha256()
    for file in sorted(p for p in path.rglob("*") if p.is_file()):
        h.update(f"{file.relative_to(path).as_posix()}\0{hashlib.sha256(file.read_bytes()).hexdigest()}\n".encode())
    return path, h.hexdigest()


def released(version: str, cache: Path) -> tuple[Path, str]:
    """A published release. The kept archive is checked against SHA256SUMS of the release on every use."""
    name = f"MCP-EDT.v{version}.zip"
    kept = cache / name
    try:
        sums = fetch(f"{RELEASES}/v{version}/SHA256SUMS").decode("utf-8", "replace")
        want = next((line.split()[0] for line in sums.splitlines() if line.split()[1:] in ([name], ["*" + name])), "")
        if not kept.is_file() or hashlib.sha256(kept.read_bytes()).hexdigest() != want:
            kept.parent.mkdir(parents=True, exist_ok=True)
            kept.write_bytes(fetch(f"{RELEASES}/v{version}/{name}"))
    except (OSError, http.client.HTTPException) as e:  # URLError is an OSError
        raise Unavailable("release-not-downloaded") from e
    data = kept.read_bytes()
    if hashlib.sha256(data).hexdigest() != want:
        kept.unlink()
        raise Unavailable("release-checksum-mismatch")
    return unpacked(data, cache / f"build-{want[:16]}"), want


def unpacked(data: bytes, dest: Path) -> Path:
    shutil.rmtree(dest, ignore_errors=True)  # from the checked archive every time: a kept folder proves nothing
    zipfile.ZipFile(io.BytesIO(data)).extractall(dest)
    return dest


def director(home: Path, java: Path | None, sites: list[str], ius: str, log: Path, tries: int, end: float) -> bool:
    """Installs components with EDT itself (p2 director). The 1C site refuses requests at times, hence several attempts."""
    cmd = [str(launcher(home)), *(["-vm", str(java / "bin" / ("java.exe" if os.name == "nt" else "java"))] if java else []), "-nosplash", "-consoleLog", "-application", "org.eclipse.equinox.p2.director", "-repository", ",".join(sites), "-installIU", ius,
           "-destination", str(home), "-profileProperties", "org.eclipse.update.install.features=true", "-tag", "release-scan", "-vmargs", "-Declipse.p2.mirrors=false", "-Dorg.eclipse.equinox.p2.transport.ecf.retry=5"]
    if platform.system() == "Linux" and not os.environ.get("DISPLAY") and shutil.which("xvfb-run"):
        cmd = ["xvfb-run", "-a", *cmd]
    for n in range(tries):
        with open(log, "ab") as out:
            if limited(cmd, out, min(INSTALL, end - time.monotonic())) == 0:
                return True
        if time.monotonic() + 15 > end:
            raise Unavailable("time-budget")
        print(f"  attempt {n + 1} of {tries} to install components into EDT failed", flush=True)
        if n + 1 < tries:
            time.sleep(15)
    return False


def limited(cmd: list[str], out: object, limit: float) -> int | None:
    """Runs a command with all it starts; None if it ran past the limit and was stopped."""
    if limit <= 0:
        return None
    proc = subprocess.Popen(cmd, stdin=subprocess.DEVNULL, stdout=out, stderr=subprocess.STDOUT, start_new_session=os.name != "nt")  # type: ignore[arg-type]
    try:
        return proc.wait(limit)
    except subprocess.TimeoutExpired:
        stop_tree(proc)
        return None


def base(channel: str, java: Path | None, cache: Path, end: float) -> Path:
    """1C:EDT from the public update site on top of Eclipse, as in the project CI. Linux x86_64 only."""
    dest = cache / f"edt-{channel}"
    identity = {"eclipse": ECLIPSE_SHA512, "repositories": repos(channel), "units": IUS, "java": java_of(java), "machine": f"{platform.system()}-{platform.machine()}"}
    try:
        kept = json.loads((dest / "ready").read_text(encoding="utf-8"))
    except (OSError, ValueError):
        kept = None
    if kept == {**identity, "edt": build_of(dest / "eclipse")}:
        return dest / "eclipse"
    if platform.system() != "Linux" or platform.machine() != "x86_64" or java is None or channel not in CHANNELS.values():
        raise Unavailable("edt-not-given")
    print(f"Installing 1C:EDT {channel} from edt.1c.ru, about 1.2 GB. This is needed only once.", flush=True)
    try:
        data = fetch(ECLIPSE)
    except (OSError, http.client.HTTPException) as e:
        raise Unavailable("edt-not-installed") from e
    if hashlib.sha512(data).hexdigest() != ECLIPSE_SHA512:
        raise Unavailable("edt-not-installed")
    shutil.rmtree(dest, ignore_errors=True)
    dest.mkdir(parents=True)
    with tarfile.open(fileobj=io.BytesIO(data), mode="r:gz") as tar:
        tar.extractall(dest, **({"filter": "tar"} if hasattr(tarfile, "tar_filter") else {}))
    if not director(dest / "eclipse", java, repos(channel), ",".join(IUS), dest / "install.log", 5, end):
        raise Unavailable("edt-not-installed")
    (dest / "ready").write_text(json.dumps({**identity, "edt": build_of(dest / "eclipse")}), encoding="utf-8")
    return dest / "eclipse"


def with_plugin(home: Path, site: Path, dest: Path, java: Path | None, end: float) -> Path:
    """A new copy of EDT in `dest` with the build installed. The given EDT is not changed."""
    channel = channel_of(home)
    if not channel:
        raise Unavailable("edt-not-supported")
    shutil.rmtree(dest, ignore_errors=True)
    dest.mkdir(parents=True)
    shutil.copytree(home, dest / "edt", symlinks=True)
    for ini in (dest / "edt").glob("*.ini"):  # a relative path to Java would stop working in the copy
        lines = ini.read_text(encoding="utf-8", errors="surrogateescape").splitlines()
        for i, line in enumerate(lines[:-1]):
            if line.strip() == "-vm" and not Path(lines[i + 1].strip()).is_absolute() and (home / lines[i + 1].strip()).exists():
                lines[i + 1] = str((home / lines[i + 1].strip()).resolve())
                ini.write_text("\n".join(lines) + "\n", encoding="utf-8", errors="surrogateescape")
    # From its own repository alone, the build can add nothing but its own bundles. Given the EDT repositories too, p2
    # also swaps third-party bundles of EDT, another set each time, and the two builds would run in different EDTs.
    # They are offered only to a build that needs something this EDT does not have.
    own = [site.resolve().as_uri()]
    if not director(dest / "edt", java, own, FEATURES, dest / "install.log", 1, end) and not director(dest / "edt", java, [*own, *repos(channel)], FEATURES, dest / "install.log", 3, end):
        raise Unavailable("plugin-not-installed")
    return dest / "edt"
