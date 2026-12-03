#!/usr/bin/env python3
"""Check EDT class references in changed Java classes against OSGi manifests.

Run after compilation, for example from the repository root:
  python3 source/check-edt-visibility.py --base origin/master \
    --main-classes <compiled bundle classes> --test-classes <compiled test classes> \
    --plugins <EDT 2026.2 plugins> --plugins <Eclipse target plugins>

javap -v includes class/descriptor constants and reflective class-name string
literals. Nested classes are included. Main code must use the host's wiring;
tests may also use the fragment's imports. Require-Bundle exposes only exports
(including reexports), never arbitrary classes in the required jar. This is a
static visibility check, not an OSGi resolver or a live EDT test.
"""

import argparse
from collections import defaultdict
from pathlib import Path
import re
import subprocess
import sys
from zipfile import BadZipFile, ZipFile


BUNDLE = "mcp/bundles/com.ditrix.edt.mcp.server"
TESTS = "mcp/tests/com.ditrix.edt.mcp.server.tests"
EDT_NAME = re.compile(r"com[/.](?:_1c|e1c)(?:[/.][\w$]+)+")


def split_header(value, delimiter=","):
    """OSGi delimiters inside quoted version ranges/directives are not separators."""
    return re.split(delimiter + r'(?=(?:[^"\\]*(?:\\.[^"\\]*)*"[^"\\]*(?:\\.[^"\\]*)*")*[^"\\]*$)', value)


def manifest(data):
    unfolded = data.decode("utf-8").replace("\r\n", "\n").replace("\n ", "")
    # Only the main section contains bundle wiring, not per-entry sections.
    return dict(line.split(": ", 1) for line in unfolded.split("\n\n", 1)[0].splitlines() if ": " in line)


def clauses(value):
    for raw in split_header(value):
        parts = [part.strip() for part in split_header(raw, ";")]
        names, attrs = [], {}
        for part in parts:
            if "=" in part:
                key, val = part.split("=", 1)
                attrs[key.rstrip(":")] = val.strip('"')
            elif part:
                names.append(part)
        for name in names:
            yield name, attrs


def version(value):
    fields = value.split(".", 3)
    numbers = [int(field) for field in fields[:3]]
    return (*numbers, *([0] * (3 - len(numbers))), fields[3] if len(fields) > 3 else "")


def matches(actual, required=""):
    if not required:
        return True
    if required[0] not in "[(":
        return version(actual) >= version(required)
    low, high = required[1:-1].split(",")
    candidate = version(actual)
    return ((candidate >= version(low) if required[0] == "[" else candidate > version(low))
            and (candidate <= version(high) if required[-1] == "]" else candidate < version(high)))


def inventory(roots):
    bundles = defaultdict(list)
    exporters = defaultdict(list)
    for jar in sorted({jar for root in roots for jar in root.rglob("*.jar")}):
        try:
            with ZipFile(jar) as archive:
                headers = manifest(archive.read("META-INF/MANIFEST.MF"))
                name = headers.get("Bundle-SymbolicName", "").split(";", 1)[0]
                if not name:
                    continue
                bundle = {"name": name, "version": headers.get("Bundle-Version", "0"), "path": jar,
                          "headers": headers, "classes": {n for n in archive.namelist()
                                                             if n.startswith(("com/_1c/", "com/e1c/"))}}
                bundles[name].append(bundle)
                for package, attrs in clauses(headers.get("Export-Package", "")):
                    if package.startswith(("com._1c.", "com.e1c.")):
                        exporters[package].append((bundle, attrs))
        except (KeyError, BadZipFile):
            continue
    return bundles, exporters


def required_exports(headers, bundles, seen=None):
    result = defaultdict(list)
    seen = set() if seen is None else seen
    for name, attrs in clauses(headers.get("Require-Bundle", "")):
        candidates = [b for b in bundles.get(name, []) if matches(b["version"], attrs.get("bundle-version", ""))]
        if not candidates:
            if attrs.get("resolution") == "optional":
                continue
            raise ValueError(f"Required bundle {name} {attrs.get('bundle-version', '')} absent from --plugins")
        bundle = max(candidates, key=lambda b: version(b["version"]))
        if name in seen:
            continue
        seen.add(name)
        for package, export in clauses(bundle["headers"].get("Export-Package", "")):
            result[package].append((bundle, export))
        reexports = ",".join(raw for raw in split_header(bundle["headers"].get("Require-Bundle", ""))
                             if any(a.get("visibility") == "reexport" for _, a in clauses(raw)))
        for package, providers in required_exports({"Require-Bundle": reexports}, bundles, seen).items():
            result[package].extend(providers)
    return result


def providers(package, headers, bundles, exporters):
    imports = dict(clauses(headers.get("Import-Package", "")))
    if package not in imports:
        return required_exports(headers, bundles).get(package, [])
    attrs = imports[package]
    return [(b, e) for b, e in exporters.get(package, [])
            if matches(e.get("version", "0"), attrs.get("version", ""))
            and (not attrs.get("bundle-symbolic-name") or attrs["bundle-symbolic-name"] == b["name"])
            and matches(b["version"], attrs.get("bundle-version", ""))]


def references(javap, files):
    result = set()
    output = subprocess.run([javap, "-v", "-p", *map(str, files)], check=True, capture_output=True, text=True).stdout
    for line in output.splitlines():
        constant = re.match(r"\s*#\d+\s+=\s+Utf8\s+(.*)", line)
        if constant:
            # Binary names cover Class.forName literals; descriptors/signatures
            # contain L<internal-name>; or L<internal-name><type-arguments>.
            # A model namespace URI containing a package name is not a class.
            names = ([constant[1]] if EDT_NAME.fullmatch(constant[1]) else
                     re.findall(r"L(com/(?:_1c|e1c)(?:/[\w$]+)+)(?=[;<])", constant[1]))
            result.update(name.replace("/", ".") for name in names)
    return result


def changed_sources(repo, base):
    def git(*args):
        return subprocess.check_output(["git", "-C", str(repo), *args], text=True).splitlines()

    common = git("merge-base", base, "HEAD")[0]
    # Include committed branch changes, index/worktree changes, and new Java files.
    names = set(git("diff", "--name-only", "--diff-filter=ACMR", common))
    names.update(git("ls-files", "--others", "--exclude-standard"))
    return sorted(name for name in names if name.endswith(".java") and (repo / name).is_file())


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--base", default="origin/master")
    parser.add_argument("--main-classes", type=Path, required=True)
    parser.add_argument("--test-classes", type=Path, required=True)
    parser.add_argument("--plugins", type=Path, action="append", required=True)
    parser.add_argument("--javap", default="javap")
    args = parser.parse_args()
    repo = Path(__file__).resolve().parent.parent
    host = manifest((repo / BUNDLE / "META-INF/MANIFEST.MF").read_bytes())
    fragment = manifest((repo / TESTS / "META-INF/MANIFEST.MF").read_bytes())
    bundles, exporters = inventory(args.plugins)
    errors, checked, classes = [], set(), set()
    for source in changed_sources(repo, args.base):
        prefix, output, wiring = ((BUNDLE, args.main_classes, [host]) if source.startswith(BUNDLE + "/src/")
                                  else (TESTS, args.test_classes, [host, fragment]))
        if not source.startswith(prefix + "/src/"):
            continue
        relative = Path(source.removeprefix(prefix + "/src/")).with_suffix("")
        primary = output / relative.with_suffix(".class")
        if not primary.is_file():
            errors.append(f"{source}: compiled class missing: {primary}")
            continue
        files = [primary, *sorted(primary.parent.glob(primary.stem + "$*.class"))]
        if any(file.stat().st_mtime < (repo / source).stat().st_mtime for file in files):
            errors.append(f"{source}: compiled classes are older than the source; recompile first")
            continue
        classes.update(files)
        for name in sorted(references(args.javap, files)):
            package = name.rpartition(".")[0]
            member = name.replace(".", "/") + ".class"
            available = [provider for headers in wiring for provider in providers(package, headers, bundles, exporters)]
            legal = [(b, e) for b, e in available if member in b["classes"]
                     and e.get("x-internal", "false") != "true"
                     and (not e.get("x-friends") or host["Bundle-SymbolicName"].split(";")[0]
                          in e["x-friends"].split(","))]
            status = "OK" if legal else "MISSING"
            print(f"{status} {source}: {name}")
            checked.add((prefix, name))
            if not legal:
                errors.append(f"{source}: {name}: no visible public export matching Import-Package/Require-Bundle")
    if not classes:
        errors.append("No changed Java class files were checked; verify --base and compilation outputs")
    for error in errors:
        print("ERROR " + error, file=sys.stderr)
    print(f"EDT visibility: {len(classes)} class files, {len(checked)} distinct scope/class references, "
          f"{len(errors)} errors")
    return bool(errors)


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (OSError, ValueError, subprocess.CalledProcessError) as exc:
        sys.exit(str(exc))
