"""The proxy's CI runs when a plugin source its MirroredSourcesTest reads changes.

MirroredSourcesTest compares plugin sources with the proxy's copies, but it runs only in the Proxy workflow,
and that workflow starts only on the paths it lists. A pinned plugin file missing from those paths lets a change
to the plugin's copy alone through, and the drift surfaces in somebody else's pull request. This test derives the
pinned files from MirroredSourcesTest itself, so a new pin without its path fails here, in the Build workflow.
"""

import fnmatch
import os
import re
import unittest


ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
MIRROR_TEST = os.path.join(ROOT, "proxy", "src", "test", "java", "com", "ditrix", "edt", "mcp", "proxy",
                           "MirroredSourcesTest.java")
WORKFLOW = os.path.join(ROOT, ".github", "workflows", "proxy.yml")
TRIGGERS = ("push", "pull_request")


def pinned_plugin_files():
    """The repository paths of the plugin files MirroredSourcesTest reads: each `<BASE>.resolve("...")` of a base
    declared as `PROXY.resolveSibling("...")`, and the type of each `Type.NAME` a REFUSALS table of a plugin file
    names (the test resolves those in the plugin's sources). A base resolved with anything but a literal fails:
    this test could not say which file it is."""
    with open(MIRROR_TEST, encoding="utf-8") as stream:
        source = stream.read()
    bases = dict(re.findall(r'\b(PLUGIN_\w+)\s*=\s*PROXY\s*\.\s*resolveSibling\(\s*"([^"]+)"\s*\)', source))
    if not bases:
        raise AssertionError("%s declares no plugin base (PLUGIN_* = PROXY.resolveSibling(...))" % MIRROR_TEST)
    files = set()
    for base, argument in re.findall(r'\b(%s)\s*\.\s*resolve\(\s*([^)]*)\)' % "|".join(bases), source):
        literal = re.fullmatch(r'"([^"]+)"', argument.strip())
        if literal is None:
            raise AssertionError("%s resolves %s with %r, not a literal path" % (MIRROR_TEST, base, argument))
        files.add(bases[base] + "/" + literal.group(1))
    for path in sorted(files):
        files.update(_refusal_table_types(path, bases.values()))
    return files


def _refusal_table_types(path, bases):
    """The sources of the types `Type.NAME` the REFUSALS table of a plugin file names, if it has one."""
    with open(os.path.join(ROOT, path), encoding="utf-8") as stream:
        text = stream.read()
    start = text.find(" REFUSALS = {")
    if start < 0:
        return set()
    table = text[start:text.find("\n    };", start)]
    types = set()
    for name in set(re.findall(r'\b([A-Z]\w*[a-z]\w*)\s*\.\s*[A-Z][A-Z0-9_]*\b', re.sub(r'"(?:[^"\\]|\\.)*"', '""', table))):
        # A base can hold another (the plugin module holds its test sources): one file found under both is one source.
        found = sorted({os.path.relpath(os.path.join(directory, name + ".java"), ROOT).replace(os.sep, "/")
                        for base in bases for directory, _, names in os.walk(os.path.join(ROOT, base))
                        if name + ".java" in names})
        if len(found) != 1:
            raise AssertionError("%s names the type %s in its REFUSALS table: sources %s" % (path, name, found))
        types.update(found)
    return types


def workflow_paths():
    """The `paths:` entries of each trigger of the Proxy workflow, by trigger."""
    with open(WORKFLOW, encoding="utf-8") as stream:
        lines = stream.read().splitlines()
    paths = {}
    trigger = None
    listing = False
    for line in lines:
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        indent = len(line) - len(line.lstrip())
        key = re.fullmatch(r"(\w+):.*", line.strip())
        if indent == 2 and key:
            trigger = key.group(1)
            listing = False
        elif indent == 0:
            trigger = None
            listing = False
        elif trigger and indent == 4:
            listing = line.strip() == "paths:"
            if listing:
                paths[trigger] = []
        elif trigger and listing:
            entry = re.fullmatch(r"-\s*'([^']+)'|-\s*\"([^\"]+)\"|-\s*(\S+)", line.strip())
            if entry is None:
                raise AssertionError("%s: a paths entry this test cannot read: %r" % (WORKFLOW, line))
            paths[trigger].append(next(group for group in entry.groups() if group))
    return paths


class ProxyWorkflowPathsTest(unittest.TestCase):

    def test_every_plugin_file_the_mirror_guard_reads_triggers_the_proxy_workflow(self):
        pinned = pinned_plugin_files()
        self.assertTrue(pinned, "no plugin file found in MirroredSourcesTest")
        for path in sorted(pinned):
            self.assertTrue(os.path.isfile(os.path.join(ROOT, path)), "MirroredSourcesTest reads %s: no such file" % path)
        paths = workflow_paths()
        for trigger in TRIGGERS:
            self.assertIn(trigger, paths, "%s has no paths: under %s" % (WORKFLOW, trigger))
            missing = [path for path in sorted(pinned)
                       if not any(fnmatch.fnmatchcase(path, pattern) for pattern in paths[trigger])]
            self.assertEqual([], missing, "pinned by MirroredSourcesTest, but a change to them alone does not run the "
                             "Proxy workflow on %s: add them to its paths:" % trigger)

    def test_every_plugin_file_the_proxy_workflow_lists_exists(self):
        for trigger, entries in sorted(workflow_paths().items()):
            stale = [entry for entry in entries if not any(character in entry for character in "*?[")
                     and not os.path.isfile(os.path.join(ROOT, entry))]
            self.assertEqual([], stale, "listed under %s paths: of %s, but no such file (moved?)" % (trigger, WORKFLOW))


if __name__ == "__main__":
    unittest.main()
