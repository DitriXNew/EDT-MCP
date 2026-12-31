#!/usr/bin/env python3
"""
EDT-MCP e2e harness — the shared base every per-tool test imports.

Owns: the HTTP/JSON-RPC(+SSE) client, the git-fixture isolation helpers
(TestConfiguration is a committed fixture; on-disk truth is git), and all
assertion helpers including error-quality. Tests call these; they never
re-implement them. See SKILL.md for the full guide.

Python stdlib only. No third-party dependencies.
"""

import base64
import collections
import contextlib
import difflib
import fnmatch
import functools
import hashlib
import http.client
import json
import math
import os
import re
import socket
import struct
import subprocess
import tempfile
import threading
import time
import urllib.request
import urllib.error
import uuid
import zlib

# The plugin's sources: the e2e reads the server's numbers and texts from them (declared) instead of keeping copies.
SERVER_SOURCES = os.path.join(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))), "mcp",
                              "bundles", "com.ditrix.edt.mcp.server", "src", "com", "ditrix", "edt", "mcp", "server")

_JAVA_TOKENS = re.compile(r'\s+|//[^\n]*|/\*.*?\*/|"((?:[^"\\\n]|\\.)*)"|([0-9][0-9_]*)[lL]?|([A-Za-z_][\w.]*)|(.)',
                          re.S)
_JAVA_ESCAPES = {"n": "\n", "t": "\t", "r": "\r", "b": "\b", "f": "\f", "0": "\0", "s": " "}
# A string or a character literal, kept; or a comment (group 1), which declared() reads past.
_JAVA_COMMENTS = re.compile(r'"(?:[^"\\\n]|\\.)*"|\'(?:[^\'\\\n]|\\.)*\'|(//[^\n]*|/\*.*?\*/)', re.S)


def declared(path, name):
    """The value of the static final constant `name` that SERVER_SOURCES/`path` (or `path`, when absolute) declares: an
    int, a long or a String, written as a literal or built from literals and other constants (`NAME`, `Type.NAME`) with
    + - * / and String.format. A declaration in a comment is none. A missing file or declaration, one declared more than
    once in the file (a nested type's beside its own), or a form this does not evaluate, raises AssertionError: the e2e
    must not go on with a stale number or text."""
    return _java_constant(os.path.normpath(os.path.join(SERVER_SOURCES, path)), name, ())


def _java_constant(file, name, seen):
    if (file, name) in seen:
        raise AssertionError("%s: %s is defined in terms of itself" % (file, name))
    try:
        with open(file, encoding="utf-8") as stream:
            source = stream.read()
    except OSError as error:
        raise AssertionError("cannot read %s: %s" % (file, error)) from None
    source = _JAVA_COMMENTS.sub(lambda token: " " if token.group(1) else token.group(0), source)
    found = list(re.finditer(r"\bstatic\s+final\s+[\w.<>\[\]]+\s+" + re.escape(name)
                             + r'\s*=\s*((?:"(?:[^"\\\n]|\\.)*"|[^;"])*);', source))
    if not found:
        raise AssertionError("%s declares no constant %s" % (file, name))
    if len(found) > 1:
        raise AssertionError("%s declares %s %d times - a nested type's beside its own? - so which one is meant is "
                             "unknown" % (file, name, len(found)))
    match = found[0]
    tokens = []
    for token in _JAVA_TOKENS.finditer(match.group(1)):
        text, number, word, other = token.groups()
        if text is not None:
            tokens.append(("text", re.sub(r"\\(u+[0-9a-fA-F]{4}|.)", _java_escape, text)))
        elif number is not None:
            tokens.append(("number", int(number.replace("_", ""))))
        elif word is not None:
            tokens.append(("word", word))
        elif other is not None:
            tokens.append(("op", other))
    reader = _JavaExpression(file, source, name, tokens, seen + ((file, name),))
    value = reader.sum()
    if reader.at < len(tokens):
        reader.unsupported()
    return value


def _java_escape(escape):
    sequence = escape.group(1)
    if sequence[0] == "u":
        return chr(int(sequence.lstrip("u"), 16))
    return _JAVA_ESCAPES.get(sequence, sequence)


class _JavaExpression:
    """Evaluates the initializer of one constant, with the precedence and the left-to-right + that Java has."""

    def __init__(self, file, source, name, tokens, seen):
        self.file, self.source, self.name, self.tokens, self.seen, self.at = file, source, name, tokens, seen, 0

    def unsupported(self):
        raise AssertionError("%s: the initializer of %s is not a form declared() evaluates: %r"
                             % (self.file, self.name, self.tokens))

    def peek(self, op):
        return self.at < len(self.tokens) and self.tokens[self.at] == ("op", op)

    def take(self, op):
        if not self.peek(op):
            self.unsupported()
        self.at += 1

    def sum(self):
        value = self.product()
        while self.peek("+") or self.peek("-"):
            plus = self.peek("+")
            self.at += 1
            right = self.product()
            if plus and (isinstance(value, str) or isinstance(right, str)):
                value = str(value) + str(right)
            elif isinstance(value, int) and isinstance(right, int):
                value = value + right if plus else value - right
            else:
                self.unsupported()
        return value

    def product(self):
        value = self.operand()
        while self.peek("*") or self.peek("/"):
            times = self.peek("*")
            self.at += 1
            right = self.operand()
            if not (isinstance(value, int) and isinstance(right, int)) or (not times and right == 0):
                self.unsupported()
            # Java's integer division truncates toward zero.
            value = value * right if times else (abs(value) // abs(right)) * (1 if (value < 0) == (right < 0) else -1)
        return value

    def operand(self):
        if self.at >= len(self.tokens):
            self.unsupported()
        kind, value = self.tokens[self.at]
        self.at += 1
        if kind in ("text", "number"):
            return value
        if (kind, value) == ("op", "-"):
            right = self.operand()
            if not isinstance(right, int):
                self.unsupported()
            return -right
        if (kind, value) == ("op", "("):
            value = self.sum()
            self.take(")")
            return value
        if (kind, value) == ("word", "String.format"):
            return self.format()
        if kind != "word" or value.count(".") > 1:
            self.unsupported()
        owner, _, constant = value.rpartition(".")
        file = java_type_file(self.file, self.source, owner) if owner else self.file
        return _java_constant(file, constant, self.seen)

    def format(self):
        self.take("(")
        if self.at < len(self.tokens) and self.tokens[self.at] == ("word", "Locale.ROOT"):
            self.at += 1
            self.take(",")
        template = self.sum()
        values = []
        while self.peek(","):
            self.at += 1
            values.append(self.sum())
        self.take(")")
        if not isinstance(template, str) or re.search(r"%(?![sd%n])", template):
            self.unsupported()
        try:
            return template.replace("%n", "\n") % tuple(values)
        except (TypeError, ValueError):
            self.unsupported()


def java_type_file(file, source, owner):
    """Resolve a type imported from the plugin or declared in the file's package."""
    imported = re.search(r"^import\s+com\.ditrix\.edt\.mcp\.server\.((?:\w+\.)*)" + re.escape(owner) + r"\s*;",
                         source, re.M)
    if imported:
        return os.path.join(SERVER_SOURCES, *imported.group(1).split(".")[:-1], owner + ".java")
    return os.path.join(os.path.dirname(file), owner + ".java")


def cleanup_cluster_registration_probe(name, server, reference, registration_id=None):
    """Remove only an exact synthetic probe from the launcher file, even if EDT cannot see it.

    Normal cleanup uses the application ID first. The fallback uses delete_infobase's
    explicit registration UUID path, never rewrites the launcher file itself, and
    returns the number of leftovers so the test fails on leaked registrations.
    """
    if not re.fullmatch(r"McpServerRegistration_McpRegistrationProbe_[0-9a-f]{16}", name):
        raise ValueError("launcher cleanup requires a uniquely named cluster registration probe")
    if name != "McpServerRegistration_" + reference or server != "localhost:1541":
        raise ValueError("launcher cleanup target does not match the synthetic probe")
    path = os.environ.get("EDT_MCP_INFOBASE_LIST")
    if not path:
        path = (os.path.join(os.environ["APPDATA"], "1C", "1CEStart", "ibases.v8i")
                if os.name == "nt" else
                os.path.expanduser("~/.1C/1cestart/ibases.v8i"))
    if not os.path.isfile(path):
        return 0
    with open(path, "rb") as stream:
        original = stream.read()
    starts = list(re.finditer(rb"(?m)^(?:\xef\xbb\xbf)?\[([^\r\n]+)\]\r?$", original))
    removals = []
    for index, match in enumerate(starts):
        # Some launcher files place a UTF-8 BOM before the first section header.
        if match.group(1).decode("utf-8") != name:
            continue
        end = starts[index + 1].start() if index + 1 < len(starts) else len(original)
        section = original[match.start():end]
        connect = re.search(rb"(?m)^Connect=(.*)\r?$", section)
        if not connect or connect.group(1).rstrip(b"\r").decode("utf-8") != (
                'Srvr="%s";Ref="%s";' % (server, reference)):
            raise AssertionError("refusing to remove a probe whose launcher address differs")
        identifier = re.search(rb"(?m)^ID=([^\r\n]+)", section)
        if registration_id is None or identifier is None or (
                identifier.group(1).decode("ascii").lower() != str(uuid.UUID(registration_id))):
            raise AssertionError("refusing launcher cleanup without the exact returned registrationId")
        removals.append((match.start(), end))
    if not removals:
        return 0
    if len(removals) != 1:
        raise AssertionError("ambiguous probe name in launcher list; inspect it in EDT")
    result = call("delete_infobase", {"projectName": PROJECT, "infobaseName": name,
                  "registrationId": registration_id,
                  "deleteRegistration": True, "deleteDatabaseFiles": False, "confirm": True})
    assert_ok(result, "cleanup a cluster probe independently of application visibility")
    with open(path, "rb") as stream:
        remaining = stream.read()
    assert ("[" + name + "]").encode("utf-8") not in remaining, "probe is still in the launcher file"
    return len(removals)

# ──────────────────────────────────────────────────────────────────────────────
# Configuration (read once at import; the orchestrator sets env BEFORE importing)
# ──────────────────────────────────────────────────────────────────────────────
MCP_HOST = os.environ.get("MCP_HOST", "127.0.0.1")
MCP_PORT = os.environ.get("MCP_PORT", "8765")
PROJECT = os.environ.get("MCP_PROJECT", "TestConfiguration")      # EDT project NAME (for MCP calls)

HARNESS_DIR = os.path.dirname(os.path.abspath(__file__))          # tests/e2e
REPO_ROOT = os.path.abspath(os.path.join(HARNESS_DIR, "..", ".."))
# The 1C fixture lives under tests/ (grouped with this suite + the YAXUnit test
# extension), so its git path is NOT the same as the EDT project name. Keep the
# two decoupled: PROJECT is the name MCP calls use; PROJECT_REL is the git path.
# Override with MCP_PROJECT_REL if the fixture is relocated again.
PROJECT_REL = os.environ.get("MCP_PROJECT_REL", "tests/" + PROJECT)  # git path rel to repo root (fwd slashes for git)
PROJECT_DIR = os.path.join(REPO_ROOT, *PROJECT_REL.split("/"))       # absolute project dir

# Wall-clock when this run started (module import happens once, before the first test).
# The EDT log ratchet uses it to look only at entries THIS run produced, so a stale workspace
# log full of yesterday's noise cannot fail - or silently pass - today's run.
RUN_STARTED_AT = time.time()

# The YAXUnit test suite lives in a SEPARATE EDT extension project (V8ExtensionNature)
# named "<base>.tests" — breakpoints in the test modules resolve against THIS project,
# not the base configuration. Override with MCP_TESTS_PROJECT if the layout changes.
TESTS_PROJECT = os.environ.get("MCP_TESTS_PROJECT", PROJECT + ".tests")
# Git path of the extension fixture (its EDT project dir is "tests", under tests/), kept
# decoupled from the extension's EDT NAME like PROJECT_REL. The tests only READ it, but a
# stale EDT model can autosave a manual editor edit back to it, so the end-of-run cleanup
# reverts this too and re-syncs the model — a session must leave the WHOLE tree clean.
TESTS_PROJECT_REL = os.environ.get("MCP_TESTS_PROJECT_REL", "tests/tests")

# The EXTERNAL-OBJECTS fixture (V8ExternalObjectsNature, issue #309): a project whose roots
# are its own external data processors / reports, linked to TestConfiguration as its base.
# It is a THIRD project kind - neither a configuration nor an extension - and the tools
# resolved FQNs in it against the BASE configuration until #309 was fixed.
EXT_OBJECTS_PROJECT = os.environ.get("MCP_EXT_OBJECTS_PROJECT", "ExternalObjects")
EXT_OBJECTS_REL = os.environ.get("MCP_EXT_OBJECTS_REL", "tests/ExternalObjects")

# The VENDOR-SUPPORT fixture (issue #642): a base configuration whose Configuration.distr locks
# some objects (and the configuration itself) while others stay editable, so the writing tools'
# support guard is proved against EDT's own verdict. Touched only by its own test file.
SUPPORTED_PROJECT = os.environ.get("MCP_SUPPORTED_PROJECT", "SupportedConfiguration")
SUPPORTED_REL = os.environ.get("MCP_SUPPORTED_REL", "tests/SupportedConfiguration")

# Fixture projects not every stand loads. Their model sync is best-effort at setup, and a reset
# includes one only when that sync succeeded or a call's outcome says it was written.
OPTIONAL_FIXTURE_PROJECTS = (EXT_OBJECTS_PROJECT, SUPPORTED_PROJECT)
# The fixtures whose models are built on PROJECT's: EDT restarts them whenever PROJECT is cleaned.
PROJECT_DEPENDENTS = (TESTS_PROJECT, EXT_OBJECTS_PROJECT)

# Opt-in gate for the ATTENDED live-infobase round-trip suite (test_live_roundtrip.py).
# Those tests drive a REAL 1C runtime-client launch / debug session against a running
# infobase with YAXUnit installed — heavy, stateful, and absent in headless CI. They
# SKIP (E2ESkip) unless this is set, so a normal `run_all.py` stays green without an
# infobase. Set EDT_MCP_LIVE_INFOBASE=1 (attended) to actually run them.
LIVE_INFOBASE = os.environ.get("EDT_MCP_LIVE_INFOBASE", "").strip() not in ("", "0", "false", "no")
# Set by the E2E 2027.1 (LanguageTool) workflow: LanguageTool is installed, so its not-available sentinel is a
# failure there, not the no-LanguageTool branch of the translation tests.
LANGUAGETOOL_EXPECTED = os.environ.get("EDT_MCP_LANGUAGETOOL_E2E", "").strip() not in ("", "0", "false", "no")
# Launch configuration name the live suite drives (a runtime-client config that points
# at the TestConfiguration infobase). Override with MCP_LIVE_LAUNCH_CONFIG.
LIVE_LAUNCH_CONFIG = os.environ.get("MCP_LIVE_LAUNCH_CONFIG", "TestConfiguration Thin Client")

MCP_URL = "http://%s:%s/mcp" % (MCP_HOST, MCP_PORT)
HEALTH_URL = "http://%s:%s/health" % (MCP_HOST, MCP_PORT)

# Per-CALL HTTP timeout (seconds). A single MCP call that exceeds this raises a socket
# timeout instead of blocking forever; run_all's per-TEST timeout is the outer backstop
# that fails the test and aborts the run. Generous by default — clean_project can
# legitimately take a while, especially right after a -clean relaunch. Override with
# MCP_CALL_TIMEOUT.
CALL_TIMEOUT = float(os.environ.get("MCP_CALL_TIMEOUT", "180"))


def project_ready_timeout(default=180):
    """How long a project - or a headless host - may take to become ready, in s: E2E_PROJECT_READY_TIMEOUT, read at
    each call. 180 suits a warm local workspace; a headless host boots EDT and imports its projects first, so its
    driver passes a longer default. A cold runner indexes for minutes and sets the variable higher."""
    return int(os.environ.get("E2E_PROJECT_READY_TIMEOUT", str(default)))

# Budget (seconds) for reset_model to out-wait the derived-data recompute a write-metadata
# test schedules. A rename of a REFERENCED object (e.g. a common module) keeps the project
# BUILDING for a long time while EDT revalidates its dependents; clean_project is REFUSED
# until that settles, so reset_model must wait at least this long before (and after) the
# clean — otherwise the clean is refused, the model is left un-reset, and the NEXT rename
# blocks for minutes on EDT's still-draining pipeline (DerivedDataManager.blockAsyncPipeline).
# Defaults to the ready timeout but never below 300s (a short local default would expire
# mid-drain). The per-test --test-timeout must exceed it. Override with E2E_MODEL_SETTLE_TIMEOUT.
MODEL_SETTLE_TIMEOUT = int(os.environ.get(
    "E2E_MODEL_SETTLE_TIMEOUT",
    str(max(project_ready_timeout(), 300))))

# reset_model's POST-CONDITION probe: objects the committed fixture always has and no test
# may leave renamed or deleted (a rename test that targets one must be reverted by the same
# reset). Resolving them is the only direct evidence that clean_project's re-import actually
# landed — 'clean_project ok' + 'project ready' can both hold while the model still carries
# the previous test's write (see reset_model).
#
# It is a LIST because a change INSIDE one object is all this brace can see, and one object is
# not a representative sample of the fixture. It deliberately does NOT have to enumerate every
# object the suite RENAMES: naming - an object created, deleted or renamed - is the INVENTORY
# brace's job (_top_object_inventory), which sees the whole top level in one call and therefore
# cannot rot as tests are added. Keeping the two braces to their own questions is what stopped
# this list from being a hand-maintained mirror of the suite: it once had to list the renamed
# CommonModule.Calc, and the next rename test to be written (CascadeEn) was of course not added
# to it, so the reset certified a model that still carried the rename.
#
# Override the whole set with E2E_BASELINE_PROBE_FQN (comma-separated) if the fixture's
# canonical objects are ever renamed.
BASELINE_PROBE_FQNS = [
    fqn.strip() for fqn in os.environ.get(
        "E2E_BASELINE_PROBE_FQN",
        "Catalog.Catalog,CommonModule.Calc,CommonModule.OK").split(",")
    if fqn.strip()
]

NON_BASE_PROBE_FQNS = {
    TESTS_PROJECT: [
        fqn.strip() for fqn in os.environ.get(
            "E2E_TESTS_BASELINE_PROBE_FQN",
            "CommonModule.Calc,Catalog.Catalog.Form.ItemForm").split(",")
        if fqn.strip()
    ],
    EXT_OBJECTS_PROJECT: [
        fqn.strip() for fqn in os.environ.get(
            "E2E_EXTERNAL_OBJECTS_BASELINE_PROBE_FQN",
            "ExternalDataProcessor.ExtProc,"
            "ExternalDataProcessor.ExtProc.Form.MainForm").split(",")
        if fqn.strip()
    ],
    SUPPORTED_PROJECT: [
        fqn.strip() for fqn in os.environ.get(
            "E2E_SUPPORTED_BASELINE_PROBE_FQN",
            "Catalog.Locked,Catalog.Open").split(",")
        if fqn.strip()
    ],
}

# The fixture projects that HAVE a configuration root of their own (an external-objects project
# has none), so the root brace of the reset post-condition is captured for exactly these.
ROOT_FINGERPRINT_PROJECTS = (PROJECT, TESTS_PROJECT, SUPPORTED_PROJECT)

# Kept as the single-value alias some tests/messages still read.
BASELINE_PROBE_FQN = BASELINE_PROBE_FQNS[0]

# get_metadata_details reports a PER-OBJECT failure under this heading inside an otherwise
# SUCCESSFUL response, so it is how the probe tells "the model answered" from "the model answered
# that my probe objects are gone". It is the tool's documented structural marker for the section.
_DETAILS_ERROR_HEADING = "## Errors"

# How many full revert + clean_project cycles reset_model may spend getting the model back
# to the baseline before it gives up and stops the run. >1 because the lost race it recovers
# from (an async disk export landing after the revert) is one-shot: the second cycle reverts
# what that export wrote and re-imports it. Not a timeout knob — each cycle re-does the work,
# it does not merely wait longer. Override with E2E_MODEL_RESET_ATTEMPTS.
MODEL_RESET_ATTEMPTS = int(os.environ.get("E2E_MODEL_RESET_ATTEMPTS", "3"))

# Within ONE such cycle, the two ways it can fail have SEPARATE budgets, because they are
# separate failures with separate diagnoses and separate fixes:
#   * the project never reports ready, so clean_project would only be refused — waiting is the
#     only remedy, and the fix is a longer E2E_MODEL_SETTLE_TIMEOUT;
#   * clean_project itself keeps coming back isError — waiting does not help, EDT does.
# Sharing one budget let three failed settles consume the whole allowance and then report
# "clean_project did not succeed in 3 attempts" — a verdict on a call that had never been made,
# and an abort that had never once tried the thing it was aborting over.
MODEL_CLEAN_ATTEMPTS = int(os.environ.get("E2E_MODEL_CLEAN_ATTEMPTS", "3"))
MODEL_SETTLE_ATTEMPTS = int(os.environ.get("E2E_MODEL_SETTLE_ATTEMPTS", "3"))

# Transient "Project is building ... Please wait and retry" refusal: when a call arrives
# while EDT is still recomputing derived data (heaviest right after a big write-metadata
# test, and slow to drain on an under-powered CI runner), the server REFUSES it UPFRONT
# with this message and NO side effect. That message is never an assertion target, so
# call() transparently re-issues the SAME call until it clears (or this budget elapses) —
# stabilizing the slower matrix legs without masking real results (a genuine success/error
# returns unchanged on the next attempt). Override with E2E_BUILDING_RETRY_TIMEOUT.
BUILDING_RETRY_TIMEOUT = int(os.environ.get("E2E_BUILDING_RETRY_TIMEOUT", "120"))
# The server's derived-data "still building, retry" refusal, in an error channel.
_BUILDING_REFUSAL_RE = re.compile(r"Project is building|Please wait and retry", re.IGNORECASE)

# Every transient building refusal call() received this run, as the server worded it. call()
# retries them away, so without this record no test could ever look at their text (issue #769:
# the wording leaked a JVM object identity for months while every refusal was silently retried).
# Capped so a long run cannot grow it without bound; the first refusals are as good as any.
_BUILDING_REFUSALS_SEEN = []
_BUILDING_REFUSALS_CAP = 200


def building_refusals_seen():
    """The texts of the transient building refusals call() has received so far this run."""
    return list(_BUILDING_REFUSALS_SEEN)

# The longest ONE logical call() can take: the retry loop keeps re-issuing a building refusal for
# BUILDING_RETRY_TIMEOUT, the attempt in flight when that elapses still gets its full CALL_TIMEOUT,
# and the backoff sleep before it is capped at 10s. Budgeting a clean_project at CALL_TIMEOUT alone
# understates all three.
_LOGICAL_CALL_CEILING = math.ceil(CALL_TIMEOUT) + BUILDING_RETRY_TIMEOUT + 10

# The longest wait_for_project_ready(MODEL_SETTLE_TIMEOUT) can actually take. Its deadline gates
# the START of each poll, so the poll in flight when the budget runs out still gets its own full
# ceiling, plus the 2s sleep between polls. Budgeting the settle at MODEL_SETTLE_TIMEOUT alone
# understates it - and understating it here is not conservative, it is the opposite: the budget
# would run out early and cut off a clean_project attempt the pre-change code always made.
_SETTLE_CEILING = MODEL_SETTLE_TIMEOUT + _LOGICAL_CALL_CEILING + 2

# One settle plus one clean_project: the MCP part of a revert+clean iteration, which is all of it
# that can plausibly run long. The git revert between them is local and unbounded only in theory.
_RESET_CYCLE_CEILING = _SETTLE_CEILING + _LOGICAL_CALL_CEILING

# Wall-clock budget for ONE revert+clean cycle. It exists for one purpose: to stop the SEPARATE
# attempt counters above from multiplying iterations. By count alone the worst case doubled, from
# CLEAN iterations to CLEAN+SETTLE ones, which is time the single shared budget never had.
#
# Sized at the full CLEAN_ATTEMPTS cycles so that in the ORDINARY failure - clean_project simply
# being refused, settle after settle succeeding - every configured attempt starts with room to
# spare and the budget is never what ends the cycle. It is NOT a promise that the counters always
# win: interleave a settle failure before each refused clean and the time runs out first (with the
# defaults, 612+922+612+922 = 3068 against a 2766 budget), which is the trade being made on
# purpose - the counters alone permit CLEAN+SETTLE iterations, roughly twice what the single shared
# budget ever had. What must not happen is that the abort then LIES about it, and it does not:
# _clean_failure_cause names the budget when the budget is what stopped it.
#
# A budget, NOT a hard stop. Neither a settle nor a clean_project can be cancelled once started and
# the deadline is only checked where an iteration BEGINS, so the cycle can overrun it by the one
# iteration already under way - worst case CLEAN_ATTEMPTS+1 cycles, against CLEAN_ATTEMPTS before
# the split and CLEAN_ATTEMPTS+SETTLE_ATTEMPTS without a budget at all. The pathological case was
# already above run_all's --test-timeout before this branch (on CI one cycle alone can approach
# 35 minutes); this narrows the regression rather than pretending to close it.
MODEL_RESET_BUDGET = int(os.environ.get(
    "E2E_MODEL_RESET_BUDGET", str(MODEL_CLEAN_ATTEMPTS * _RESET_CYCLE_CEILING)))

# The MCP protocol version the server speaks: McpConstants.PROTOCOL_VERSION.
SERVER_PROTOCOL_VERSION = declared("protocol/McpConstants.java", "PROTOCOL_VERSION")
# The MCP protocol version this client speaks (sent as the MCP-Protocol-Version header, per the Streamable HTTP
# transport spec): the server's, unless MCP_PROTOCOL_VERSION names another.
PROTOCOL_VERSION = os.environ.get("MCP_PROTOCOL_VERSION", SERVER_PROTOCOL_VERSION)
# The JSON-RPC error of a message that is not a valid request: McpConstants.ERROR_INVALID_REQUEST.
INVALID_REQUEST = declared("protocol/McpConstants.java", "ERROR_INVALID_REQUEST")

_REQUEST_ID = 0
# Captured from the server's InitializeResult response (Mcp-Session-Id header). The server
# issues one on every initialize and VALIDATES it from then on (400 without it, 404 for an
# unknown or terminated one), so echoing it is not optional: without initialize() having run,
# every call below would be refused.
_SESSION_ID = None

# The headers of a session and of the protocol version: McpConstants.HEADER_SESSION_ID, HEADER_PROTOCOL_VERSION.
SESSION_HEADER = declared("protocol/McpConstants.java", "HEADER_SESSION_ID")
PROTOCOL_VERSION_HEADER = declared("protocol/McpConstants.java", "HEADER_PROTOCOL_VERSION")


# ──────────────────────────────────────────────────────────────────────────────
# Errors
# ──────────────────────────────────────────────────────────────────────────────
class E2EAssertion(Exception):
    """Raised when an e2e assertion fails (a normal test failure)."""


class E2ECallTimeout(Exception):
    """One MCP call exceeded MCP_CALL_TIMEOUT.

    NOT the same as a failed call: the request was never answered, so the server may still be
    RUNNING it - a write tool keeps mutating the model after we walk away. Measured on CI: a
    rename_metadata_object the client abandoned at 300s completed server-side at 301s
    ("Completed tools/call: rename_metadata_object in 301090ms, outcome=ok" followed by
    "Client connection lost: Broken pipe") and left the object renamed, so the next test failed
    on a fixture nobody had touched. Nothing here can cancel that call, so the run must STOP
    rather than read - or try to reset - a model somebody else is still writing.
    """


class E2EModelResetFailed(Exception):
    """clean_project could not be gotten to succeed within its retry budget - raised by both
    reset_model() (per-test model cleanup) and final_cleanup() (start/end-of-run sync), and by
    either one's FINAL settle wait reporting the project still not ready afterward.

    Either way the in-memory model may still carry an unsynchronised change (the just-finished
    test's write, or whatever a stale session/manual edit left behind), and the next reader - the
    next test, or a caller trusting a "clean" run - would inherit it. Silently continuing is what
    used to turn one real failure into two (or report a run green over a model that was never
    actually back in sync), so this is raised rather than swallowed, and callers must not treat
    it as best-effort.
    """


class E2ESkip(Exception):
    """Raised to SKIP a test (an unmet precondition, not a failure).

    The orchestrator reports these as `skip` and does NOT count them against the
    run, so the gated live-infobase suite stays out of the way of a headless run.
    """


def _fail(msg):
    raise E2EAssertion(msg)


def dirty_calc_address():
    """Attended windowed run: append an unsaved comment to fixture Calc, keeping its positions."""
    if os.environ.get("EDT_MCP_DIRTY_CALC") != "1":
        raise E2ESkip("requires the Calc editor with a trailing unsaved comment (EDT_MCP_DIRTY_CALC=1)")
    address = {"projectName": PROJECT, "fqn": "CommonModule.Calc"}
    saved = call("get_module_structure", address)
    assert_ok(saved, "verify dirty editor precondition")
    prefix = "> **Unsaved editor changes:** An open editor has unsaved changes in "
    dirty = [path for line in saved.text.splitlines() if line.startswith(prefix)
             for path in line[len(prefix):].partition("; this answer shows the saved file.")[0].split(", ")]
    assert f"/{PROJECT}/src/CommonModules/Calc/Module.bsl" in dirty, saved.text
    return address


# Set by CI when the runner lacks a native library EDT's form editor loads (#1668). A form render refused there
# for want of the editor page says nothing about the tool, so the test is skipped with that reason.
FORM_EDITOR_LIBS_MISSING = os.environ.get("EDT_MCP_FORM_EDITOR_LIBS_MISSING", "")
_FORM_RENDER_TOOLS = frozenset({"get_form_screenshot", "get_form_layout_snapshot"})
_FORM_EDITOR_UNAVAILABLE = ("WYSIWYG page is not available", "WYSIWYG viewer is not available")


_form_editor_needed = threading.local()


class _FormEditorUnavailable(E2ESkip):
    """The skip a refused form render gets on a host without the editor's library; needs_form_editor tells it
    from a test's own skips."""


def needs_form_editor(fn):
    """Mark a test that cannot pass without EDT's form editor (put it under @e2e_test). Only inside such a
    test does a form render refused for want of the editor become a skip; a test whose refusal must come
    before the editor is touched (an invalid mode, an unknown argument) still fails if it reaches the editor.
    The project must still be clean when that skip comes: the refused render opened the editor, and a change
    it left on disk fails the test. A marked test therefore makes no edit before its first render."""
    @functools.wraps(fn)
    def wrapper(*args, **kwargs):
        _form_editor_needed.on = True
        try:
            return fn(*args, **kwargs)
        except _FormEditorUnavailable:
            assert_no_diff("a form render refused for want of the editor")
            raise
        finally:
            _form_editor_needed.on = False
    return wrapper


def _skip_without_form_editor(tool, result):
    if getattr(_form_editor_needed, "on", False):
        skip_without_form_editor(tool, result)


def skip_without_form_editor(tool, result):
    """Skip now if CI reported the editor's library missing and this render was refused for want of the editor.
    For a test that first checks what holds without the editor (state unchanged by the call) and only then
    needs a rendered answer: call it after those checks instead of marking the whole test."""
    if (FORM_EDITOR_LIBS_MISSING and tool in _FORM_RENDER_TOOLS and result.is_error
            and any(s in result.error_text() for s in _FORM_EDITOR_UNAVAILABLE)):
        raise _FormEditorUnavailable(
            "the form editor cannot open on this host: %s is missing (#1668)" % FORM_EDITOR_LIBS_MISSING)


def requires_live_infobase(reason=""):
    """Gate an ATTENDED live-infobase test. Raises E2ESkip unless EDT_MCP_LIVE_INFOBASE
    is set, so the test is skipped (not failed) in a normal headless run. Call this as
    the FIRST line of every test in test_live_roundtrip.py."""
    if not LIVE_INFOBASE:
        raise E2ESkip(
            "live-infobase round-trip skipped (set EDT_MCP_LIVE_INFOBASE=1 to run)"
            + (": " + reason if reason else ""))


# Allowed roots: the stand declares them in EDT_MCP_ALLOWED_ROOTS (name=folder;...), the same value the
# server reads, so a test can name its scratch folders the way a caller does.
ALLOWED_ROOTS_ENV = "EDT_MCP_ALLOWED_ROOTS"


def allowed_roots():
    """The stand's Allowed roots as [(name, folder)], from EDT_MCP_ALLOWED_ROOTS; empty when unset."""
    roots = []
    for entry in os.environ.get(ALLOWED_ROOTS_ENV, "").split(";"):
        name, sep, folder = entry.strip().partition("=")
        if sep and name.strip() and folder.strip():
            roots.append((name.strip(), os.path.realpath(folder.strip())))
    return roots


def rooted(path):
    """A local folder or file as a location parameter takes it: '<root>/<relative path>'."""
    real = os.path.realpath(str(path))
    best = None
    for name, folder in allowed_roots():
        try:
            relative = os.path.relpath(real, folder)
        except ValueError:
            continue  # another drive
        if relative == os.pardir or relative.startswith(os.pardir + os.sep) or os.path.isabs(relative):
            continue
        if best is None or len(folder) > len(best[1]):
            best = (name, folder, relative)
    if best is None:
        _fail("%s is under no Allowed root; set %s on the stand and for the suite (e.g. 'tmp=%s')"
              % (path, ALLOWED_ROOTS_ENV, tempfile.gettempdir()))
    name, _, relative = best
    return name if relative == os.curdir else name + "/" + relative.replace(os.sep, "/")


def unrooted(value):
    """The real local location of a '<root>/<relative path>' value, or of any other path."""
    text = str(value)
    head, _, rest = text.replace("\\", "/").partition("/")
    for name, folder in allowed_roots():
        if head.lower() == name.lower():
            return os.path.realpath(os.path.join(folder, *[p for p in rest.split("/") if p]))
    return os.path.realpath(text)


# ──────────────────────────────────────────────────────────────────────────────
# MCP client (real black-box client over HTTP; handles SSE framing)
# ──────────────────────────────────────────────────────────────────────────────
class Result:
    def __init__(self, raw):
        self.raw = raw
        result = raw.get("result", {}) if isinstance(raw, dict) else {}
        self.result = result
        self.is_error = bool(result.get("isError", False))
        self.structured = result.get("structuredContent")
        self.text = _extract_text(result)
        self.rpc_error = raw.get("error") if isinstance(raw, dict) else None

    def error_text(self):
        """Best-effort human-readable error string (structured.error, then text, then rpc error)."""
        if isinstance(self.structured, dict) and self.structured.get("error"):
            return str(self.structured.get("error"))
        if self.text:
            return self.text
        if self.rpc_error:
            return str(self.rpc_error.get("message", self.rpc_error))
        return ""


def _extract_text(result):
    content = result.get("content") or []
    if content and isinstance(content[0], dict):
        c0 = content[0]
        if c0.get("text"):
            return c0["text"]
        res = c0.get("resource")
        if isinstance(res, dict) and res.get("text"):
            return res["text"]
    return ""


def _parse_response(text):
    """Parse a Streamable-HTTP response body: a bare JSON object, or SSE event frames.

    Robust to multiple events and `event:`/`id:`/`data:` lines (the 2025-11-25
    transport may stream several messages); returns the last JSON-RPC response
    object (the one carrying result/error)."""
    t = text.strip()
    if t.startswith("{"):
        return json.loads(t)
    events, cur = [], []
    for line in t.splitlines():
        if line.startswith("data:"):
            cur.append(line[5:].lstrip())
        elif not line.strip():
            if cur:
                events.append("\n".join(cur))
                cur = []
    if cur:
        events.append("\n".join(cur))
    for payload in reversed(events):
        try:
            obj = json.loads(payload)
            if isinstance(obj, dict) and ("result" in obj or "error" in obj):
                return obj
        except Exception:
            pass
    return json.loads(t)  # last resort: raise with detail


# Set once a call times out. After that the server is still busy with work nobody can cancel,
# so EVERY later call is refused HERE rather than at each call site: a test-level `finally` that
# tears down its fixture (delete_project, delete_metadata, remove_breakpoint) would otherwise race
# the request we walked away from. The run is over at that point; the latch just makes it true
# everywhere instead of only where someone remembered to check.
_TIMED_OUT = False
_ABORT_REASON = "an earlier call timed out and may still be running"


def _request_headers(session=None, origin=None):
    """The headers of every MCP request this suite sends; the session and the Origin only when given."""
    headers = {
        "Content-Type": "application/json; charset=utf-8",
        "Accept": "application/json, text/event-stream",
        PROTOCOL_VERSION_HEADER: PROTOCOL_VERSION,
    }
    if session:
        headers[SESSION_HEADER] = session
    if origin:
        headers["Origin"] = origin
    return headers


_NO_PARAMS = object()


def rpc_message(method, params=_NO_PARAMS, request_id=None):
    """A JSON-RPC 2.0 message: a request when `request_id` is given, a notification otherwise.

    The `params` member is sent exactly as given - None as a JSON null - and left out when the argument
    is omitted, so a wire-contract test decides the envelope."""
    message = {"jsonrpc": "2.0"}
    if request_id is not None:
        message["id"] = request_id
    message["method"] = method
    if params is not _NO_PARAMS:
        message["params"] = params
    return message


def _http_request(message=None, session=None, origin=None, http_method="POST", url=None):
    """The urllib request of one message to the MCP endpoint; `message` None sends no body, as a DELETE does."""
    data = json.dumps(message).encode("utf-8") if message is not None else None
    return urllib.request.Request(url or MCP_URL, data=data, headers=_request_headers(session, origin),
                                  method=http_method)


def _post(method, params):
    global _REQUEST_ID, _SESSION_ID
    _REQUEST_ID += 1
    if _TIMED_OUT:
        raise E2ECallTimeout(
            "refusing to send %s: %s, so the run is over. (The latch, not a new timeout - see "
            "_TIMED_OUT.)" % (method, _ABORT_REASON))
    req = _http_request(rpc_message(method, params, _REQUEST_ID), session=_SESSION_ID)
    try:
        with urllib.request.urlopen(req, timeout=CALL_TIMEOUT) as resp:
            sid = resp.headers.get(SESSION_HEADER)
            if sid:
                _SESSION_ID = sid
            text = resp.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        try:
            text = e.read().decode("utf-8", "replace")
        except (TimeoutError, socket.timeout) as body_timeout:
            # Headers arrived, the body did not - still a call we cannot account for.
            _arm_timeout_latch(method, params)
            raise _call_timeout_error(body_timeout, method, params)
    except urllib.error.URLError as e:
        # A socket read timeout arrives either bare or wrapped in URLError, depending on the
        # Python build. Unclassified/writer timeouts become E2ECallTimeout; shared-table
        # reads keep an ordinary TimeoutError so earlier completed writes can be cleaned up.
        if isinstance(getattr(e, "reason", None), (TimeoutError, socket.timeout)):
            _arm_timeout_latch(method, params)
            raise _call_timeout_error(e, method, params)
        raise
    except (TimeoutError, socket.timeout) as e:
        _arm_timeout_latch(method, params)
        raise _call_timeout_error(e, method, params)
    return _parse_response(text)


def _is_read_only_model_request(method, params):
    return (method == "tools/call" and isinstance(params, dict)
            and _is_read_only_model_action(params.get("name"), params.get("arguments")))


def _arm_timeout_latch(method=None, params=None):
    """Read-only actions cannot leave an in-flight model mutation."""
    if _is_read_only_model_request(method, params):
        return
    abort_further_calls("an earlier call timed out and may still be running")


def abort_further_calls(reason):
    """Refuse every SUBSEQUENT MCP call AND every fixture reset, whatever is still holding the wire.

    Armed by a call timeout and by the orchestrator when it abandons a timed-out worker. Both
    mean the same thing: something we cannot cancel is still working, and every later request -
    a test's own teardown, a reset_model still in flight on the abandoned thread - would race it.
    Refusing at the ONE place they all pass through beats hoping each caller checks a flag.

    The git tree is frozen by the SAME act, because it is the same fact: a `git checkout` while
    EDT may still be exporting races a write we cannot see. Deriving both from one condition is
    the point - keeping two flags in step across two threads is how the window reopens.

    @return freeze_fixtures()'s verdict: False when a fixture reset was still running and did not
            finish within FIXTURE_FREEZE_WAIT, which the caller should say out loud"""
    global _TIMED_OUT, _ABORT_REASON
    _TIMED_OUT = True
    _ABORT_REASON = reason
    return freeze_fixtures()


# Failures that mean the request MAY have reached the server and its outcome is UNKNOWN - the only
# ones that justify stopping the run over a write. Deliberately not "any exception":
#   * a body we could not build (json.dumps on a bad argument) never left this process;
#   * a response we could not parse DID arrive, so nothing is still in flight;
# neither leaves work running that a cleanup could race, and aborting a suite over either would be
# a false alarm. http.client's own exceptions are listed because a truncated body (IncompleteRead)
# is not an OSError and is exactly the uncertain case.
_UNCERTAIN_TRANSPORT_ERRORS = (E2ECallTimeout, OSError, http.client.HTTPException)


def calls_aborted():
    """Has the latch been armed - i.e. is something uncancellable believed to be still running?

    The orchestrator asks after every test. A test can arm it without failing in a way the runner
    would otherwise recognise (a mutating request that died on the wire errors that ONE test), and
    from that moment every later call is refused anyway - so continuing would only manufacture
    cascade failures against tests that did nothing wrong."""
    return _TIMED_OUT


def abort_reason():
    """Why calls are being refused, in words fit to print. Meaningless unless calls_aborted()."""
    return _ABORT_REASON


def _call_timeout_error(cause, method, params):
    # The runner can still clean up earlier writes after a failed read.
    error = TimeoutError if _is_read_only_model_request(method, params) else E2ECallTimeout
    return error(_call_timeout_message(cause, method, params))


def _call_timeout_message(cause, method=None, params=None):
    if _is_read_only_model_request(method, params):
        return ("no response in %gs (MCP_CALL_TIMEOUT). The read-only request may still be "
                "running on the server. %s" % (CALL_TIMEOUT, cause))
    return ("no response in %gs (MCP_CALL_TIMEOUT). The server may still be RUNNING this call, "
            "so the model is not safe to read or even to reset - the run stops here. Check the "
            "EDT log for the matching 'Completed tools/call: ... in Nms' line to see whether it "
            "finished late (raise MCP_CALL_TIMEOUT) or never finished (a real hang). %s"
            % (CALL_TIMEOUT, cause))


def _clean_refused_as_busy(result):
    """clean_project began nothing because a project of the configuration is still building. Told by its fields:
    the clause that names the state of a busy project has several wordings."""
    payload = result.structured
    return (isinstance(payload, dict) and bool(payload.get("busyProjects"))
            and str(payload.get("error")).startswith("EDT did not start the clean build: "))


def _is_transient_building(result):
    """Whether a Result is the transient derived-data "Project is building ... please wait
    and retry" refusal — surfaced in any channel (an isError text, or a structured
    success=false envelope). The call was refused with NO side effect, so re-issuing it is
    safe and correct (it is never an assertion target)."""
    structured_error = (isinstance(result.structured, dict)
                        and result.structured.get("success") is False)
    if not result.is_error and not structured_error:
        return False
    # A committed or possibly still running write is not a refusal, whatever its text says.
    if isinstance(result.structured, dict) and (result.structured.get("mutationCommitted")
                                                or result.structured.get("mutationOutcomeUnknown")):
        return False
    # Neither is a finished job's error: polling it again changes nothing.
    if failed_job(result) is not None:
        return False
    if _clean_refused_as_busy(result):
        return True
    return bool(_BUILDING_REFUSAL_RE.search(result.error_text()))


_OUTPUT_SCHEMAS = None


def _output_schemas(refresh=False):
    """Cache each advertised tool's contract, including explicit schema-free entries."""
    global _OUTPUT_SCHEMAS
    if refresh:
        _OUTPUT_SCHEMAS = None
    if _OUTPUT_SCHEMAS is None:
        schemas, params, cursors = {}, {}, set()
        while True:
            raw = _post("tools/list", params)
            page = raw.get("result", {})
            if "error" in raw or not isinstance(page.get("tools"), list):
                raise AssertionError("tools/list: cannot load outputSchema contracts: %r" % raw)
            for tool in page["tools"]:
                schemas[tool["name"]] = tool.get("outputSchema")
            cursor = page.get("nextCursor")
            if not cursor:
                break
            if cursor in cursors:
                raise AssertionError("tools/list: repeated nextCursor %r" % cursor)
            cursors.add(cursor)
            params = {"cursor": cursor}
        _OUTPUT_SCHEMAS = schemas
    return _OUTPUT_SCHEMAS


def validate_output_schema(value, schema, tool, path="$"):
    """Validate the server's JSON Schema subset using only the standard library.

    Annotation keywords do not constrain instances. Unknown validation keywords fail
    closed so a new server schema feature cannot silently weaken this check.
    """
    def fail(rule, detail):
        raise AssertionError("%s structuredContent %s: %s: %s" % (tool, path, rule, detail))

    if isinstance(schema, bool):
        if not schema:
            fail("false schema", "no value is allowed")
        return
    supported = {"type", "properties", "items", "required", "enum", "additionalProperties",
                 "oneOf", "anyOf", "description", "title", "$schema", "$id", "$comment",
                 "default", "examples"}
    for keyword in schema:
        if keyword not in supported:
            fail("unsupported schema keyword", keyword)
    types = schema.get("type")
    if types is not None:
        types = types if isinstance(types, list) else [types]
        matches = {"object": isinstance(value, dict), "array": isinstance(value, list),
                   "string": isinstance(value, str), "boolean": isinstance(value, bool),
                   "null": value is None,
                   "integer": type(value) in (int, float) and value % 1 == 0,
                   "number": type(value) in (int, float)}
        if any(t not in matches for t in types):
            fail("type", "unsupported type %r" % types)
        if not any(matches[t] for t in types):
            fail("type", "expected %r, got %s" % (types, type(value).__name__))
    if "enum" in schema:
        # Python equates True with 1, unlike JSON Schema. Compare JSON values recursively.
        def equal(a, b):
            if isinstance(a, bool) or isinstance(b, bool):
                return type(a) is type(b) and a == b
            if isinstance(a, list) and isinstance(b, list):
                return len(a) == len(b) and all(equal(x, y) for x, y in zip(a, b))
            if isinstance(a, dict) and isinstance(b, dict):
                return a.keys() == b.keys() and all(equal(a[k], b[k]) for k in a)
            return a == b
        if not any(equal(value, candidate) for candidate in schema["enum"]):
            fail("enum", "%r is not one of %r" % (value, schema["enum"]))
    for keyword in ("oneOf", "anyOf"):
        if keyword in schema:
            count, errors = 0, []
            for alternative in schema[keyword]:
                try:
                    validate_output_schema(value, alternative, tool, path)
                    count += 1
                except AssertionError as error:
                    errors.append(str(error))
            if (keyword == "oneOf" and count != 1) or (keyword == "anyOf" and count == 0):
                fail(keyword, "%d matching alternatives; %s" % (count, "; ".join(errors)))
    if isinstance(value, dict):
        for name in schema.get("required", []):
            if name not in value:
                fail("required", "missing property %r" % name)
        properties = schema.get("properties", {})
        for name, member in value.items():
            member_path = path + "[" + json.dumps(name, ensure_ascii=True) + "]"
            if name in properties:
                validate_output_schema(member, properties[name], tool, member_path)
            elif "additionalProperties" in schema:
                if schema["additionalProperties"] is False:
                    raise AssertionError("%s structuredContent %s: additionalProperties: unexpected property"
                                         % (tool, member_path))
                validate_output_schema(member, schema["additionalProperties"], tool, member_path)
    if isinstance(value, list) and "items" in schema:
        for index, member in enumerate(value):
            validate_output_schema(member, schema["items"], tool, "%s[%d]" % (path, index))


def _validate_tool_output(tool, result):
    if result.is_error or result.rpc_error or "structuredContent" not in result.result:
        return
    if isinstance(result.structured, dict) and result.structured.get("success") is False:
        return
    schemas = _output_schemas()
    if tool not in schemas:
        schemas = _output_schemas(refresh=True)
    if tool not in schemas:
        raise AssertionError("%s structuredContent $: outputSchema discovery: tool is not advertised "
                             "by tools/list; enable its toolset before calling it" % tool)
    schema = schemas[tool]
    if schema is not None:
        validate_output_schema(result.structured, schema, tool)


def call(tool, arguments):
    """Send tools/call and return a Result.

    Transparently retries the transient "Project is building ... please wait and retry"
    refusal (derived data still recomputing — the call was refused with no side effect, so
    re-issuing the SAME call is safe). That message is never asserted on, so retrying it
    until it clears stabilizes the slower matrix legs without masking a real success/error
    (which returns unchanged on the next attempt). Bounded by BUILDING_RETRY_TIMEOUT; on
    expiry the building refusal is returned so the test fails loudly rather than hanging."""
    global _OUTPUT_SCHEMAS
    deadline = time.time() + BUILDING_RETRY_TIMEOUT
    attempt = 0
    # Record the attempt BEFORE issuing it, once for the whole retry loop. If the request dies
    # without a parseable answer (connection reset, truncated body, timeout), the server may
    # still have committed the write — recording only on the way out left the shortcut believing
    # nothing happened, so it skipped the reset and the next test inherited the mutation. An
    # unknown outcome counts as a mutation; a REFUSAL that was actually read back takes it back.
    # Prove the body can be built before counting the attempt. If this raises, nothing left this
    # process, so no outcome exists for anyone to read back.
    json.dumps({"name": tool, "arguments": arguments})
    if tool == "enable_toolset":
        _OUTPUT_SCHEMAS = None
    _record_attempt(tool, arguments)
    while True:
        try:
            raw = _post("tools/call", {"name": tool, "arguments": arguments})
        except _UNCERTAIN_TRANSPORT_ERRORS:
            # A MUTATING request that died IN FLIGHT is the same situation as one that timed out,
            # and gets the same treatment. The socket is gone; the server-side handler is not
            # necessarily gone with it, and it may still be committing the write. Cleaning up on top
            # of that - git-reverting the fixture, then clean_project - RACES it: the late commit or
            # export lands on the restored tree and leaks into the next test. So arm the same latch
            # a timeout arms, which also freezes the fixtures, and let the run stop. Reading a write
            # back is what makes it safe to undo; nothing else does.
            if (tool in MODEL_MUTATION_TOOLS and not _is_read_only_model_action(tool, arguments)
                    and not _TIMED_OUT):
                abort_further_calls(
                    "a %s request died in flight, so the server may still be executing it" % tool)
            raise
        result = Result(raw)
        building = _is_transient_building(result)
        if building and len(_BUILDING_REFUSALS_SEEN) < _BUILDING_REFUSALS_CAP:
            _BUILDING_REFUSALS_SEEN.append(result.error_text())
        if not building or time.time() >= deadline:
            if _runs_as_job_by_default(tool, arguments):
                # The pending answer and the job's final one are both validated; the outcome recorded is the final one.
                _validate_tool_output(tool, result)
                result = follow_pending(result, tool)
                _record_outcome(tool, arguments, result.is_error, result.structured)
                _validate_tool_output(tool, result)
                return result
            _record_outcome(tool, arguments, result.is_error, result.structured)
            _validate_tool_output(tool, result)
            _skip_without_form_editor(tool, result)
            return result
        attempt += 1
        time.sleep(min(2 * attempt, 10))


# A confirmed delete runs as a background job (#1080). A call that does not pass its own waitSeconds gets
# the job's final answer, as a synchronous call did; a test of the pending answer itself passes waitSeconds.
JOB_BY_DEFAULT_TOOLS = frozenset({"delete_metadata", "delete_project"})
# These run as a job whatever they are asked, a delete_infobase preview included.
ALWAYS_JOB_TOOLS = frozenset({"create_project", "create_infobase", "delete_infobase"})


def _runs_as_job_by_default(tool, arguments):
    """A delete preview is inline by contract: its pending answer must reach the test as sent."""
    confirm = arguments.get("confirm")
    confirmed = confirm is True or (isinstance(confirm, str) and confirm.lower() == "true")
    may_run_as_job = tool in ALWAYS_JOB_TOOLS or tool in JOB_BY_DEFAULT_TOOLS and confirmed
    return may_run_as_job and "waitSeconds" not in arguments


# ── Background-job answers: a long rename preview continues as a job (#803) ────────────
PENDING_PREFIX = "**Pending:**"
_JOB_ID_RE = re.compile(r"^\| jobId \| ([^|]+) \|\s*$", re.MULTILINE)
_JOB_FRONT_MATTER_ID_RE = re.compile(r"^jobId: ([^\r\n]+)$", re.MULTILINE)
_JOB_STATUS_RE = re.compile(r"^# Background job: (\S+)", re.MULTILINE)
_JOB_RESULT_MARKER = "\n## Result\n\n"
_JOB_POLL_WAIT_SECONDS = 45


def _text_result(text, is_error=False):
    """A Result carrying `text` as the tool's own answer, the shape a direct call would return."""
    result = {"content": [{"type": "text", "text": text}]}
    if is_error:
        result["isError"] = True
    return Result({"result": result})


def failed_job(status):
    """The `job` facts (owningTool, status, elapsed, progress) of a get_job_status answer that reports a FAILED
    job, or None. A failed job is answered as an error, so this tells it from a poll that itself was refused."""
    job = status.structured.get("job") if status.is_error and isinstance(status.structured, dict) else None
    return job if isinstance(job, dict) and job.get("status") == "failed" else None


def started_job_id(started, ctx=""):
    """The jobId of a just started background job. The job may already have FAILED when the start answers, so a
    failed job's error answer names it too; any other error is a refused start and fails the test."""
    if failed_job(started) is not None:
        job_id = started.structured.get("jobId")
    else:
        assert_ok(started, ctx)
        match = _JOB_ID_RE.search(started.text)
        job_id = match.group(1).strip() if match else None
    if not job_id:
        _fail("%s: the start names no jobId:\n%s" % (ctx or "started_job_id", started.text))
    return job_id


def follow_pending(result, ctx="", writes=False):
    """Return what the call would have answered had it not continued as a background job.

    A Pending or running FrontMatter answer, or a JSON answer {success: true, status: "running",
    jobId} (clean_project, update_database), names a jobId; this polls until terminal
    (bounded by MCP_CALL_TIMEOUT overall) and returns its Result as an ordinary success, or a failed
    job's error answer as it came. Any other answer - an inline preview, a confirm report, a refusal -
    is returned unchanged, so a caller can route every call of a job-capable tool through here.
    writes: a job still running at the timeout may yet write, so the run must stop as for a timed-out writer."""
    front_matter = result.text.split("---", 2)[1] if result.text.startswith("---\n") else ""
    json_pending = (not result.is_error and isinstance(result.structured, dict)
                    and result.structured.get("status") == "running"
                    and bool(result.structured.get("jobId")))
    owner_pending = json_pending or "\nstatus: running\n" in "\n" + front_matter
    if result.is_error or not (result.text.startswith(PENDING_PREFIX) or owner_pending):
        return result
    if json_pending:
        match = re.match(r"(.+)", str(result.structured["jobId"]))
    else:
        match = (_JOB_FRONT_MATTER_ID_RE.search(front_matter) if owner_pending
                 else _JOB_ID_RE.search(result.text))
    if not match:
        _fail("%s: a Pending answer must name its jobId:\n%s" % (ctx or "follow_pending", result.text))
    job_id = match.group(1).strip()
    deadline = time.monotonic() + CALL_TIMEOUT
    while True:
        remaining = deadline - time.monotonic()
        wait = int(max(0, min(_JOB_POLL_WAIT_SECONDS, remaining)))
        status = call("get_job_status", {"jobId": job_id, "waitSeconds": wait})
        failed = failed_job(status)
        if failed is None:
            assert_ok(status, "%s: poll background job %s" % (ctx or "follow_pending", job_id))
            identity = _JOB_ID_RE.search(status.text)
            identity = identity.group(1).strip() if identity else None
        else:
            identity = status.structured.get("jobId")
        if identity != job_id:
            raise E2ECallTimeout("Polling returned a different/missing jobId; owner outcome is unknown: "
                                 + status.text)
        if failed is not None:
            return status
        state = _JOB_STATUS_RE.search(status.text)
        state = state.group(1) if state else ""
        if state == "running":
            if time.monotonic() >= deadline:
                message = "%s: background job %s still running after %gs (MCP_CALL_TIMEOUT):\n%s" % (
                    ctx or "follow_pending", job_id, CALL_TIMEOUT, status.text)
                if owner_pending or writes:
                    raise E2ECallTimeout(message)
                _fail(message)
            continue
        if state == "done" and _JOB_RESULT_MARKER in status.text:
            domain = status.text.split(_JOB_RESULT_MARKER, 1)[1]
            try:
                payload = json.loads(domain)
            except ValueError:
                payload = None
            finished = _text_result(domain, is_error=isinstance(payload, dict) and payload.get("success") is False)
            if json_pending and isinstance(payload, dict):
                # A JSON tool's answer is its structuredContent, carried as a direct call's Result carries it.
                finished.structured = payload
                finished.result["structuredContent"] = payload
            return finished
        _fail("%s: background job %s ended without a Result or an Error:\n%s"
              % (ctx or "follow_pending", job_id, status.text))


def clean_call(arguments, ctx=""):
    """clean_project, followed to its end. A clean that outlives its per-call wait (waitSeconds,
    default 20 s) answers {success: true, status: "running", jobId}; the caller must see the finished
    clean's own JSON, never the acceptance, or the next step runs on a model that is still
    restarting. A tool test that needs the pending answer itself (waitSeconds: 0) calls
    call("clean_project", ...) directly and is listed in
    runner_tests/test_clean_project_calls.py. A mutationOutcomeUnknown result stays an ordinary
    error result here: the reset loop already counts it as a failed attempt."""
    return follow_pending(call("clean_project", arguments), ctx or "clean_project")


# Preserve output directories if a test must abort with an unobserved export outcome.
_UNSETTLED_EXPORT_OUTPUTS = set()


def export_output_settled(path):
    """Whether cleanup may touch this destination after export_call returned/raised."""
    return unrooted(path) not in _UNSETTLED_EXPORT_OUTPUTS


def outcome_unknown(result):
    """Whether an error answer says the write may still have happened; the error of a `done` job is JSON text."""
    payload = result.structured
    if not isinstance(payload, dict):
        try:
            payload = json.loads(result.text)
        except ValueError:
            return False
    return isinstance(payload, dict) and payload.get("mutationOutcomeUnknown") is True


def export_call(arguments):
    """Follow export to its domain result before dependent tests consume its XML."""
    output = arguments.get("outputPath")
    key = unrooted(output) if isinstance(output, str) and output else None
    if key:
        _UNSETTLED_EXPORT_OUTPUTS.add(key)
    result = follow_pending(call("export_configuration_to_xml", arguments), "export_configuration_to_xml")
    if result.is_error and outcome_unknown(result):
        raise E2ECallTimeout("Export owner ended with an unknown outcome; preserve outputPath: " + result.text)
    if key:
        _UNSETTLED_EXPORT_OUTPUTS.discard(key)
    return result


def import_xml_call(arguments):
    """call("import_configuration_from_xml", arguments), followed to its domain answer.

    An import that outlives waitSeconds answers Pending with a jobId; every e2e that imports XML
    goes through here, so a slow runner is a longer wait, not a red test - and an import whose
    outcome is unknown stops the run instead of letting the next test start on a dirty EDT."""
    result = follow_pending(call("import_configuration_from_xml", arguments), "import_configuration_from_xml")
    if result.is_error and outcome_unknown(result):
        raise E2ECallTimeout("Import owner ended with an unknown outcome; the workspace may hold "
                             "a half-imported project: " + result.text)
    return result


def rename_call(arguments):
    """call("rename_metadata_object", arguments), following a Pending answer to its Result.

    A preview or a confirm that outlives its waitSeconds answers Pending instead of inline; every e2e
    goes through here so a slow runner turns into a longer wait, not a red test. A refusal comes back
    exactly as call() returned it."""
    return follow_pending(call("rename_metadata_object", arguments), "rename_metadata_object",
                          writes=_confirmed(arguments))


# ── Model-reset shortcut: don't pay for a reset when nothing was changed ──────────────
#
# The write-metadata cleanup (reset_fixture + reset_model) dominates the whole suite: 331
# tests, ~3560 s, ~11 s each, while the tool call itself is a fraction of a second. Most of
# those tests are NEGATIVE - they hand a write tool a bad argument and assert the refusal -
# and refusing changes nothing, so the clean_project they pay for re-imports a model that
# never moved.
#
# The shortcut is decided on EVIDENCE, never on a guess about what a tool "probably" did:
# after the test the fixture must be git-clean AND the model's top-object inventory must
# equal the snapshot taken before the suite ran. Failing either, the full reset runs. On top
# of that, a test that invoked one of the DEEP tools always pays in full - those mutate
# broadly enough (cascades, cross-object rewrites, whole-configuration import) that an
# unchanged inventory is not evidence of an unchanged model.
DEEP_MUTATION_TOOLS = frozenset({
    "move_methods",
    "rename_metadata_object", "delete_metadata", "adopt_metadata_object", "apply_metadata_changes",
    "update_database", "import_configuration_from_xml", "resync_to_disk",
    "clean_project", "create_project", "delete_project",
    # Creates a NEW project from a 1C file; a failed import is rolled back by the tool.
    "import_project_from_file",
    # Registers a project folder in the workspace; the fixture model is only read.
    "import_existing_project",
})

# These tools can confirm writes in fixture projects that the response does not name.
# delete_metadata: the server records EDT's cascade participants but deliberately omits them from
# writtenProjects.
# rename_metadata_object: EDT builds one refactoring for the base plus every extension holding an
# adopted counterpart, and the tool records no WriteScope - its MARKDOWN response has no
# structuredContent to name them in.
CASCADE_MUTATION_TOOLS = frozenset({"delete_metadata", "rename_metadata_object", "move_methods"})


_SERVER_TRUE = frozenset({"true", "1", "yes"})


def _confirmed(args):
    # Follow the server's true/1/yes tokens wherever stringification is unambiguous. A bare
    # integer 1 stays deliberately wide because a JSON integer may stringify as the true token
    # "1"; non-dict arguments keep the prior widening because their confirm value is unknowable.
    if not isinstance(args, dict):
        return True
    value = args.get("confirm")
    if isinstance(value, bool):
        return value
    if isinstance(value, str):
        return value.strip().lower() in _SERVER_TRUE
    if isinstance(value, int):
        return value == 1
    if isinstance(value, float):
        return False
    return False

# Tools that change the BM model. A SUCCESSFUL call, an observed post-commit error, or an error
# whose mutating API cannot report rollback forfeits the shortcut, whatever later evidence says.
#
# Because the evidence has a blind spot, and this closes it: a metadata write can succeed
# with persisted=false — the transaction changed the in-memory model while the fixture stays
# git-clean — and a NESTED change (an attribute added to an existing catalog) leaves the
# top-object inventory identical. Both probes then report "pristine" while the next test
# inherits an in-memory child. A refusal changes nothing, so negative tests — the ones the
# shortcut is actually for — still qualify.
# Kept honest by test_mutation_set_ratchet.py: a tool that extends AbstractMetadataWriteTool on
# the Java side and is missing here fails the suite. Hand-maintained membership silently rots -
# apply_quick_fix landed on master mutating the model, and this set did not know about it.
WORKMATE_PREFIX = declared("utils/WorkmateGateway.java", "PREFIX")
WORKMATE_EDIT = WORKMATE_PREFIX + "1C_EditMetadata"


MODEL_MUTATION_TOOLS = frozenset({
    "move_methods",
    WORKMATE_EDIT,
    "manage_tech_log",  # Writes only config/capture/export files; never the fixture model.
    # A conflict-dialog Import press can rewrite project sources through EDT.
    "edt_dialog",
    "sort_metadata", "create_metadata", "modify_metadata", "template_content", "write_module_source",
    # A batch of create/modify/delete steps; a delete step previews first and never writes without the hash.
    "apply_metadata_changes",
    "apply_quick_fix", "build_external_objects",
    # The preview never writes; a confirmed clone writes only after validation and the hash check.
    "clone_metadata_object",
    # Like clone_metadata_object, into targetProjectName: the preview never writes.
    "clone_metadata_set",
    "set_extension_object_mapping",  # Preview is read only; confirmed writes name their fixture project.
    # dcs authors schemas / settings / dynamic lists. It belongs here rather than in
    # DEEP_MUTATION_TOOLS because an ordinary refusal does not move the model: the writer validates
    # the request before the first eSet. The exception is a post-commit force-export scheduling
    # failure; every post-commit error carries mutationCommitted:true, and an opaque in-flight
    # failure carries mutationOutcomeUnknown:true. Both forfeit the shortcut without making an
    # ordinary negative test do so.
    "dcs",
    # Like dcs, get only reads; replace/remove write after validation and consent.
    "business_process_route_map",
    # Writers whose write happens OUTSIDE our code: both call LanguageTool through reflection.
    # Their entry points now mark an exception after invoke() as outcome-unknown, but source
    # scanning still cannot discover their membership; the ratchet pins their names explicitly.
    "generate_translation_strings", "translate_configuration",
    # Rewrites the extension's DT-INF/PROJECT.PMF and restarts it; the fixture extension is the
    # target. A preview writes nothing (action "preview" is recognised by the harness).
    "set_extension_base_project",
}) | DEEP_MUTATION_TOOLS

# Confirmed outcomes from this subset can dirty the committed fixture's in-memory model and
# therefore require kind="write-metadata". The exclusions are deliberate and kept one-per-line:
# Tools that never move the FIXTURE's model, whatever arguments they are given.
NON_FIXTURE_MODEL_MUTATION_TOOLS = frozenset({
    "manage_tech_log",  # User-profile configuration and independent log files only.
    "clean_project",    # Restores the in-memory model FROM the fixture on disk.
    "create_project",   # Changes workspace composition, not the fixture's model.
    "import_project_from_file",  # Adds a NEW project; the fixture model is only read.
    "import_existing_project",  # Registers a copy of a folder as a project; fixtures are only read.
    "delete_project",   # Changes workspace composition, not the fixture's model.
    "update_database",  # Writes to the information base, not the fixture's model.
})


# Action-based writers share one exemption table. All other actions stay conservative.
READ_ONLY_MODEL_ACTIONS = {
    "edt_dialog": frozenset({"list"}),
    "dcs": frozenset({"get", "options"}),
    "business_process_route_map": frozenset({"get"}),
    "adopt_metadata_object": frozenset({"status"}),
}


def _is_read_only_model_action(tool, args):
    if tool == "move_methods":
        return isinstance(args, dict) and not _confirmed(args)
    if tool == WORKMATE_EDIT:
        return isinstance(args, dict) and args.get("operation") == "help" and "operations" not in args
    if tool == "manage_tech_log":
        return isinstance(args, dict) and args.get("mode", "preview") in {"preview", "status"}
    if tool == "sort_metadata":
        return isinstance(args, dict) and args.get("mode") == "list"
    return (isinstance(args, dict) and isinstance(args.get("action"), str)
            and args["action"] in READ_ONLY_MODEL_ACTIONS.get(tool, ()))


def _call_moves_the_fixture_model(tool, args, structured):
    """Did THIS call move the fixture's model? Asked per call, not per tool.

    Two tools are non-mutating in their ordinary mode and mutating in an opt-in one, so a
    tool-wide exemption is wrong in both directions - it was, and the review caught it:

    * resync_to_disk is "Direction MODEL -> DISK, the opposite of clean_project", but with
      cleanDanglingReferences=true it removes dangling proxies from the Configuration inside a
      BM WRITE transaction;
    * build_external_objects compiles .epf/.erf artefacts, but recordBuildTime defaults to TRUE
      and then stamps the build time into the object's Comment in a BM write.

    A PREVIEW is the third case, and it is general rather than per-tool: a response whose action
    is "preview" is a dry run by construction (rename/delete build the refactoring and report it
    without applying), so it cannot have moved anything.
    """
    if tool in NON_FIXTURE_MODEL_MUTATION_TOOLS or _is_read_only_model_action(tool, args):
        return False
    if isinstance(structured, dict) and structured.get("action") == "preview":
        return False
    args = args or {}
    if tool == "resync_to_disk":
        return bool(args.get("cleanDanglingReferences"))
    if tool == "build_external_objects":
        # Absent means true - the tool's own default.
        return args.get("recordBuildTime", True) is not False
    return True
_CALLED_TOOLS = set()
# Whether a confirmed CASCADE_MUTATION_TOOLS call supplied mutation evidence in the current test.
_CASCADE_CONFIRMED_CALLED = False
# Fixture projects named by mutating calls during the current test. This is recorded on the
# attempt because a request that dies on the wire may already have changed the server-side model.
_MUTATED_PROJECTS = set()
# Fixture projects tied to a call whose own outcome supplied mutation evidence. Unlike the
# attempted-target union above, this is safe to use when deciding whether an unsynchronized
# optional fixture must be reset: a separate successful call cannot confirm a refused target.
_EVIDENCED_MUTATION_PROJECTS = set()
# Project targets belonging to mutating calls whose response has not been parsed yet. Counts keep
# two attempts naming the same project independent: resolving one refusal must not erase the other
# call's still-unknown evidence. Unlike the per-test outcome set above, these survive
# begin_test_calls() until either that call resolves or a verified model reset retires them.
_UNRESOLVED_MUTATION_PROJECTS = {}
# Confirmed cascade calls with no parsed outcome survive test boundaries because an unread
# outcome is a fact about the model, not about the test that issued it.
_UNRESOLVED_CASCADE_CALLS = 0
# Model baselines are captured independently because each fixture has its own model. The
# single-value name remains the base project's alias: the base-only shortcut and detail-backed
# verification deliberately continue to read it exactly as before.
_BASELINE_INVENTORY_BY_PROJECT = {}
_BASELINE_DETAILS_BY_PROJECT = {}
# The third brace: the configuration ROOT's own properties, per project that has a root. See
# _root_fingerprint.
_BASELINE_ROOT_BY_PROJECT = {}
_BASELINE_INVENTORY = None
_BASELINE_DETAILS = None
# The OPTIONAL fixtures, so final_cleanup cannot require their model refresh to succeed. A
# project's inventory is safe to capture only when that refresh DID succeed; empty is the
# fail-closed import default and is reset at the start of every final_cleanup attempt.
_OPTIONAL_MODELS_SYNCED = set()

# A mutating call that succeeded, committed before failing, or entered an opaque mutation whose
# rollback outcome is unknown. Any one is enough to forfeit the shortcut for the whole test.
_MUTATION_CONFIRMED = False
# The corresponding tool names, retained separately so the runner can identify a test whose
# declared kind failed to account for a successful fixture-model mutation.
_CONFIRMED_MUTATION_TOOLS = set()
# Mutating calls issued whose outcome was never read back (connection reset, truncated body,
# timeout). The server may well have committed them, so while this is non-zero the model counts
# as moved. A call that throws never reaches _record_outcome, so it stays counted - which is
# the point.
#
# It is deliberately NOT per-test. An unknown outcome is not a fact about the test that issued
# it, it is a fact about the MODEL, and it stays true until something re-establishes the
# baseline. Clearing it in begin_test_calls() (as the per-test counters are) threw away exactly
# the evidence it was collected for: the test that issued the call would reset in full - fine -
# but a test that did NOT declare kind='write-metadata' gets no reset at all, and the next
# write test would then start from a cleared counter and happily take the shortcut over a model
# carrying an uncommitted write. So only a VERIFIED restore clears it (see _mark_model_synced),
# and until then every write test pays in full: slower, never wrong.
_MUTATIONS_UNRESOLVED = 0

# Only arguments whose schema says they NAME a project participate in target inference. Across the
# fixture-model writers these are projectName, adopt_metadata_object's extensionProjectName and
# clone_metadata_object's targetProjectName (the project a cross-project clone writes);
# fixture-looking text in source, fqn, or any other value is unrelated. The one exception is
# `_implicit_extension_targets` below: an adoption whose omitted or empty extensionProjectName makes
# the server select the single extension. An unresolved outcome widens evidence only for these
# candidate projects, because this branch already treats "outcome unknown" as "assume it moved".
_PROJECT_ARGUMENT_KEYS = frozenset({"projectName", "extensionProjectName", "targetProjectName"})


def _fixture_projects_named_in(args):
    """Fixture names supplied through project-typed arguments; never block the call."""
    try:
        values = (args.get(key) for key in _PROJECT_ARGUMENT_KEYS) \
            if isinstance(args, dict) else ()
        return {
            value for value in values
            if isinstance(value, str) and value in ALL_FIXTURE_PROJECTS
        }
    except Exception:
        return set()


# The server selects the base's single extension when extensionProjectName is omitted or empty, so
# the target is not in the arguments. Only the base project's own extension is inferable -
# TESTS_PROJECT; any other projectName, fixture or not, implies nothing. A non-string value is
# treated as omitted on purpose: that only widens the reset.
def _implicit_extension_targets(tool, args):
    if tool == "adopt_metadata_object" and isinstance(args, dict):
        extension_project = args.get("extensionProjectName")
        if (args.get("projectName") == PROJECT
                and (not isinstance(extension_project, str) or extension_project == "")):
            return {TESTS_PROJECT}
    return set()


def _candidate_mutation_targets(tool, args):
    return _fixture_projects_named_in(args) | _implicit_extension_targets(tool, args)


# A cascade can cross fixture projects only when rooted at PROJECT, whose open extension is
# TESTS_PROJECT. EXT_OBJECTS_PROJECT is neither an extension nor a base, and SUPPORTED_PROJECT
# is a base no fixture extends; an unknown root stays wide. Do not infer delete dispatch from FQN shape: the server-side form parser decides whether
# EDT uses metadata refactoring or the direct form-member path.
def _cascades_across_fixtures(tool, args):
    named = _fixture_projects_named_in(args)
    return (tool in CASCADE_MUTATION_TOOLS and _confirmed(args)
            and (PROJECT in named or not named))


def _record_attempt(tool, args=None):
    """Called ONCE per logical call, before the request goes out."""
    global _MUTATIONS_UNRESOLVED, _UNRESOLVED_CASCADE_CALLS
    _CALLED_TOOLS.add(tool)
    if _is_read_only_model_action(tool, args):
        return
    if _cascades_across_fixtures(tool, args):
        _UNRESOLVED_CASCADE_CALLS += 1
    if (tool in (MODEL_MUTATION_TOOLS | DEEP_MUTATION_TOOLS)
            and tool not in NON_FIXTURE_MODEL_MUTATION_TOOLS):
        candidate_projects = _candidate_mutation_targets(tool, args)
        _MUTATED_PROJECTS.update(candidate_projects)
        for project in candidate_projects:
            _UNRESOLVED_MUTATION_PROJECTS[project] = \
                _UNRESOLVED_MUTATION_PROJECTS.get(project, 0) + 1
    if tool in MODEL_MUTATION_TOOLS:
        _MUTATIONS_UNRESOLVED += 1


def _record_outcome(tool, args, is_error, structured):
    """Called once the server's answer has actually been read.

    Mutation-bearing failures are identified by boolean response fields, never their prose.
    ToolResult emits mutationCommitted for an observed commit and mutationOutcomeUnknown for an
    entered opaque/in-flight mutation, so wording changes cannot accidentally re-arm the shortcut.
    """
    global _MUTATIONS_UNRESOLVED, _UNRESOLVED_CASCADE_CALLS
    global _MUTATION_CONFIRMED, _CASCADE_CONFIRMED_CALLED
    written_fixture_projects = set()
    try:
        written_projects = structured.get("writtenProjects") \
            if isinstance(structured, dict) else None
        if isinstance(written_projects, list):
            written_fixture_projects.update(
                project for project in written_projects
                if isinstance(project, str) and project in ALL_FIXTURE_PROJECTS)
            _MUTATED_PROJECTS.update(written_fixture_projects)
            # The server named these as actual write targets, so they need no argument inference.
            _EVIDENCED_MUTATION_PROJECTS.update(written_fixture_projects)
    except Exception:
        # A malformed or exotic structured response must not escape the call path.
        pass
    if _cascades_across_fixtures(tool, args):
        _UNRESOLVED_CASCADE_CALLS = max(0, _UNRESOLVED_CASCADE_CALLS - 1)
    if tool not in MODEL_MUTATION_TOOLS:
        return
    if not _is_read_only_model_action(tool, args):
        # Retire only an attempt this call actually recorded; a read cannot settle a writer.
        if tool not in NON_FIXTURE_MODEL_MUTATION_TOOLS:
            for project in _candidate_mutation_targets(tool, args):
                remaining = _UNRESOLVED_MUTATION_PROJECTS.get(project, 0) - 1
                if remaining > 0:
                    _UNRESOLVED_MUTATION_PROJECTS[project] = remaining
                else:
                    _UNRESOLVED_MUTATION_PROJECTS.pop(project, None)
        _MUTATIONS_UNRESOLVED = max(0, _MUTATIONS_UNRESOLVED - 1)
    mutation_committed = (isinstance(structured, dict)
                          and structured.get("mutationCommitted") is True)
    mutation_unknown = (isinstance(structured, dict)
                        and structured.get("mutationOutcomeUnknown") is True)
    mutation_evidenced = not is_error or mutation_committed or mutation_unknown
    call_moves_fixture = (mutation_evidenced
                          and _call_moves_the_fixture_model(tool, args, structured))
    if mutation_evidenced:
        if mutation_committed or mutation_unknown or not _is_read_only_model_action(tool, args):
            _MUTATION_CONFIRMED = True
        if _cascades_across_fixtures(tool, args):
            _CASCADE_CONFIRMED_CALLED = True
        # The RATCHET's set is narrower than the reset shortcut's flag on purpose: the shortcut
        # stays conservative outside the shared read-only actions, while accusing a test of a
        # mis-declared kind must be right about THIS call moving the fixture's model.
        if call_moves_fixture:
            _CONFIRMED_MUTATION_TOOLS.add(tool)
    # Keep the named targets correlated with THIS outcome. A success counts only when this call
    # mode moves the fixture; the server's committed/unknown markers are stronger than client
    # inference, and writtenProjects is independently sufficient even on an error response.
    if (tool not in NON_FIXTURE_MODEL_MUTATION_TOOLS
            and (written_fixture_projects or mutation_committed or mutation_unknown
                 or (not is_error and call_moves_fixture))):
        _EVIDENCED_MUTATION_PROJECTS.update(_candidate_mutation_targets(tool, args))


def _mark_model_synced():
    """Called ONLY where the model was just proven to be back on the baseline.

    That proof (reset_model verifying _baseline_mismatch) is what retires an
    unknown outcome: whatever the abandoned request may or may not have committed, the model has
    since been re-imported from the clean disk and checked. Nothing else may clear it."""
    global _MUTATIONS_UNRESOLVED, _UNRESOLVED_CASCADE_CALLS
    _MUTATIONS_UNRESOLVED = 0
    _UNRESOLVED_CASCADE_CALLS = 0
    _UNRESOLVED_MUTATION_PROJECTS.clear()


def _model_may_have_moved():
    """True when a write succeeded, or when one was issued and its fate is unknown."""
    return _MUTATION_CONFIRMED or _MUTATIONS_UNRESOLVED > 0


def mutations_unresolved():
    """Was a mutating call issued whose outcome nobody ever read? (public: the orchestrator asks)

    It is the one piece of this evidence a test's DECLARED kind cannot be trusted to cover. A test
    declares kind='write-metadata' when it means to write, and the orchestrator resets those; a
    request that died on the wire is by definition not what the test meant to do, and it can hit a
    test of any kind. So this question is asked of every test, not just the declared writers."""
    return _MUTATIONS_UNRESOLVED > 0


def confirmed_mutation_tools():
    """Names of tools whose responses confirmed a mutation during the current test."""
    return frozenset(_CONFIRMED_MUTATION_TOOLS)


def mutated_fixture_projects():
    """Fixture projects named by mutating calls attempted during the current test."""
    return frozenset(_MUTATED_PROJECTS)


def evidenced_mutation_fixture_projects():
    """Fixture projects tied to an evidenced or still-unresolved mutating call."""
    return frozenset(
        _EVIDENCED_MUTATION_PROJECTS | set(_UNRESOLVED_MUTATION_PROJECTS))


def mutation_could_have_cascaded():
    """Whether a confirmed cascade call was evidenced or still has an unread outcome."""
    return _CASCADE_CONFIRMED_CALLED or _UNRESOLVED_CASCADE_CALLS > 0


def optional_model_synced(project):
    """Whether final_cleanup synchronized this optional fixture's model at setup."""
    return project in _OPTIONAL_MODELS_SYNCED


def external_objects_model_synced():
    """Whether final_cleanup synchronized the optional ExternalObjects model at setup."""
    return optional_model_synced(EXT_OBJECTS_PROJECT)


def mutation_kind_violation_tools(kind, confirmed_tools):
    """Confirmed fixture-model writers that require a different declared test kind."""
    if kind == "write-metadata":
        return ()
    return tuple(sorted(confirmed_tools))


def begin_test_calls():
    """Start recording what a test invokes (the orchestrator calls this per test).

    Resets only what is genuinely per-test. _MUTATIONS_UNRESOLVED is not - see its comment."""
    global _MUTATION_CONFIRMED, _CASCADE_CONFIRMED_CALLED
    _CALLED_TOOLS.clear()
    _CASCADE_CONFIRMED_CALLED = False
    _MUTATED_PROJECTS.clear()
    _EVIDENCED_MUTATION_PROJECTS.clear()
    _MUTATION_CONFIRMED = False
    _CONFIRMED_MUTATION_TOOLS.clear()


def _top_object_inventory(project=PROJECT):
    """A stable, cheap fingerprint of the model's top-level metadata objects.

    One call. It sees exactly the mutations a git-clean tree can still hide: an object
    created, deleted or renamed IN MEMORY without reaching disk. Returns None when it cannot
    be read, which callers must treat as "no evidence" (and therefore reset in full).

    A TIMEOUT is not "no evidence" and must not be swallowed: E2ECallTimeout means the request
    may STILL BE RUNNING server-side and it arms the global latch, so absorbing it here would
    let the run continue and pin the latched failure on the next innocent test - or start a git
    reset while EDT is still writing. It propagates, like every other probe's."""
    try:
        r = call("get_metadata_objects", {"projectName": project, "limit": 1000})
    except E2ECallTimeout:
        raise
    except Exception:
        return None
    if r.is_error or not (r.text or "").strip():
        return None
    return "\n".join(sorted(line.strip() for line in r.text.splitlines() if line.strip()))


def _probe_details(project=PROJECT, fqns=None):
    """The DETAIL text of the requested probe FQNs, or None when it cannot be read AS EVIDENCE.

    None means "no evidence", and every caller treats it as such. The distinction that matters is
    that an EMPTY body is also no evidence: an unexplained blank answer is not a fingerprint, and
    the one thing it must never do is become the thing later answers are compared against - a
    stored "" makes any later blank-but-not-error response compare EQUAL and certify a model
    nobody read.

    A TIMEOUT propagates, like every other probe's: it arms the global latch and means the request
    may still be running server-side, so absorbing it here would let the run continue and pin the
    latched failure on the next innocent test."""
    if fqns is None:
        fqns = BASELINE_PROBE_FQNS
    try:
        r = call("get_metadata_details",
                 {"projectName": project, "objectFqns": list(fqns)})
    except E2ECallTimeout:
        raise
    except Exception:
        return None
    if r.is_error:
        return None
    text = (r.text or "").strip()
    if not text:
        return None
    # is_error is NOT the whole story. get_metadata_details reports a PER-OBJECT failure inside a
    # SUCCESSFUL response - a "## Errors" section saying "Object not found" - so a body in which
    # every probe object is missing arrives as a perfectly good result. Storing that as the
    # baseline would make the model's WORST state canonical, and every later reset would then be
    # certified by reproducing it. A body that reports a probe object missing is not evidence.
    #
    # Matched as an anchored HEADING, not as free text anywhere in the document. The heading is the
    # tool's documented structural marker for this condition, while a bare substring search would
    # also fire on a fixture object that merely MENTIONS it - in a synonym, a comment, a module
    # body - and that false positive is expensive: it would drop the detail brace for good and
    # then fail every reset's post-condition.
    if any(line.lstrip().startswith(_DETAILS_ERROR_HEADING) for line in text.splitlines()):
        return None
    return text


def _root_fingerprint(project=PROJECT):
    """The project's configuration ROOT as get_configuration_properties renders it, or None when it
    cannot be read AS EVIDENCE (a tool error or an empty body).

    The third brace of the post-condition. modify_metadata writes the root's own properties (its
    version, vendor, synonym, ... - issue #741), and neither of the other two braces reads the root:
    the inventory lists the top objects, the detail probes read three of them. A root write that
    survived a reset would therefore be certified as reset, and fail a later, innocent test - one that
    asserts the fixture's synonym, say, or the languages it keeps in use. get_configuration_properties
    renders exactly those properties, in one cheap call.

    A TIMEOUT propagates, like every other probe's: it arms the global latch and means the request may
    still be running server-side."""
    try:
        r = call("get_configuration_properties", {"projectName": project})
    except E2ECallTimeout:
        raise
    except Exception:
        return None
    if r.is_error:
        return None
    text = (r.text or "").strip()
    return text or None


def _capture_root_baseline(project):
    """Record the root fingerprint of `project` when it has a root and it can be read as evidence."""
    if project not in ROOT_FINGERPRINT_PROJECTS:
        return
    root = _root_fingerprint(project)
    if root is not None:
        _BASELINE_ROOT_BY_PROJECT[project] = root
    elif project == PROJECT:
        # Degraded, not broken - but say so: without it a root write that survives a reset goes unseen.
        print("!! the configuration root of %s could not be fingerprinted - the reset post-condition "
              "cannot see a root write that survives it" % project, flush=True)


def _root_mismatch(project):
    """Why `project`'s configuration root no longer matches its captured baseline, or None.

    Applied only when a root baseline was captured - the same degradation as the other braces: no
    baseline, no brace. A root that cannot be read once the baseline exists is a mismatch, because a
    post-condition must not certify what it could not look at."""
    baseline = _BASELINE_ROOT_BY_PROJECT.get(project)
    if baseline is None:
        return None
    root = _root_fingerprint(project)
    if root is None:
        return "the configuration root of %s could not be read as evidence" % project
    if root != baseline:
        return ("the configuration root of %s (get_configuration_properties) no longer matches the "
                "baseline - a write to 'Configuration' survived" % project)
    return None


def snapshot_model_baseline():
    """Record the pristine fingerprints once, before the first test runs.

    Two of them, because they answer different questions: the INVENTORY sees a top object that
    appeared, vanished or was renamed, while the DETAIL of the probed objects sees a change
    INSIDE one - a property, a child, a synonym - which the inventory cannot. Together they are
    what makes "the model did not move" an observation rather than an assumption.

    Either may come back unreadable, and then it is simply not recorded - the shortcut degrades to
    the evidence that IS available (and to no shortcut at all when the inventory is missing). What
    it must not do is record something unusable AS the baseline; see _probe_details.

    @return (inventory_captured, details_captured) so the caller can say which brace it lost."""
    global _BASELINE_INVENTORY, _BASELINE_DETAILS
    _BASELINE_INVENTORY_BY_PROJECT.clear()
    _BASELINE_DETAILS_BY_PROJECT.clear()
    _BASELINE_ROOT_BY_PROJECT.clear()
    _BASELINE_INVENTORY = _top_object_inventory()
    if _BASELINE_INVENTORY is not None:
        _BASELINE_INVENTORY_BY_PROJECT[PROJECT] = _BASELINE_INVENTORY
    _BASELINE_DETAILS = _probe_details()
    if _BASELINE_DETAILS is not None:
        _BASELINE_DETAILS_BY_PROJECT[PROJECT] = _BASELINE_DETAILS
    _capture_root_baseline(PROJECT)
    for project in (TESTS_PROJECT,) + OPTIONAL_FIXTURE_PROJECTS:
        if project in OPTIONAL_FIXTURE_PROJECTS and project not in _OPTIONAL_MODELS_SYNCED:
            # Its disk was still reverted, but an absent, unloaded or otherwise uncleanable
            # optional project can retain a stale in-memory model. No baseline is safer than
            # certifying that stale model; _non_base_mismatch then degrades to its disk check.
            continue
        try:
            inventory = _top_object_inventory(project)
        except E2ECallTimeout:
            # NOT swallowed, for the reason _top_object_inventory states: a timeout means the
            # request may still be running server-side AND it has armed the global latch, so
            # continuing would let the whole run proceed on a latched harness and pin the failure
            # on whichever test trips over it next. An absent or unloaded fixture does not reach
            # here at all - it comes back as an error result, i.e. None.
            raise
        except Exception:
            # Any other failure means this optional fixture simply has no baseline; the reset then
            # falls back to its disk check, which is exactly the documented degradation.
            continue
        if inventory is not None:
            _BASELINE_INVENTORY_BY_PROJECT[project] = inventory
        details = _probe_details(project, NON_BASE_PROBE_FQNS[project])
        if details is not None:
            _BASELINE_DETAILS_BY_PROJECT[project] = details
        _capture_root_baseline(project)
    return (_BASELINE_INVENTORY is not None, _BASELINE_DETAILS is not None)


def model_is_pristine():
    """Is there POSITIVE evidence that the model still matches the committed baseline?

    False whenever the evidence is missing or ambiguous - the caller then does the full
    reset, so a wrong answer here costs time, never correctness.

    SETTLE FIRST, then look. A metadata write's disk export is ASYNC: read git the moment the
    test returns and a write that has not flushed yet reads as "clean", the reset is skipped,
    and the export lands later - inside some LATER test, which then fails for a change it
    never made. That is not hypothetical; skipping the settle did exactly this to
    modify_metadata::test_subsystem_content_reject_subsystem_member. reset_model settles for
    the same reason before it reverts, and the settle is the cheap half of it - the expensive
    half is the clean_project this shortcut is trying to avoid."""
    if _BASELINE_INVENTORY is None or _model_may_have_moved():
        return False
    if _CALLED_TOOLS & DEEP_MUTATION_TOOLS:
        return False
    if _MUTATED_PROJECTS - {PROJECT}:
        # This shortcut remains base-only. A named non-base mutation must run its project's full
        # reset so that project's dedicated disk-and-inventory post-condition is evaluated.
        return False
    try:
        # Its VERDICT matters, not just that it ran: it returns False on timeout, meaning EDT is
        # still building. The whole reason to settle here is that a pending async export would
        # otherwise land after the git/inventory snapshots and leak into a later test - so a
        # settle that did not finish is exactly the case where the evidence must not be trusted.
        if not wait_for_project_ready():
            return False
    except E2ECallTimeout:
        raise
    except Exception:
        return False
    try:
        if all_fixtures_status().strip():
            return False
    except E2EAssertion:
        # git itself failed (locked index, filesystem hiccup). all_fixtures_status refuses to read
        # that as "clean", and rightly so - but here a raise would fail the finished test over its
        # cleanup. It is simply no evidence, and no evidence means the full reset.
        return False
    # The same question the reset post-condition asks, deliberately in the same words: a shortcut
    # that skips the reset on weaker evidence than the reset itself accepts is a hole of exactly
    # the same shape. It carries the third brace with it - a change INSIDE an object leaves both
    # the tree and the top-object list identical.
    return _baseline_mismatch() is None


def _initialize_params(client_name, capabilities=None):
    """The params of the one `initialize` every session of the suite opens with."""
    return {
        "protocolVersion": PROTOCOL_VERSION,
        "capabilities": capabilities or {},
        "clientInfo": {"name": client_name, "version": "1"},
    }


# The method and params of the `notifications/initialized` that completes every handshake of the suite.
_INITIALIZED = ("notifications/initialized", {})


def _notify(method, params):
    """Send a JSON-RPC notification on the suite's session; it is answered 202 with no body."""
    raw_request(rpc_message(method, params), session=_SESSION_ID, timeout=30)


def assert_server_instructions(text, where):
    """The `instructions` of an initialize result state the working rules: tools only, no direct file edits, stop
    and offer an issue when the tools cannot do it, where a tool's guide is, and where the skills are. Kept small: every session pays."""
    if not isinstance(text, str):
        _fail("%s must carry an instructions string, got %r" % (where, text))
    for rule in ("only through this server's tools",
                 "Do not read or edit the project's files on disk unless the user explicitly says so",
                 "stop and tell the user",
                 "https://github.com/DitriXNew/EDT-MCP/issues/new/choose",
                 'get_tool_guide("<tool>")',
                 "skill://"):
        if rule not in text:
            _fail("%s: the instructions must say %r, got %r" % (where, rule, text))
    if len(text) > 700:
        _fail("%s: the instructions are %d characters, over 700" % (where, len(text)))


def initialize(capabilities=None):
    """MCP lifecycle handshake: initialize -> capture session id -> notifications/initialized.

    Per the 2025-06-18 / 2025-11-25 spec the client MUST send initialize first and
    then the initialized notification before normal operations. Reset cached contracts
    for the new session's capabilities and visible tools."""
    global _OUTPUT_SCHEMAS
    _OUTPUT_SCHEMAS = None
    result = _post("initialize", _initialize_params("edt-mcp-e2e", capabilities))
    _notify(*_INITIALIZED)
    return result


# ──────────────────────────────────────────────────────────────────────────────
# Raw transport access, for tests of the wire contract itself
#
# call() hides what these tests assert: it turns an HTTP error status into a parsed JSON-RPC payload,
# speaks only on the suite's session and never sends a malformed or foreign request. A test of the
# transport - sessions, the Origin allow-list, cancellation - goes through raw_request() instead, on
# sessions it opens and closes itself, so the suite's own session is never touched. Raw requests bypass
# the mutation bookkeeping of call(): use them for requests that change nothing.
# ──────────────────────────────────────────────────────────────────────────────
class RawResponse(collections.namedtuple("RawResponse", "status headers text")):
    """What the server answered to raw_request(): the HTTP status, the response headers (an
    http.client.HTTPMessage, so a lookup ignores the case the server spelled a name in) and the body text."""

    __slots__ = ()

    @property
    def body(self):
        """The body as JSON - a bare object, or the JSON-RPC message of an SSE frame; None when the body is
        empty, {"_unparsed": text} when it is not JSON."""
        if not self.text.strip():
            return None
        try:
            return _parse_response(self.text)
        except ValueError:
            return {"_unparsed": self.text.strip()}


def raw_request(message=None, session=None, origin=None, http_method="POST", url=None, timeout=60):
    """One HTTP request to the MCP endpoint, answered as a RawResponse.

    An HTTP error status is a result here, not an exception: the status is what such a test asserts.
    `message` is sent as the JSON body (see rpc_message); None sends no body, as a DELETE does."""
    req = _http_request(message, session=session, origin=origin, http_method=http_method, url=url)
    return _raw_response(req, timeout)


def _raw_response(req, timeout):
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return RawResponse(resp.status, resp.headers, resp.read().decode("utf-8", "replace"))
    except urllib.error.HTTPError as e:
        return RawResponse(e.code, e.headers, e.read().decode("utf-8", "replace"))


MODERN_VERSION = "2026-07-28"


def modern_request(method, params=None, *, version=MODERN_VERSION, capabilities=None, headers=None, request_id=None):
    """Build a sessionless POST. Callers may close an open response to cancel it."""
    fields = dict(params or {})
    fields["_meta"] = {"io.modelcontextprotocol/protocolVersion": version,
                       "io.modelcontextprotocol/clientCapabilities": capabilities or {},
                       "io.modelcontextprotocol/clientInfo": {"name": "edt-e2e", "version": "1"}}
    req = _http_request(rpc_message(method, fields, uuid.uuid4().hex if request_id is None else request_id))
    mirrors = {PROTOCOL_VERSION_HEADER: version, "Mcp-Method": method}
    if method in ("tools/call", "prompts/get", "resources/read"):
        name = fields["uri" if method == "resources/read" else "name"]
        if (not name.isascii() or not name.isprintable() or name.strip() != name
                or (name.startswith("=?base64?") and name.endswith("?="))):
            name = "=?base64?" + base64.b64encode(name.encode()).decode("ascii") + "?="
        mirrors["Mcp-Name"] = name
    mirrors.update(headers or {})
    for key, value in mirrors.items():
        req.add_header(key, value)
    return req


def modern_rpc(method, params=None, *, status=200, **options):
    req = modern_request(method, params, **options)
    response = _raw_response(req, CALL_TIMEOUT)
    if response.status != status or response.headers.get(SESSION_HEADER):
        _fail("%s expected sessionless HTTP %s, got %s" % (method, status, response.status))
    answer = _parse_response(response.text)
    if answer.get("jsonrpc") != "2.0" or answer.get("id") != json.loads(req.data)["id"]:
        _fail("%s returned the wrong envelope" % method)
    if status != 200:
        return answer["error"]
    result = answer["result"]
    if result.get("resultType") != "complete":
        _fail("%s must return a complete result" % method)
    cacheable = method.endswith("/list") or method in ("server/discover", "skills/get", "resources/read")
    if cacheable and (type(result.get("ttlMs")) is not int or result["ttlMs"] < 0
                      or result.get("cacheScope") not in ("private", "public")):
        _fail("%s returned invalid cache hints" % method)
    return result


def open_raw_session(client_name, url=None, opened=None):
    """Opens a session of the test's own with a full handshake and returns its id.

    The id is appended to `opened` (when given) as soon as it is issued, so the caller's cleanup closes
    the session even when the rest of the handshake fails."""
    response = raw_request(rpc_message("initialize", _initialize_params(client_name), request_id="init"), url=url)
    if response.status != 200:
        _fail("initialize must be answered 200, got %s: %s" % (response.status, response.text))
    session = response.headers.get(SESSION_HEADER)
    if not session:
        _fail("initialize must issue an %s header; got headers %s" % (SESSION_HEADER, sorted(response.headers)))
    if opened is not None:
        opened.append(session)
    raw_request(rpc_message(*_INITIALIZED), session=session, url=url)
    return session


def close_raw_session(session, url=None):
    """DELETE of a session opened by open_raw_session(); the RawResponse of the DELETE."""
    return raw_request(session=session, http_method="DELETE", url=url)


def raw_tool_call(request_id, tool, arguments, session=None, timeout=None, url=None):
    """A tools/call sent as a raw request under an id the test chose - the way to keep a call running on
    a background thread, or to read its HTTP status. Waits for the answer, up to CALL_TIMEOUT by default."""
    return raw_request(rpc_message("tools/call", {"name": tool, "arguments": arguments}, request_id),
                       session=session, timeout=CALL_TIMEOUT if timeout is None else timeout, url=url)


def has_result(answer):
    """Whether a RawResponse carries a JSON-RPC result that is not a tool error (an SSE frame included).

    A call that was not started is answered with a result flagged isError: that is not a result here."""
    result = answer.body.get("result") if isinstance(answer.body, dict) else None
    return isinstance(result, dict) and not result.get("isError")


def wait_until(what, condition, seconds):
    """Polls `condition` until it holds, and fails the test when it does not within `seconds`."""
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        if condition():
            return
        time.sleep(0.2)
    _fail("timed out after %ss waiting for: %s" % (seconds, what))


def running_calls(tool, project_name=None, snapshot=None):
    """The calls of `tool` that get_server_status lists as running now.

    get_server_status reports a running call by its tool and its string `projectName` argument only, so a
    test that must tell its own call from another of the same tool passes a unique `projectName` with it
    and filters on it here. `snapshot` is a get_server_status payload already in hand; without one the
    server is asked."""
    if snapshot is None:
        status = call("get_server_status", {})
        assert_ok(status, "get_server_status, to see the running %s calls" % tool)
        snapshot = status.structured or {}
    return [entry for entry in (snapshot.get("activeCalls") or [])
            if entry.get("tool") == tool and (project_name is None or entry.get("projectName") == project_name)]


def quietly(action):
    """Cleanup that must not mask the failure that brought the test here."""
    try:
        action()
    except Exception:  # noqa: BLE001 - best-effort cleanup
        pass


# How many tool operations the server runs at once: McpServer.EXECUTION_SLOTS.
EXECUTION_SLOTS = declared("McpServer.java", "EXECUTION_SLOTS")
# How long a call waits for a slot before it is answered "not started": McpServer.TOOL_QUEUE_WAIT_MS, in s.
QUEUE_WAIT_SECONDS = declared("McpServer.java", "TOOL_QUEUE_WAIT_MS") // 1000
# How long each holder of every_slot_held() keeps its slot, in s. No check measures a time against it - the tests
# order what they see by whether a holder has its answer yet - so it only has to outlast getting the holders running
# and the checks made while they run; half of QUEUE_WAIT_SECONDS, so a call queued behind them still gets a slot.
SLOT_HOLD_SECONDS = QUEUE_WAIT_SECONDS // 2
# What every answer of a call whose operation never began says - not started, not run, stopped before it started,
# shutting down: McpConstants.NOTHING_RAN.
NOT_STARTED = declared("protocol/McpConstants.java", "NOTHING_RAN")
# The head of a refusal of arguments that do not match a tool's inputSchema, a format of the tool's name: it ends
# with NOT_STARTED.
INVALID_ARGUMENTS = declared("protocol/ToolArgumentValidator.java", "INVALID_ARGUMENTS")
# A long call that changes nothing: wait_for_break with an applicationId no debug session can have blocks
# for exactly its `timeout` and then answers {hit:false, reason:"timeout"} (see test_wait_for_break.py).
SLOW_TOOL = "wait_for_break"


@contextlib.contextmanager
def every_slot_held(client_name):
    """Holds all EXECUTION_SLOTS with read-only wait_for_break calls of SLOT_HOLD_SECONDS on made-up application
    ids, and yields (session, finish, ended): finish() waits for the holders and checks that each ended with its
    own result; ended() is how many holders have their answer so far. While they run every ordinary tool call
    queues; list_projects and the control tools (McpServer.CONTROL_TOOLS, get_server_status among them) have slots
    of their own. It fails when a holder had ended before all of them were running: the slots were never all held
    at once."""
    sessions = []
    holders = []
    held = {}

    def hold(index, session):
        held[index] = raw_tool_call(
            "e2e-hold-%d-%s" % (index, uuid.uuid4().hex), SLOW_TOOL,
            {"applicationId": "e2e-hold-" + uuid.uuid4().hex, "timeout": SLOT_HOLD_SECONDS},
            session=session, timeout=SLOT_HOLD_SECONDS + 60)

    def finish():
        for thread in holders:
            thread.join(SLOT_HOLD_SECONDS + 60)
        for index in range(EXECUTION_SLOTS):
            kept = held.get(index)
            if kept is None:
                _fail("holder %d never got an answer: its request failed or is still waiting" % index)
            if kept.status != 200 or not has_result(kept):
                _fail("holder %d must end with its own result: %s %r" % (index, kept.status, kept.text))

    try:
        session = open_raw_session(client_name, opened=sessions)
        for i in range(EXECUTION_SLOTS):
            thread = threading.Thread(target=hold, args=(i, session), name="e2e-hold-%d" % i, daemon=True)
            thread.start()
            holders.append(thread)
        # Nothing else holds a slot in a serial e2e run: the holders are running once that many are listed.
        wait_until("all %d holders running" % EXECUTION_SLOTS,
                   lambda: len(running_calls(SLOW_TOOL)) >= EXECUTION_SLOTS, 30)
        if held:
            _fail("%d of the %d holders had ended before all of them were running: getting them running took longer "
                  "than their %ss" % (len(held), EXECUTION_SLOTS, SLOT_HOLD_SECONDS))
        yield session, finish, lambda: len(held)
    finally:
        for thread in holders:
            quietly(lambda thread=thread: thread.join(SLOT_HOLD_SECONDS + 60))
        for session in sessions:
            quietly(lambda session=session: close_raw_session(session))



def answered_while_every_slot_is_held(tool, client_name):
    """A tool with slots of its own (list_projects, the control tools) is answered at once while every_slot_held()
    holds all EXECUTION_SLOTS: with its result, not "not started", and before any holder ends."""
    with every_slot_held(client_name) as (session, finish, ended):
        answer = raw_tool_call("e2e-own-slot-" + uuid.uuid4().hex, tool, {},
                               session=session, timeout=SLOT_HOLD_SECONDS + 60)
        ended_before = ended()

        if answer.status != 200 or not has_result(answer):
            _fail("%s must be answered while the %d slots are busy: %s %r"
                  % (tool, EXECUTION_SLOTS, answer.status, answer.text))
        if NOT_STARTED in answer.text:
            _fail("%s must run on its own slots, not be answered 'not started': %r" % (tool, answer.text))
        if ended_before:
            _fail("%s was answered only after %d of the %d holders had ended: it waited for a slot one of them gave "
                  "back" % (tool, ended_before, EXECUTION_SLOTS))
        # Answered while every holder still ran: it did not get a slot one of them gave back.
        still = len(running_calls(SLOW_TOOL))
        if still < EXECUTION_SLOTS:
            _fail("only %d of the %d holders still ran when %s was answered: it may have taken a slot one of them "
                  "gave back" % (still, EXECUTION_SLOTS, tool))
        finish()

def wait_for_server(timeout=60):
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            with urllib.request.urlopen(HEALTH_URL, timeout=5) as r:
                if r.status == 200:
                    return True
        except Exception:
            pass
        time.sleep(2)
    raise RuntimeError("MCP server not reachable at %s" % HEALTH_URL)


def _workspace_dir(list_projects_markdown=None):
    """Locate the EDT workspace marked by a .metadata directory.

    EDT_MCP_EDT_WORKSPACE is the source: answers name neither the workspace folder (list_projects
    reports only a workspace id) nor a project folder. Without it, only an older plugin's Path
    column is left: each project's ancestors are walked looking for .metadata, Eclipse's workspace
    marker. Locating a workspace does not imply a readable log:
    readers report unavailable sources, and any caller that certifies log contents must check that
    it read at least one itself. A missing current .log is accepted here so its rotated backups
    remain reachable. Returns None when the workspace cannot be found - callers decide whether
    missing diagnostics should be skipped or merely reported as unavailable.

    @param list_projects_markdown a list_projects table the caller ALREADY holds. Pass it from
    any path that must not touch the wire: a call() that times out arms the global abort latch
    (abort_further_calls), which refuses every later MCP call AND every fixture reset - so a
    diagnostic that issued one could destroy the very reset it was called to explain.
    """
    override = os.environ.get("EDT_MCP_EDT_WORKSPACE")
    if override:
        return override if os.path.isdir(os.path.join(override, ".metadata")) else None

    if list_projects_markdown is not None:
        text = list_projects_markdown
    else:
        text = call("list_projects", {}).text or ""
    return _workspace_from_legacy_paths(text)


def default_project_dir(project):
    """The folder EDT gives a project created or imported without a location: <workspace>/<name>.

    Answers name no project folder, so a test that must look at a created project's files derives
    it from the workspace (EDT_MCP_EDT_WORKSPACE)."""
    workspace = _workspace_dir()
    if workspace is None:
        raise AssertionError("EDT workspace not found; set EDT_MCP_EDT_WORKSPACE to the -data directory")
    return os.path.join(workspace, project)


def _workspace_from_legacy_paths(text):
    """The workspace above a project folder an older plugin's table or text still names."""
    # An older list_projects table has a Path column, and spaces are ordinary cell content. Parse
    # that column with the same escape-aware splitter used by the e2e tests so a literal '\|' is
    # data, not a delimiter. If this is arbitrary non-table text, retain the historical path mining.
    rows = [split_markdown_row(line) for line in text.splitlines()]
    path_column = None
    header_row = None
    for index, cells in enumerate(rows):
        lowered = [cell.lower() for cell in cells]
        if "path" in lowered:
            path_column = lowered.index("path")
            header_row = index
            break
    if path_column is None:
        paths = re.findall(r"[A-Za-z]:\\[^|\s]+|/(?:[^/|\s]+/)*[^|\s]+", text)
    else:
        paths = [cells[path_column] for cells in rows[header_row + 1:]
                 if len(cells) > path_column]

    for raw in paths:
        candidate = raw.rstrip("\\/ `")
        for _ in range(4):
            candidate = os.path.dirname(candidate)
            if not candidate:
                break
            if os.path.isdir(os.path.join(candidate, ".metadata")):
                return candidate
    return None


def _all_edt_projects_ready(list_projects_markdown, not_ready=None, ignore=()):
    """True when every EDT project in the list_projects table reads 'ready'.

    Two kinds of row are skipped, because neither can ever become ready and neither can serve a
    tool: one KNOWN to be non-EDT (`EDT Project` = No and no V8 nature), and one that is
    CLOSED (`Open` = No). External-object projects carry V8ExternalObjectsNature and must settle
    even though list_projects labels them `EDT Project` = No. Legacy five-column tables have
    no nature evidence and keep skipping No rows.
    A closed project reads 'not_available' forever - EDT is deliberately not building it, which
    is the entire point of closing a heavy configuration - so blocking on it aborts every local
    run on such a workspace before the first test starts. A test that actually targets a closed
    project still fails on its own, through the per-tool ProjectStateChecker guard, with a message
    naming that project instead of a mute suite-level timeout. Everything else, "-" included,
    keeps blocking: a real project that is genuinely building must never be mistaken for one that
    cannot become ready.

    A workspace that hosts a 1C STANDALONE SERVER
    contains the WST container project ("Servers", `EDT Project` = No, no natures), which is
    permanently 'not_available' because it is not an EDT project at all and can never become
    ready. A plain substring scan for 'not_available' over the whole table therefore never
    succeeds on such a workspace: the suite waited out the full timeout and aborted with "the
    configuration did not finish indexing" while every real project had been ready all along.

    Falls back to a conservative substring scan when no row can be parsed (an output-format
    change must not degrade to a permanent "ready"). When `not_ready` is supplied,
    fill it with the blocking (project name, state) pairs from this same parse so timeout callers
    can report which project prevented progress without parsing the table again. Project names
    explicitly supplied in `ignore` are skipped before their state is checked.

    Known limit of the nature evidence: ListProjectsTool renders only the FIRST THREE natures of a
    project and summarises the rest as '...+N', so a V8 nature in fourth place or later is not seen
    here and that `EDT Project` = No row falls back to being skipped. Harmless for the fixture (its
    projects carry two natures), but a project with more natures needs `ignore` or a wider cell.
    """
    rows = []
    # Columns by header name: the current table has no Path column, an older plugin's has it third.
    columns = {"open": 3, "edt project": 4, "natures": 5}
    for line in list_projects_markdown.splitlines():
        line = line.strip()
        if not line.startswith("|") or set(line) <= set("|- "):
            continue  # separator row (or an empty one)
        cells = [c.strip() for c in line.strip("|").split("|")]
        if cells and cells[0].lower() == "name":
            header = [cell.lower() for cell in cells]
            if "open" in header and "edt project" in header:
                columns = {key: header.index(key) for key in ("open", "edt project", "natures")
                           if key in header}
            continue
        if len(cells) < 5:
            continue  # a table shape this parse does not know
        rows.append(cells)
    if not rows:
        low = list_projects_markdown.lower()
        blocking_states = [state for state in ("building", "not_available") if state in low]
        if not_ready is not None:
            not_ready[:] = [("<unparsed project table>", state) for state in blocking_states]
        return not blocking_states
    blocking_projects = []
    for cells in rows:
        if cells[0] in ignore:
            continue
        state = cells[1].strip().lower()
        is_open = _cell(cells, columns.get("open")).lower()
        edt_project = _cell(cells, columns.get("edt project")).lower()
        natures = _cell(cells, columns.get("natures"))
        edt_nature = any(token.strip().startswith("V8") and token.strip().endswith("Nature")
                         for token in natures.split(","))
        if edt_project == "no" and not edt_nature:
            continue  # a KNOWN non-EDT project (the standalone server's "Servers" container)
        if is_open == "no":
            continue  # closed on purpose: it will never leave 'not_available' by itself
        if state in ("building", "not_available"):
            blocking_projects.append((cells[0], state))
    if not_ready is not None:
        not_ready[:] = blocking_projects
    return not blocking_projects


def _cell(cells, index):
    """The stripped cell at index, or '' when the row is shorter or the column is absent."""
    return cells[index].strip() if index is not None and index < len(cells) else ""


def _projects_not_ready_message(timeout, projects):
    states = ", ".join("%s=%s" % (name, state) for name, state in projects)
    return "projects not ready after %ds: %s" % (timeout, states or "states unavailable")


_PROJECT_READY_OBSERVED_LIMIT = 20


def _store_project_ready_progress(progress, changed, observed, polls, start,
                                  last_list_projects):
    """Publish one completed wait's observations without leaving stale caller-owned keys."""
    if progress is None:
        return
    progress.clear()
    progress.update({
        "changed": changed,
        "observed": [list(snapshot) for snapshot in observed],
        "polls": polls,
        "elapsed": int(time.time() - start),
        # The reset diagnostic needs the exact final response, not a reconstructed table.
        "last_list_projects": last_list_projects,
    })


def wait_for_project_ready(timeout=None, failure_details=None, progress=None, ignore_projects=()):
    """Wait until every EDT project is fully indexed (state 'ready') — i.e. none is still
    'building' its derived data AND none is 'not_available' (mid (re)load). V8-natured projects,
    including external-object projects labeled `EDT Project` = No, participate. Non-EDT projects
    without a V8 nature are ignored (see _all_edt_projects_ready): a standalone server's "Servers"
    container is permanently 'not_available' and would otherwise block every run on such a workspace.

    After a `-clean` relaunch the MCP port opens (wait_for_server) BEFORE EDT finishes
    indexing, so a cascade/mutation tool (rename / delete / create) run too early would
    hit a project whose state is 'building'. A heavy preceding run (lots of
    clean_project / reset_model) can also leave a project transiently 'not_available'
    or 'building' while EDT recomputes the reference index — a debug launch / breakpoint
    against such a project fails with "Project build in progress (derived data not
    complete)". list_projects reports each project's state value, so poll until none
    reads 'building' OR 'not_available'.

    Timeout: the local dev loop indexes a warm workspace fast, but a COLD cloud runner
    (first-time index of the whole config, modest 2-core CPU) takes several minutes, so
    the default is overridable via E2E_PROJECT_READY_TIMEOUT (seconds). Progress is
    logged periodically so a slow cloud run is visibly "still indexing", not hung.

    Best-effort: returns True once ready (or if state cannot be read), False on timeout.
    If `failure_details` is a list, a timeout replaces its contents with one diagnostic naming
    the last parsed blocking projects and their states. If `progress` is a dict, completion
    replaces its contents with whether the blocking project/state snapshot ever changed, the
    observed snapshots (consecutive duplicates removed and capped), the poll count, elapsed
    seconds, and the final raw list_projects text. The per-tool ProjectStateChecker guard is the
    real safety net — this only removes the test-timing flake so a normal run starts on a
    fully-indexed workspace. Names in `ignore_projects` do not participate in this wait.
    """
    if timeout is None:
        timeout = project_ready_timeout()
    start = time.time()
    deadline = start + timeout
    # Seed last_log with `start` (not 0) so a SHORT wait stays silent: this function is
    # also called after every write-metadata test (the model briefly re-indexes and is
    # ready again within ~2s), and each such call would otherwise emit one immediate
    # "still indexing" line — a confusing wall of identical "1199s left" entries (each a
    # fresh call at t≈0, not one stuck wait). Logging only after 15s of ACTUAL waiting
    # suppresses that churn and makes the counter visibly count DOWN during a genuine
    # long cold-index wait.
    last_log = start
    last_not_ready = []
    last_snapshot = None
    observed = []
    changed = False
    polls = 0
    last_list_projects = ""
    while time.time() < deadline:
        try:
            polls += 1
            text = call("list_projects", {}).text or ""
            last_list_projects = text
            if text:
                not_ready = []
                ready = _all_edt_projects_ready(text, not_ready=not_ready, ignore=ignore_projects)
                snapshot = tuple(sorted(not_ready))
                if last_snapshot is not None and snapshot != last_snapshot:
                    changed = True
                if last_snapshot is None or snapshot != last_snapshot:
                    observed.append(snapshot)
                    if len(observed) > _PROJECT_READY_OBSERVED_LIMIT:
                        observed.pop(0)
                last_snapshot = snapshot
                if ready:
                    _store_project_ready_progress(
                        progress, changed, observed, polls, start, last_list_projects)
                    return True
                if not_ready:
                    last_not_ready = not_ready
        except E2ECallTimeout:
            # The one failure a best-effort catch must NOT swallow: the server is still running
            # that call, so retrying - or reporting success - hides it from the runner, the only
            # place that can stop the run before the next test reads a model it is still writing.
            # last_list_projects is assigned only after a call returns, so it still holds the last
            # poll that COMPLETED. With that snapshot the collector makes no MCP calls, is safe
            # after the abort latch is armed, and returns immediately because its reads run on a
            # daemon thread. The startup pre-flight can exit right afterward, so that block is
            # best-effort.
            _failed_settle_evidence(last_list_projects)
            raise
        except Exception:
            pass
        now = time.time()
        if now - last_log >= 15:
            print("  [wait_for_project_ready] config still indexing (%ds elapsed, %ds left of %ds)..."
                  % (int(now - start), int(deadline - now), timeout), flush=True)
            last_log = now
        time.sleep(2)
    if failure_details is not None:
        failure_details[:] = [_projects_not_ready_message(timeout, last_not_ready)]
    _store_project_ready_progress(
        progress, changed, observed, polls, start, last_list_projects)
    return False


def wait_for_named_projects_ready(names, timeout=180, ctx="", *, invoke=None):
    """Poll list_projects(format=json) until every project in `names` reads 'ready'.

    Returns the last {name: state} map so the caller asserts on it (and on what else it holds).
    Unlike wait_for_project_ready this reads the JSON contract and requires every named project
    to exist and read 'ready', regardless of its EDT flag, nature, or open state.
    An optional invoke uses the same readiness contract over a different transport.
    """
    deadline = time.time() + timeout
    while True:
        listed = (invoke or call)("list_projects", {"format": "json"})
        assert_ok(listed, "list_projects while waiting for %s" % (ctx or sorted(names)))
        states = {row["name"]: row["state"] for row in listed.structured["projects"]}
        if all(states.get(name) == "ready" for name in names) or time.time() > deadline:
            return states
        time.sleep(2)


def settle_or_fail(what):
    """Wait for the project to be ready, and FAIL the test if it never is.

    The precondition form of wait_for_project_ready, and the only one a test should use. Calling
    the bare function and dropping its answer is a trap that has now been walked into twice in
    this suite: the settle gets added precisely because a still-building EDT breaks the test, and
    then the code proceeds into that exact state when the wait expires - looking fixed, behaving
    as before. There is no sensible way to continue from a False here, so it is not a decision a
    caller should be offered.

    Failing (rather than skipping) is deliberate: a project that cannot reach ready within the
    ready timeout is a broken environment, and a run that quietly skipped its way past that would
    report green over tests nobody executed.

    @param what a short phrase naming what was about to run, for the message
    """
    failure_details = []
    if not wait_for_project_ready(failure_details=failure_details):
        _fail("%s, so EDT is still recomputing derived data - %s would be measuring that "
              "recompute, not itself." % (failure_details[0], what))


# ──────────────────────────────────────────────────────────────────────────────
# git fixture (TestConfiguration is the committed baseline; on-disk truth = git)
# ──────────────────────────────────────────────────────────────────────────────
def _git(*args, timeout=None):
    # Decode git output as UTF-8 explicitly. With bare text=True, Python uses the
    # platform locale codepage (cp125x on Windows), which mangles UTF-8 content in
    # `git diff` — Cyrillic BSL bodies came back as mojibake and substring checks
    # missed them.
    #
    # core.quotepath=false: by default git quotes non-ASCII PATHS as C-style octal
    # escapes ('?? "tests/.../\320\241..."'), so the `line[3:]` path parsing in
    # assert_diff_contains / tree_snapshot got a quoted-escaped string that
    # os.path.isfile() cannot resolve — a freshly created Cyrillic-named object
    # (e.g. Catalogs/Сережка/Сережка.mdo) was silently skipped and its content
    # never searched (the ё-normalization e2e failures). With quotepath=false git
    # emits the raw UTF-8 bytes, which this explicit utf-8 decoding handles.
    return subprocess.run(
        ["git", "-C", REPO_ROOT, "-c", "core.quotepath=false", *args],
        capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=timeout,
    )


# Every fixture project. The BASE is the one most tests mutate (reset before every test); the
# EXTENSION, the EXTERNAL-OBJECTS and the VENDOR-SUPPORT projects are touched only by their own
# files, and the end-of-run cleanup reverts them all.
ALL_FIXTURE_RELS = [PROJECT_REL, TESTS_PROJECT_REL, EXT_OBJECTS_REL, SUPPORTED_REL]
# The same fixtures addressed as PROJECTS, for callers that must clean a model rather than a
# path (the kind ratchet cleans them all: an undeclared write names no project).
ALL_FIXTURE_PROJECTS = [PROJECT, TESTS_PROJECT, EXT_OBJECTS_PROJECT, SUPPORTED_PROJECT]
# Written out rather than zipped from the two lists above, so a project can never be silently
# paired with another fixture's path if one of them gains an entry and the other does not.
FIXTURE_REL_BY_PROJECT = {
    PROJECT: PROJECT_REL,
    TESTS_PROJECT: TESTS_PROJECT_REL,
    EXT_OBJECTS_PROJECT: EXT_OBJECTS_REL,
    SUPPORTED_PROJECT: SUPPORTED_REL,
}


def _reset_rel(rel):
    """Hard-revert one fixture path to the committed baseline (HEAD).

    Metadata delete/rename/create operations persist to disk AND can leave the change
    STAGED in the index (observed: a renamed-to module appears as `A` staged). The
    revert therefore: (1) `reset` to UNSTAGE (staged add -> untracked; staged delete ->
    unstaged delete), (2) `checkout HEAD --` to restore tracked files (undo deletions /
    mods / renames-from), (3) `clean -fd` to remove the now-untracked files. Plain
    `checkout --` (from the index) cannot undo staged changes, so all three are needed.

    @return the git commands that exited non-zero, as readable strings (empty when all three ran).
            _git never checks a return code, so without this a revert that could not run at all -
            a locked index, a file the editor still holds open - is indistinguishable from one
            that had nothing to do."""
    failures = []
    for args in (("reset", "-q", "--", rel), ("checkout", "HEAD", "--", rel), ("clean", "-fd", rel)):
        completed = _git(*args)
        if completed.returncode != 0:
            failures.append("git %s -> exit %d: %s"
                            % (" ".join(args), completed.returncode,
                               (completed.stderr or "").strip()[:200]))
    return failures


# Held for the duration of a git fixture reset, and by whoever freezes the fixtures. It is what
# makes "may I touch the tree?" and "I am touching the tree" ONE decision instead of two.
#
# A plain flag cannot do that. The abandoning thread sets it while the abandoned worker is between
# its own check and its `git checkout` - a window a slow settle makes seconds wide - and the worker
# then resets a tree the main thread has just declared untouchable, racing writes the server may
# still be performing. Re-reading the flag closer to the git call only makes the window smaller.
#
# The lock is held only across the git commands (fast and local), never across an MCP call, so
# freeze_fixtures() waits for at most one reset and cannot deadlock behind a wedged EDT.
_FIXTURE_LOCK = threading.RLock()
_FIXTURES_FROZEN = False

# How long freeze_fixtures() waits for a reset already in progress. Three local git commands, so
# anything beyond this is a stall (a locked index, an unresponsive filesystem), not slowness - and
# then reporting it beats blocking the thread that has to write the run's summary.
FIXTURE_FREEZE_WAIT = float(os.environ.get("E2E_FIXTURE_FREEZE_WAIT", "60"))

# Ceiling on a git STATUS read (see _git_checked). Not applied to the reverting commands: a
# checkout/clean can legitimately take a while on a big change, while a scoped status cannot.
GIT_STATUS_TIMEOUT = float(os.environ.get("E2E_GIT_STATUS_TIMEOUT", "120"))


def freeze_fixtures():
    """Forbid every later fixture reset, and wait out any that is already running.

    Called when a worker is abandoned: from that moment nobody - the abandoned worker included -
    may touch the tree, because the server may still be writing to it.

    The wait is BOUNDED, and the flag is set either way. git subprocesses have no timeout of their
    own, so a `git checkout` stalled on a locked index or an unresponsive filesystem would hold the
    lock indefinitely - and this is called from the main thread on the per-test timeout path, i.e.
    exactly where blocking forever means the run never prints its summary or writes its JUnit
    report. Setting the flag is a plain assignment and needs no lock; what the lock buys is the
    guarantee that no reset is IN PROGRESS when we return, and that guarantee is reported rather
    than waited for indefinitely.

    @return True if no fixture reset is running any more, False if one is stuck and the caller
            should treat the tree as being touched by somebody else"""
    global _FIXTURES_FROZEN
    _FIXTURES_FROZEN = True
    if not _FIXTURE_LOCK.acquire(timeout=FIXTURE_FREEZE_WAIT):
        return False
    _FIXTURE_LOCK.release()
    return True


def fixtures_frozen():
    """Whether the fixtures have been declared untouchable (see freeze_fixtures)."""
    return _FIXTURES_FROZEN


def reset_fixture():
    """Hard reset the BASE fixture to HEAD. Called before EVERY test (never trust the prev).

    @return True if the reset ran, False if the fixtures are frozen and it was refused."""
    with _FIXTURE_LOCK:
        if _FIXTURES_FROZEN:
            return False
        _reset_rel(PROJECT_REL)
        return True


def reset_fixture_rel(rel):
    """Hard reset ONE fixture path to HEAD - for a test file that mutates a fixture other
    than the base project (the external-objects one, say), which reset_fixture() does not cover.

    @return True if the reset ran, False if the fixtures are frozen and it was refused."""
    with _FIXTURE_LOCK:
        if _FIXTURES_FROZEN:
            return False
        _reset_rel(rel)
        return True


def status_porcelain_rel(rel):
    """git status --porcelain scoped to one fixture path (see _status_porcelain)."""
    return _git_checked("status", "--porcelain", "--", rel).stdout.rstrip("\r\n")


def assert_no_diff_rel(rel, ctx=""):
    """The given fixture path must be clean - assert_no_diff for a non-base fixture."""
    st = status_porcelain_rel(rel)
    if st:
        _fail("expected NO change to %s but found [%s]:\n%s" % (rel, ctx, st[:500]))


def diff_rel(rel):
    """git diff scoped to one fixture path."""
    return _git("diff", "--", rel).stdout


# A run of root-level lines of one collection, such as `  <catalogs>Catalog.Goods</catalogs>`; the default roles
# are no such list.
_TOP_OBJECT_LIST_RE = re.compile(rb"^  <((?!default)\w+)>\w+\.[^<\r\n]+</\1>\r?\n(?:  <\1>\w+\.[^<\r\n]+</\1>\r?\n)+",
                                 re.MULTILINE)


def project_digests(rel):
    """Every file under the project at `rel` with its digest, to prove a call wrote nothing there.

    In Configuration.mdo the order inside each list of top objects does not count: 1C:Code style V8's autosort
    moves a seeded object to its alphabetical place on its own schedule, after EDT already reads ready."""
    root = os.path.join(REPO_ROOT, *rel.split("/"))
    digests = {}
    for folder, _dirs, files in os.walk(root):
        for name in files:
            path = os.path.join(folder, name)
            with open(path, "rb") as stream:
                content = stream.read()
            if name == "Configuration.mdo":
                content = _TOP_OBJECT_LIST_RE.sub(lambda run: b"".join(sorted(run.group(0).splitlines(True))), content)
            digests[os.path.relpath(path, root)] = hashlib.sha256(content).hexdigest()
    return digests


def read_fixture_file(rel, relpath):
    """Read a file inside a fixture path other than the base project."""
    with open(os.path.join(REPO_ROOT, *rel.split("/"), *relpath.split("/")), encoding="utf-8") as f:
        return f.read()


def reset_all_fixtures():
    """Hard reset and verify every fixture path against HEAD.

    Both halves of the condition matter, and dropping either one is wrong in a different way.
    A dirty path ALONE is not a failure: this function is the revert callable INSIDE
    _revert_and_clean's retry loop, and a late asynchronous export re-dirtying the tree between
    the revert and the check is the exact race that loop exists to absorb - raising on it would
    turn a retryable condition into a hard abort. A failed git command alone is not a failure
    either: `clean -fd` can report a file it could not remove that the checkout had already
    restored. Together they say the revert could not do its job and nothing later will notice.

    @return True if the reverts ran, False if the fixtures are frozen and it was refused
    @raise E2EModelResetFailed if a git command failed AND left its path dirty"""
    with _FIXTURE_LOCK:
        if _FIXTURES_FROZEN:
            return False
        failures = {}
        for rel in ALL_FIXTURE_RELS:
            failed = _reset_rel(rel)
            if failed:
                failures[rel] = failed
        for rel, failed in failures.items():
            status = status_porcelain_rel(rel)
            if status:
                raise E2EModelResetFailed(
                    "the revert of fixture path %r could not run (%s) and the path is still "
                    "dirty:\n%s" % (rel, "; ".join(failed), status[:500]))
        return True


def _status_porcelain():
    # Strip only TRAILING newlines. A bare .strip() also eats the LEADING space of the
    # first porcelain line (status column "XY" -> " M file" becomes "M file"), which
    # shifts the fixed-width `line[3:]` path slice by one and breaks path parsing in
    # assert_diff_contains / assert_diff_paths. Leading whitespace is significant here.
    return _git_checked("status", "--porcelain", "--", PROJECT_REL).stdout.rstrip("\r\n")


def diff():
    return _git("diff", "--", PROJECT_REL).stdout


def read_disk(relpath):
    with open(os.path.join(PROJECT_DIR, relpath), encoding="utf-8") as f:
        return f.read()


class ModuleFile(str):
    """A module a test names twice, both stated by the test: the src-relative path its disk checks read (the string
    itself) and the {fqn, moduleType} pair its tool calls take. Nothing derives one from the other - the server owns
    the path grammar."""

    def __new__(cls, path, fqn, module_type):
        value = super().__new__(cls, path)
        value.fqn = fqn
        value.module_type = module_type
        return value


def module_file(path, fqn, module_type):
    """A ModuleFile: ``path`` for the disk, ``fqn`` + ``module_type`` for the call (``module_type`` None omits it)."""
    return ModuleFile(path, fqn, module_type)


def module_address(module, copy_source=False):
    """The tool-call address of a ModuleFile: {"fqn", "moduleType"}, or write_module_source's copy-source keys
    (fromFqn, fromModuleType) with copy_source=True. A bare path string is refused: the test states the pair."""
    assert isinstance(module, ModuleFile), "state the module's fqn and moduleType with module_file(): %r" % (module,)
    keys = ("fromFqn", "fromModuleType") if copy_source else ("fqn", "moduleType")
    address = {keys[0]: module.fqn}
    if module.module_type is not None:
        address[keys[1]] = module.module_type
    return address


# A method declaration line in either dialect, with optional annotations and Async.
_METHOD_DECLARATION = re.compile(
    r"^[ \t]*(?:&[^\s&]+[ \t]*)*(?:(?:Async|\u0410\u0441\u0438\u043d\u0445)[ \t]+)?"
    r"(?:Procedure|Function|\u041f\u0440\u043e\u0446\u0435\u0434\u0443\u0440\u0430|\u0424\u0443\u043d\u043a\u0446\u0438\u044f)"
    r"[ \t]+([^\s(]+)[ \t]*\(", re.IGNORECASE | re.MULTILINE)
_QUIET_WRITE = {"awaitMarkers": False, "rejectOnNewMarkers": "none"}


def _module_revision(base):
    """(contentHash, totalLines, text) of a module, or None when it cannot be read (a missing file)."""
    result = call("read_module_source", base)
    if result.is_error:
        return None
    text = result.text or ""
    digest = re.search(r'contentHash:\s*"?([0-9a-f]{16})"?', text)
    total = re.search(r"totalLines:\s*(\d+)", text)
    body = re.search(r"```bsl\n(.*?)\n?```", text, re.DOTALL)
    if not digest or not total:
        _fail("read_module_source answered without contentHash/totalLines:\n%s" % text[:300])
    return digest.group(1), int(total.group(1)), body.group(1) if body else ""


def empty_module(address, project=None):
    """Empty a module that holds code through the block route the server allows by default: its methods
    with deleteMethods, then its remaining lines with deleteLines. A module whose methods deleteMethods cannot
    address (a terminator sharing its line) goes to deleteLines at once: the method scan cannot judge it, so
    the boundary rule does not apply. A missing or blank module is left as is."""
    base = {"projectName": project or PROJECT, **address}
    revision = _module_revision(base)
    if revision is None or not revision[2].strip():
        return
    names = _METHOD_DECLARATION.findall(revision[2])
    if names:
        deleted = call("write_module_source", {**base, **_QUIET_WRITE, "expectedHash": revision[0],
                                               "mode": "deleteMethods", "methodNames": names})
        if not (deleted.is_error and "which methodNames cannot address" in deleted.error_text()):
            assert_ok(deleted, "empty_module: delete the methods of %s" % address)
            revision = _module_revision(base)
    if revision[1] > 0:
        assert_ok(call("write_module_source", {**base, **_QUIET_WRITE, "expectedHash": revision[0],
                                               "mode": "deleteLines", "startLine": 1, "endLine": revision[1]}),
                  "empty_module: delete the remaining lines of %s" % address)


def rewrite_module(address, source, project=None, **extra):
    """Set a module's whole text: empty_module, then mode=create. ``extra`` goes to the create call, whose
    result is returned."""
    empty_module(address, project)
    return call("write_module_source", {"projectName": project or PROJECT, **address, "mode": "create",
                                        "source": source, **extra})


def metadata_collection_state(project_name, fqn):
    """Read one actual model EList and its optional V8 code style autosort policy."""
    result = call("sort_metadata", {"projectName": project_name, "fqn": fqn, "mode": "list"})
    assert_ok(result, "read current model collection order: %s" % fqn)
    body = result.structured or {}
    rows = body.get("collections", [])
    if body.get("mode") != "list" or len(rows) != 1 or not isinstance(rows[0].get("order"), list):
        _fail("expected one read-only model order for %s, got %r" % (fqn, body))
    if "autosort" in rows[0]:
        assert_autosort_notice(rows[0], message=body.get("message", ""))
    return rows[0]


def assert_autosort_notice(payload, governs=None, message=None):
    """Validate the shared user-owned autosort notice; presence is the capability signal."""
    block = payload.get("autosort")
    fields = {"plugin", "governs", "setting", "order", "effect", "userAction"}
    if not isinstance(block, dict) or set(block) != fields:
        _fail("expected a complete autosort notice, got %r" % block)
    assert block["plugin"] == "1C:Code style V8 (com.e1c.v8codestyle.autosort)", block
    if governs is not None:
        assert block["governs"] == governs, block
    assert block["setting"] in ("all top-level lists", "all subordinate lists", "this list"), block
    assert block["order"] in ("ascending, natural", "ascending, plain", "descending, natural", "descending, plain"), block
    action = block["userAction"]
    assert action.startswith("Autosort (1C:Code style V8) keeps this list in alphabetical order. "), block
    assert "ask the user to turn it off for this list in Project > Properties > V8 > Metadata objects sort > Auto sort" in action, block
    assert action.endswith("do not change this setting yourself."), block
    assert ".prefs" not in str(block) and "topObjects" not in str(block) and "subordinateObjects" not in str(block), block
    text = payload.get("message", "") if message is None else message
    assert action in text and block["effect"] in text, (block, text)
    return block


def autosort_descending(state):
    return "autosort" in state and state["autosort"]["order"].startswith("descending,")


def assert_configuration_list_settled(name, project_name=None, fixture_rel=None, holds=None):
    """The answered write left this list of Configuration.mdo in autosort's order, if autosort governs it.

    Call right after the write: the file is read once, before any other call, so a place that autosort corrects
    after the answer (a second write of the file) fails here."""
    text = read_fixture_file(fixture_rel or PROJECT_REL, "src/Configuration/Configuration.mdo")
    names = re.findall(r"^  <%s>\w+\.([^<]+)</%s>" % (name, name), text, re.MULTILINE)
    if holds is not None and holds not in names:
        _fail("Configuration.mdo does not list %r in <%s> when the call answers: %r" % (holds, name, names))
    state = metadata_collection_state(project_name or PROJECT, "Configuration." + name)
    if "autosort" in state:
        expected = sorted(names, key=str.casefold, reverse=autosort_descending(state))
        if names != expected:
            _fail("<%s> of Configuration.mdo when the call answered: %r, autosort keeps %r" % (name, names, expected))


def metadata_collection_order(project_name, fqn):
    """Preserve stored order; get_metadata_objects is a presentation listing."""
    return metadata_collection_state(project_name, fqn)["order"]


# ── Markdown table parsing (this project's OWN presentation contract) ──────────
#
# Splits on a '|' COLUMN DELIMITER but never on an escaped '\|'. This mirrors the
# production writer: MarkdownUtils.escapeForTable turns a literal '|' inside a cell's
# own text into '\|' precisely so it cannot be mistaken for a delimiter. A naive
# str.split("|") does not know about that escape, so it cuts an escaped cell at the
# WRONG point: the row then yields MORE cells than the table has columns, and a caller
# filtering on an exact column count silently DROPS that row - a real row, quietly
# invisible to the test. Any e2e test parsing a table this project rendered must go
# through here (see CLAUDE.md pre-push item #10). Covered by test_markdown_table.py.
_MD_CELL_SPLIT = re.compile(r"(?<!\\)\|")


def split_markdown_row(line):
    r"""Splits one rendered '| c1 | c2 | ... |' table row into its cell strings.

    Delimiters are unescaped '|' only; each returned cell is stripped and has its
    '\|' escapes turned back into a literal '|', so a cell's value equals the text
    production was given. Returns [] for a line that is not a table row.
    """
    if line is None:
        return []
    stripped = line.strip()
    if not stripped.startswith("|"):
        return []
    parts = _MD_CELL_SPLIT.split(stripped)
    # A well-formed row's OUTER delimiters produce an empty string before the first and
    # after the last real cell - drop those two BY POSITION, never by stripping '|'
    # characters off the ends (that would eat a genuine trailing '\|' in the last cell).
    if len(parts) >= 2 and parts[0] == "" and parts[-1] == "":
        parts = parts[1:-1]
    return [p.strip().replace("\\|", "|") for p in parts]


# How many differing objects an abort message names before it says "and N more". A reset that
# cannot get the model home has usually lost ONE object; a difference of dozens is a different
# failure entirely (the wrong project, a truncated listing) and the first few names say so just
# as well as all of them would.
_MAX_DIFF_NAMES = 12


def _named(lines):
    """A set of inventory lines as a short, readable list of object names.

    The inventory is a markdown TABLE, so its lines are "| Name | Synonym | ... |" - printing them raw
    turns a one-object difference into a wall of pipes. Only the Name (and the Type, when the row
    has the width the tool documents) carries diagnosis; anything that is not a row - a heading, a
    total, the separator - is worth printing verbatim, because a changed total IS the finding.
    """
    out = []
    for line in sorted(lines):
        # split_markdown_row, not a hand split on "|": a synonym or comment cell may contain an
        # ESCAPED pipe, and splitting on every "|" would shift every cell after it - printing a
        # confident wrong Type. It returns [] for anything that is not a row.
        cells = split_markdown_row(line)
        if cells and cells[0]:
            # 6 columns, or 7 with the extension Origin column (get_metadata_objects). Any other
            # width is not the table this reads, so name the object and claim nothing else.
            out.append("%s (%s)" % (cells[0], cells[3]) if len(cells) in (6, 7) else cells[0])
        else:
            out.append(line)
    if len(out) > _MAX_DIFF_NAMES:
        return "%s and %d more" % (", ".join(out[:_MAX_DIFF_NAMES]), len(out) - _MAX_DIFF_NAMES)
    return ", ".join(out)


def _inventory_difference_against(current, baseline):
    """The top objects that differ between two inventory fingerprints, as prose."""
    have = set(current.splitlines())
    want = set((baseline or "").splitlines())
    extra = _named(have - want)
    missing = _named(want - have)
    parts = []
    if extra:
        parts.append("in the model but not in the baseline: %s" % extra)
    if missing:
        parts.append("in the baseline but not in the model: %s" % missing)
    # Equal sets with unequal text means the two rendered the same names differently - possible
    # only if the listing itself changed shape, which is worth saying rather than swallowing.
    return "; ".join(parts) or "the top-object listing changed without any name appearing or "\
        "disappearing"


def _inventory_difference(current):
    """The top objects that differ between `current` and the captured baseline, as prose.

    A reset that cannot get the model home aborts the run, and the abort is the only artifact
    anyone reads afterwards - so it must say WHAT is wrong. "the model still does not resolve
    Catalog.Catalog" (a name that was never the problem) cost a full investigation to see
    through; "in the model but not in the baseline: Reckoner / in the baseline but not in the
    model: CascadeEn" is the same failure, already diagnosed."""
    return _inventory_difference_against(current, _BASELINE_INVENTORY)


def _baseline_mismatch():
    """Why the model is not back on the committed baseline, or None when it is.

    'clean_project returned ok' and 'the project reports ready' are both SIGNALS, not proof:
    they say EDT finished the work it knew about, not that the model now matches the committed
    fixture. Only reading the model says that.

    ONE definition of "the model is home", asked by both the reset post-condition
    (reset_model) and the skip-the-reset shortcut (model_is_pristine). They used to ask
    DIFFERENT questions, and in the wrong direction: the shortcut compared the whole top-object
    inventory, while the post-condition compared three named FQNs. So a renamed common module
    correctly forced a reset - and was then certified as reset, because the object it renamed was
    not one of the three. The run continued on a stale model and the failure surfaced in a later,
    innocent test (rename_metadata_object::test_unparsable_disable_index_token_is_refused_before
    _rename, which read a configuration listing that had never come back). A post-condition
    weaker than the precondition that triggered it can only certify the thing it was called to
    catch, so the two are now literally the same code.

    Both braces are needed and neither subsumes the other: the INVENTORY sees a top object that
    appeared, vanished or was renamed; the DETAIL of BASELINE_PROBE_FQNS sees a change INSIDE one
    - a property, a child, a synonym - which leaves every name identical. A third brace, the ROOT
    (_root_fingerprint), sees a write to the configuration root itself, which neither of them reads.

    Best-effort by construction: anything that cannot be read counts as a mismatch and the caller
    retries the whole revert+clean cycle (or, for the shortcut, simply does not skip it). A call
    TIMEOUT still propagates - see call().
    """
    if _BASELINE_INVENTORY is not None:
        inventory = _top_object_inventory()
        if inventory is None:
            return "the top-object inventory could not be read"
        if inventory != _BASELINE_INVENTORY:
            return _inventory_difference(inventory)
    # _probe_details already rejects everything that is not positive evidence - a blank body, a
    # tool error, and a per-object "not found" reported inside a successful one - so there is
    # nothing left to re-check here: either it handed back a real fingerprint or it handed back
    # nothing.
    text = _probe_details()
    if text is None:
        return "the detail of %s could not be read as evidence" % ", ".join(BASELINE_PROBE_FQNS)
    if _BASELINE_DETAILS is not None and text != _BASELINE_DETAILS:
        return "%s still resolve, but their detail no longer matches the baseline - something "\
            "INSIDE one of them changed" % ", ".join(BASELINE_PROBE_FQNS)
    # The root brace: a write to the configuration root changes neither the inventory nor the probes.
    return _root_mismatch(PROJECT)


def _settle_progress_note(progress):
    """One clause describing what the settle observed, for the failure message.

    Deliberately NOT a decision. list_projects reports a COARSE categorical state: a project
    reads `building` for the entire recompute, whether the queue is draining steadily or has
    stalled, so an unchanged snapshot is not evidence of a stall and must not shorten the
    retries - a slow-but-healthy runner would start failing. It is still worth SAYING, because
    the next occurrence is diagnosed from what was printed.
    """
    polls = progress.get("polls", 0)
    elapsed = int(progress.get("elapsed", 0))
    if not progress.get("observed"):
        return "project state could not be read at all in %d polls over %ds" % (polls, elapsed)
    if progress.get("changed"):
        return "project state changed during the wait (%d polls over %ds)" % (polls, elapsed)
    return ("project state never changed in %d polls over %ds (a coarse state, so this does not "
            "by itself distinguish a stalled queue from a slow one)" % (polls, elapsed))


# The evidence tail is capped so a large log cannot turn a diagnostic into a delay. 80 lines of
# EDT log run well under this; the cap only decides how much is READ to find them.
_EVIDENCE_LOG_TAIL_BYTES = 256 * 1024

# The line budget for the whole block, split between the files it ended up reading, and the floor
# below which a share stops being worth printing. Split rather than shared: see the assembly.
_EVIDENCE_TAIL_LINES = 80
_EVIDENCE_TAIL_MIN_LINES = 20

# ...and the size cap alone is not enough: open/seek/read on a hung or very slow filesystem do not
# return, so the bytes are bounded while the WAIT is not. A BOUNDED wait does not fix it either -
# the runner's per-test timeout is absolute, so any wait at all can be the one that overruns it,
# and an overrun abandons the worker and arms the global abort latch, killing the remaining reset
# attempts. The only wait that provably cannot change the outcome is no wait, so the whole block is
# collected and printed by a daemon thread and the caller returns at once.
#
# Which leaves the threads themselves as the last way to spend the caller's budget: a later settle
# failure must not start another collector, whether the first is still reading or already printed.
# Apart from duplicating a block titled FIRST, enough overlapping collectors can reach the thread
# limit and make Thread.start() raise SYNCHRONOUSLY - the diagnostic replacing the retry it exists
# to explain. Hence single-flight for the whole run: once a collector starts, the stored thread is
# never replaced. A start that fails is reported as unavailable evidence rather than raised, and
# clears the slot so a later failure can still try to leave the run's one block.
_FAILED_SETTLE_EVIDENCE_THREAD = None
_FAILED_SETTLE_EVIDENCE_LOCK = threading.Lock()


def _read_log_tail(log_path, capture_identity=False):
    """Return the last _EVIDENCE_LOG_TAIL_BYTES of `log_path`.

    Reads the TAIL rather than the file: seek back a bounded number of bytes instead of pulling in
    a log that may have grown to any size. It can still BLOCK on a filesystem that stopped
    answering, which is safe only because its sole caller runs off the reset thread entirely.

    When requested, return the identity of the generation that was actually opened along with the
    text. The fstat happens after open, so a backup path reused after selection cannot silently
    substitute a different file generation.
    """
    with open(log_path, "rb") as handle:
        opened_identity = None
        if capture_identity:
            st = os.fstat(handle.fileno())
            opened_identity = (st.st_mtime_ns, st.st_size, getattr(st, "st_ino", 0))
        handle.seek(0, os.SEEK_END)
        size = handle.tell()
        handle.seek(max(0, size - _EVIDENCE_LOG_TAIL_BYTES))
        # read(N), not read(): the seek bounds where the read STARTS, not where it ends, and
        # EDT is still appending. A bare read() runs to the CURRENT end of file and returns
        # however much was written meanwhile - so the cap that justifies calling this cheap
        # was not being applied at all.
        blob = handle.read(_EVIDENCE_LOG_TAIL_BYTES)
    text = blob.decode("utf-8", errors="replace")
    return (text, opened_identity) if capture_identity else text


def _failed_settle_evidence(last_list_projects):
    """Print one best-effort evidence block for the first failed settle in the run.

    Returns immediately because the work runs on one daemon thread. It issues no MCP call, reads
    bounded bytes, and never starts another collector while a filesystem read is still in flight.
    """
    global _FAILED_SETTLE_EVIDENCE_THREAD

    try:
        with _FAILED_SETTLE_EVIDENCE_LOCK:
            current = _FAILED_SETTLE_EVIDENCE_THREAD
            if current is not None:
                if current.is_alive():
                    message = "collection is still in flight from an earlier settle and was skipped"
                else:
                    message = "evidence was already collected for an earlier settle and was skipped"
                _print_failed_settle_evidence_note(message)
                return
            thread = threading.Thread(
                target=_print_failed_settle_evidence, args=(last_list_projects,),
                name="e2e-failed-settle-evidence", daemon=True)
            _FAILED_SETTLE_EVIDENCE_THREAD = thread
            try:
                thread.start()
            except Exception as exc:
                _FAILED_SETTLE_EVIDENCE_THREAD = None
                _print_failed_settle_evidence_note(
                    "evidence is unavailable because collection could not start and was skipped "
                    "(%s: %s)" % (type(exc).__name__, exc))
    except Exception as exc:
        _print_failed_settle_evidence_note(
            "evidence is unavailable and collection was skipped (%s: %s)" %
            (type(exc).__name__, exc))


# At most this many backups are read for one evidence block, on top of the current .log. Not a
# guess about rotation frequency - a ceiling on what a diagnostic may cost if something
# pathological is rotating in a loop. Which files the cap KEEPS is the part that matters, and it
# keeps the earliest rotations; see _backups_covering. Realistically the selection returns one.
_EVIDENCE_LOG_MAX_BACKUPS = 3


def _backup_identities(metadata):
    """Return (`{path: identity}`, scan failure) for every `.bak_*.log`.

    The identity is (mtime_ns, size, inode), not the mtime alone. EDT reuses the backup NAMES, so
    a rotation can overwrite .bak_1 rather than add a file - and if the replacement happens to
    carry the same coarse timestamp, an mtime-only comparison calls that "unchanged" and the
    rotation goes unseen. Three independent fields make a same-name replacement essentially
    impossible to miss: the file that replaced it would have to match all three.

    A file vanishing between enumeration and stat is a normal rotation race and remains a
    successful scan. A failure of the scan itself is returned separately: an empty dict alone
    cannot tell the collector whether there really were no backups or whether it failed to look
    for them.
    """
    seen = {}
    try:
        with os.scandir(metadata) as entries:
            for entry in entries:
                if not fnmatch.fnmatch(entry.name, ".bak_*.log"):
                    continue
                if not entry.is_file(follow_symlinks=True):
                    continue
                path = os.path.join(metadata, entry.name)
                try:
                    st = os.stat(path)
                except FileNotFoundError:
                    continue    # rotation removed it between enumeration and stat
                seen[path] = (st.st_mtime_ns, st.st_size, getattr(st, "st_ino", 0))
    except Exception as exc:
        return ({}, "%s: %s" % (type(exc).__name__, exc))
    return (seen, None)


def _rotated_during(before, after):
    """Backups that APPEARED or CHANGED between snapshots: each was `.log` moments ago."""
    return [path for path, identity in after.items() if before.get(path) != identity]


def _backups_covering(before, after, failures=None):
    """The backups that can still hold the failure moment, oldest first.

    `before` and `after` are _backup_identities snapshots taken around the read of the current
    log. Two groups qualify, and each answers a different rotation:

    - every backup that APPEARED or CHANGED between the snapshots. Each one is a file that was
      .log moments ago, so a burst of rotations during collection cannot push the failure past us
      - which is what one "newest backup" could not survive: two rotations in a row leave the
      failure in the FIRST rotation's backup while the second becomes the newest;
    - the newest backup that already existed, where an earlier rotation had put it.

    Comparing SNAPSHOTS is what makes this exact - no clock, no epsilon - and comparing identities
    rather than timestamps is what survives EDT reusing a backup name. Names never order these
    files: a workspace can hold a .bak_7 written hours after its .bak_8.

    THE CAP KEEPS THE EARLIEST ROTATION, not the newest. The failure is at or before the moment
    collection started, so among the backups created during collection it lives in the FIRST one -
    the file that was .log when the settle failed. Later ones hold what was written after. Sorting
    newest-first and truncating would throw away precisely the file being looked for, which is the
    mistake the previous revision made.
    """
    appeared = _rotated_during(before, after)
    pre_existing = [path for path in before if path not in appeared]
    overwritten = sorted(path for path in appeared if path in before)

    def when(path):
        """Only the MTIME orders these files.

        The identity tuple carries size and inode as well, but those exist to DETECT a same-name
        replacement, not to sequence one. Sorting by the whole tuple means that when two rotations
        share a coarse timestamp the "earliest" is decided by which file is smaller or which inode
        the filesystem happened to hand out - and the earliest is exactly the one the cap keeps.
        """
        identity = after.get(path, before.get(path, (0, 0, 0)))
        return identity[0]

    # Do not make selection cleverer in an ambiguity: enlarging the cap, reserving a slot or
    # inventing a tie-break cannot prove that the omitted source was safe to omit. The honest
    # answer is to mark the evidence incomplete and tell the reader to inspect the raw workspace.
    if failures is not None:
        if overwritten:
            failures.append(
                "%d pre-existing backup%s overwritten in place during collection, so %s earlier "
                "contents are gone: %s"
                % (len(overwritten), "" if len(overwritten) == 1 else "s",
                   "its" if len(overwritten) == 1 else "their",
                   ", ".join(os.path.basename(path) for path in overwritten)))
        slots_left = max(0, _EVIDENCE_LOG_MAX_BACKUPS - len(appeared))
        omitted_pre_existing = max(0, len(pre_existing) - slots_left)
        if omitted_pre_existing:
            failures.append(
                "backup cap of %d omitted %d pre-existing backup%s for want of room"
                % (_EVIDENCE_LOG_MAX_BACKUPS, omitted_pre_existing,
                   "" if omitted_pre_existing == 1 else "s"))
        appeared_by_mtime = {}
        for path in appeared:
            appeared_by_mtime.setdefault(when(path), []).append(path)
        for timestamp, tied in sorted(appeared_by_mtime.items()):
            if len(tied) > _EVIDENCE_LOG_MAX_BACKUPS:
                failures.append(
                    "backup mtime tie: %d appeared backups share timestamp %d, exceeding cap "
                    "of %d; their order is not decidable"
                    % (len(tied), timestamp, _EVIDENCE_LOG_MAX_BACKUPS))

    appeared.sort(key=when)
    # The earliest rotations first: the failure is at or before the moment collection started, so
    # among the files that became backups DURING collection it lives in the first of them.
    chosen = appeared[:_EVIDENCE_LOG_MAX_BACKUPS]
    # Then the pre-existing backups, NEWEST first, for whatever room is left. More than one,
    # because rotations that completed BEFORE the collector started leave nothing in the snapshot
    # diff to find them by - a failure that had already rotated twice sits behind the newest one.
    # Newest-first here is not the same rule inverted: among files that predate collection, the
    # newest is the closest to the failure, while among files created during it, the earliest is.
    for path in sorted(pre_existing, key=when, reverse=True):
        if len(chosen) >= _EVIDENCE_LOG_MAX_BACKUPS:
            break
        chosen.append(path)
    # Oldest first, which is also the display order. A tie between the two snapshot groups is
    # broken by the group, since a pre-existing backup can never be the later one.
    pre_existing_set = set(pre_existing)
    chosen.sort(key=lambda path: (when(path), 0 if path in pre_existing_set else 1))
    return chosen


def _share_tail_lines(sources):
    """Split the line budget between sources, leaving none of it unspent.

    Each source starts with an equal share; a source with fewer lines than its share releases the
    difference, and the remainder is dealt round-robin to the ones that can still use it. The floor
    keeps a share from collapsing to nothing when many files were read.

    @param sources the lines of each source, in the order they will be displayed
    @return the TAIL of each source, same order, each already cut to its final share
    """
    if not sources:
        return []
    share = max(_EVIDENCE_TAIL_MIN_LINES, _EVIDENCE_TAIL_LINES // len(sources))
    wanted = [len(lines) for lines in sources]
    granted = [min(share, want) for want in wanted]
    spare = max(0, _EVIDENCE_TAIL_LINES - sum(granted))
    while spare > 0 and any(g < w for g, w in zip(granted, wanted)):
        for index, (grant, want) in enumerate(zip(granted, wanted)):
            if spare <= 0:
                break
            if grant < want:
                granted[index] = grant + 1
                spare -= 1
    return [lines[-grant:] if grant else [] for lines, grant in zip(sources, granted)]


def _print_failed_settle_evidence_note(message):
    """Print a one-line status without letting diagnostic output alter the reset outcome."""
    try:
        print("  [failed settle evidence] %s" % message, flush=True)
    except Exception:
        pass


def _print_failed_settle_evidence(last_list_projects):
    """Build and print the evidence block. Runs on the daemon thread started above."""
    sections = [("last list_projects (raw)", last_list_projects or "<empty response>")]

    try:
        workspace = _workspace_dir(last_list_projects or "")
        if workspace is None:
            raise RuntimeError(
                "EDT workspace not found; set EDT_MCP_EDT_WORKSPACE to the -data directory")
        metadata = os.path.join(workspace, ".metadata")
        current = os.path.join(metadata, ".log")
        by_path = {}
        sources = []
        failures = []

        def scan_backups(when):
            try:
                identities, failure = _backup_identities(metadata)
            except Exception as exc:
                # Keep a helper failure local just like a failed log read: .log may still be
                # readable, but the block must admit that a rotated source may be missing.
                identities = {}
                failure = "%s: %s" % (type(exc).__name__, exc)
            if failure:
                failures.append("backup scan %s: %s" % (when, failure))
            return identities

        def read_into(log_path, selected_identity=None):
            try:
                if selected_identity is None:
                    text = _read_log_tail(log_path)
                else:
                    text, opened_identity = _read_log_tail(log_path, True)
                    if selected_identity is not None and opened_identity != selected_identity:
                        failures.append(
                            "selected backup identity changed at read time: %s" % log_path)
                by_path[log_path] = text
            except Exception as exc:
                # Rotation may remove a path before it can be opened, so one failed read must not
                # hide evidence that remains available in the other file. This also contains a
                # failed local fstat: identity verification must never raise out of this block.
                failures.append("%s: %s: %s" %
                                (os.path.basename(log_path), type(exc).__name__, exc))

        # ORDER IS THE MECHANISM, and what has to be ordered are the OPERATIONS, not just the
        # reads. EDT rotates by renaming .log to a .bak_N and starting an empty .log, so the file
        # holding the failure moves while it is being collected. Bracket the read of the current
        # log with two cheap directory snapshots, and every rotation that happens in that window
        # shows up as a backup that appeared or changed - which is exactly the set that has to be
        # read as well:
        #   rotation before the read -> .log comes back empty, but the rotated-out file is in the
        #                               `after` snapshot and gets read;
        #   rotation after the read  -> the failure is already in hand, and both successful reads
        #                               keep their own sections because the timing is ambiguous;
        #   two in a row             -> BOTH new backups are in the snapshot diff, so the failure
        #                               stays in the covering backup's chronological slot.
        # Choosing a single "newest backup" survived none of these fully, and choosing it BEFORE
        # the read survived neither of the first two. Re-scanning at the end alone is no fix - it
        # races the writer the same way; the pair of snapshots is what makes the window observable.
        before_rotation = scan_backups("before reading .log")
        read_into(current)
        after_rotation = scan_backups("after reading .log")
        backup_paths = _backups_covering(before_rotation, after_rotation, failures)
        backups = [(path, after_rotation.get(path, before_rotation.get(path)))
                   for path in backup_paths]
        for log_path, selected_identity in backups:
            read_into(log_path, selected_identity)
        # Chronological for DISPLAY - the opposite of the read order, and stated separately rather
        # than derived from it, which would make the displayed chronology silently wrong the moment
        # the read order is touched.
        display_order = backup_paths + [current]
        # Every successfully read member keeps one section in this order. The snapshots can show
        # that a backup path changed, but not whether rotation happened before or after .log was
        # opened; text equality or containment cannot settle that either, because distinct log
        # generations may have identical text or one may contain the other. There is therefore no
        # sound predicate for dropping an observed source.
        #
        # THE PRICE IS PAID DELIBERATELY, so do not "optimise" it away: when a rotation really did
        # move the bytes in hand, one stream prints under two headings and the budget below splits
        # between them - two 40-line tails of the same 81-line capture show 80 rendered rows but
        # only 40 DISTINCT lines, and an early failure marker can fall outside both. That cost is
        # visible in the output, both headings state their line counts, and a test pins it. Every
        # rule that bought those lines back instead removed the live .log section outright on a
        # textual coincidence, silently and with no INCOMPLETE marker. Buying them back needs a
        # new source of proof - a writer-supplied generation id, or handles held across the
        # rotation - not another predicate over these snapshots and these strings.
        texts = []
        for log_path in display_order:
            if log_path in by_path:
                texts.append(by_path[log_path])
                sources.append(".metadata/" + os.path.basename(log_path))
        if not sources:
            raise RuntimeError("no readable EDT logs (%s)" % "; ".join(failures))
        # ONE SECTION PER SOURCE, each with its OWN share of the line budget. Concatenating the
        # files and taking the last 80 lines of the result looks equivalent and is not: when the
        # failure has rotated into a backup and the current .log has since accumulated 80 lines of
        # its own, the global cut discards every backup line - the failure included - while the
        # heading still names the backup as a source. That would undo the whole reason these files
        # are collected, and present the result as complete. Per-source budgets cannot do it, and
        # a reader can see which lines came from which file.
        # An equal split alone still drops evidence while the block is under budget: two sources
        # get 40 lines each, and a short current log leaves 39 of its share unspent while the
        # backup holding the failure is cut at 40. So the shares are settled first, giving every
        # source what it can use and handing the remainder to those that want more.
        for source, lines in zip(sources, _share_tail_lines([body.splitlines() for body in texts])):
            sections.append(("EDT log tail: %s (last %d lines, last %d bytes at most)"
                             % (source, len(lines), _EVIDENCE_LOG_TAIL_BYTES),
                             "\n".join(lines).rstrip() or "<empty log>"))
        # A PARTIAL tail must say so. A backup that rotation removed before it could be opened is
        # a file that may have held the failure, and reporting only what was read would present an
        # incomplete block as a complete one - the same overclaim this block keeps being fixed for,
        # in its own output this time.
        if failures:
            sections.append(("EDT log tail - INCOMPLETE",
                             "evidence may be partial: %s" % "; ".join(failures)))
    except Exception as exc:
        sections.append(("EDT log tail (last 80 lines, last %d bytes per file at most)" %
                         _EVIDENCE_LOG_TAIL_BYTES,
                         "<evidence unavailable: %s: %s>" %
                         (type(exc).__name__, exc)))

    try:
        lines = ["\n===== FIRST FAILED SETTLE EVIDENCE ====="]
        for heading, body in sections:
            lines.extend(("--- %s ---" % heading, body))
        lines.append("===== END FIRST FAILED SETTLE EVIDENCE =====")
        print("\n".join(lines), flush=True)
    except Exception as exc:
        # Diagnostics must never replace or otherwise alter the reset failure being diagnosed.
        print("\n===== FIRST FAILED SETTLE EVIDENCE =====\n"
              "<evidence unavailable: %s: %s>\n"
              "===== END FIRST FAILED SETTLE EVIDENCE ====="
              % (type(exc).__name__, exc), flush=True)


def _revert_and_clean(project, revert, ignore_projects=()):
    """One revert + clean_project cycle for `project`, with SEPARATE budgets for its two failures.

    Settling and cleaning fail for different reasons and are fixed differently (see
    MODEL_CLEAN_ATTEMPTS / MODEL_SETTLE_ATTEMPTS), so a settle that never reports ready must not
    consume the allowance for a call it prevented from ever being made.

    Bounded by MODEL_RESET_BUDGET as well as by the counters, so the split cannot spend more wall
    clock than the single shared budget could - see that constant.

    @param revert the disk revert to re-run once the project has settled - the base fixture for a
           per-test reset, every fixture for the end-of-run cleanup
    @return (cleaned, clean_attempts, settle_failures, last_settle_failure) - the counts and the
            last project-state diagnostic are the material the caller turns into a message, so
            an abort always names what actually ran out and which project blocked it."""
    clean_attempts = 0
    settle_failures = 0
    last_settle_failure = None
    deadline = time.time() + MODEL_RESET_BUDGET
    while (clean_attempts < MODEL_CLEAN_ATTEMPTS and settle_failures < MODEL_SETTLE_ATTEMPTS
           and time.time() < deadline):
        # Settle BEFORE the revert: out-wait the recompute (so the clean is accepted) and
        # give any lagging disk export time to land, so the revert below is the last write.
        # A settle that TIMED OUT means the export may still be in flight, so reverting now
        # would not be the last write: retry the whole cycle instead of building on it. The
        # verification the caller does afterwards is what finally decides.
        failure_details = []
        progress = {}
        if not wait_for_project_ready(timeout=MODEL_SETTLE_TIMEOUT,
                                      failure_details=failure_details,
                                      progress=progress,
                                      ignore_projects=ignore_projects):
            settle_failures += 1
            last_settle_failure = failure_details[0]
            # No deadline credit-back: the call returns at once (the block is built and
            # printed on a daemon thread), so there is no diagnostic time to give back.
            _failed_settle_evidence(progress.get("last_list_projects", ""))
            last_settle_failure = "%s; %s" % (
                last_settle_failure, _settle_progress_note(progress))
            continue
        # Re-revert: undo whatever that late export wrote over the orchestrator's revert.
        # Cheap local git and idempotent, so doing it on the first pass too costs nothing.
        revert()
        # Counted BEFORE the call, so an attempt that dies on the way out still spends its
        # budget - otherwise a repeatable transport failure loops here forever.
        clean_attempts += 1
        try:
            if not clean_call({"projectName": project}).is_error:
                return (True, clean_attempts, settle_failures, last_settle_failure)
        except E2ECallTimeout:
            # The one failure a best-effort catch must NOT swallow: the server is still running
            # that call, so retrying - or reporting success - hides it from the runner, the only
            # place that can stop the run before the next test reads a model it is still writing.
            raise
        except Exception:
            # Best-effort - UNLESS this failure already stopped the run. A clean_project that dies
            # in flight arms the global latch inside call(), and looping on from a latched harness
            # is pointless: the next request is refused anyway. It is refused IMMEDIATELY, so this
            # costs no wall clock either way - what it costs is the diagnosis, because the abort
            # then gets attributed to whichever call trips over the latch next instead of to the
            # one that actually died. Re-raise and keep the cause attached to its effect.
            if calls_aborted():
                raise
    return (False, clean_attempts, settle_failures, last_settle_failure)


def _clean_failure_cause(clean_attempts, settle_failures, last_settle_failure):
    """Name the budget that actually ran out, for the abort message."""
    terminal = (clean_attempts >= MODEL_CLEAN_ATTEMPTS or
                settle_failures >= MODEL_SETTLE_ATTEMPTS)
    if clean_attempts == 0:
        return ("%s (%d settle attempts of %ds each%s), so "
                "clean_project was never even accepted for an attempt"
                % (last_settle_failure or "projects never reported ready",
                   settle_failures, MODEL_SETTLE_TIMEOUT,
                   "" if terminal else "; the %ds reset budget ran out first" % MODEL_RESET_BUDGET))
    return ("clean_project was refused in all %d attempts%s%s"
            % (clean_attempts,
               " (plus %d settle timeouts; %s)" % (settle_failures, last_settle_failure)
               if settle_failures else "",
               "" if terminal else ", and the %ds reset budget ran out first" % MODEL_RESET_BUDGET))


def _reset_model_project(project, revert, verify):
    """Re-sync ONE fixture project's in-memory BM model to its on-disk baseline.

    Metadata-write tools (create/add/delete/rename metadata) mutate the in-memory BM model
    but do NOT flush every change to disk, so a git reset alone cannot undo them - the model
    would carry the unsaved change into the next test. clean_project re-imports the clean disk
    + revalidates, discarding the in-memory change.

    CRITICAL ORDERING (root cause of the rename >300s e2e timeout): a metadata write also
    SCHEDULES a derived-data recompute, so the project is BUILDING right after the test -
    and clean_project REFUSES a building project. An earlier revision called clean_project
    FIRST and swallowed the refusal (it returns an isError result, not an exception), leaving
    the model UN-reset; the next rename then blocked for minutes inside EDT's still-draining
    derived-data pipeline (DerivedDataManager.blockAsyncPipeline), tripping the per-test
    timeout. So: wait for the project to SETTLE first (out-waiting that recompute) so the
    clean is accepted, THEN clean_project (which itself blocks on its own derived-data
    rebuild). Retry if a late-starting recompute re-flags BUILDING between the wait and the
    call.

    A successful clean_project is NOT that guarantee on its own, which is the second race
    this function has to close. The orchestrator reverts the fixture on disk BEFORE the
    test's model cleanup, but a metadata write's disk export is ASYNC: EDT can flush the
    MUTATED state back out DURING the settle wait, i.e. AFTER that revert - and then
    clean_project faithfully re-imports the mutated disk and still reports ok. Observed on
    EDT 2026.2 (a renamed Catalog survived a green clean_project and the next test failed
    on the baseline FQN). Hence, per attempt: settle FIRST so any lagging export has landed,
    re-revert the disk, THEN clean, and finally VERIFY instead of assuming. Verification -
    not a longer timeout - is what makes this correct: the failure is a lost write-back race,
    not slowness.

    @param revert the disk revert for THIS project's fixture path
    @param verify the post-condition, returning a mismatch description or None. The base project
           uses its inventory-plus-detail fingerprint; the others use their disk status plus an
           inventory fingerprint when one was readable before the run.
    """
    last_mismatch = "the post-condition was never reached"
    for _ in range(MODEL_RESET_ATTEMPTS):
        cleaned, clean_attempts, settle_failures, settle_failure = \
            _revert_and_clean(project, revert)
        if not cleaned:
            # The model still carries the finished test's write, and the next test would read it.
            # That is the cascade this reset exists to prevent, so stop the run instead of
            # continuing on a model we know is stale.
            # Do not start a "FAILED MODEL SETTLE" collector here: _revert_and_clean already did
            # so if a settle failed; if only clean_project retries ran out, there is no failed
            # settle snapshot and that title would overclaim what the evidence represents.
            raise E2EModelResetFailed(
                "%s, so the in-memory model still carries the last test's write. Continuing would "
                "hand it to the next test."
                % _clean_failure_cause(clean_attempts, settle_failures, settle_failure))
        # Final settle: clean_project's revalidation re-triggers derived data; make sure the
        # next test starts on a fully-indexed model regardless of which branch above we took.
        # A negative result here is the same hazard as the exhausted-retries branch above (the
        # model is not guaranteed to be back in sync) and must not be swallowed either.
        failure_details = []
        progress = {}
        if not wait_for_project_ready(timeout=MODEL_SETTLE_TIMEOUT,
                                      failure_details=failure_details, progress=progress):
            _failed_settle_evidence(progress.get("last_list_projects", ""))
            raise E2EModelResetFailed(
                "clean_project succeeded, but %s; %s, so the model is not guaranteed to be back "
                "in sync." % (failure_details[0], _settle_progress_note(progress)))
        mismatch = verify()
        if mismatch is None:
            return
        last_mismatch = mismatch
    # Every attempt reported success and the model STILL does not match the baseline. Continuing
    # would hand the previous test's mutation to the next one (exactly the cascade this reset
    # exists to prevent), and the next failure would be reported against an innocent test.
    # Every settle succeeded here, so a block titled "FAILED MODEL SETTLE" would be misleading;
    # the baseline mismatch below is the evidence for this semantic post-condition failure.
    raise E2EModelResetFailed(
        "the model did not come back to the committed fixture after %d revert+clean_project "
        "cycles, even though every clean_project reported ok and the project reported ready: %s. "
        "The next test would read the last test's write."
        % (MODEL_RESET_ATTEMPTS, last_mismatch))


def _disk_mismatch(rel):
    """Why a fixture is dirty on disk, or None when its path is clean."""
    status = status_porcelain_rel(rel)
    if status:
        return "fixture path %r is still dirty:\n%s" % (rel, status[:500])
    return None


def _non_base_mismatch(project, rel):
    """Why a non-base fixture is not back on its captured disk-and-model baseline.

    Each fixture has its own detail probes. The INVENTORY is direct evidence that an in-memory
    create, delete or rename did not survive clean_project; the DETAIL catches changes inside an
    existing object.

    Each model brace is applied when its own baseline was captured. Only when neither baseline was
    captured does the disk check stand alone. This prevents a fixture whose inventory listing
    failed during setup but whose detail baseline was captured from being certified as restored
    while a nested change survives. This also admits one new abort path: such a fixture can abort
    reset when the live detail probe cannot be read, exactly as this verifier already permits when
    the inventory baseline exists and as the base-project verifier does.
    """
    disk_mismatch = _disk_mismatch(rel)
    if disk_mismatch is not None:
        # Disk evidence is checked first, so it is also the reported cause when both checks fail.
        return disk_mismatch
    baseline = _BASELINE_INVENTORY_BY_PROJECT.get(project)
    if baseline is not None:
        inventory = _top_object_inventory(project)
        if inventory is None:
            return "the top-object inventory for %s could not be read" % project
        if inventory != baseline:
            return _inventory_difference_against(inventory, baseline)
    # The root brace, applied when its own baseline was captured (an extension's root is as writable
    # as the base's, and neither the inventory nor the detail probes read it).
    root_mismatch = _root_mismatch(project)
    if root_mismatch is not None:
        return root_mismatch
    detail_baseline = _BASELINE_DETAILS_BY_PROJECT.get(project)
    if detail_baseline is None:
        return None
    # This is one extra get_metadata_details call per non-base reset to verify nested state.
    details = _probe_details(project, NON_BASE_PROBE_FQNS[project])
    if details is None:
        return "the detail probes for %s could not be read as evidence" % project
    if details != detail_baseline:
        return "the detail probes for %s no longer match the baseline" % project
    return None


def reset_model(projects=None):
    """Re-sync the named fixture projects to their on-disk baselines after a write.

    Every project goes through the SAME protected cycle - see _reset_model_project for why its
    ordering is what it is. They differ only in their post-condition: the base project keeps its
    inventory-plus-detail check, while the others use disk status plus a captured inventory when
    their model was readable before the run.

    The base project goes first. A dependent that no call of the test named (it is in the reset
    because the write named no target) is reverted on disk in the base's cycle, because the base's
    clean makes EDT restart it and a restart imports the disk; it is cleaned on its own only when
    that did not bring its baseline back (#1678). A dependent a call named is always cleaned on its
    own: state its probes do not read would otherwise rest on the restart alone.

    @param projects the fixture projects to reset; the base project alone by default, which is
           what the ~331 base-only write tests pay. A test that addressed another fixture names
           it, so the reset follows the write instead of assuming where it landed.
    """
    requested = (PROJECT,) if projects is None else tuple(projects)
    for project in requested:
        if project not in FIXTURE_REL_BY_PROJECT:
            raise ValueError("not a fixture project: %r" % project)
    named = mutated_fixture_projects()
    restarted = [project for project in requested if project in PROJECT_DEPENDENTS and project not in named] \
        if PROJECT in requested else []
    for project in sorted(requested, key=lambda name: name != PROJECT):
        if project == PROJECT:
            _reset_model_project(project, lambda: _reset_with(restarted), _baseline_mismatch)
        else:
            rel = FIXTURE_REL_BY_PROJECT[project]
            # Without a captured inventory the check below would rest on the disk alone.
            if project in restarted and project in _BASELINE_INVENTORY_BY_PROJECT \
                    and _non_base_mismatch(project, rel) is None:
                continue
            _reset_model_project(
                project,
                lambda rel=rel: reset_fixture_rel(rel),
                lambda project=project, rel=rel: _non_base_mismatch(project, rel),
            )
    if requested:
        # Retire unresolved mutations only after every requested project has passed its strongest
        # available post-condition.
        _mark_model_synced()


def _reset_with(dependents):
    """Revert PROJECT and `dependents` on disk."""
    reset_fixture()
    for project in dependents:
        reset_fixture_rel(FIXTURE_REL_BY_PROJECT[project])


def _git_checked(*args):
    """Run git and REFUSE to interpret a failure as an answer.

    `_git` never looks at the return code, so a `git status` that failed - a locked index, a
    filesystem hiccup, a broken repo - comes back with empty stdout, which every caller reads
    as "the tree is clean". That false positive is the worst possible direction: it lets the
    reset shortcut skip over a genuinely dirty tree and lets the end-of-run gate certify a run
    that left changes behind.

    It is also BOUNDED, unlike the reverting commands. This is the read the end-of-run gate makes
    after every test has finished: a `git status` that never returns (an unresponsive filesystem,
    the same one that can wedge a reset) would hang the run with no summary and no JUnit report.
    A status scoped to a fixture path takes well under a second, so the ceiling only ever fires on
    a stall - and a stall is exactly the thing that has to become a message rather than a hang."""
    try:
        r = _git(*args, timeout=GIT_STATUS_TIMEOUT)
    except subprocess.TimeoutExpired:
        raise E2EAssertion("git %s did not return within %gs - the working tree cannot be read"
                           % (" ".join(args), GIT_STATUS_TIMEOUT)) from None
    if r.returncode != 0:
        raise E2EAssertion("git %s failed (rc=%s): %s"
                           % (" ".join(args), r.returncode, (r.stderr or "").strip()[:300]))
    return r


def all_fixtures_status():
    """Porcelain status across EVERY fixture path (base + extension). The end-of-run gate
    uses this so a session that leaves ANY fixture dirty is VISIBLE — 'no diff' then means
    the run touched nothing it should not have."""
    parts = []
    for rel in ALL_FIXTURE_RELS:
        s = _git_checked("status", "--porcelain", "--", rel).stdout.rstrip("\r\n")
        if s:
            parts.append(s)
    return "\n".join(parts)


def _sync_optional_fixture(project, ignore_projects):
    """Best-effort revert+clean+settle of ONE optional fixture; records it as synced on success."""
    skip_reason = None
    try:
        cleaned, clean_attempts, settle_failures, settle_failure = \
            _revert_and_clean(project, reset_all_fixtures, ignore_projects=ignore_projects)
        if not cleaned:
            skip_reason = _clean_failure_cause(clean_attempts, settle_failures, settle_failure)
        else:
            failure_details = []
            if wait_for_project_ready(timeout=MODEL_SETTLE_TIMEOUT,
                                      failure_details=failure_details,
                                      ignore_projects=ignore_projects):
                _OPTIONAL_MODELS_SYNCED.add(project)
            else:
                skip_reason = (failure_details[0] if failure_details
                               else "projects did not become ready after clean_project")
    except E2ECallTimeout:
        # NOT best-effort. A timeout means the request may still be running server-side and it has
        # already armed the global latch, so continuing would carry the whole run on a latched
        # harness and pin the failure on whichever test trips over it next. The baseline capture
        # re-raises it for this same reason; "optional fixture" means its model may be absent, not
        # that the server may be unreachable.
        raise
    except Exception as e:
        # A latched optional failure must surface before any later call inherits its abort.
        if calls_aborted():
            raise
        skip_reason = str(e) or type(e).__name__
    if project not in _OPTIONAL_MODELS_SYNCED:
        print("!! optional project %r model synchronization skipped: %s"
              % (project, skip_reason or "unknown failure"), flush=True)


def final_cleanup():
    """Leave the working tree verifiably clean ('no diff' == the session passed and left
    nothing behind).

    Reverts every fixture on disk, then mandatorily clean_projects the base and test-extension
    projects with the SAME retry-until-synced contract as reset_model() - literally the same code,
    _revert_and_clean: wait for the projects to settle, THEN clean_project, each with its own
    budget. Each OPTIONAL fixture (ExternalObjects, SupportedConfiguration) uses that same path
    only AFTER the mandatory projects have passed their unchanged clean-and-settle gate: failure is
    reported and its model baseline is disabled rather than aborting the run.

    call() only raises on a TIMEOUT, so a mandatory clean_project that came back with isError
    (e.g. the derived-data pipeline outlived BUILDING_RETRY_TIMEOUT and the server refused it) must
    not be swallowed by a bare `except Exception: pass` - that silently declares an unsynchronised
    model clean. The clean_project is the part that defeats the autosave
    resurrection: it tears down EDT's in-memory model and re-imports it from the now-clean disk
    (synchronously — the call blocks on the project restart + derived-data rebuild), so a STALE
    model (e.g. a manual edit made in the EDT editor, or a metadata write whose model change was
    not flushed) no longer has a pending change to AUTOSAVE back and re-dirty the tree (the
    Compute/Goods whack-a-mole). If a project still refuses after the retry budget - or the
    final settle never reports every project ready - that must be EXPLICIT: raises
    E2EModelResetFailed rather than let a run be reported green over a model nobody actually
    verified is back in sync. The final reset_all_fixtures() only mops up any file clean_project
    itself re-touched (e.g. a CRLF/marker touch). Run at startup AND at the end."""
    _OPTIONAL_MODELS_SYNCED.clear()
    reset_all_fixtures()
    optional = set(OPTIONAL_FIXTURE_PROJECTS)
    for proj in (PROJECT, TESTS_PROJECT):
        cleaned, clean_attempts, settle_failures, settle_failure = \
            _revert_and_clean(
                proj, reset_all_fixtures, ignore_projects=optional)
        if not cleaned:
            # Any failed settle already started the single-flight collector in _revert_and_clean;
            # exhausted clean_project retries alone do not provide a failed-settle snapshot.
            raise E2EModelResetFailed(
                "%s for project %r, so its in-memory model may still carry an unsynchronised "
                "change - reporting this run clean would be a lie."
                % (_clean_failure_cause(clean_attempts, settle_failures, settle_failure), proj))
    failure_details = []
    progress = {}
    if not wait_for_project_ready(timeout=MODEL_SETTLE_TIMEOUT,
                                  failure_details=failure_details, progress=progress,
                                  ignore_projects=optional):
        _failed_settle_evidence(progress.get("last_list_projects", ""))
        raise E2EModelResetFailed(
            "clean_project succeeded for every project, but %s; %s, so the model is not "
            "guaranteed to be back in sync."
            % (failure_details[0], _settle_progress_note(progress)))

    # The optional fixtures are not installed/loaded on every stand. Keep each attempt completely
    # outside the mandatory projects' outcome above (and outside the other optional ones'), but
    # retain the full revert+clean+settle contract before allowing snapshot_model_baseline to read
    # its in-memory inventory.
    for project in OPTIONAL_FIXTURE_PROJECTS:
        _sync_optional_fixture(project, optional - {project})
    reset_all_fixtures()
    # Deliberately NOT _mark_model_synced() here. This function cleans and settles but never
    # VERIFIES the baseline came back (that is reset_model's _baseline_mismatch), and only a
    # verified restore may retire an unknown outcome. Clearing it on a weaker signal is how the
    # flag would come to mean "we tried" instead of "we checked".


def restore_extension_fixture(ctx):
    """Put the EXTENSION fixture back - its files AND EDT's model of it - from inside a test that
    wrote into it, and FAIL the test when that cannot be done.

    The one such restore: every test that writes into the extension (create_metadata's
    extension-owned form, apply_quick_fix, adopt_metadata_object's nested subsystems) calls this
    instead of carrying a copy. The orchestrator resets after the test as well - a call that named
    the extension makes that reset follow it there - so this exists for what that reset comes too
    late for: a test that measures its NEXT step against the committed extension (apply_quick_fix
    judges every candidate against it), and a test that fails half way and must not hand a polluted
    extension to the extension-reading tests after it.

    One pass, each step closing a race: revert every fixture path; clean_project the extension, so
    EDT drops what the test wrote and re-imports the clean files; settle; revert again (an export of
    the test's write still in flight, or clean_project's own revalidation, may have rewritten a
    file); settle again, because that second revert is a change EDT has not seen yet and whatever
    reads the extension next would race its re-import. Retrying belongs to the orchestrator's reset.

    Every step is CHECKED (settle_or_fail, not a bare wait whose answer is dropped): a refused
    clean_project or a project that never settles fails the test here, named by ctx, while it is
    still attributable - carrying on would hand the next step a measurement against the last one's
    leftovers.

    @param ctx what is being undone, for the failure message (e.g. "a nested-subsystem adoption")"""
    reset_all_fixtures()
    assert_ok(clean_call({"projectName": TESTS_PROJECT}),
              "clean_project of the extension %s after %s - without it EDT's model keeps what the test "
              "wrote" % (TESTS_PROJECT, ctx))
    settle_or_fail("whatever reads the extension after %s" % ctx)
    reset_all_fixtures()
    settle_or_fail("whatever reads the extension after %s" % ctx)


# ──────────────────────────────────────────────────────────────────────────────
# Form render mode (an independent oracle for render-dependent form tests)
# ──────────────────────────────────────────────────────────────────────────────
def form_render_flags():
    """Only a complete capability answer can select a render contract."""
    r = call("get_server_status", {})
    if r.is_error or not isinstance(r.structured, dict):
        _fail("form render prerequisites: get_server_status failed: %s" % (r.error_text() or "")[:300])
    flags = r.structured.get("formRenderFlags")
    legacy = {"nativeFormLayoutRender", "nativeFormBufferedLayoutRender"}
    modern = {"nativeFormLayoutRender", "nativeFormLayoutCalculation", "nativeFormStandaloneWindow"}
    if not isinstance(flags, dict) or set(flags) not in (legacy, modern):
        _fail("unexpected formRenderFlags: %r" % flags)
    fields = ("atStartup", "current") if set(flags) == modern else ("atStartup",)
    for name, state in flags.items():
        for field in fields:
            if not isinstance(state, dict) or state.get(field) not in ("on", "off"):
                _fail("unreadable formRenderFlags.%s.%s: %r" % (name, field, state))
    return flags


def native_form_layout_render_mode():
    state = form_render_flags()["nativeFormLayoutRender"]
    return state.get("current", state["atStartup"])


def is_edt_2027_1_or_later(edt_version):
    """edtVersion is the release, or the EDT core bundle version when the installation does not
    name its release (CI assembles EDT from the update site). Core 29 is EDT 2027.1."""
    major, minor = (int(part) for part in edt_version.split(".")[:2])
    return (major, minor) >= (2027, 1) if major >= 2000 else major >= 29


def buffered_form_render_at_startup():
    """EDT 2026.2 returns on/off. EDT 2027.1 has no such mode and returns None."""
    return form_render_flags().get("nativeFormBufferedLayoutRender", {}).get("atStartup")


def png_colours(blob):
    """Decodes a base64 PNG (8-bit, not interlaced) and counts its pixels by colour: Counter of bytes."""
    data = base64.b64decode(blob, validate=True)
    assert data[:8] == b"\x89PNG\r\n\x1a\n", "not a PNG: %r" % data[:8]
    header, packed, at, ended = None, [], 8, False
    while at < len(data) and not ended:
        size, kind = struct.unpack(">I4s", data[at:at + 8])
        body = data[at + 8:at + 8 + size]
        assert struct.unpack(">I", data[at + 8 + size:at + 12 + size])[0] == zlib.crc32(kind + body), kind
        if kind == b"IHDR":
            header = struct.unpack(">IIBBBBB", body)
        elif kind == b"IDAT":
            packed.append(body)
        ended = kind == b"IEND"
        at += 12 + size
    assert header and ended, "the PNG is cut"
    width, height, depth, colour, _, _, interlace = header
    channels = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}[colour]
    assert depth == 8 and not interlace, "unexpected PNG layout: %r" % (header,)
    raw, stride = zlib.decompress(b"".join(packed)), width * channels
    assert len(raw) == height * (stride + 1), "the PNG holds %d bytes of pixels" % len(raw)
    colours, above = collections.Counter(), bytes(stride)
    for row in range(height):
        start = row * (stride + 1)
        above = _png_row(raw[start], bytearray(raw[start + 1:start + 1 + stride]), above, channels)
        colours.update(bytes(above[x:x + channels]) for x in range(0, stride, channels))
    return colours


def _png_row(kind, line, above, channels):
    """Undoes the filter of one PNG row."""
    assert kind <= 4, "unknown PNG filter %d" % kind
    if kind == 0:
        return line
    for x in range(len(line)):
        left = line[x - channels] if x >= channels else 0
        up = above[x]
        if kind == 1:
            guess = left
        elif kind == 2:
            guess = up
        elif kind == 3:
            guess = (left + up) // 2
        else:
            corner = above[x - channels] if x >= channels else 0
            # Ties go to left, then up, as the PNG format demands.
            guess = min((left, up, corner), key=lambda value: abs(left + up - corner - value))
        line[x] = (line[x] + guess) & 255
    return line


# ──────────────────────────────────────────────────────────────────────────────
# Assertions
# ──────────────────────────────────────────────────────────────────────────────
def snapshot_application_bindings(project):
    """Observe default and RuntimeClient IDs for infobase refusal/validation checks."""
    applications = call("get_applications", {"projectName": project})
    assert_ok(applications, "snapshot application default")
    configurations = call("list_configurations", {"projectName": project, "type": "client"})
    assert_ok(configurations, "snapshot RuntimeClient bindings")
    assert isinstance(applications.structured, dict), applications.structured
    assert isinstance(configurations.structured, dict), configurations.structured
    configs = configurations.structured["configurations"]
    assert isinstance(configs, list), configs
    return (applications.structured.get("defaultApplicationId"),
            sorted((entry["name"], entry.get("applicationId")) for entry in configs))


def assert_ok(result, ctx=""):
    if result.is_error:
        _fail("expected success but tool returned isError [%s]: %s" % (ctx, result.error_text()[:300]))


def assert_error(result, ctx=""):
    """Assert the tool reported an error; return the error message text for further checks."""
    if not result.is_error:
        _fail("expected isError but tool succeeded [%s]: %s" % (ctx, (result.text or "")[:200]))
    return result.error_text()


def assert_contains(haystack, needle, ctx=""):
    if needle not in (haystack or ""):
        _fail("expected text to contain %r [%s]: %s" % (needle, ctx, (haystack or "")[:300]))


def assert_not_contains(haystack, needle, ctx=""):
    if needle in (haystack or ""):
        _fail("expected text to NOT contain %r [%s]: %s" % (needle, ctx, (haystack or "")[:300]))


def workspace_id(location):
    """The id list_projects names a workspace by - the plugin's WorkspaceId, pinned by its vectors."""
    if location is None or not location.strip():
        return None
    windows = re.match(r"[A-Za-z]:(?:[\\/]|$)|\\\\", location) is not None
    segments = [part for part in re.split(r"[/\\]" if windows else "/", location) if part]
    segment = segments[-1] if segments else ""
    if not segment or (windows and re.fullmatch(r"[A-Za-z]:", segment)):
        segment = "workspace"
    return segment + "~" + hashlib.sha256(location.encode("utf-8")).hexdigest()[:8]


def location_spellings(location):
    """Every spelling of a folder an answer could carry: OS, both slash styles, JSON-escaped."""
    normal = os.path.normpath(location)
    forms = {normal, normal.replace("\\", "/"), normal.replace("/", "\\")}
    forms |= {json.dumps(form)[1:-1] for form in list(forms)}
    return sorted(form for form in forms if form)


def assert_names_no_location(answer, location, ctx=""):
    """The answer (text, or a structured payload) must not name `location` in any spelling."""
    text = answer if isinstance(answer, str) else json.dumps(answer, ensure_ascii=False)
    lowered = (text or "").lower()
    for form in location_spellings(location):
        if form.lower() in lowered:
            _fail("expected no mention of the folder %r [%s]: %s" % (form, ctx, (text or "")[:300]))


def assert_no_diff(ctx=""):
    """Non-destructive guardrail: the project working tree must be clean (no mod, no new files)."""
    st = _status_porcelain()
    if st:
        _fail("expected NO change to %s but found [%s]:\n%s" % (PROJECT_REL, ctx, st[:500]))


def assert_no_substantive_diff(ctx=""):
    """Like assert_no_diff, but tolerant of a tracked file that a live EDT autosave only
    TOUCHED with a line-ending/whitespace normalization — under core.autocrlf such a
    touch shows as modified in `git status` yet yields an EMPTY `git diff`. Still fails
    on a real CONTENT change (non-empty diff) or any new/deleted/renamed file.

    Use for live RUNTIME tools (a real YAXUnit run / debug launch) that must not change
    project SOURCE but may incidentally make EDT re-touch a metadata `.mdo` on disk while
    it updates the infobase — a CRLF touch is not the tool 'writing into the project'."""
    # `git diff HEAD` (NOT plain `git diff`) so a STAGED in-place modify is caught too —
    # EDT tools can leave a change staged in the index (see reset_fixture). A CRLF-only
    # touch still normalises to an EMPTY diff under core.autocrlf, so it is tolerated; a
    # real content change (staged or unstaged) yields a non-empty diff and fails.
    content = _git("diff", "HEAD", "--", PROJECT_REL).stdout
    if content.strip():
        _fail("substantive content change to %s [%s]:\n%s" % (PROJECT_REL, ctx, content[:600]))
    # `git diff HEAD` does not list untracked files, so scan status for new/deleted/
    # renamed entries (a CRLF-only modify shows as ' M' with no add/delete/rename code).
    status = _git("status", "--porcelain", "--untracked-files=all", "--", PROJECT_REL).stdout
    for line in status.splitlines():
        code = line[:2]
        if "?" in code or "A" in code or "D" in code or "R" in code:
            _fail("new/deleted/renamed file under %s [%s]:\n%s" % (PROJECT_REL, ctx, status[:500]))


def _tree_sample(fixture_rel=None):
    """One instantaneous read of the fixture's on-disk state. See tree_snapshot()."""
    rel = PROJECT_REL if fixture_rel is None else fixture_rel
    status = _git("status", "--porcelain", "--untracked-files=all", "--", rel).stdout
    diff_head = _git("diff", "HEAD", "--", rel).stdout
    hashes = {}
    for line in status.splitlines():
        if line[:2] == "??":
            path = line[3:].strip()
            full = os.path.join(REPO_ROOT, path)
            if os.path.isfile(full):
                try:
                    with open(full, "rb") as f:
                        hashes[path] = hashlib.sha1(f.read()).hexdigest()
                except OSError:
                    hashes[path] = "<unreadable>"
    return {"status": status, "diff": diff_head, "untracked": hashes}


def tree_snapshot(stable_for=0.75, timeout=8, fixture_rel=None):
    """Capture the BASE fixture's full on-disk state for a later 'changed NOTHING'
    comparison: porcelain status (every untracked file listed individually), the
    tracked content diff vs HEAD (staged + unstaged), and a content hash of each
    untracked file (so an in-place rewrite of a brand-new file is caught too).

    For tests whose SETUP legitimately dirties the tree (e.g. seeding a referenced
    catalog before probing a blocked delete): plain assert_no_diff would flag the
    seeding itself. Snapshot AFTER the seeding, run the operation under test, then
    assert_tree_unchanged(snapshot) — asserting the operation added nothing on top.

    SETTLED, not instantaneous. EDT exports asynchronously, so a snapshot taken the moment
    a test finishes seeding can capture a tree the exporter is still writing — and then the
    exporter catching up, NOT the operation under test, is what assert_tree_unchanged
    reports. That is a real flake, and it reads as an accusation: "a rejected call must
    change nothing" failing with `tracked diff changed (before 713 chars, after 677 chars)`
    — the diff SHRANK while the call under test was busy being refused.

    So sample until two consecutive reads agree. Both sides of the comparison are then
    states the exporter has finished with, which is what makes the difference between them
    attributable to the operation. Settling the AFTER side does not hide a late write the
    operation caused — it waits for it, so it is caught rather than raced against.

    A tree that never settles within the timeout returns its last sample: the assertion is
    then no worse off than before this settling existed, and failing here would blame the
    test for a stand that is busy for reasons of its own.

    fixture_rel names another fixture path under the repository root (e.g. the extension project,
    TESTS_PROJECT_REL); the default is the base project.
    """
    previous = _tree_sample(fixture_rel)
    deadline = time.time() + timeout
    while time.time() < deadline:
        time.sleep(stable_for)
        current = _tree_sample(fixture_rel)
        if current == previous:
            return current
        previous = current
    return previous


def _changed_lines(before, after, limit=20, width=160):
    """The lines two `git diff` texts differ in: '-' was only in the first, '+' is only in the second."""
    compared = difflib.unified_diff(before.splitlines(), after.splitlines(), lineterm="", n=0)
    # The first two lines name the compared texts; "@@" ones only give positions inside a diff of a diff.
    lines = [line for line in list(compared)[2:] if not line.startswith("@@")]
    shown = [line if len(line) <= width else line[:width] + "..." for line in lines[:limit]]
    if len(lines) > limit:
        shown.append("... %d more changed line(s)" % (len(lines) - limit))
    return "\n".join(shown)


def assert_tree_unchanged(before, ctx="", fixture_rel=None):
    """The fixture's on-disk state is IDENTICAL to the given tree_snapshot() — the
    operation between the snapshot and this call must not have touched the project
    (even though the tree itself may be legitimately dirty from earlier seeding). Pass the same
    fixture_rel as to the snapshot when it was taken of a fixture other than the base project."""
    after = tree_snapshot(fixture_rel=fixture_rel)
    if after == before:
        return
    deltas = []
    if after["status"] != before["status"]:
        deltas.append("status before:\n%s\nstatus after:\n%s"
                      % (before["status"][:400], after["status"][:400]))
    if after["diff"] != before["diff"]:
        deltas.append("tracked diff changed (before %d chars, after %d chars):\n%s"
                      % (len(before["diff"]), len(after["diff"]), _changed_lines(before["diff"], after["diff"])))
    for path in sorted(set(before["untracked"]) | set(after["untracked"])):
        if before["untracked"].get(path) != after["untracked"].get(path):
            deltas.append("untracked file changed: %s" % path)
    _fail("expected the operation to change NOTHING on disk (relative to the post-setup "
          "snapshot) but it did [%s]:\n%s" % (ctx, "\n".join(deltas)[:4000]))


def assert_diff_contains(substr, ctx=""):
    """The on-disk change includes substr — in a modified TRACKED file (via `git diff`)
    OR in a new UNTRACKED file, INCLUDING a file inside a brand-new untracked directory.

    A newly-created metadata object lands as a whole new folder (e.g. Catalogs/<name>/),
    which `git status --porcelain` collapses to the DIRECTORY line (`?? .../<name>/`),
    so a plain os.path.isfile() on that path skips the object's own .mdo content. We
    therefore enumerate untracked entries with --untracked-files=all, which lists each
    untracked FILE individually, so the new object's own .mdo is searched, not skipped."""
    if substr in diff():
        return
    status = _git("status", "--porcelain", "--untracked-files=all", "--", PROJECT_REL).stdout
    for line in status.splitlines():
        path = line[3:].strip()
        full = os.path.join(REPO_ROOT, path)
        if os.path.isfile(full):
            try:
                with open(full, encoding="utf-8", errors="replace") as f:
                    if substr in f.read():
                        return
            except Exception:
                pass
    _fail("expected on-disk change to contain %r [%s]; diff:\n%s\nstatus:\n%s"
          % (substr, ctx, diff()[:400], status[:300]))


def assert_diff_paths(paths, ctx=""):
    """Exactly these repo-relative paths must have changed (modified/added/deleted)."""
    changed = set(l[3:].strip() for l in _status_porcelain().splitlines())
    missing = set(paths) - changed
    if missing:
        _fail("expected changed paths %s not found [%s]; changed: %s"
              % (sorted(missing), ctx, sorted(changed)))


_STACKTRACE = re.compile(r"\n\tat |\bat [\w.$]+\([\w.]+:\d+\)")


def assert_error_quality(err, names=None, suggests=None, ctx=""):
    """Assert the error is a GOOD error: clear, names the bad value, actionable, not a bare 'Error'/stacktrace."""
    e = (err or "").strip()
    low = e.lower()
    if not e or low in ("error", "error:"):
        _fail("error is bare/empty, not a clear message [%s]: %r" % (ctx, err))
    if _STACKTRACE.search(e):
        _fail("error looks like a raw stack trace, not an actionable message [%s]: %s" % (ctx, e[:200]))
    for n in (names or []):
        if n.lower() not in low:
            _fail("error must name the invalid value %r [%s]: %s" % (n, ctx, e[:300]))
    for s in (suggests or []):
        if s.lower() not in low:
            _fail("error must be actionable / mention %r [%s]: %s" % (s, ctx, e[:300]))


def assert_error_envelope(result, error):
    """structuredContent is ToolResult.error(error): the bare message, without the text channel's guide pointer."""
    data = result.structured
    if not isinstance(data, dict) or data.get("success") is not False or data.get("error") != error:
        _fail("the refusal must come as structuredContent {success: false, error: %r}, got: %r" % (error, data))


def assert_unknown_project_refusal(result, project, *result_keys):
    """The guide pointer names the tool, so check for result fields and rendered output separately."""
    assert_error(result, "unknown project")
    error = f"Project not found: {project}. Use list_projects to see available projects."
    assert_error_envelope(result, error)
    assert_contains(result.text, error, "the text channel gives the reason too")
    if set(result_keys).intersection(result.structured):
        _fail("expected a refusal without result fields: %r" % result.structured)
    for line in result.text.splitlines():
        if split_markdown_row(line) or re.match(r"\s*(?:#{1,6}\s|OK - )", line):
            _fail("unknown project returned result text: " + result.text)


def languagetool_unavailable_sentinel(r):
    """The server's own "LanguageTool I...Api is not available. Install ..." answer, not a relayed
    LanguageTool error that happens to contain the phrase."""
    return r.is_error and r.error_text().startswith("LanguageTool ") and "is not available" in r.error_text()


def languagetool_installed(project):
    """get_translation_project_info, a LanguageTool API, answers with its info document (its FrontMatter tag and
    its Storages section). Any other answer (the sentinel, a missing project, a transport error, a partial
    document) counts as not installed: fail closed."""
    info = call("get_translation_project_info", {"projectName": project})
    return (not info.is_error and "tool: get_translation_project_info" in info.text
            and "\n## Storages\n" in info.text)


def assert_translation_target_refusal(r, action, project, codes):
    """The entire call must be refused before job admission or a LanguageTool write."""
    want = (f"{action} failed: Unknown targetLanguages for {project}: {codes}. "
            "Use exact language codes configured in LanguageTool. Nothing was changed.")
    err = assert_error(r, action)
    # The unconfigured fixture in the pinned workflow has a placeholder with no default language.
    if LANGUAGETOOL_EXPECTED or "Cannot check targetLanguages" in err:
        want = (f"{action} failed: Cannot check targetLanguages [{codes}] for project '{project}' in LanguageTool. "
                "Check the project's translation settings and target languages in EDT and use a compatible "
                "LanguageTool version. Nothing was changed.")
    if err != want or not isinstance(r.structured, dict) or r.structured.get("success") is not False \
            or r.structured != {"success": False, "error": want}:
        raise E2EAssertion(f"expected unmarked target refusal {want!r}, got {err!r}, {r.structured!r}")
    assert_not_contains(r.text, "status: success", action)
    assert_not_contains(r.text, "jobId:", action)
    assert_not_contains(r.text, "NullPointerException", action)
    assert_not_contains(r.text, "LanguageTool API mismatch", action)


def assert_languagetool_error(r, action, api, project):
    """The error answer of translate_configuration or generate_translation_strings on the e2e fixture.

    Without LanguageTool only the server's not-available sentinel for the action's API is right. In the
    LanguageTool workflow (EDT_MCP_LANGUAGETOOL_E2E) the fixture has no translation languages, so the
    target check must refuse en without a mutation-outcome mark. Outside
    that workflow, with LanguageTool installed, a relayed reason that contains the project name passes.
    """
    err = r.error_text()
    if err == "LanguageTool %s is not available. Install LanguageTool in EDT." % api:
        if LANGUAGETOOL_EXPECTED:
            raise E2EAssertion("this run installs LanguageTool (EDT_MCP_LANGUAGETOOL_E2E), so the not-available "
                               "sentinel means it did not load: %r" % err)
        return
    if not languagetool_installed(project):
        raise E2EAssertion("get_translation_project_info does not answer with its info, so LanguageTool is not "
                           "usable here and this call must return the not-available sentinel, got: %r" % err[:300])
    prefix = action + " failed: "
    if LANGUAGETOOL_EXPECTED or "targetLanguages" in err or "is not set up for translation" in err:
        assert_translation_target_refusal(r, action, project, "en")
        return
    if not err.startswith(prefix) or project not in err[len(prefix):]:
        raise E2EAssertion("a LanguageTool refusal must be relayed as '%s<reason>' with a reason naming %s, got: %r"
                           % (prefix, project, err[:300]))
    assert_error_quality(err[len(prefix):], names=[], suggests=[],
                         ctx="the reason LanguageTool gave after '%s'" % prefix)


def languagetool_call(tool, arguments):
    """translate_configuration or generate_translation_strings, followed to its end (#1080). A run that outlives
    waitSeconds answers a jobId; a failed job's error is the tool's own error JSON, given back as structuredContent
    like the inline answer, so assert_languagetool_error reads both alike."""
    return languagetool_call_result(call(tool, arguments))


def languagetool_call_result(result):
    """languagetool_call for an answer already received: the job it names followed to its end."""
    r = follow_pending(result, "LanguageTool job")
    if r.is_error and not isinstance(r.structured, dict):
        try:
            parsed = json.loads(r.text)
        except ValueError:
            parsed = None
        if isinstance(parsed, dict):
            r.structured = parsed
    return r


def assert_languagetool_success_allowed(project):
    """A success answer of translate_configuration or generate_translation_strings on the e2e fixture fails in
    the LanguageTool workflow, whose pinned LanguageTool 1.11 refuses the fixture, and wherever the probe says
    LanguageTool is not usable; elsewhere it passes on to the success assertions."""
    if LANGUAGETOOL_EXPECTED:
        raise E2EAssertion("this run installs LanguageTool 1.11, which refuses the e2e fixture, so a success "
                           "answer means the refusal was lost")
    if not languagetool_installed(project):
        raise E2EAssertion("get_translation_project_info does not answer with its info, so LanguageTool is not "
                           "usable here and a success answer is wrong")


def poll_diff_contains(substr, timeout=10, ctx=""):
    """For tools whose on-disk flush may be async: poll until the change appears (no blind sleep)."""
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            assert_diff_contains(substr, ctx)
            return
        except E2EAssertion:
            time.sleep(0.5)
    assert_diff_contains(substr, ctx)  # final attempt raises with detail


def assert_diff_contains_rel(rel, substr, ctx=""):
    """assert_diff_contains for a fixture path other than the base project.

    Searches the tracked diff of that path AND every untracked file under it, so a change that
    landed in a brand-new file counts too - the same two channels assert_diff_contains reads."""
    if substr in diff_rel(rel):
        return
    status = _git("status", "--porcelain", "--untracked-files=all", "--", rel).stdout
    for line in status.splitlines():
        path = line[3:].strip()
        full = os.path.join(REPO_ROOT, path)
        if os.path.isfile(full):
            try:
                with open(full, encoding="utf-8", errors="replace") as f:
                    if substr in f.read():
                        return
            except OSError:
                continue
    _fail("expected the on-disk change under %s to contain %r [%s]; status was: %s"
          % (rel, substr, ctx, status_porcelain_rel(rel)[:500]))


def poll_diff_contains_rel(rel, substr, timeout=10, ctx=""):
    """poll_diff_contains for a fixture path other than the base project: the export is async,
    so poll instead of sleeping blindly."""
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            assert_diff_contains_rel(rel, substr, ctx)
            return
        except E2EAssertion:
            time.sleep(0.5)
    assert_diff_contains_rel(rel, substr, ctx)  # final attempt raises with detail


def poll_disk_path_gone(rel_path, timeout=10, ctx=""):
    """Poll until a path under the fixture is REMOVED from disk (for delete tools — the
    removal can lag a beat after the call returns, like the write export). rel_path is
    relative to the project dir, e.g. 'src/CommonModules/Calc/Calc.mdo'."""
    full = os.path.join(PROJECT_DIR, rel_path)
    deadline = time.time() + timeout
    while time.time() < deadline:
        if not os.path.exists(full):
            return
        time.sleep(0.5)
    _fail("expected %s to be deleted from disk [%s]" % (rel_path, ctx))


def poll_disk_contains(rel_path, substr, timeout=10, ctx=""):
    """Poll until ONE named fixture file contains substr. rel_path is relative to the project dir,
    e.g. 'src/XDTOPackages/P/Package.xdto'.

    Use this instead of poll_diff_contains whenever the assertion that follows reads ONE SPECIFIC
    file: poll_diff_contains is satisfied by the substring appearing in ANY changed file, so when a
    write touches several files (an object plus the ones it cascades into) it can release while the
    file about to be read is still being exported - a race that only shows up on a fast machine.
    A missing file just keeps polling: the export may not have created it yet.

    Returns the text of the read that matched. Assert on THAT text rather than reading the file
    again: a later export pass may be rewriting it, and a second read can land mid-rewrite."""
    return poll_disk_contains_all(rel_path, [substr], timeout=timeout, ctx=ctx)


def poll_disk_contains_all(rel_path, substrs, timeout=10, ctx="", fixture_rel=None, *, check=None):
    """Poll until ONE read of a named fixture file contains every substring in substrs, and return
    that read. Polling each needle separately proves each was present at SOME moment, not that one
    snapshot of the file holds them all. An optional check(text) must also accept that same read;
    use it for structural comparisons that cannot be expressed as substring checks.

    rel_path is relative to the BASE project by default, or to the fixture path `fixture_rel` names
    (TESTS_PROJECT_REL for the extension, say) - one poll for every fixture, not a copy per root.

    A file that does not exist yet, or cannot be read at this moment (a read that lands while the
    export replaces it), is no verdict either: the poll goes on until the timeout, and only then
    fails, naming what the last read saw."""
    root = PROJECT_DIR if fixture_rel is None else os.path.join(REPO_ROOT, *fixture_rel.split("/"))
    shown = rel_path if fixture_rel is None else "%s/%s" % (fixture_rel, rel_path)
    full = os.path.join(root, rel_path)
    deadline = time.time() + timeout
    last = ""
    while time.time() < deadline:
        try:
            with open(full, encoding="utf-8", errors="replace") as f:
                last = f.read()
            if all(s in last for s in substrs) and (check is None or check(last)):
                return last
        except FileNotFoundError:
            last = "(file does not exist yet)"
        except OSError as e:
            last = "(file could not be read yet: %s)" % e
        time.sleep(0.5)
    missing = [s for s in substrs if s not in last]
    if check is not None and not missing:
        _fail("expected %s to pass its content check [%s]; it holds:\n%s" % (shown, ctx, last[:700]))
    _fail("expected %s to contain %r [%s]; it holds:\n%s"
          % (shown, missing[0] if len(missing) == 1 else missing, ctx, last[:700]))


def assert_disk_path_gone(rel_path, ctx=""):
    """A path under the fixture is ALREADY gone — checked once, with no polling.

    PRECONDITION, and it is not optional: only for a path THIS call already dealt with — either it
    removed the path itself and synchronously (a form's resource folder goes through IFolder.delete),
    or it SUBMITTED the export that removes it (create_metadata / modify_metadata / the specialized
    delete branches call forceExportToDisk, then the #406 barrier waits, so submission
    happens-before the wait). The barrier only WAITS, so it is ordered with an export only when the
    same call queued it — otherwise it can truthfully observe a quiet export segment before the
    work has been queued at all.

    The generic delete path now submits too, but only for the CONTAINER of the deleted node (#408).
    The deleted object's OWN file is not covered: EDT builds a save task by looking the FQN up in
    the transaction, so an FQN that no longer resolves yields no task, and nobody but the
    refactoring can schedule that removal. Poll for it — which is what
    test_confirm_deletes_top_object_gone_from_model_and_disk does, right next to an immediate
    assertion on the container's file."""
    full = os.path.join(PROJECT_DIR, rel_path)
    if os.path.exists(full):
        _fail("expected %s to be gone from disk the moment the call returned, but it is still "
              "there - the tool answered before its export reached disk [%s]" % (rel_path, ctx))


def assert_disk_lacks(rel_path, substr, ctx=""):
    """One named fixture file EXISTS and does not contain substr — checked once, no polling.

    Requiring the file to exist is deliberate, and is the difference from poll_disk_lacks:
    that helper treats a MISSING file as satisfying "lacks", so it would also pass while the
    owning file is mid-rewrite. Here the file must be present AND already correct.

    Same precondition as assert_disk_path_gone: only for a file whose export this call submitted —
    which, for the generic delete path, is the CONTAINER's file and not the deleted object's own."""
    full = os.path.join(PROJECT_DIR, rel_path)
    if not os.path.exists(full):
        _fail("expected %s to exist and no longer mention %r, but the file is missing [%s]"
              % (rel_path, substr, ctx))
    with open(full, encoding="utf-8", errors="replace") as f:
        content = f.read()
    if substr in content:
        _fail("expected %s to no longer contain %r the moment the call returned - the tool "
              "answered before its export reached disk [%s]" % (rel_path, substr, ctx))


def poll_disk_lacks(rel_path, substr, timeout=10, ctx=""):
    """Poll until a fixture file no longer contains substr (e.g. a removed collection
    reference). A missing file also satisfies 'lacks'. Polls because the on-disk edit
    can lag a beat after the call returns."""
    full = os.path.join(PROJECT_DIR, rel_path)
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            with open(full, encoding="utf-8", errors="replace") as f:
                if substr not in f.read():
                    return
        except FileNotFoundError:
            return
        time.sleep(0.5)
    _fail("expected %s to no longer contain %r [%s]" % (rel_path, substr, ctx))


def poll_disk_count(rel_path, substr, expected, timeout=10, stable_for=1.0, ctx=""):
    """Poll until ONE named fixture file has held substr EXACTLY `expected` times for `stable_for`.

    The COUNT sibling of poll_disk_contains, for the "written exactly once" class of assertion (an
    idempotent re-add must not duplicate a row), where presence is not enough: the count itself is
    the claim, so the failure message has to carry the count - a bare
    `read_disk(f).count(x) == n` reports neither the number it saw nor the file, and "must NOT
    duplicate" then describes a count of 0 just as readily as a count of 2.

    WHY THE DWELL, and not "return on the first matching read": in the case this exists for, the
    expected count is ALREADY true before the call under test - the row was written by the previous
    step. A first-sample poll is therefore satisfied by the PRE-call contents and never observes
    what the call did, so a regression that eventually writes a second row would pass. Requiring the
    count to HOLD for `stable_for` closes that: a late duplicate resets the dwell, the count settles
    at 2, `expected` is never reached again and the call fails with the count it actually saw.

    This is a dwell, not a proof that an export happened - the write under test may legitimately be
    a no-op that rewrites nothing, so demanding evidence of a rewrite would fail those cases
    spuriously. Pick `stable_for` longer than the export lag you care about.

    A missing file keeps polling (and resets the dwell): the export may not have created it yet."""
    full = os.path.join(PROJECT_DIR, rel_path)
    deadline = time.time() + timeout
    last = ""
    actual = None
    stable_since = None
    while time.time() < deadline:
        try:
            with open(full, encoding="utf-8", errors="replace") as f:
                last = f.read()
            actual = last.count(substr)
        except FileNotFoundError:
            last = "(file does not exist yet)"
            actual = None
        if actual == expected:
            if stable_since is None:
                stable_since = time.time()
            if time.time() - stable_since >= stable_for:
                return
        else:
            stable_since = None
        time.sleep(0.1)
    _fail("expected %s to contain %r exactly %d time(s) held for %.1fs, last saw %s [%s]; "
          "it holds:\n%s"
          % (rel_path, substr, expected, stable_for,
             "no file" if actual is None else "%d" % actual, ctx, last[:700]))


# ──────────────────────────────────────────────────────────────────────────────
# Written-object marker report of create_metadata / modify_metadata (#643)
# ──────────────────────────────────────────────────────────────────────────────
MARKER_FIELDS = ("markersIncomplete", "markersIncompleteReason", "markerCount", "markers")
MARKER_REASONS = frozenset({"validationPending", "validationUnobservable", "objectUnresolved",
                            "readFailed", "checksDisabled"})
MARKER_ROW_KEYS = frozenset({"object", "severity", "checkId", "message", "location", "hasQuickFix"})
MARKER_MAX_ROWS = 20


def assert_marker_contract(structured, ctx=""):
    """Assert the #643 marker members of a write success and return (incomplete, rows).

    The flag is a real boolean, the reason is present IFF the flag is true and is one of the
    documented values, markerCount >= len(markers), at most 20 rows, each row carries exactly
    the documented keys."""
    if not isinstance(structured, dict):
        _fail("a write success must carry structuredContent [%s]: %r" % (ctx, structured))
    incomplete = structured.get("markersIncomplete")
    if not isinstance(incomplete, bool):
        _fail("markersIncomplete must be a boolean on a write that exported an object [%s]: %r"
              % (ctx, structured))
    reason = structured.get("markersIncompleteReason")
    if incomplete and reason not in MARKER_REASONS:
        _fail("markersIncomplete:true needs a documented reason [%s], got %r" % (ctx, reason))
    if not incomplete and "markersIncompleteReason" in structured:
        _fail("a complete report must not carry a reason [%s]: %r" % (ctx, reason))
    rows = structured.get("markers")
    count = structured.get("markerCount")
    if not isinstance(rows, list) or not isinstance(count, int) or isinstance(count, bool):
        _fail("markers must be a list and markerCount an integer [%s]: %r" % (ctx, structured))
    if len(rows) > MARKER_MAX_ROWS or count < len(rows):
        _fail("at most %d rows and markerCount >= rows [%s]: count=%r rows=%d"
              % (MARKER_MAX_ROWS, ctx, count, len(rows)))
    for row in rows:
        if not isinstance(row, dict) or not MARKER_ROW_KEYS.issuperset(row.keys()) \
                or not {"object", "checkId", "message", "location", "hasQuickFix"}.issubset(row.keys()):
            _fail("a marker row must be {object, severity, checkId, message, location, hasQuickFix} "
                  "[%s]: %r" % (ctx, row))
    # The marker sentence is appended as a sentence: "Created X. EDT ...", never "Created X EDT".
    message = structured.get("message")
    if isinstance(message, str):
        joined = re.search(r"(\S)( +)EDT (validation of|reports) ", message)
        if joined and (joined.group(1) not in ".!?" or joined.group(2) != " "
                       or ".. EDT" in message):
            _fail("the marker sentence must follow a closed sentence [%s]: %r" % (ctx, message))
    return incomplete, rows


def assert_no_marker_fields(structured, ctx=""):
    """A response that wrote no object (or is not a create/modify success) carries none of the four."""
    present = [k for k in MARKER_FIELDS if isinstance(structured, dict) and k in structured]
    if present:
        _fail("unexpected marker members %s [%s]: %r" % (present, ctx, structured))


def project_error_rows(fqn, project=PROJECT, include_modules=False, loose=False):
    """The settled `get_project_errors objectFqns=[fqn]` rows as (checkId, message, location).

    loose=True sends `objects` (a case-insensitive substring of the reported location) instead of the
    exact `objectFqns`: the project's root has no addressable FQN for the exact filter.

    BSL-module rows (a module in the fqn / moduleType cells) are left out unless asked for: they are
    keyed by module URI and are outside the write tools' per-object slice."""
    r = call("get_project_errors", {"projectName": project, "objects" if loose else "objectFqns": [fqn],
                                    "limit": 1000})
    assert_ok(r, "get_project_errors %s=[%s]" % ("objects" if loose else "objectFqns", fqn))
    structured = r.structured if isinstance(r.structured, dict) else {}
    report = structured.get("report") if isinstance(structured.get("report"), str) else (r.text or "")
    rows = []
    for row in problem_table_rows(report):
        if is_module_problem_row(row) and not include_modules:
            continue
        rows.append((row["Check code"].strip("`"), row["Description"], row["Location"]))
    return rows


def problem_table_rows(report):
    """The rows of a get_project_errors problem table as {header: cell} dicts, read by header name."""
    rows = []
    headers = None
    for line in (report or "").splitlines():
        cells = split_markdown_row(line)
        if not cells:
            continue
        if headers is None:
            if cells[0] == "Description":
                headers = cells
            continue
        if set("".join(cells)) <= set("-: "):
            continue  # the separator row
        if len(cells) != len(headers):
            continue
        rows.append(dict(zip(headers, cells)))
    return rows


def is_module_problem_row(row):
    """Whether a problem row is in a BSL module: a module pair, or a base form's module outside metadata."""
    module_type = row.get("moduleType", "")
    if module_type == "outsideMetadata":
        return row.get("fqn", "").endswith(".bsl")
    return bool(module_type)


def assert_object_fix_execution(result, check_id):
    """Object-level execution is successful without claiming EDT verified a change."""
    assert_ok(result, "object quick-fix execution")
    data = result.structured
    assert isinstance(data, dict) and data.get("success") is True and data.get("verified") is False, data
    assert data.get("checkId") == check_id and data.get("appliedVariant"), data
    location = data.get("object") or check_id
    assert data.get("message") == (
        f"Executed quick-fix '{data['appliedVariant']}' at {location}. EDT does not report what it changed."
        " After revalidation, confirm with get_project_errors that the marker is gone"
        " and inspect the object with get_metadata_details."), data
    assert not {"error", "mutationCommitted", "mutationOutcomeUnknown", "writtenProjects",
                "fqn", "moduleType", "line", "file", "outsideMetadata"}.intersection(data), data


def seed_quick_fix_marker(fqn, module_type, source, check_id, line):
    """Create a module in an empty fixture slot and require its exact diagnostic before testing a fix."""
    address = {"projectName": PROJECT, "fqn": fqn, "moduleType": module_type}
    written = follow_pending(call("write_module_source", dict(address, mode="create", source=source,
                                                               rejectOnNewMarkers="none")))
    assert_ok(written, "seed " + check_id)
    deadline = time.monotonic() + 90
    while True:
        report = call("get_project_errors", {"projectName": PROJECT, "checkId": check_id,
                                             "responseFormat": "detailed"})
        assert_ok(report, "look for " + check_id)
        for row in problem_table_rows(report.text):
            if (row["fqn"], row["moduleType"], row["Check code"], row["Line"]) == (
                    fqn, module_type, "`" + check_id + "`", str(line)):
                return row
        if time.monotonic() >= deadline:
            _fail("missing %s at %s %s:%s: %s" % (check_id, fqn, module_type, line, report.text[:600]))
        time.sleep(1)


def seed_interactive_fix():
    return seed_quick_fix_marker("CommonModule.OK", "Module",
                                 "// Calculates a price.\nFunction Price(Rate) Export\n    Return Rate;\nEndFunction\n",
                                 "doc-comment-parameter-section", 2)


def poll_project_error_check(fqn, check_id, timeout=60, project=PROJECT):
    """Poll get_project_errors objectFqns=[fqn] until a `check_id` row shows up; True when it did."""
    deadline = time.time() + timeout
    while True:
        if any(row[0] == check_id for row in project_error_rows(fqn, project)):
            return True
        if time.time() >= deadline:
            return False
        time.sleep(2)


# ──────────────────────────────────────────────────────────────────────────────
# Live-infobase helpers (used only by the gated test_live_roundtrip.py suite)
# ──────────────────────────────────────────────────────────────────────────────
def parse_yaxunit_counts(text):
    """Parse the YAXUnit Markdown summary table into a dict of counts + the verdict.

    The report (run_yaxunit_tests, MARKDOWN) renders a `| Metric | Count |` table:
        | Total  | 8 |   | Passed | 8 |   | Failed | 0 |   | Errors | 0 |   | Skipped | 0 |
    followed by `**Result: PASSED**` (or FAILED). Returns e.g.
        {"total":8,"passed":8,"failed":0,"errors":0,"skipped":0,"result":"PASSED"}
    Keys are absent when a row is missing, so callers should use .get()."""
    out = {}
    for metric in ("Total", "Passed", "Failed", "Errors", "Skipped"):
        m = re.search(r"\|\s*%s\s*\|\s*(\d+)\s*\|" % metric, text or "", re.IGNORECASE)
        if m:
            out[metric.lower()] = int(m.group(1))
    verdict = re.search(r"\*\*Result:\s*([A-Za-z]+)\*\*", text or "")
    if verdict:
        out["result"] = verdict.group(1).upper()
    return out


_APP_ID_RE = re.compile(r"\*\*applicationId:\*\*\s*`([^`]+)`")


def extract_application_id(text):
    """Pull the applicationId out of a debug launch handle Markdown (the
    `- **applicationId:** \\`<id>\\`` bullet from buildDebugLaunchMarkdown). Returns
    the id string, or None if absent (e.g. the launch produced no app id)."""
    m = _APP_ID_RE.search(text or "")
    return m.group(1) if m else None


def _configurations_payload(result):
    """Return list_configurations' entries as a list of dicts. The tool is a
    JSON-responseType tool, so the data lands in structuredContent (r.text is just a
    'Done' placeholder). Falls back to parsing r.text if structured is absent."""
    s = result.structured
    if isinstance(s, dict) and isinstance(s.get("configurations"), list):
        return s["configurations"]
    try:
        obj = json.loads(result.text or "")
        if isinstance(obj, dict) and isinstance(obj.get("configurations"), list):
            return obj["configurations"]
    except Exception:
        pass
    return []


def any_launch_running(config_name=None):
    """True if list_configurations reports a live launch (optionally only for a given
    config name). Reads the structured `running` flag, not a text heuristic."""
    cfgs = _configurations_payload(call("list_configurations", {}))
    for c in cfgs:
        if config_name and c.get("name") != config_name:
            continue
        if c.get("running"):
            return True
    return False


def terminate_all_live_launches():
    """Teardown helper: kill EVERY live EDT launch (all=true,confirm=true). Idempotent
    and safe when nothing is running (returns the benign not_found sentinel). Best
    effort in a finally block: it swallows every failure EXCEPT a call timeout, which means
    the server is still busy and must not be hidden."""
    try:
        call("terminate_launch", {"all": True, "confirm": True})
    except E2ECallTimeout:
        # The one failure a best-effort catch must NOT swallow: the server is still running
        # that call, so retrying - or reporting success - hides it from the runner, the only
        # place that can stop the run before the next test reads a model it is still writing.
        raise
    except Exception:
        pass


def wait_until_no_running_launch(config_name=None, timeout=60):
    """Poll list_configurations until no launch reports running=true (optionally only
    for a given config). Used after terminate to confirm the infobase actually went
    down before the next test. Returns True once quiet, False on timeout."""
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            if not any_launch_running(config_name):
                return True
        except E2ECallTimeout:
            # The one failure a best-effort catch must NOT swallow: the server is still running
            # that call, so retrying - or reporting success - hides it from the runner, the only
            # place that can stop the run before the next test reads a model it is still writing.
            raise
        except Exception:
            pass
        time.sleep(2)
    return False


# ──────────────────────────────────────────────────────────────────────────────
# Test registry (per-tool files register via @e2e_test; the orchestrator runs them)
# ──────────────────────────────────────────────────────────────────────────────
REGISTRY = []


def e2e_test(tool, kind="read", last=False, first=False):
    """Register a test function. kind: 'read' | 'write' | 'write-metadata' | 'action'.

    first=True runs before ordinary tests within the selected shard. Use it only for a test
    whose exact pin needs an EDT that no earlier test has changed.

    last=True defers the test to the END of the run. Use it only when the SUBJECT of the test
    is the run itself rather than one tool's behaviour - the EDT-log ratchet, which can only
    judge what the suite logged once the suite has logged it. Registry order is import order,
    so without this such a test lands wherever its filename sorts and certifies a window that
    has barely opened.
    """
    def deco(fn):
        REGISTRY.append({"func": fn, "tool": tool, "kind": kind, "name": fn.__name__,
                         "last": last, "first": first})
        return fn
    return deco
