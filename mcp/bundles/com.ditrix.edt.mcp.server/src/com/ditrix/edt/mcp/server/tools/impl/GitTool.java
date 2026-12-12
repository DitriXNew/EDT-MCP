/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import org.eclipse.jgit.errors.ConfigInvalidException;
import org.eclipse.jgit.lib.Config;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.storage.file.FileBasedConfig;

import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolAnnotations;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.McpJobs;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.git.BranchBindingLock;
import com.ditrix.edt.mcp.server.utils.git.GitCheckoutSupport;
import com.ditrix.edt.mcp.server.utils.git.GitCloneTarget;
import com.ditrix.edt.mcp.server.utils.git.GitFailureLog;
import com.ditrix.edt.mcp.server.utils.git.GitCommonDirectory;
import com.ditrix.edt.mcp.server.utils.git.GitRepositoryResolver;
import com.ditrix.edt.mcp.server.utils.git.WorkTreeProjects;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Runs a git command in a project's repository via the real {@code git} CLI - the non-UI equivalent of
 * typing it in a terminal. The agent sends a shell-style command STRING (e.g. {@code status},
 * {@code commit -m "fix"}, {@code push origin main}); the tool PARSES it, accepts only a safe
 * {@link #ALLOWED_SUBCOMMANDS whitelist} of subcommands, and executes {@code git} with a clean argument
 * vector - never through a shell, so there is no command-injection surface.
 * <p>
 * Authentication and configuration are the MACHINE's ({@code ssh-agent} / a git credential helper / the
 * user's {@code ~/.gitconfig}) - exactly like the terminal the developer already uses; the tool never
 * stores a secret and never prompts ({@code GIT_TERMINAL_PROMPT=0} makes a missing credential fail fast
 * instead of hanging). It runs equally against an EGit-shared project and a plain {@code .git} checkout,
 * so it does not require EGit.
 * <p>
 * Powerful (it can run push / checkout / stash / ...), so it is placed in its own {@code git} toolset and
 * <b>disabled by default</b> - the operator opts in by checking it in the MCP Server Tools preference tab
 * (it is disabled at the TOOL level, so {@code enable_toolset}, which only affects progressive-disclosure
 * visibility, does not turn it on). Runs on a bounded ({@link #TIMEOUT_SECONDS}s) external process off the
 * UI thread; a timeout kills the process tree.
 * <p>
 * <b>Trust boundary.</b> This is a terminal-equivalent convenience, NOT a sandbox. What it guarantees
 * is the list above: no shell, a whitelisted subcommand, consent before a write, nothing that waits
 * for a human, one bounded process killed with every child the JVM can still see (a fully DETACHED
 * grandchild is out of reach - the JVM has no portable process-group/job-object API, which is why
 * descendants are sampled while git runs), a capped output. Everything else here - the
 * blocked-option list, the checks that keep a path inside the repository, the credential redaction -
 * is a best-effort guardrail against a common mistake. Git owns the option grammar (values attach,
 * cluster and abbreviate) and the output format, so those guardrails cannot be complete, and the
 * repository's own config (hooks, filters, credential helpers, {@code core.sshCommand}) runs with the
 * EDT user's authority exactly as it does in the developer's terminal. Extend them when a real
 * spelling is found - but do not present them as containment: the honest answer for an unattended,
 * hostile-input setting is a structured tool with fixed argument vectors, not a wider denylist.
 * <p>
 * GPG signing is neutralized in the executed COMMAND (the signing config is off and no usable
 * {@code gpg.*program} remains), not by inspecting tokens: git accepts too many spellings of a signing
 * flag for a scan to be reliable, and every attempt at one produced false rejections of legitimate
 * values. A signing request therefore fails fast with a git error instead of opening pinentry - and,
 * because git verifies with the same programs, signature VERIFICATION is unavailable here too (stated
 * in the tool guide).
 */
public class GitTool implements IMcpTool
{
    /** MCP tool name. */
    public static final String NAME = "git"; //$NON-NLS-1$

    private static final String KEY_COMMAND = "command"; //$NON-NLS-1$
    private static final String KEY_EXIT_CODE = "exitCode"; //$NON-NLS-1$
    private static final String KEY_OUTPUT = "output"; //$NON-NLS-1$
    private static final String KEY_TRUNCATED = "truncated"; //$NON-NLS-1$

    /** Wall-clock bound for the git process; a stalled network op is killed at this point. */
    static final long TIMEOUT_SECONDS = 120;

    /** Upper bound on the returned combined stdout+stderr, so a huge log/diff cannot flood the wire. */
    static final int MAX_OUTPUT_CHARS = 100_000;

    /** What {@link #escapeControlBytes} writes in front of the two hex digits. */
    private static final String ESCAPE_PREFIX = "\\x"; //$NON-NLS-1$

    /** Spare capacity for the first escapes, so the common case does not reallocate immediately. */
    private static final int ESCAPE_HEADROOM_CHARS = 16;

    /**
     * Upper bound on the command STRING. Everything reflected back - the rejection text, the echoed
     * {@code command}, the consent preview - is derived from it, so an unbounded one would let a
     * multi-megabyte argument flood the response, the log and the consent dialog.
     */
    static final int MAX_COMMAND_CHARS = 4_000;

    /**
     * The git subcommands the parser accepts - a minimal dev-loop + inspection set. Anything else is
     * rejected with an actionable error (extend deliberately). Deliberately EXCLUDED: {@code config}
     * (sets {@code core.sshCommand} / aliases = arbitrary exec), {@code clean} / {@code gc} /
     * {@code reset} (irrecoverable data loss), {@code filter-branch} / {@code submodule} /
     * {@code worktree} / {@code daemon} / {@code credential}.
     * <p>
     * {@code init} is IN, on its own terms (#934): it is the one subcommand that runs where there is
     * NO repository yet, so it takes the project's own folder instead of a resolved repository
     * ({@link #executeInit}), refuses a project that already belongs to one, and accepts only the
     * narrow grammar of {@link #checkInitGrammar}.
     * <p>
     * {@code clone} is IN on its own terms too (#934): it takes no project at all - the target is its
     * directory operand, judged by {@link GitCloneTarget} - accepts only the grammar of
     * {@link #checkCloneGrammar}, and runs as a background job ({@link #executeClone}).
     */
    static final Set<String> ALLOWED_SUBCOMMANDS = Set.of(
        "status", "diff", "log", "show", "blame", "ls-files", "rev-parse", "describe", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
        "add", "restore", "commit", "stash", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "fetch", "pull", "push", "merge", "cherry-pick", "revert", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        "branch", "checkout", "switch", "tag", "remote", "init", "clone"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$

    /** The subcommand that creates a repository in the project folder (#934). */
    static final String INIT = "init"; //$NON-NLS-1$

    /** The subcommand that copies a remote repository into a new directory (#934). */
    static final String CLONE = "clone"; //$NON-NLS-1$

    /** The most a clone may run before its process is killed: a large repository over a slow link. */
    static final long CLONE_TIMEOUT_SECONDS = 30L * 60;

    /**
     * How long the {@code clone} call itself waits for the job before it answers with the job id: a
     * clone that fails at once - no credentials, an unknown host - comes back in the same call.
     */
    static final int CLONE_CALL_WAIT_SECONDS = 20;

    /** Job budget on top of the clone's own limit: room to kill the process and take the partial clone back. */
    private static final long CLONE_CLEANUP_MARGIN_MILLIS = 60_000;

    /**
     * The URL schemes a clone accepts: https, ssh (in git's three spellings) and git - plus git's
     * scp-like {@code [user@]host:path} ({@link #SCP_URL}). Narrower than {@link #SAFE_URL_SCHEMES}:
     * {@code file://} and a local path would copy a repository from anywhere on disk, and plain
     * {@code http}/{@code ftp(s)} are left out of a NEW remote by the plan of #934.
     */
    private static final Set<String> CLONE_SCHEMES =
        Set.of("https", "ssh", "git+ssh", "ssh+git", "git"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$

    /**
     * git's scp-like remote, {@code [user@]host:path}: a {@code :} before any {@code /} or {@code \},
     * a host of two characters or more (a one-letter "host" is a Windows drive, which git reads as a
     * local path) or a bracketed IPv6 address, and neither the user nor the host starting with
     * {@code -} (ssh would read it as an option).
     */
    private static final Pattern SCP_URL = Pattern.compile(
        "^(?:[A-Za-z0-9._~][A-Za-z0-9._~+\\-]*+@)?+(?:\\[[0-9A-Fa-f:.]++\\]|[A-Za-z0-9][A-Za-z0-9._\\-]++):([^\\\\].*+)$"); //$NON-NLS-1$

    /** git's documented filter-spec forms a clone accepts; {@code sparse:} and {@code combine:} are not among them. */
    private static final Pattern CLONE_FILTER = Pattern.compile(
        "blob:none|blob:limit=\\d++[kKmMgG]?+|tree:\\d++|object:type=(?:blob|tree|commit|tag)"); //$NON-NLS-1$

    /** The result key naming the directory a clone went into. */
    private static final String KEY_DIRECTORY = "directory"; //$NON-NLS-1$

    /** The result key of the background job a clone runs in. */
    private static final String KEY_JOB_ID = "jobId"; //$NON-NLS-1$

    /** The result key of that job's state: {@code running}, {@code done}, {@code failed}, {@code cancelled}. */
    private static final String KEY_STATUS = "status"; //$NON-NLS-1$

    /** The result key of what EDT's git integration cannot use in a fresh clone. */
    private static final String KEY_WARNINGS = "warnings"; //$NON-NLS-1$

    /** The result key saying whether a failed clone was taken back. */
    private static final String KEY_CLEANED_UP = "cleanedUp"; //$NON-NLS-1$

    /** The background-job registry a clone runs in. */
    private final BackgroundJobs jobs;

    /** Test seam: makes each clone's cancellation state. */
    java.util.function.Supplier<CloneControl> controls = CloneControl::new;

    /** A tool on the bundle-wide job registry. */
    public GitTool()
    {
        this(BackgroundJobs.shared());
    }

    /** @param jobs the job registry a clone runs in (a test passes its own) */
    GitTool(BackgroundJobs jobs)
    {
        this.jobs = jobs;
    }

    /** {@code git init}'s long option for the initial branch, spelled in full. */
    private static final String INITIAL_BRANCH_OPTION = "--initial-branch"; //$NON-NLS-1$

    /** The result key that carries what to do after a successful {@code init}. */
    private static final String KEY_NEXT_STEP = "nextStep"; //$NON-NLS-1$

    /**
     * What a successful {@code init} leaves to the user. Connecting the project to EGit is EGit's
     * {@code ConnectProviderOperation}, an internal ({@code x-friends}) API, so this tool does not do it.
     */
    static final String INIT_NEXT_STEP = "The repository is created but EDT does not use it yet: connect the " //$NON-NLS-1$
        + "project with Team -> Share Project -> Git in EDT (it finds this repository in the project " //$NON-NLS-1$
        + "folder), then commit."; //$NON-NLS-1$

    /**
     * Long options that could make git execute an arbitrary program or operate on a different
     * repository, rejected wherever they appear (by exact value or as a {@code <flag>=<value>} prefix):
     * the {@code --upload-pack} / {@code --receive-pack} / {@code --exec} remote/step-program options and
     * the {@code --config} / {@code --config-env} inline-config (can set {@code core.sshCommand}) and the
     * {@code --git-dir} / {@code --work-tree} / {@code --exec-path} / {@code --namespace} repository
     * redirections; plus {@code --ext-diff} (runs the configured external diff driver), {@code --output}
     * ({@code git diff --output=<file>} writes an arbitrary file) and {@code --help} (spawns the man
     * viewer). These are all long flags that are never a legitimate flag of a whitelisted SUBcommand in
     * a way we want to allow, so blocking them everywhere has no false positives. The short {@code -c} /
     * {@code -C}
     * globals are NOT in this set (they are legitimate subcommand flags, e.g. {@code commit -c} /
     * {@code branch -C}); their dangerous global form is instead rejected by the rule that the first
     * token must be a bare subcommand, so no global option can precede it. {@code rebase} (whose
     * {@code --exec}/{@code -x} runs a command per step) is deliberately omitted from the whitelist.
     */
    static final Set<String> BLOCKED_FLAGS = Set.of(
        "--upload-pack", "--receive-pack", "--exec", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "--config", "--config-env", //$NON-NLS-1$ //$NON-NLS-2$
        "--git-dir", "--work-tree", "--exec-path", "--namespace", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "--ext-diff", "--textconv", "--output", "--help", "--no-index", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        // Options that take an ARBITRARY FILE as their operand on an otherwise allowlisted
        // subcommand: 'blame --contents <file>' prints that file's lines, and 'commit/tag/merge
        // --file <file>' copies it into the message, where 'log' reads it straight back out. The
        // diff-operand guard cannot see these - the path is an option VALUE, not an operand.
        "--contents", "--file", "--template", "--pathspec-from-file", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "--ignore-revs-file", "--exclude-from", //$NON-NLS-1$ //$NON-NLS-2$
        // A merge strategy is a PROGRAM: git runs 'git-<strategy>' from PATH, so '-s pwn' is an
        // arbitrary-program option in the same class as --upload-pack. The default strategy needs no
        // flag, so refusing the option costs nothing here. ('-X'/--strategy-option only configures
        // the built-in strategy and stays allowed.)
        "--strategy", //$NON-NLS-1$
        // --exclude-per-directory is resolved by git RELATIVE TO EVERY DIRECTORY it walks, so
        // '../../secret.rules' escapes the work tree from a nested one - the containment check can
        // only resolve against the root.
        "--exclude-per-directory", //$NON-NLS-1$
        // --encoding=UTF-16 (or any non-UTF-8) makes git emit bytes this tool decodes as UTF-8, so a
        // credential in the output no longer looks like a URL to the redaction and passes through.
        "--encoding"); //$NON-NLS-1$

    /**
     * A URL carrying USERINFO ({@code scheme://user@host}, with or without a {@code :password}) -
     * rejected so a secret is never written into the repository. The bare {@code token@} form matters
     * too: a token is commonly passed that way ({@code https://<token>@host/...}) and
     * {@code remote add} / {@code set-url} would PERSIST it in the repo config. Applied in exactly
     * two positions: at the START of a token, and to the value after the {@code =} of an option
     * ({@code --repo=https://t@host/r.git}) - a URL further inside a token is text, not a remote.
     * The authority match stops at {@code /}, {@code ?} and {@code #} so an {@code @} inside a path
     * or query is not a false positive.
     * <p>
     * NOTE: this keeps the secret out of git CONFIG; it does not scrub the rejected command from the
     * MCP call history, which records the raw request body.
     */
    private static final Pattern CREDENTIAL_URL =
        Pattern.compile("[a-zA-Z][a-zA-Z0-9+.\\-]*+://[^/?#@\\s]*+@"); //$NON-NLS-1$

    /**
     * The sentinel "signing program": an ABSOLUTE path that cannot exist, so git fails to sign
     * immediately instead of opening a pinentry dialog. Absolute (not a bare name) so it is never
     * resolved through {@code PATH}, where an executable of that name could in principle exist.
     */
    private static final String SIGNING_DISABLED_PROGRAM =
        "/nonexistent/edt-mcp-signing-disabled"; //$NON-NLS-1$

    /** The {@code ://} that separates a URL scheme from its authority. */
    private static final String SCHEME_SEPARATOR = "://"; //$NON-NLS-1$

    /**
     * The short options that take a FILE for the subcommands whose operands are scanned:
     * {@code diff -O<order-file>}, {@code blame -S<revs-file>}, {@code commit}/{@code tag}/
     * {@code merge -F<message-file>}, {@code ls-files -X<exclude-file>}. Their separated spellings
     * are refused outright by the parser; this map is what finds the value ATTACHED inside a cluster.
     */
    private static final Map<String, String> FILE_TAKING_SHORT_OPTIONS = Map.of(
        "diff", "O", //$NON-NLS-1$ //$NON-NLS-2$
        "log", "O", //$NON-NLS-1$ //$NON-NLS-2$
        "show", "O", //$NON-NLS-1$ //$NON-NLS-2$
        "blame", "S", //$NON-NLS-1$ //$NON-NLS-2$
        "commit", "Ft", //$NON-NLS-1$ //$NON-NLS-2$
        "tag", "F", //$NON-NLS-1$ //$NON-NLS-2$
        "merge", "F", //$NON-NLS-1$ //$NON-NLS-2$
        "ls-files", "X"); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * The short options that consume the REST of their cluster as a value, PER SUBCOMMAND - the same
     * letter differs: {@code -c} takes a commit for {@code commit} but is the value-less
     * {@code --cached} for {@code ls-files} and {@code blame}, and {@code -n} is a line count for
     * {@code tag} but {@code --no-stat} for {@code merge}. A cluster scan stops at one of these,
     * because everything after it is that option's value rather than another flag.
     * <p>
     * Only the subcommands whose clusters are scanned appear here; an unlisted one stops at nothing,
     * which errs toward refusing a cluster rather than letting a file/strategy option through.
     */
    private static final Map<String, String> VALUE_TAKING_SHORT_OPTIONS = Map.of(
        "diff", "SGlU", //$NON-NLS-1$ //$NON-NLS-2$
        "log", "SGLnU", //$NON-NLS-1$ //$NON-NLS-2$
        "show", "SGU", //$NON-NLS-1$ //$NON-NLS-2$
        "commit", "mcCuSt", //$NON-NLS-1$ //$NON-NLS-2$
        "tag", "mnu", //$NON-NLS-1$ //$NON-NLS-2$
        "merge", "mXS", //$NON-NLS-1$ //$NON-NLS-2$
        "pull", "XSjor", //$NON-NLS-1$ //$NON-NLS-2$
        "blame", "LCM", //$NON-NLS-1$ //$NON-NLS-2$
        "ls-files", "x"); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * The subcommands whose ARGUMENTS may be written to the unattended-bypass audit line: their
     * grammar carries refs and paths - WHAT was destroyed - and no caller-authored message.
     * <p>
     * The distinction is needed because the two halves pull opposite ways. A message is the
     * caller's own text and can hold a token, so it must not reach a log; but
     * {@code restore --worktree <path>}, {@code branch -D <name>} and {@code checkout -- <path>}
     * destroy something and leave NO other record - no commit, no reflog entry, no remote - so
     * for those the audit line is the only place the target is written down at all, and a line
     * carrying just a subcommand and a character count would be evidence of nothing.
     * </p>
     * <p>
     * It is an ALLOW-list, so the default is redaction: a subcommand added to
     * {@link #ALLOWED_SUBCOMMANDS} later is redacted until someone reads its grammar and puts it
     * here. {@code commit}, {@code tag}, {@code stash}, {@code merge} and {@code pull} are
     * deliberately absent - each accepts a message ({@code -m}, {@code -F}, or {@code stash save}
     * positionally), and the choice is per SUBCOMMAND rather than per invocation because judging
     * {@code tag -d} apart from {@code tag -m} means tracking git's per-option arity, which is
     * exactly the thing this class refuses to reimplement elsewhere. {@code push} and {@code fetch} are
     * absent for the same reason under a different spelling: {@code --push-option} /
     * {@code --server-option} transmit an arbitrary server-specific payload (a CI variable, say),
     * which is caller text and not a ref - and both leave their own trace anyway, in the
     * remote-tracking refs they move.
     * </p>
     */
    private static final Set<String> LOGGABLE_ARGUMENT_SUBCOMMANDS = Set.of(
        "restore", "checkout", "switch", "add", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "branch", "remote", "revert", "cherry-pick", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        // init's accepted grammar is -q and a branch NAME (checkInitGrammar); its preview adds the
        // folder the repository is created in - a path, the record of where it happened.
        INIT,
        // clone's accepted grammar is a URL that may carry no credential (parseCommand refuses one),
        // a target directory, branch/remote names, a depth and a filter spec (checkCloneGrammar) - no
        // caller-authored message; the record of what was copied where.
        CLONE);

    /** How long the MCP call waits for the post-command workspace refresh before returning. */
    private static final long REFRESH_WAIT_SECONDS = 30;

    /** Grace period for a kill when the caller has no deadline of its own to share. */
    private static final long KILL_GRACE_SECONDS = 5;

    /** How often the run loop looks for new child processes while git is alive. */
    private static final long DESCENDANT_POLL_MILLIS = 250;

    /** Seconds the {@code git config --get core.sshCommand} probe may take before it is killed. */
    private static final int CONFIG_PROBE_TIMEOUT_SECONDS = 5;

    /** Milliseconds to wait for the probe's drain thread after the process itself has ended. */
    private static final long DRAIN_JOIN_MILLIS = 1000;

    /**
     * Subcommands whose {@code -s} is the short spelling of {@code --strategy} (a PROGRAM name).
     * NOT {@code cherry-pick} / {@code revert}: there {@code -s} is {@code --signoff}, which is
     * harmless - their {@code --strategy} is blocked by the long-option list like everywhere else.
     */
    private static final Set<String> STRATEGY_SUBCOMMANDS =
        Set.of("merge", "pull"); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * Subcommands whose {@code -F} is the short spelling of {@code --file} (read the message from a
     * file). Scoped, because {@code -F} means {@code --fixed-strings} for {@code log}, which is
     * legitimate.
     */
    private static final Set<String> MESSAGE_FILE_SUBCOMMANDS =
        Set.of("commit", "tag", "merge"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /**
     * The subcommands that only READ. Everything else in {@link #ALLOWED_SUBCOMMANDS} is
     * write-capable and therefore asks for consent - including a read-only FORM of one, such as
     * {@code remote -v} - see {@link #destructiveForm}.
     */
    private static final Set<String> READ_ONLY_SUBCOMMANDS = Set.of(
        "status", "diff", "log", "show", "blame", "ls-files", "rev-parse", "describe"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$

    /**
     * The subcommands with anything to do with a remote, in BOTH directions - the set gates two
     * different checks and narrowing it for one of them would unhook the other:
     * <ul>
     * <li>a token in the COMMAND can be a remote URL, so a credential URL there is refused - the
     * {@code scanUrls} gate in {@link #parseCommand};</li>
     * <li>the command can print or use a remote already STORED in the configuration, which is why
     * {@link #storedRemoteRefusal} keys on the same set - there {@code remote} matters most, since
     * {@code remote -v} prints every stored URL while carrying no URL of its own.</li>
     * </ul>
     */
    private static final Set<String> REMOTE_SUBCOMMANDS =
        Set.of("remote", "push", "fetch", "pull"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    /** The git config section that holds the remotes ({@code [remote "<name>"]}). */
    private static final String REMOTE_SECTION = "remote"; //$NON-NLS-1$

    /**
     * The prefix of git's OTHER spelling of a remote, {@code [remote.origin]} - a section whose
     * name carries the remote in it instead of a subsection. Native git reads it and prints such a
     * remote in {@code remote -v}; JGit reports it as a plain section, so it never appears in
     * {@code getSubsections("remote")}.
     */
    private static final String DOTTED_REMOTE_PREFIX = "remote."; //$NON-NLS-1$

    /** The config section declaring repository-format extensions ({@code [extensions]}). */
    private static final String EXTENSIONS_SECTION = "extensions"; //$NON-NLS-1$

    /** The extension that makes git read a per-worktree configuration file as well. */
    private static final String WORKTREE_CONFIG_KEY = "worktreeConfig"; //$NON-NLS-1$

    /** That file, relative to the git directory - what {@code --git-path config.worktree} resolves to. */
    private static final String WORKTREE_CONFIG_FILE = "config.worktree"; //$NON-NLS-1$

    /** The repository's own configuration file, beside it. */
    private static final String REPOSITORY_CONFIG_FILE = "config"; //$NON-NLS-1$

    /**
     * The section holding remote GROUPS ({@code [remotes] mygroup = <url> <url>}), whose members
     * {@code git fetch <group>} and {@code git remote update} print one per line as
     * {@code Fetching <value>} - a value that needs no {@code [remote]} subsection to exist.
     */
    private static final String REMOTE_GROUP_SECTION = "remotes"; //$NON-NLS-1$

    /**
     * git's LEGACY per-remote files, relative to the COMMON directory - not to the git directory,
     * which is a different place in a linked worktree and which git ignores there (see
     * {@link GitCommonDirectory}). Not configuration: {@code remotes/<name>} carries {@code URL:}
     * lines, {@code branches/<name>} a bare URL, and {@code git remote get-url} prints either
     * verbatim while JGit's config knows nothing of them.
     */
    private static final String LEGACY_REMOTES_DIRECTORY = "remotes"; //$NON-NLS-1$

    /** The one of those two whose format ends a URL at {@code #} and reads the tail as a HEAD. */
    private static final String LEGACY_BRANCHES_DIRECTORY = "branches"; //$NON-NLS-1$

    private static final List<String> LEGACY_REMOTE_DIRECTORIES =
        List.of(LEGACY_REMOTES_DIRECTORY, LEGACY_BRANCHES_DIRECTORY);

    /**
     * The three line keys git recognises in a {@code remotes/} file, spelled as it spells them -
     * the match is case-SENSITIVE and anchored at the start of the line, which is what was measured:
     * {@code url:}, {@code Url:}, an indented key and {@code URL :} all yield no address at all.
     */
    private static final List<String> LEGACY_REMOTE_KEYS =
        List.of("URL:", "Push:", "Pull:"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /**
     * Where an offending entry lives. Not decoration: each one needs a DIFFERENT repair, and naming
     * a command that leaves the entry in place is the retry loop the refusal exists to prevent.
     */
    private enum RemoteSource
    {
        /** A {@code [remote "<name>"]} section, wherever in the merged configuration it sits. */
        CONFIG,

        /** A {@code remotes.<group>} key - a plain config key, not a remote. */
        GROUP,

        /**
         * {@code $GIT_COMMON_DIR/remotes/<name>} or {@code $GIT_COMMON_DIR/branches/<name>} - not
         * config at all, and shared with every worktree of the repository.
         */
        LEGACY_FILE
    }

    /** Most legacy files read per directory; beyond that the directory is refused, not walked. */
    private static final int MAX_LEGACY_REMOTE_FILES = 256;

    /** Most bytes read from one legacy file; a genuine one is a line or two. */
    private static final int MAX_LEGACY_REMOTE_BYTES = 64 * 1024;

    /**
     * The schemes for which a userinfo without a password marker is a LOGIN, not a credential -
     * git's documented SSH remote spelling. One list, asked by {@link #isPlainSshUser} on the input
     * side and by {@link #isPlainSshLogin} on the stored side.
     */
    private static final Set<String> SSH_SCHEMES =
        Set.of("ssh", "git+ssh", "ssh+git"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /** Length of the longest {@link #SSH_SCHEMES} entry, so a scheme run can be rejected uncopied. */
    private static final int LONGEST_SSH_SCHEME_CHARS = 7;

    /**
     * The {@code remote.<name>.*} keys that carry a URL git prints or connects to. Both are read as
     * a LIST: {@code url} is multi-valued ({@code remote set-url --add}) and {@code remote -v} prints
     * every value, so reading only the first would miss a credential stored in a later one.
     */
    private static final List<String> REMOTE_URL_KEYS =
        List.of("url", "pushurl"); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * Upper bound on the remote name echoed in a refusal. A config subsection name is untrusted text
     * of arbitrary length, and the message travels back to the client and into the request history.
     */
    private static final int MAX_REMOTE_NAME_CHARS = 80;

    /**
     * Stands in for a remote name that cannot be quoted safely - see {@link #safeRemoteName}. Written
     * as prose rather than a {@code <name>}-style placeholder so it cannot be mistaken for something
     * to type.
     */
    private static final String WITHHELD_REMOTE_NAME = "<name withheld: it may embed a credential>"; //$NON-NLS-1$

    /**
     * Refusal for a repository whose configuration cannot be read: the check FAILS CLOSED, because a
     * remote that cannot be inspected cannot be shown to be safe.
     * <p>
     * The underlying exception's MESSAGE is withheld from this text and from what THIS code logs
     * alike - because JGit can quote the offending configuration in it, which is exactly where the
     * credential lives. Only the exception types are logged ({@link #configReadFailureLog}).
     */
    private static final String CONFIG_UNREADABLE_REFUSAL =
        "The git configuration could not be read, so this tool cannot tell whether a stored remote " //$NON-NLS-1$
        + "carries a credential it would be unable to mask in git's output. The operation is " //$NON-NLS-1$
        + "refused instead of run blind. The file at fault is not necessarily this repository's own " //$NON-NLS-1$
        + "config: reading it loads the user and the system configuration as well, and a failure in " //$NON-NLS-1$
        + "any of the three - or of a file they '[include]' - arrives here the same way, so check " //$NON-NLS-1$
        + "them in a terminal, repair the broken one and retry. This tool logs only the failure's " //$NON-NLS-1$
        + "exception types: the message itself is withheld, here and in the log, because it can " //$NON-NLS-1$
        + "quote the offending configuration, credentials included."; //$NON-NLS-1$

    /**
     * Refusal for a repository whose {@code commondir} pointer cannot be resolved: the check FAILS
     * CLOSED, because that one file is what says where the whole shared repository lives - its
     * configuration and its legacy remote files alike - and none of it can be inspected without it.
     * <p>
     * Its own text rather than {@link #CONFIG_UNREADABLE_REFUSAL}: the file at fault is not a
     * configuration file, so pointing the caller at the config chain would send them to repair
     * something that is not broken. It names no literal path - a {@code commondir} file does not
     * guarantee the {@code .git/worktrees/<name>} layout that {@code git worktree add} happens to
     * produce - and quotes no content.
     * <p>
     * It names no side, and that is the correction this text exists to record. Which of these
     * conditions kills native git was measured to depend on the PLATFORM - the same
     * {@code commondir} that stops git on Windows is an ordinary relative path on POSIX - so a
     * refusal naming a side was wrong on half the machines whatever it said. It names the fault and
     * leaves git to the terminal. It used to carry a list of the conditions as well, and that list
     * was stale within one round of adding a refusal, which is why nothing enumerates any more.
     * <p>
     * The repair it names is the FILE, not a command, and that too is measured rather than assumed:
     * {@code git worktree repair} does NOT rewrite {@code commondir}. Run against a worktree whose
     * pointer names a directory that does not exist, it left the file byte for byte as it was and
     * reported {@code repair: .git file broken} - about a {@code .git} file that was perfectly
     * intact. Advising it would have sent an operator to fix the wrong thing and back into the
     * retry loop this refusal exists to prevent, which is the standard {@link #repairClause} holds
     * every other refusal in this tool to.
     */
    private static final String COMMON_DIR_UNREADABLE_REFUSAL_HEAD =
        "This is a linked git worktree, and the 'commondir' file in its git directory - the pointer " //$NON-NLS-1$
        + "to the shared repository holding the configuration and the remotes - could not be " //$NON-NLS-1$
        + "resolved to a directory. Without it this tool cannot read the shared configuration, and " //$NON-NLS-1$
        + "cannot even tell whether the per-worktree one is switched on, so the effective set of " //$NON-NLS-1$
        + "remotes cannot be established at all and the operation is refused instead of run blind. "; //$NON-NLS-1$

    /**
     * The head for a refusal that established NOTHING - not that this is a linked worktree, not
     * that it has a {@code commondir}. Used when the fault is unclassified, and when it is
     * {@link GitCommonDirectory.Fault#confirmed()} {@code == false}.
     */
    /**
     * The repair for a failure at the LAYOUT level - the git directory itself could not be read, so
     * there is no pointer to send anyone to.
     */
    private static final String LAYOUT_REPAIR_TAIL =
        "Check the git directory of this project in a terminal: whether it exists, whether it can " //$NON-NLS-1$
        + "be read, and whether its path is one this platform accepts. This tool logs only the " //$NON-NLS-1$
        + "failure's exception types."; //$NON-NLS-1$

    /**
     * The repair when the POINTER is fine and what it names is not reachable - a different fault
     * and a different fix, which is why it is not the tail below.
     */
    private static final String TARGET_REPAIR_TAIL =
        "The 'commondir' file itself may be perfectly good: what it POINTS AT is what could not be " //$NON-NLS-1$
        + "examined. Check that directory in a terminal - that it exists, and that this user may " //$NON-NLS-1$
        + "read it - before editing the pointer, which may need no change at all. This tool logs " //$NON-NLS-1$
        + "only the failure's exception types."; //$NON-NLS-1$

    /**
     * The repair when what the pointer NAMES is not there. Two causes, and this text names both
     * because the fault cannot tell them apart: the pointer may be wrong, or the pointer may be
     * right and its target gone - a dangling symbolic link, an unmounted share. Advising only the
     * first would send an operator to edit a file that is correct.
     */
    private static final String MISSING_TARGET_REPAIR_TAIL =
        "Two things can put you here and this tool cannot tell them apart, so check both: the " //$NON-NLS-1$
        + "'commondir' file may name the wrong place - it holds the path to the shared repository, " //$NON-NLS-1$
        + "absolute or relative to the directory the file sits in ('../..' is what " //$NON-NLS-1$
        + "'git worktree add' writes) - or it may be right and what it names may be gone, which a " //$NON-NLS-1$
        + "dangling link or an unmounted share will do. Look at the target first; it needs no edit " //$NON-NLS-1$
        + "if it is simply missing. Do NOT reach for 'git worktree repair' - measured on git " //$NON-NLS-1$
        + "2.35.1, it does not touch this file at all. This tool logs only the failure's exception " //$NON-NLS-1$
        + "types."; //$NON-NLS-1$

    private static final String UNEXAMINED_REPOSITORY_REFUSAL_HEAD =
        "The git repository for this project could not be examined for stored remotes: reading " //$NON-NLS-1$
        + "the layout of its git directory failed, so the operation is refused instead of run " //$NON-NLS-1$
        + "blind. Check the repository in a terminal. "; //$NON-NLS-1$

    /**
     * The tail of that refusal: the repair, which is the same whichever fault fired.
     * <p>
     * NORMATIVE, not descriptive. It used to say the file "holds one line", which the refusal for
     * an EMPTY pointer then contradicted in its own second sentence; what it means is what the
     * repaired file must look like.
     * <p>
     * And it must not demand more than this code does. "Exactly one line" was such a demand:
     * {@link GitCommonDirectory} strips only TRAILING line terminators, so a path with a newline
     * INSIDE it survives and resolves - and on a POSIX filesystem a newline is a legal character in
     * a filename, so that is a real path, resolved the same way git resolves it. An operator who
     * followed the old advice on such a repository would have replaced a pointer that was merely
     * unreachable with one that was permanently wrong. The advice now describes what is actually
     * read: the path, with any trailing terminators ignored.
     */
    private static final String COMMON_DIR_UNREADABLE_REFUSAL_TAIL =
        "If this worktree has a 'commondir' file, repair that file itself: it must be a regular " //$NON-NLS-1$
        + "file whose contents are the path to the shared repository, with any trailing line " //$NON-NLS-1$
        + "terminators ignored - not necessarily a single line, since a path may legitimately " //$NON-NLS-1$
        + "contain one on some filesystems. " //$NON-NLS-1$
        + "That path may be absolute; when it is relative it is resolved against the " //$NON-NLS-1$
        + "directory the file sits in, which is what 'git worktree add' writes ('../..'). A working " //$NON-NLS-1$
        + "absolute spelling does not need to be made relative. " //$NON-NLS-1$
        + "Do NOT reach for 'git worktree repair' - measured on git 2.35.1, it " //$NON-NLS-1$
        + "does not touch this file at all, and reports the unrelated '.git file broken' while " //$NON-NLS-1$
        + "leaving the fault exactly where it was. This tool logs only the failure's exception " //$NON-NLS-1$
        + "types."; //$NON-NLS-1$

    /**
     * Subcommands that rewrite the WORKING TREE, after which the Eclipse workspace must be refreshed
     * so the model sees the new file state (the branch-switch path refreshes for the same reason).
     */
    private static final Set<String> WORKTREE_CHANGING =
        Set.of("checkout", "switch", "pull", "merge", "restore", "rebase", "reset", "stash", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
            "clean", "apply", "cherry-pick", "revert"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    /**
     * Subcommands that can change the branch a project's repository has checked out ({@code branch} through
     * {@code -m}/{@code -M} on the checked-out branch; {@code pull} through {@code --rebase} or a configured
     * {@code pull.rebase}, which detaches HEAD while the rebase runs and leaves it detached when it stops on a
     * conflict): they run under {@link BranchBindingLock}, the lock {@code set_branch_infobase}'s binding changes
     * take (#656), so none lands between a detach's re-check and EDT's write. {@code stash} joins them in its
     * {@code stash branch <name>} form, which checks a new branch out ({@link #changesBranch}). The rest of
     * {@link #ALLOWED_SUBCOMMANDS} moves no branch: {@code merge}, {@code cherry-pick} and {@code revert} commit
     * on the checked-out branch, conflict or not; {@code fetch} never moves HEAD; {@code rebase} itself is not on
     * it.
     */
    private static final Set<String> BRANCH_CHANGING = Set.of("checkout", "switch", "branch", "pull"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    /** The subcommand whose {@code branch} form checks a new branch out ({@code git stash branch <name>}). */
    private static final String STASH = "stash"; //$NON-NLS-1$

    /** {@code git stash}'s subcommand that checks a new branch out. */
    private static final String STASH_BRANCH = "branch"; //$NON-NLS-1$

    /**
     * A transport-helper remote ({@code <helper>::<address>}, e.g. {@code ext::sh -c ...} / {@code fd::})
     * - rejected: the {@code ext} helper runs an arbitrary command, and {@code remote add}/{@code set-url}
     * would PERSIST it (beyond what {@code GIT_ALLOW_PROTOCOL} blocks at use time). The two-colon form
     * distinguishes it from a normal {@code scheme://} URL and a Windows {@code C:\} path.
     */
    // The scheme may start with a digit: git dispatches '9foo::'/'9foo://' as git-remote-9foo too.
    private static final Pattern TRANSPORT_HELPER = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9+.\\-]*::"); //$NON-NLS-1$

    /** Scheme of a {@code scheme://...} URL operand (group 1), used to reject unknown-scheme remotes. */
    private static final Pattern URL_SCHEME = Pattern.compile("^([A-Za-z0-9][A-Za-z0-9+.\\-]*)://"); //$NON-NLS-1$

    /**
     * URL schemes accepted for a remote, in git's canonical LOWERCASE. Git treats a URL with any other
     * scheme as a remote-helper ({@code git-remote-<scheme>}) invocation - and it preserves the scheme's
     * case, so {@code HTTPS://} dispatches {@code git-remote-HTTPS}, NOT normal https. We therefore match
     * the scheme case-SENSITIVELY: an unknown or non-canonical-case scheme (e.g. {@code ext://},
     * {@code 9foo://}, {@code HTTPS://}) is rejected, even though {@link #TRANSPORT_HELPER} (the
     * {@code scheme::} form) does not match it. {@code remote add}/{@code set-url} would otherwise persist it.
     * <p>
     * {@code file://} is deliberately NOT here: git would read - and on a push WRITE - a repository
     * anywhere on disk, and the containment check cannot see that path (it lives inside a URI, not in
     * an operand). A local remote without a scheme ({@code ../other-repo}) needs no exception: the
     * containment check already refuses one that leaves the work tree.
     */
    private static final Set<String> SAFE_URL_SCHEMES = Set.of(
        "http", "https", "ssh", "git", "ftp", "ftps", "git+ssh", "ssh+git"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Run a git command in a project's repository through the real git CLI, sent as a shell-style " //$NON-NLS-1$
            + "string. Only a whitelisted set of subcommands runs, and the write-capable ones (commit, push, " //$NON-NLS-1$
            + "checkout, stash) change the repository. 'clone <url> <directory>' takes no projectName and runs " //$NON-NLS-1$
            + "in background: an unfinished call returns a jobId - poll get_job_status, do not call again. " //$NON-NLS-1$
            + "DISABLED by default: enable it in Preferences -> MCP " //$NON-NLS-1$
            + "Server -> Tools; enable_toolset does not turn it on. Parameters, the whitelist and examples: " //$NON-NLS-1$
            + "get_tool_guide('git')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(McpKeys.PROJECT_NAME,
                "EDT project whose git repository to run in; required for every subcommand except 'clone', " //$NON-NLS-1$
                + "which takes none.") //$NON-NLS-1$
            .stringProperty(KEY_COMMAND,
                "The git command to run, shell-style (required). A leading 'git' is optional. Examples: " //$NON-NLS-1$
                + "'status', 'diff HEAD~1', 'commit -m \"fix\"', 'push origin main'. Quotes group " //$NON-NLS-1$
                + "arguments (e.g. a commit message); the command is NOT run through a shell. Only a " //$NON-NLS-1$
                + "whitelist of subcommands is accepted - anything else is rejected with an actionable error.", //$NON-NLS-1$
                true)
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether git exited with code 0; true for a 'clone' still running " //$NON-NLS-1$ //$NON-NLS-2$
                + "in the background (status 'running')", true) //$NON-NLS-1$
            .stringProperty("error", "Actionable message when success is false (rejected command, git " //$NON-NLS-1$ //$NON-NLS-2$
                + "non-zero exit, timeout, or a run failure)") //$NON-NLS-1$
            .integerProperty(KEY_EXIT_CODE, "The git process exit code (0 = success); absent on a rejected " //$NON-NLS-1$
                + "command or a run/timeout failure") //$NON-NLS-1$
            .stringProperty(KEY_COMMAND, "Display form of the command that was run ('git ...', arguments " //$NON-NLS-1$
                + "joined by spaces - not an exact re-quoting)") //$NON-NLS-1$
            .stringProperty(KEY_OUTPUT, "Combined stdout+stderr from git (bounded); also present on " //$NON-NLS-1$
                + "timeout. C0 control bytes (0x00-0x1F) and DEL (0x7F) arrive escaped as \\xNN; tab, LF " //$NON-NLS-1$
                + "and CR are kept as-is, and C1 (0x80-0x9F) is not touched; text that literally spells " //$NON-NLS-1$
                + "\\x01 is indistinguishable from the byte") //$NON-NLS-1$
            .booleanProperty(KEY_TRUNCATED, "Present and true when 'output' was truncated to the size cap") //$NON-NLS-1$
            .stringProperty(KEY_NEXT_STEP, "Present after a successful 'init' or 'clone': what is left to do " //$NON-NLS-1$
                + "in EDT (connect the repository / import the cloned projects)") //$NON-NLS-1$
            .stringProperty(KEY_JOB_ID, "'clone' only: the background job it runs in (poll get_job_status)") //$NON-NLS-1$
            .stringProperty(KEY_STATUS, "'clone' only: the job's state - running, done, failed or cancelled") //$NON-NLS-1$
            .stringProperty(KEY_DIRECTORY, "'clone' only: the real path of the directory cloned into") //$NON-NLS-1$
            .stringArrayProperty(KEY_WARNINGS, "'clone' only: what the git integration bundled with EDT cannot " //$NON-NLS-1$
                + "use in the new repository (a SHA-256 or partial clone), or a staging directory left behind") //$NON-NLS-1$
            .booleanProperty(KEY_CLEANED_UP, "'clone' only, on failure: whether what the clone wrote was " //$NON-NLS-1$
                + "removed again") //$NON-NLS-1$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.JSON;
    }

    @Override
    public ToolAnnotations getAnnotations()
    {
        // Runs whitelisted git subcommands that can DESTROY work (force/deleting push, branch/tag delete,
        // restore, stash drop/clear) and reach a remote (push/pull/fetch): destructiveHint=true,
        // openWorldHint=true, not read-only.
        return new ToolAnnotations(null, Boolean.FALSE, Boolean.TRUE, null, Boolean.TRUE);
    }

    @Override
    public String execute(Map<String, String> params)
    {
        // projectName is checked after the parse: 'clone' is the one subcommand that takes none.
        String err = JsonUtils.requireArguments(params, KEY_COMMAND);
        if (err != null)
        {
            return err;
        }
        String projectName = JsonUtils.extractStringArgument(params, McpKeys.PROJECT_NAME);
        String command = JsonUtils.extractStringArgument(params, KEY_COMMAND);

        // Parse + whitelist-validate BEFORE touching the repository, so a rejected command never
        // resolves or opens anything.
        List<String> argv;
        try
        {
            argv = parseCommand(command);
        }
        catch (CommandRejectedException e)
        {
            return ToolResult.error(e.getMessage()).toJson();
        }
        if (CLONE.equals(argv.get(1)))
        {
            return executeClone(projectName, argv);
        }
        err = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME);
        if (err != null)
        {
            return err;
        }
        if (INIT.equals(argv.get(1)))
        {
            // The one subcommand with no repository to resolve: it runs in the project FOLDER.
            return executeInit(projectName, argv);
        }

        GitRepositoryResolver.Resolution resolution = null;
        try
        {
            resolution = GitRepositoryResolver.resolve(projectName);
            if (!resolution.ok())
            {
                return resolution.errorJson();
            }
            Repository repo = resolution.repository();
            File workTree = repo.getWorkTree(); // NoWorkTreeException for a bare repo -> caught below
            // Every read-only refusal, behind ONE entry point so a test can drive it (see
            // preflightRefusal): a check reachable only from here would be pinned by nothing.
            String refusal = preflightRefusal(repo, argv, workTree);
            if (refusal != null)
            {
                return refusal;
            }
            // Consent LAST, after every read-only check has passed: a stale project name or a command
            // this tool would refuse anyway must fail on its own error, not sit in front of a human
            // (or burn the consent timeout) for a call that could never run.
            String consentError = requireConsentFor(argv);
            if (consentError != null)
            {
                return consentError;
            }
            // The refresh budget starts HERE, not before the consent prompt: an operator taking a
            // minute to approve must not eat the wait the workspace refresh needs afterwards.
            long startedAt = System.nanoTime();
            // A command that rewrites the working tree changed files behind Eclipse's back: refresh the
            // project so the workspace - and the EDT model built on it - sees them. Refreshed on ANY
            // outcome of the process, not just success: a merge/cherry-pick/revert that hits conflicts, fails
            // late (e.g. while signing) or times out has usually ALREADY updated the index and worktree, and
            // leaving EDT stale after that is worse than a redundant refresh. Best-effort: a refresh
            // failure is logged, never turned into a failed git result. A branch-changing command keeps
            // the binding lock through it (runGit).
            boolean worktreeChanging = changesWorkTree(argv);
            return runGitWith(argv, workTree, change -> {
                if (worktreeChanging)
                {
                    refreshWorkTree(workTree, startedAt, change);
                }
            });
        }
        catch (Exception e) // NOSONAR unattended-safety: no exception may escape the tool (CLAUDE.md #8)
        {
            Activator.logError(GitFailureLog.typesOnly("git: operation failed", e), null); //$NON-NLS-1$
            return ToolResult.error("Failed to run git. Check the repository and access permissions.").toJson(); //$NON-NLS-1$
        }
        finally
        {
            if (resolution != null)
            {
                try
                {
                    resolution.closeIfOwned();
                }
                catch (RuntimeException e) // NOSONAR closing must never turn a good result into a thrown error
                {
                    Activator.logError("git: closing repository failed", e); //$NON-NLS-1$
                }
            }
        }
    }

    /**
     * Runs every READ-ONLY refusal a command must survive once the repository is known, and returns
     * the ready-to-send error JSON of the first one that fires.
     * <p>
     * The two checks share ONE package-visible entry point so the pre-run gauntlet is reachable from
     * a test. {@link #execute(Map)} needs a resolved EDT project - and, past this point, a consent
     * gate that can ASK a human - so a check invoked only from inside it is pinned by nothing:
     * deleting it, or sliding it below the consent gate, would leave the whole suite green while a
     * poisoned remote printed verbatim. Everything here therefore leaves the repository untouched
     * and is answerable from it alone (the fail-closed path logs, nothing more), and
     * {@code execute()} keeps exactly one call to it.
     * <p>
     * The containment check runs FIRST: an operand outside the work tree is the cheaper and more
     * specific error, and it is about the command the caller just sent rather than about the
     * repository's stored state.
     * <p>
     * The stored-remote check is the one that cannot be replaced by masking, and it asks exactly
     * that: what {@link #redactCredentialUrls} would be ABLE to do to the value once git printed it.
     * A credential behind ASCII whitespace, behind a {@code ?} / {@code #}, or outside any
     * {@code scheme://} URL at all is invisible to that redaction (its userinfo scan stops at the
     * first three and never looks at the fourth; {@link #urlLimit} does not stop, but it only bounds
     * where one URL ends), so {@code remote -v} / {@code push} would print such a stored remote
     * verbatim; a raw control character is refused alongside them because the redaction masks
     * credentials and never removes a byte. {@link #escapeControlBytes} spells MOST such bytes
     * {@code \xNN} on the way out - but NOT tab, LF or CR, which it deliberately keeps, and a stored
     * remote carrying one of those three is refused here all the same. Either way that escaping is a
     * safeguard on how the output RENDERS and does not lift this refusal: what is judged here is the
     * stored entry, and a control character can never occur in a legitimate remote address. The
     * remotes are read from the {@link Repository} this
     * call already holds - no extra git process is started for it.
     * <p>
     * {@link #requireConsentFor} deliberately stays OUT of this seam: it may block on a human, which
     * an unattended run - and a unit test - must never trigger, and it has to stay LAST anyway.
     *
     * @param repo the repository the command would run in
     * @param argv the validated argument vector ({@code argv[0]} is git)
     * @param workTree the repository work tree
     * @return the error JSON to hand back, or {@code null} when the command may proceed
     */
    static String preflightRefusal(Repository repo, List<String> argv, File workTree)
    {
        String outsideOperand = outsideRepositoryOperand(argv, workTree);
        if (outsideOperand != null)
        {
            return ToolResult.error(outsideOperand).toJson();
        }
        String storedRefusal = storedRemoteRefusal(repo, argv);
        if (storedRefusal != null)
        {
            return ToolResult.error(storedRefusal).toJson();
        }
        return null;
    }

    /**
     * {@code git init} for a project (#934): creates a repository in the project's own folder.
     * <p>
     * It cannot take the path every other subcommand takes, because that path starts by resolving
     * the repository and there is none yet. In its place {@link GitRepositoryResolver#resolveInitTarget}
     * resolves the project folder and REFUSES when the project already belongs to a repository - an
     * EGit mapping or a {@code .git} up the tree - since {@code init} there would nest one repository
     * in another. Then the same order as {@link #execute}: consent last, the bounded process, and the
     * workspace refresh, which here makes Eclipse see the new {@code .git} folder.
     * <p>
     * EGit is not connected: its {@code ConnectProviderOperation} is internal API ({@code x-friends}),
     * so a successful answer names that step instead ({@link #INIT_NEXT_STEP}).
     *
     * @param projectName the EDT project whose folder becomes the work tree
     * @param argv the validated argument vector ({@code git init ...})
     * @return the result JSON
     */
    private String executeInit(String projectName, List<String> argv)
    {
        try
        {
            GitRepositoryResolver.InitTarget target = GitRepositoryResolver.resolveInitTarget(projectName);
            if (!target.ok())
            {
                return target.errorJson();
            }
            File folder = target.folder();
            String consentError = requireConsent(INIT, initConsentPreview(argv, folder));
            if (consentError != null)
            {
                return consentError;
            }
            long startedAt = System.nanoTime();
            // No branch change: init moves no branch, so it refreshes like every non-branch command (null).
            return runInit(argv, folder, () -> refreshWorkTree(folder, startedAt, null));
        }
        catch (Exception e) // NOSONAR unattended-safety: no exception may escape the tool (CLAUDE.md #8)
        {
            Activator.logError(GitFailureLog.typesOnly("git init: operation failed", e), null); //$NON-NLS-1$
            return ToolResult.error("Failed to run git init. Check the repository and access permissions.").toJson(); //$NON-NLS-1$
        }
    }

    /**
     * Runs a validated {@code git init} in {@code folder}, then {@code afterProcess}; a successful
     * answer carries {@link #INIT_NEXT_STEP}. The seam the process tests drive: everything
     * {@link #executeInit} adds before it needs an EDT project or a human.
     *
     * @param argv the validated argument vector ({@code git init ...})
     * @param folder the project folder to create the repository in
     * @param afterProcess the workspace refresh, or {@code null}
     * @return the result JSON
     */
    String runInit(List<String> argv, File folder, Runnable afterProcess)
    {
        // Straight to the process: init changes no branch ({@link #changesBranch} is false for it), so
        // there is no binding lock to take and no branch change to register.
        String output = runGitProcess(argv, folder, result -> result.put(KEY_NEXT_STEP, INIT_NEXT_STEP));
        if (afterProcess != null)
        {
            afterProcess.run();
        }
        return output;
    }

    /**
     * The preview a human sees before {@code git init} runs. Unlike the other subcommands' preview
     * it names the FOLDER: what is being decided is where a repository appears, and the command
     * alone ({@code init -b main}) does not say that.
     *
     * @param argv the validated argument vector ({@code git init ...})
     * @param folder the project folder the repository is created in
     * @return the preview to put in front of the gate
     */
    static ConsentPreview initConsentPreview(List<String> argv, File folder)
    {
        return new ConsentPreview("git " + INIT, //$NON-NLS-1$
            "'git init' creates a new git repository (a '.git' folder) in the project folder '" + folder //$NON-NLS-1$
                + "'. Files already there stay untouched and untracked.", //$NON-NLS-1$
            1, argv.size() > 2 ? List.of(folder.getPath(), renderArguments(argv.subList(1, argv.size())))
                : List.of(folder.getPath()));
    }

    /**
     * Refuses anything in a {@code git init} command but the two options it may carry here.
     * <p>
     * An ALLOW-list, unlike the deny-list every other subcommand gets: {@code init} takes no
     * operand this tool would want (the repository goes in the project folder, nowhere else), and
     * most of its options put the repository elsewhere or make it one the EDT side cannot use, so
     * listing the good ones is both shorter and safe by default:
     * <ul>
     * <li>{@code -q} / {@code --quiet};</li>
     * <li>{@code -b <name>} / {@code --initial-branch=<name>}, also {@code -b<name>},
     * {@code --initial-branch <name>} and a cluster such as {@code -qb <name>} - the letters are read
     * the way git reads them, so everything after {@code b} is the name.</li>
     * </ul>
     * Refused: a directory operand, {@code --bare} and {@code --separate-git-dir} (the repository
     * would not be the project folder's), {@code --shared} (permissions), {@code --object-format}
     * (a SHA-256 repository: the bundled JGit 6.8 opens one but cannot read a single object - measured
     * as {@code MissingObjectException} on the first commit), {@code --template} (already blocked for
     * every subcommand), and any other or abbreviated option. A branch name must not start with
     * {@code -} (it would read as a forgotten value) and must make a valid ref under
     * {@code refs/heads/}.
     *
     * @param args the tokens after {@code init}
     * @throws CommandRejectedException naming the token and what is accepted instead
     */
    static void checkInitGrammar(List<String> args) throws CommandRejectedException
    {
        for (int i = 0; i < args.size(); i++)
        {
            String token = args.get(i);
            if ("-q".equals(token) || "--quiet".equals(token)) //$NON-NLS-1$ //$NON-NLS-2$
            {
                continue;
            }
            if (INITIAL_BRANCH_OPTION.equals(token))
            {
                i++;
                checkInitialBranch(i < args.size() ? args.get(i) : null);
                continue;
            }
            if (token.startsWith(INITIAL_BRANCH_OPTION + '='))
            {
                checkInitialBranch(token.substring(INITIAL_BRANCH_OPTION.length() + 1));
                continue;
            }
            if (token.startsWith("--")) //$NON-NLS-1$
            {
                throw initOptionRefused(safeToken(token));
            }
            if (token.length() < 2 || token.charAt(0) != '-')
            {
                throw new CommandRejectedException("'git init' takes no directory or other operand here: " //$NON-NLS-1$
                    + "the repository is always created in the project's own folder (projectName). Drop " //$NON-NLS-1$
                    + "the operand; to create it elsewhere, use a project located there."); //$NON-NLS-1$
            }
            i = checkInitCluster(token, args, i);
        }
    }

    /**
     * One short-option cluster of {@code git init}: any number of {@code q}, then optionally
     * {@code b}, whose value is the rest of the cluster or, when that is empty, the next token.
     *
     * @return the index of the last token consumed
     */
    private static int checkInitCluster(String token, List<String> args, int index)
        throws CommandRejectedException
    {
        for (int c = 1; c < token.length(); c++)
        {
            char letter = token.charAt(c);
            if (letter == 'q')
            {
                continue;
            }
            if (letter == 'b')
            {
                String attached = token.substring(c + 1);
                if (!attached.isEmpty())
                {
                    checkInitialBranch(attached);
                    return index;
                }
                int next = index + 1;
                checkInitialBranch(next < args.size() ? args.get(next) : null);
                return next;
            }
            throw initOptionRefused("-" + letter); //$NON-NLS-1$
        }
        return index;
    }

    /** Refuses an initial branch name that is missing, looks like an option, or is not a valid branch. */
    private static void checkInitialBranch(String name) throws CommandRejectedException
    {
        if (name == null || name.isEmpty() || name.startsWith("-")) //$NON-NLS-1$
        {
            throw new CommandRejectedException("'git init -b' / '--initial-branch' needs a branch name " //$NON-NLS-1$
                + "right after it, e.g. 'init -b main'; the name must not start with '-'."); //$NON-NLS-1$
        }
        // 'HEAD' passes the ref-name rules and git 2.35 creates refs/heads/HEAD from it (measured), a
        // branch 'git branch' itself refuses to name - so it is refused here.
        if (Constants.HEAD.equals(name) || !Repository.isValidRefName(Constants.R_HEADS + name))
        {
            throw new CommandRejectedException("The initial branch name given to 'git init' is not a " //$NON-NLS-1$
                + "valid git branch name (no spaces, control characters, '..', '~', '^', ':', '?', '*', " //$NON-NLS-1$
                + "'[' or '\\', and it must not end with '/' or '.lock'). Pass a plain name such as 'main'."); //$NON-NLS-1$
        }
    }

    private static CommandRejectedException initOptionRefused(String option)
    {
        return new CommandRejectedException("The option '" + option + "' is not accepted for 'git init'. " //$NON-NLS-1$ //$NON-NLS-2$
            + "Only -q/--quiet and -b <name>/--initial-branch=<name> are, spelled in full: the " //$NON-NLS-1$
            + "repository is always the project folder's own (no --bare, --separate-git-dir), " //$NON-NLS-1$
            + "--shared changes file permissions, and --object-format=sha256 makes a repository " //$NON-NLS-1$
            + "the git integration in EDT cannot read."); //$NON-NLS-1$
    }

    // ==================== clone (#934) ====================

    /**
     * {@code git clone <url> <directory>} (#934): copies a remote repository into a NEW
     * directory, in a background job.
     * <p>
     * It takes no project - the target is the directory operand - so a {@code projectName} is refused
     * rather than ignored: it would suggest the clone lands in that project. The order is the one of the
     * other subcommands: every read-only refusal first ({@link GitCloneTarget#check}), consent LAST, and
     * the target judged once more after the prompt, since a human may take a while and the directory
     * can change meanwhile.
     *
     * @param projectName the {@code projectName} argument, which a clone must not carry
     * @param argv the validated argument vector ({@code git clone ...})
     * @return the result JSON: the clone's own result when it ends within
     *         {@link #CLONE_CALL_WAIT_SECONDS}, else the job to poll
     */
    private String executeClone(String projectName, List<String> argv)
    {
        if (projectName != null && !projectName.isBlank())
        {
            return ToolResult.error("'git clone' takes no projectName: the repository goes into the " //$NON-NLS-1$
                + "directory named in the command ('clone <url> <directory>'), not into a project. Drop " //$NON-NLS-1$
                + "projectName and retry.").toJson(); //$NON-NLS-1$
        }
        try
        {
            CloneCommand clone = checkCloneGrammar(argv.subList(2, argv.size()));
            Path directory = Paths.get(clone.directory());
            GitCloneTarget.Checked target =
                GitCloneTarget.check(directory, GitCloneTarget.workspaceProjectFolders());
            if (!target.ok())
            {
                return ToolResult.error(target.refusal()).toJson();
            }
            String consentError = requireConsent(CLONE, cloneConsentPreview(argv, clone, target));
            if (consentError != null)
            {
                return consentError;
            }
            GitCloneTarget.Checked again =
                GitCloneTarget.check(directory, GitCloneTarget.workspaceProjectFolders());
            if (!again.ok())
            {
                return ToolResult.error(again.refusal()).toJson();
            }
            return startClone(argv, clone, again, TimeUnit.SECONDS.toMillis(CLONE_TIMEOUT_SECONDS),
                CLONE_CALL_WAIT_SECONDS);
        }
        catch (Exception e) // NOSONAR unattended-safety: no exception may escape the tool (CLAUDE.md #8)
        {
            Activator.logError(GitFailureLog.typesOnly("git clone: operation failed", e), null); //$NON-NLS-1$
            return ToolResult.error("Failed to run git clone. Check the repository and access permissions.").toJson(); //$NON-NLS-1$
        }
    }

    /** How long a cancel waits for the clone's own rollback before answering - below the registry's 30 s handler guard. */
    static final long CLONE_CANCEL_WAIT_MILLIS = 25_000;

    /** How long the rollback waits, after the kill, for git and every child it saw to exit before deleting anything. */
    static final long CLONE_EXIT_WAIT_MILLIS = 15_000;

    /** What cancel_job's preview says a cancel of a clone does. */
    static final String CLONE_CANCEL_PREVIEW = "Cancelling a running git clone kills its git process and every " //$NON-NLS-1$
        + "child process it saw, and removes the partial clone from the staging directory it was written to; " //$NON-NLS-1$
        + "the target directory is not touched. A clone that has already finished is left in place."; //$NON-NLS-1$

    /**
     * Starts a checked clone as a background job and waits up to {@code waitSeconds} for it: the seam
     * the process tests drive, past the consent prompt.
     * <p>
     * The target is CLAIMED for the clone ({@link GitCloneTarget#claim}), so a second clone of this server
     * into the same directory is refused. The job never queues (it is admitted only while a worker is
     * free) and COMMITS before it creates anything ({@code tryCommit}): from then on a cancel goes through
     * the clone's own handler ({@link CloneControl#cancel}), which kills git and returns the rollback
     * report as the job's cancellation result. A job cancelled before it committed did nothing.
     *
     * @param argv the validated argument vector
     * @param clone its parsed operands
     * @param target the checked target
     * @param timeoutMillis the clone's limit
     * @param waitSeconds how long this call waits for the job
     * @return the result JSON
     */
    String startClone(List<String> argv, CloneCommand clone, GitCloneTarget.Checked target, long timeoutMillis,
        int waitSeconds)
    {
        Path directory = target.real();
        GitCloneTarget.Claim claim = GitCloneTarget.claim(directory);
        if (claim == null)
        {
            return ToolResult.error("Another clone of this server is running into '" + directory //$NON-NLS-1$
                + "' (or a directory inside it or around it), or is still being cleaned up. Wait for that " //$NON-NLS-1$
                + "job to end (get_job_status) or name another directory.").toJson(); //$NON-NLS-1$
        }
        boolean handedOver = false;
        try
        {
            List<String> display = new ArrayList<>(argv);
            display.set(2 + clone.directoryIndex(), directory.toString());
            String safeCommand = redactCredentialUrls(String.join(" ", display)); //$NON-NLS-1$
            CloneControl control = controls.get();
            control.claim.set(claim);
            AtomicReference<String> outcome = new AtomicReference<>();
            BackgroundJobs.JobSnapshot started;
            try
            {
                started = jobs.start(NAME, timeoutMillis + CLONE_CLEANUP_MARGIN_MILLIS, jobs.getWorkerThreads(),
                    "Cloning " + redactCredentialUrls(clone.url()) + " into " + directory + ".", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    BackgroundJobs.CancellationCapability.of(CLONE_CANCEL_PREVIEW, control::cancel),
                    progress -> {
                        try
                        {
                            if (!progress.tryCommit())
                            {
                                return null; // cancelled before anything was created
                            }
                            long limit = Math.max(1L,
                                Math.min(timeoutMillis, progress.remainingMillis() - CLONE_CLEANUP_MARGIN_MILLIS));
                            CloneRun result = cloneThroughStaging(argv, clone, target, control, limit);
                            outcome.set(result.json());
                            if (control.stopRequested())
                            {
                                // A cancel that gave up waiting settled the job without this report:
                                // hand it in now, so the poller still learns what was (not) removed.
                                progress.cancellationResult(result.json());
                            }
                            if (!result.success())
                            {
                                throw new BackgroundJobs.MarkedFailure(result.failure(), null);
                            }
                            progress.add("Cloned into " + directory + "."); //$NON-NLS-1$ //$NON-NLS-2$
                            return result.json();
                        }
                        finally
                        {
                            claim.close();
                        }
                    });
            }
            catch (java.util.concurrent.RejectedExecutionException e)
            {
                return ToolResult.error("The clone could not start: the background-job registry is full or " //$NON-NLS-1$
                    + "stopping. Nothing was cloned; poll the running jobs with get_job_status and retry.").toJson(); //$NON-NLS-1$
            }
            if (started == null)
            {
                return ToolResult.error("The clone could not start: every background worker is busy with " //$NON-NLS-1$
                    + "another job. Nothing was cloned; retry when one of them has ended (get_job_status).").toJson(); //$NON-NLS-1$
            }
            handedOver = true;
            String jobId = started.getId();
            claim.bindTo(() -> {
                BackgroundJobs.JobSnapshot snapshot = jobs.get(jobId);
                return snapshot != null && (snapshot.getStatus() == BackgroundJobs.Status.RUNNING || snapshot.isClaimed());
            });
            BackgroundJobs.JobSnapshot latest = BackgroundJobPolling.await(jobs, jobId, waitSeconds);
            return renderClone(latest, jobId, outcome.get(), safeCommand, directory);
        }
        finally
        {
            if (!handedOver)
            {
                claim.close();
            }
        }
    }

    /**
     * Clones into a staging directory this run creates ({@link GitCloneTarget#createStaging}) and, when
     * git succeeded and no cancel won first, moves the clone into the target
     * ({@link GitCloneTarget#install}). Anything else - a git failure, the limit, a cancel - takes the
     * staging directory back, and only after git and every child it saw are confirmed gone; the target
     * is never touched. The seam the process tests drive directly.
     *
     * @param argv the validated argument vector (its directory operand is replaced by the staging path)
     * @param clone its parsed operands
     * @param target the checked target
     * @param control the run's cancellation state
     * @param timeoutMillis the process limit
     * @return the outcome
     */
    CloneRun cloneThroughStaging(List<String> argv, CloneCommand clone, GitCloneTarget.Checked target,
        CloneControl control, long timeoutMillis)
    {
        Path directory = target.real();
        List<String> display = new ArrayList<>(argv);
        display.set(2 + clone.directoryIndex(), directory.toString());
        String safeCommand = redactCredentialUrls(String.join(" ", display)); //$NON-NLS-1$
        GitCloneTarget.Staging staging;
        try
        {
            staging = GitCloneTarget.createStaging(target);
        }
        catch (IOException | RuntimeException e)
        {
            Activator.logError(GitFailureLog.typesOnly("git clone: creating the staging directory failed", e), null); //$NON-NLS-1$
            control.conclude();
            boolean replaced = e instanceof GitCloneTarget.StagingReplacedException;
            String error = replaced
                ? "The clone could not start: " + e.getMessage() + ". git was not started; the target '" + directory //$NON-NLS-1$ //$NON-NLS-2$
                    + "' was not touched." //$NON-NLS-1$
                : "The clone could not start: its staging directory beside '" + directory //$NON-NLS-1$
                    + "' could not be created (" + e.getClass().getSimpleName() + "). Nothing was written; " //$NON-NLS-1$ //$NON-NLS-2$
                    + "check that this user may create a directory there, then retry."; //$NON-NLS-1$
            String json = ToolResult.error(error).put(KEY_COMMAND, safeCommand).put(KEY_DIRECTORY, directory.toString())
                .put(KEY_CLEANED_UP, !replaced).toJson();
            control.finished(json);
            return new CloneRun(false, json, error);
        }
        GitCloneTarget.Claim held = control.claim.get();
        if (held != null)
        {
            // No other clone of this server may target a path inside this staging directory meanwhile.
            held.coverStaging(staging.path());
        }
        List<String> run = new ArrayList<>(argv);
        run.set(2 + clone.directoryIndex(), staging.repository().toString());
        AtomicBoolean exitedZero = new AtomicBoolean();
        control.beforeGit.run();
        // git is handed the staging path only while it is provably this run's container: a link or junction
        // swapped in for it would make git write wherever that points.
        boolean replacedBeforeGit = !staging.unchanged();
        String json;
        if (replacedBeforeGit)
        {
            control.conclude();
            String error = "The staging directory '" + staging.path() + "' was replaced by something else (a link, " //$NON-NLS-1$ //$NON-NLS-2$
                + "a junction or another directory) before git started, so git was not started and nothing in it " //$NON-NLS-1$
                + "was touched; check that path by hand. The target '" + directory + "' was not touched."; //$NON-NLS-1$ //$NON-NLS-2$
            String refused = ToolResult.error(error).put(KEY_COMMAND, safeCommand).put(KEY_DIRECTORY, directory.toString())
                .put(KEY_CLEANED_UP, false).toJson();
            control.finished(refused);
            return new CloneRun(false, refused, error);
        }
        json = control.stopRequested() ? ToolResult.error("git was not started.").toJson() //$NON-NLS-1$
            : runGitProcess(run, staging.path().getParent().toFile(), timeoutMillis, result -> exitedZero.set(true),
                control.watch());
        control.afterGit.run();
        // A registry shutdown interrupts this thread; the rollback must still wait and pause, and the flag
        // goes back afterwards.
        boolean interrupted = Thread.interrupted();
        try
        {
            boolean treeGone = control.watch().awaitExit(CLONE_EXIT_WAIT_MILLIS);
            String notInstalled = null;
            if (exitedZero.get() && treeGone && control.conclude())
            {
                control.beforeInstall.accept(staging);
                GitCloneTarget.Installed installed = GitCloneTarget.install(staging, target);
                notInstalled = installed.refusal();
                if (installed.ok())
                {
                    JsonObject result = JsonParser.parseString(json).getAsJsonObject();
                    result.addProperty(KEY_COMMAND, safeCommand);
                    result.addProperty(KEY_DIRECTORY, directory.toString());
                    result.addProperty(KEY_NEXT_STEP, cloneNextStep(directory));
                    List<String> warnings = new ArrayList<>(GitCloneTarget.formatWarnings(directory));
                    if (installed.stagingLeftover() != null)
                    {
                        // The clone is in place; only its emptied staging directory could not be removed.
                        warnings.add("The clone is in place, but its emptied staging directory '" //$NON-NLS-1$
                            + installed.stagingLeftover() + "' could not be removed: delete it by hand."); //$NON-NLS-1$
                    }
                    if (!warnings.isEmpty())
                    {
                        result.add(KEY_WARNINGS, GsonProvider.get().toJsonTree(warnings));
                    }
                    String success = GsonProvider.toJson(result);
                    control.finished(success);
                    return new CloneRun(true, success, null);
                }
            }
            boolean cancelled = !control.conclude() && control.stopRequested();
            return rollBack(json, notInstalled, staging, directory, safeCommand, treeGone, cancelled, control);
        }
        finally
        {
            if (interrupted)
            {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Takes a clone's staging directory back and builds the failure answer. */
    private static CloneRun rollBack(String processJson, String notInstalled, GitCloneTarget.Staging staging,
        Path directory, String safeCommand, boolean treeGone, boolean cancelled, CloneControl control)
    {
        boolean clean = treeGone && staging.remove();
        String cleanup;
        if (clean)
        {
            cleanup = " The partial clone was removed (it was written to the staging directory '" + staging.path() //$NON-NLS-1$
                + "'); the target '" + directory + "' was not touched."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        else if (!treeGone)
        {
            cleanup = " git (or a child process it started) had not exited " + CLONE_EXIT_WAIT_MILLIS / 1000 //$NON-NLS-1$
                + " s after it was killed, so nothing was removed: delete the staging directory '" + staging.path() //$NON-NLS-1$
                + "' by hand once it has. The target '" + directory + "' was not touched."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        else
        {
            cleanup = " The partial clone could not be removed: delete the staging directory '" + staging.path() //$NON-NLS-1$
                + "' by hand. The target '" + directory + "' was not touched."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        JsonObject result = JsonParser.parseString(processJson).getAsJsonObject();
        String error;
        if (notInstalled != null)
        {
            error = "git cloned successfully, but " + notInstalled; //$NON-NLS-1$
        }
        else
        {
            error = result.has("error") ? result.get("error").getAsString() : "git clone failed."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        if (cancelled)
        {
            error = "The clone was cancelled (cancel_job) and its git process was killed. " + error; //$NON-NLS-1$
        }
        error += cleanup;
        result.addProperty("success", false); //$NON-NLS-1$
        result.addProperty("error", error); //$NON-NLS-1$
        result.addProperty(KEY_COMMAND, safeCommand);
        result.addProperty(KEY_DIRECTORY, directory.toString());
        result.addProperty(KEY_CLEANED_UP, clean);
        String output = result.has(KEY_OUTPUT) ? result.get(KEY_OUTPUT).getAsString() : ""; //$NON-NLS-1$
        String failure = output.isBlank() ? error : error + "\n\ngit output:\n\n" + fenced(output); //$NON-NLS-1$
        String json = GsonProvider.toJson(result);
        control.finished(json);
        return new CloneRun(false, json, failure);
    }

    /**
     * The state a clone's cancellation and its worker decide over, so exactly one of them wins (#934,
     * review round 1): either the worker CONCLUDES first - it is about to install a clone git finished,
     * or has failed on its own - and a later cancel leaves it alone, or the cancel STOPS it first, and
     * the worker then takes the staging directory back however git ended, an exit 0 included.
     * <p>
     * The test seams of this class are plain fields: production never writes them, and a test sets them
     * before it calls the run seam on its own thread, or before the clone job starts (the job's scheduling
     * publishes them to the worker that reads them).
     */
    static final class CloneControl
    {
        private enum State
        {
            RUNNING, STOPPING, CONCLUDED
        }

        private final AtomicReference<State> state = new AtomicReference<>(State.RUNNING);
        private final ProcessWatch watch;

        /** How long a cancel waits for the rollback; a test shortens it. */
        volatile long cancelWaitMillis = CLONE_CANCEL_WAIT_MILLIS;

        /** The target's claim, extended to the staging directory once it exists (null in a direct test run). */
        private final AtomicReference<GitCloneTarget.Claim> claim = new AtomicReference<>();

        /** Test seam: runs once the staging directory exists, before it is proved and handed to git. */
        Runnable beforeGit = () -> { };

        /** Test seam: runs after git succeeded, right before the install, with the staging directory. */
        java.util.function.Consumer<GitCloneTarget.Staging> beforeInstall = staging -> { };

        /** Test seam: runs right after git's process has ended, before the worker concludes. */
        Runnable afterGit = () -> { };

        CloneControl()
        {
            this(new ProcessWatch());
        }

        /** @param watch the process watch (a test passes one whose processes do not exit) */
        CloneControl(ProcessWatch watch)
        {
            this.watch = watch;
        }
        private final java.util.concurrent.CompletableFuture<String> report = new java.util.concurrent.CompletableFuture<>();

        /** @return {@code true} when the worker concluded before any cancel (the cancel then leaves it alone) */
        boolean conclude()
        {
            return state.compareAndSet(State.RUNNING, State.CONCLUDED) || state.get() == State.CONCLUDED;
        }

        /** @return {@code true} once a cancel has won */
        boolean stopRequested()
        {
            return state.get() == State.STOPPING;
        }

        ProcessWatch watch()
        {
            return watch;
        }

        /** Publishes the run's final answer to a cancel waiting for it. */
        void finished(String json)
        {
            report.complete(json);
        }

        /**
         * Stops a running clone: wins the state for the cancel and kills git and every child it saw.
         *
         * @return {@code false} when the worker had already concluded
         */
        boolean requestStop()
        {
            if (!state.compareAndSet(State.RUNNING, State.STOPPING))
            {
                return false;
            }
            watch.killAll();
            return true;
        }

        /**
         * cancel_job's handler: stops a running clone - kills git and every child it saw - and waits
         * for the worker's rollback, whose report becomes the job's cancellation result.
         */
        BackgroundJobs.CommittedCancellation cancel()
        {
            if (!requestStop())
            {
                return BackgroundJobs.CommittedCancellation.notStopped("The clone had already finished (or failed on " //$NON-NLS-1$
                    + "its own) when the cancellation arrived, so nothing was stopped or removed; the job's own " //$NON-NLS-1$
                    + "result says where it stands."); //$NON-NLS-1$
            }
            try
            {
                String json = report.get(cancelWaitMillis, TimeUnit.MILLISECONDS);
                JsonObject result = JsonParser.parseString(json).getAsJsonObject();
                boolean clean = result.has(KEY_CLEANED_UP) && result.get(KEY_CLEANED_UP).getAsBoolean();
                String message = result.has("error") ? result.get("error").getAsString() : "The clone was stopped."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                return clean ? BackgroundJobs.CommittedCancellation.stopped(message, json)
                    : BackgroundJobs.CommittedCancellation.stopInitiated(message, json);
            }
            catch (java.util.concurrent.TimeoutException | java.util.concurrent.ExecutionException e)
            {
                return BackgroundJobs.CommittedCancellation.stopInitiated("git was killed, but the clone's rollback " //$NON-NLS-1$
                    + "had not finished within " + cancelWaitMillis / 1000 + " s; poll get_job_status: the rollback " //$NON-NLS-1$ //$NON-NLS-2$
                    + "report becomes the job's result when it ends.", null); //$NON-NLS-1$
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                return BackgroundJobs.CommittedCancellation.stopInitiated("git was killed; the wait for the clone's " //$NON-NLS-1$
                    + "rollback was interrupted.", null); //$NON-NLS-1$
            }
        }
    }

    /**
     * The git process of a run and every child of it that was seen, so a clone's cancel can kill them and
     * its rollback can wait until they are all gone before deleting what they were writing.
     */
    static class ProcessWatch
    {
        private final List<ProcessHandle> handles = new ArrayList<>();
        private boolean killRequested;

        /** Records the started process; kills it at once when a kill was already requested. */
        void started(Process process)
        {
            boolean kill;
            synchronized (this)
            {
                try
                {
                    handles.add(process.toHandle());
                }
                catch (RuntimeException e) // NOSONAR no handle: the process API is used instead
                {
                    Activator.logError("git: obtaining the clone's process handle failed", e); //$NON-NLS-1$
                }
                kill = killRequested;
            }
            if (kill)
            {
                destroyProcessQuietly(process);
            }
        }

        /** Records children seen while git ran. */
        synchronized void saw(List<ProcessHandle> descendants)
        {
            for (ProcessHandle handle : descendants)
            {
                if (!handles.contains(handle))
                {
                    handles.add(handle);
                }
            }
        }

        /** Kills everything recorded, and every live descendant of it. */
        void killAll()
        {
            List<ProcessHandle> snapshot;
            synchronized (this)
            {
                killRequested = true;
                snapshot = new ArrayList<>(handles);
            }
            for (ProcessHandle handle : snapshot)
            {
                try
                {
                    handle.descendants().forEach(GitTool::destroyQuietly);
                }
                catch (RuntimeException e) // NOSONAR best-effort enumeration
                {
                    Activator.logError("git: enumerating the clone's child processes failed", e); //$NON-NLS-1$
                }
                destroyQuietly(handle);
            }
        }

        /**
         * Waits until every recorded process has exited.
         *
         * @param millis the budget
         * @return {@code true} when none is alive any more
         */
        boolean awaitExit(long millis)
        {
            List<ProcessHandle> snapshot;
            synchronized (this)
            {
                snapshot = new ArrayList<>(handles);
            }
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
            for (ProcessHandle handle : snapshot)
            {
                awaitExitQuietly(handle, deadline);
            }
            return snapshot.stream().noneMatch(ProcessHandle::isAlive);
        }
    }

    /** {@code text} in a Markdown code fence longer than any backtick run inside it. */
    private static String fenced(String text)
    {
        int longest = 0;
        int run = 0;
        for (int i = 0; i < text.length(); i++)
        {
            run = text.charAt(i) == '`' ? run + 1 : 0;
            longest = Math.max(longest, run);
        }
        String fence = "`".repeat(Math.max(3, longest + 1)); //$NON-NLS-1$
        return fence + "\n" + text + (text.endsWith("\n") ? "" : "\n") + fence; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    /** What a clone's run ended with. */
    static final class CloneRun
    {
        private final boolean success;
        private final String json;
        private final String failure;

        CloneRun(boolean success, String json, String failure)
        {
            this.success = success;
            this.json = json;
            this.failure = failure;
        }

        /** @return {@code true} when the clone is in place */
        boolean success()
        {
            return success;
        }

        /** @return the result JSON */
        String json()
        {
            return json;
        }

        /** @return the failure as the job reports it (with git's output), or {@code null} */
        String failure()
        {
            return failure;
        }
    }

    /**
     * The answer of a clone call: the clone's own result when its job ended within the wait, else the
     * job to poll.
     */
    private static String renderClone(BackgroundJobs.JobSnapshot latest, String jobId, String outcome,
        String safeCommand, Path directory)
    {
        if (latest == null)
        {
            return ToolResult.error("The clone job '" + jobId + "' expired before this call could read it. " //$NON-NLS-1$ //$NON-NLS-2$
                + "Check '" + directory + "' before cloning again.").toJson(); //$NON-NLS-1$ //$NON-NLS-2$
        }
        BackgroundJobs.Status status = latest.getStatus();
        if (status == BackgroundJobs.Status.RUNNING)
        {
            return ToolResult.success().put(KEY_JOB_ID, jobId).put(KEY_STATUS, status.value())
                .put(KEY_COMMAND, safeCommand).put(KEY_DIRECTORY, directory.toString())
                .put(KEY_NEXT_STEP, "The clone runs in the background (up to " + CLONE_TIMEOUT_SECONDS / 60 //$NON-NLS-1$
                    + " minutes). Poll get_job_status with this jobId until it ends; do not call clone again " //$NON-NLS-1$
                    + "- the directory is held until then. cancel_job stops it, kills git and removes the " //$NON-NLS-1$
                    + "partial clone.") //$NON-NLS-1$
                .toJson();
        }
        // A cancel stopped by the clone's own handler carries its rollback report as the job's result.
        String report = status == BackgroundJobs.Status.CANCELLED && latest.getResult() instanceof String
            ? (String)latest.getResult() : outcome;
        if (report != null && status != BackgroundJobs.Status.RUNNING)
        {
            JsonObject result = JsonParser.parseString(report).getAsJsonObject();
            result.addProperty(KEY_JOB_ID, jobId);
            result.addProperty(KEY_STATUS, status.value());
            return GsonProvider.toJson(result);
        }
        String reason = latest.getErrorMessage() != null ? latest.getErrorMessage()
            : "The clone job ended as '" + status.value() + "'."; //$NON-NLS-1$ //$NON-NLS-2$
        return ToolResult.error(reason).put(KEY_JOB_ID, jobId).put(KEY_STATUS, status.value())
            .put(KEY_COMMAND, safeCommand).put(KEY_DIRECTORY, directory.toString()).toJson();
    }

    /** What a successful clone leaves to the caller: the repository is on disk only. */
    static String cloneNextStep(Path directory)
    {
        return "The repository is cloned to '" + directory + "' - on disk only: EDT does not see it, and this " //$NON-NLS-1$ //$NON-NLS-2$
            + "tool imports nothing. If it holds EDT projects (folders with a '.project' file), import them in " //$NON-NLS-1$
            + "EDT with File -> Import -> Git -> Projects from Git -> Existing local repository (or General -> " //$NON-NLS-1$
            + "Existing Projects into Workspace); for a Designer XML dump use import_configuration_from_xml. " //$NON-NLS-1$
            + "Then run git commands for an imported project with its projectName."; //$NON-NLS-1$
    }

    /**
     * The preview a human sees before {@code git clone} runs: the URL (it carries no credential -
     * {@link #parseCommand} refuses one) and the target's full REAL path, which is what is being
     * decided and what git is given.
     *
     * @param argv the validated argument vector
     * @param clone its parsed operands
     * @param target the checked target
     * @return the preview
     */
    static ConsentPreview cloneConsentPreview(List<String> argv, CloneCommand clone, GitCloneTarget.Checked target)
    {
        return new ConsentPreview("git " + CLONE, //$NON-NLS-1$
            "'git clone' downloads the repository '" + redactCredentialUrls(clone.url()) + "' into " //$NON-NLS-1$ //$NON-NLS-2$
                + "the new directory '" //$NON-NLS-1$
                + target.real() + "'.", //$NON-NLS-1$
            1, List.of(target.real().toString(), renderArguments(argv.subList(1, argv.size()))));
    }

    /** A {@code git clone} command, parsed: its two operands. */
    static final class CloneCommand
    {
        private final String url;
        private final String directory;
        private final int directoryIndex;

        CloneCommand(String url, String directory, int directoryIndex)
        {
            this.url = url;
            this.directory = directory;
            this.directoryIndex = directoryIndex;
        }

        /** @return the remote URL */
        String url()
        {
            return url;
        }

        /** @return the target directory, as spelled */
        String directory()
        {
            return directory;
        }

        /** @return the directory's index among the tokens after {@code clone} */
        int directoryIndex()
        {
            return directoryIndex;
        }
    }

    /** The {@code git clone} long options that take no value. */
    private static final Set<String> CLONE_FLAGS = Set.of("--quiet", "--single-branch", "--no-checkout"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /** The {@code git clone} long options that take one. */
    private static final Set<String> CLONE_VALUE_OPTIONS = Set.of("--branch", "--depth", "--filter", "--origin"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    /**
     * Refuses anything in a {@code git clone} command outside its allow-list, and returns the two
     * operands. An ALLOW-list, like {@code init}'s: most of {@code clone}'s options would make the clone
     * something else - a repository that borrows another's objects ({@code --reference*},
     * {@code --shared}, {@code --local}), one whose git directory lives elsewhere
     * ({@code --separate-git-dir}), no work tree at all ({@code --bare}, {@code --mirror}), more
     * repositories from URLs nobody checked ({@code --recurse-submodules}), configuration written into
     * the new repository ({@code -c} / {@code --config}, which can set {@code core.sshCommand}) or a
     * program run on the remote side ({@code -u} / {@code --upload-pack}, {@code --template}).
     * <p>
     * Accepted, spelled in full: {@code -q}/{@code --quiet}, {@code -n}/{@code --no-checkout},
     * {@code --single-branch}, {@code -b}/{@code --branch <name>}, {@code --depth <n>},
     * {@code --filter <spec>}, {@code -o}/{@code --origin <name>} - a value attached with {@code =} or as
     * the next token, the short ones also clustered ({@code -qb main}, {@code -bmain}) the way git reads
     * them - and {@code --}. Then exactly two operands: the URL ({@link #checkCloneUrl}) and an ABSOLUTE
     * directory without {@code .} or {@code ..} segments, so the path judged is the path git uses.
     *
     * @param args the tokens after {@code clone}
     * @return the parsed operands
     * @throws CommandRejectedException naming the token and what is accepted instead
     */
    static CloneCommand checkCloneGrammar(List<String> args) throws CommandRejectedException
    {
        List<Integer> operands = new ArrayList<>();
        boolean endOfOptions = false;
        for (int i = 0; i < args.size(); i++)
        {
            String token = args.get(i);
            if (endOfOptions || !token.startsWith("-") || "-".equals(token)) //$NON-NLS-1$ //$NON-NLS-2$
            {
                operands.add(Integer.valueOf(i));
                continue;
            }
            if ("--".equals(token)) //$NON-NLS-1$
            {
                endOfOptions = true;
                continue;
            }
            if (token.startsWith("--")) //$NON-NLS-1$
            {
                int eq = token.indexOf('=');
                String name = eq > 0 ? token.substring(0, eq) : token;
                if (CLONE_FLAGS.contains(name))
                {
                    if (eq > 0)
                    {
                        throw new CommandRejectedException("The option '" + name //$NON-NLS-1$
                            + "' of 'git clone' takes no value. Drop the '=...' part."); //$NON-NLS-1$
                    }
                    continue;
                }
                if (!CLONE_VALUE_OPTIONS.contains(name))
                {
                    throw cloneOptionRefused(safeToken(name));
                }
                String value;
                if (eq > 0)
                {
                    value = token.substring(eq + 1);
                }
                else
                {
                    i++;
                    value = i < args.size() ? args.get(i) : null;
                }
                checkCloneValue(name, value);
                continue;
            }
            i = checkCloneCluster(token, args, i);
        }
        if (operands.size() != 2)
        {
            throw new CommandRejectedException("'git clone' takes exactly two operands here, the URL and an " //$NON-NLS-1$
                + "absolute target directory: 'clone <url> <directory>', e.g. 'clone " //$NON-NLS-1$
                + "https://example.com/team/repo.git C:\\work\\repo'. Got " + operands.size() + "."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String url = args.get(operands.get(0).intValue());
        checkCloneUrl(url);
        int directoryIndex = operands.get(1).intValue();
        String directory = args.get(directoryIndex);
        checkCloneDirectory(directory);
        return new CloneCommand(url, directory, directoryIndex);
    }

    /**
     * One short-option cluster of {@code git clone}: any of {@code q} and {@code n}, then optionally
     * {@code b} or {@code o}, whose value is the rest of the cluster or, when that is empty, the next
     * token.
     *
     * @return the index of the last token consumed
     */
    private static int checkCloneCluster(String token, List<String> args, int index)
        throws CommandRejectedException
    {
        for (int c = 1; c < token.length(); c++)
        {
            char letter = token.charAt(c);
            if (letter == 'q' || letter == 'n')
            {
                continue;
            }
            if (letter == 'b' || letter == 'o')
            {
                String option = letter == 'b' ? "--branch" : "--origin"; //$NON-NLS-1$ //$NON-NLS-2$
                String attached = token.substring(c + 1);
                if (!attached.isEmpty())
                {
                    checkCloneValue(option, attached);
                    return index;
                }
                int next = index + 1;
                checkCloneValue(option, next < args.size() ? args.get(next) : null);
                return next;
            }
            throw cloneOptionRefused("-" + letter); //$NON-NLS-1$
        }
        return index;
    }

    /** Refuses a missing or malformed value of a value-taking clone option. */
    private static void checkCloneValue(String option, String value) throws CommandRejectedException
    {
        if (value == null || value.isEmpty() || value.startsWith("-")) //$NON-NLS-1$
        {
            throw new CommandRejectedException("'git clone " + option + "' needs a value right after it " //$NON-NLS-1$ //$NON-NLS-2$
                + "(e.g. '" + option + "=" + exampleValue(option) + "'); it must not start with '-'."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        switch (option)
        {
            case "--branch": //$NON-NLS-1$
                if (Constants.HEAD.equals(value) || !Repository.isValidRefName(Constants.R_HEADS + value))
                {
                    throw new CommandRejectedException("The branch given to 'git clone --branch' is not a " //$NON-NLS-1$
                        + "valid branch or tag name. Pass a plain name such as 'main' or 'v1.0'."); //$NON-NLS-1$
                }
                return;
            case "--origin": //$NON-NLS-1$
                if (!Repository.isValidRefName(Constants.R_REMOTES + value + "/HEAD")) //$NON-NLS-1$
                {
                    throw new CommandRejectedException("The remote name given to 'git clone --origin' is not " //$NON-NLS-1$
                        + "a valid remote name. Pass a plain name such as 'upstream'."); //$NON-NLS-1$
                }
                return;
            case "--depth": //$NON-NLS-1$
                if (!value.matches("[1-9]\\d{0,8}")) //$NON-NLS-1$
                {
                    throw new CommandRejectedException("'git clone --depth' needs a positive whole number of " //$NON-NLS-1$
                        + "commits, e.g. '--depth=1'."); //$NON-NLS-1$
                }
                return;
            default: // --filter
                if (!CLONE_FILTER.matcher(value).matches())
                {
                    throw new CommandRejectedException("'git clone --filter' accepts one of git's filter specs: " //$NON-NLS-1$
                        + "'blob:none', 'blob:limit=<n>[k|m|g]', 'tree:<depth>' or " //$NON-NLS-1$
                        + "'object:type=<blob|tree|commit|tag>'. 'sparse:' and 'combine:' are not accepted."); //$NON-NLS-1$
                }
                return;
        }
    }

    private static String exampleValue(String option)
    {
        switch (option)
        {
            case "--depth": //$NON-NLS-1$
                return "1"; //$NON-NLS-1$
            case "--filter": //$NON-NLS-1$
                return "blob:none"; //$NON-NLS-1$
            case "--origin": //$NON-NLS-1$
                return "upstream"; //$NON-NLS-1$
            default:
                return "main"; //$NON-NLS-1$
        }
    }

    /**
     * Refuses a clone URL outside the accepted forms: {@code https://}, {@code ssh://} (and git's
     * {@code git+ssh://} / {@code ssh+git://}), {@code git://}, and the scp-like {@code [user@]host:path}.
     * The checks every remote-touching subcommand gets have already run in {@link #parseCommand} (no
     * credential, query or fragment, no transport helper); on top of them: no whitespace or control
     * character anywhere, no {@code file://} or local path, a host that does not start with {@code -}
     * (ssh would read it as an option), and an scp-like path without {@code @} (that is
     * {@code user:password@host:path} read by git as host {@code user}).
     */
    private static void checkCloneUrl(String url) throws CommandRejectedException
    {
        for (int i = 0; i < url.length(); i++)
        {
            char c = url.charAt(i);
            if (c <= ' ' || c == 0x7F)
            {
                throw new CommandRejectedException("The clone URL must not contain whitespace or control " //$NON-NLS-1$
                    + "characters. Pass it on one line, with any space in the path written as %20."); //$NON-NLS-1$
            }
        }
        java.util.regex.Matcher scheme = URL_SCHEME.matcher(url);
        if (scheme.find())
        {
            if (!CLONE_SCHEMES.contains(scheme.group(1)))
            {
                throw cloneUrlRefused("its scheme '" + scheme.group(1) + "://' is not accepted"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            String rest = url.substring(scheme.end());
            int slash = rest.indexOf('/');
            String authority = slash < 0 ? rest : rest.substring(0, slash);
            String host = authority.substring(authority.lastIndexOf('@') + 1);
            if (host.isEmpty() || host.startsWith("-") || host.startsWith(":")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                throw cloneUrlRefused("it names no host, or a host starting with '-'"); //$NON-NLS-1$
            }
            return;
        }
        java.util.regex.Matcher scp = SCP_URL.matcher(url);
        if (scp.matches())
        {
            if (scp.group(1).indexOf('@') >= 0)
            {
                throw new CommandRejectedException("The clone URL carries an '@' after the ':' of git's " //$NON-NLS-1$
                    + "'host:path' form, which is how 'user:password@host:path' reads - git would take 'user' " //$NON-NLS-1$
                    + "for the host and keep the password in the remote. Use 'git@host:path' with an ssh key, " //$NON-NLS-1$
                    + "or an https URL with a credential helper."); //$NON-NLS-1$
            }
            return;
        }
        throw cloneUrlRefused("it is a local path (or a file:// URL), which would copy a repository from " //$NON-NLS-1$
            + "anywhere on disk"); //$NON-NLS-1$
    }

    private static CommandRejectedException cloneUrlRefused(String why)
    {
        return new CommandRejectedException("The clone URL is refused: " + why + ". Accepted: https://, " //$NON-NLS-1$ //$NON-NLS-2$
            + "ssh:// (also git+ssh://), git:// and git's 'git@host:path' form, e.g. " //$NON-NLS-1$
            + "'https://example.com/team/repo.git' or 'git@example.com:team/repo.git'. A local repository, " //$NON-NLS-1$
            + "'file://' and plain 'http://' are not."); //$NON-NLS-1$
    }

    /** Refuses a target directory that is not absolute or carries {@code .} / {@code ..} segments. */
    private static void checkCloneDirectory(String directory) throws CommandRejectedException
    {
        Path path;
        try
        {
            path = Paths.get(directory);
        }
        catch (InvalidPathException e)
        {
            throw new CommandRejectedException("The clone target '" + safeToken(directory) //$NON-NLS-1$
                + "' is not a valid path on this machine (" + e.getReason() + ")."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!path.isAbsolute())
        {
            throw new CommandRejectedException("The clone target must be an ABSOLUTE directory path (e.g. " //$NON-NLS-1$
                + "'C:\\work\\repo' or '/home/me/work/repo'), so it is clear where the repository lands; got '" //$NON-NLS-1$
                + safeToken(directory) + "'."); //$NON-NLS-1$
        }
        for (Path segment : path)
        {
            String name = segment.toString();
            if (".".equals(name) || "..".equals(name)) //$NON-NLS-1$ //$NON-NLS-2$
            {
                throw new CommandRejectedException("The clone target must not contain '.' or '..' segments: " //$NON-NLS-1$
                    + "spell the directory out, so the path checked is the path git uses."); //$NON-NLS-1$
            }
        }
    }

    private static CommandRejectedException cloneOptionRefused(String option)
    {
        return new CommandRejectedException("The option '" + option + "' is not accepted for 'git clone'. " //$NON-NLS-1$ //$NON-NLS-2$
            + "Accepted, spelled in full: -q/--quiet, -n/--no-checkout, --single-branch, -b/--branch <name>, " //$NON-NLS-1$
            + "--depth <n>, --filter <spec>, -o/--origin <name>. Refused among others: -c/--config (writes " //$NON-NLS-1$
            + "configuration such as core.sshCommand into the new repository), -u/--upload-pack and " //$NON-NLS-1$
            + "--template (run programs), --bare, --mirror and --separate-git-dir (no work tree in the " //$NON-NLS-1$
            + "directory), --reference, --shared and --local (borrow another repository's objects), " //$NON-NLS-1$
            + "--recurse-submodules (more repositories from URLs nobody checked)."); //$NON-NLS-1$
    }

    /**
     * The process a validated command runs as: the command with the non-interactive config, run in
     * {@code workTree}, stderr merged, the hardened environment - and, for {@code init}, the
     * repository-format pins of {@link #applyInitDefaults}. Package-visible so a test can see what
     * the process would get without running it.
     *
     * @param argv the validated argument vector ({@code git} first)
     * @param workTree the directory git runs in
     * @return the configured, not yet started process builder
     */
    static ProcessBuilder processFor(List<String> argv, File workTree)
    {
        ProcessBuilder builder = new ProcessBuilder(withNonInteractiveConfig(argv));
        builder.directory(workTree);
        builder.redirectErrorStream(true);
        hardenEnv(builder.environment(), workTree, argv.get(0));
        if (argv.size() > 1 && (INIT.equals(argv.get(1)) || CLONE.equals(argv.get(1))))
        {
            // A clone creates a repository too: of an EMPTY remote it takes the machine's default
            // format, and a core.sharedRepository of the machine makes it a shared one.
            applyInitDefaults(builder.command(), builder.environment());
        }
        return builder;
    }

    /**
     * The {@code -c} pins {@code init} runs with (#934), each a setting of the MACHINE that would make
     * {@code init} create what its grammar refuses on the command line:
     * <ul>
     * <li>{@code core.sharedRepository=false} - a {@code core.sharedRepository} in the user's or the
     * system configuration makes a plain {@code init} a shared one (measured on git 2.35:
     * {@code group} writes {@code sharedrepository = 1} and {@code receive.denyNonFastforwards}), the
     * same as the refused {@code --shared};</li>
     * <li>{@code init.defaultObjectFormat=sha1} and {@code init.defaultRefFormat=files} - the
     * configuration spellings of {@code --object-format} / {@code --ref-format}; git versions that
     * do not know them ignore them.</li>
     * </ul>
     * Command-line configuration overrides every configuration file. The other defaults stay the
     * user's, as in their terminal: {@code init.defaultBranch}, {@code init.templateDir} (the hooks
     * a template installs run with the user's authority anyway, like every repository hook here).
     */
    private static final List<String> INIT_CONFIG_PINS = List.of(
        "-c", "core.sharedRepository=false", //$NON-NLS-1$ //$NON-NLS-2$
        "-c", "init.defaultObjectFormat=sha1", //$NON-NLS-1$ //$NON-NLS-2$
        "-c", "init.defaultRefFormat=files"); //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * Pins the format of the repository {@code init} creates, whatever the machine's environment and
     * configuration say: the {@link #INIT_CONFIG_PINS} after the executable, and the environment
     * variables that choose the format ({@code GIT_DEFAULT_HASH}, {@code GIT_DEFAULT_REF_FORMAT}) set
     * to the defaults. The hash matters most: a SHA-256 repository is one the bundled JGit 6.8 opens but
     * cannot read a single object of (measured), and {@code GIT_DEFAULT_HASH=sha256} in EDT's
     * environment produced exactly that from a plain {@code init} (measured on git 2.35). The variables
     * are SET rather than removed: in git's own precedence a variable wins over its configuration key
     * ({@code init.defaultObjectFormat} / {@code init.defaultRefFormat}), so setting both leaves the
     * same answer whichever of the two a given git version consults.
     *
     * @param command the command to run ({@code git} first), modified in place
     * @param env the process environment, modified in place
     */
    static void applyInitDefaults(List<String> command, Map<String, String> env)
    {
        command.addAll(1, INIT_CONFIG_PINS);
        env.put("GIT_DEFAULT_HASH", "sha1"); //$NON-NLS-1$ //$NON-NLS-2$
        env.put("GIT_DEFAULT_REF_FORMAT", "files"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ==================== parser (security-critical) ====================

    /**
     * Parses a shell-style git command string into a clean argument vector {@code [git, <subcommand>,
     * ...]}, rejecting anything outside the safe contract. Package-visible for direct unit testing.
     *
     * @param command the user-supplied command string
     * @return the argv to execute (always starts with {@code git})
     * @throws CommandRejectedException when the command is empty, unbalanced-quoted, uses a blocked
     *             exec-flag, leads with an option instead of a subcommand, or names a non-whitelisted
     *             subcommand
     */
    static List<String> parseCommand(String command) throws CommandRejectedException
    {
        if (command != null && command.length() > MAX_COMMAND_CHARS)
        {
            throw new CommandRejectedException("The command is longer than " + MAX_COMMAND_CHARS //$NON-NLS-1$
                + " characters. Everything this tool reports back is derived from it (the echoed " //$NON-NLS-1$
                + "command, errors, the consent preview), so send a shorter one."); //$NON-NLS-1$
        }
        List<String> tokens = tokenize(command);
        if (!tokens.isEmpty() && "git".equals(tokens.get(0))) //$NON-NLS-1$
        {
            tokens = tokens.subList(1, tokens.size());
        }
        if (tokens.isEmpty())
        {
            throw new CommandRejectedException("Empty git command. Provide a subcommand, e.g. 'status', " //$NON-NLS-1$
                + "'diff', 'commit -m \"msg\"', 'push origin main'."); //$NON-NLS-1$
        }
        // Fail-closed: scan EVERY token for a denied flag - NOT stopping at a "--", because git may
        // consume a standalone "--" as the value of a preceding option (e.g. 'fetch --server-option --'),
        // leaving a later "--<blocked>" still parsed as an option. Over-rejecting a positional operand
        // that merely looks like a denied flag is the safe trade.
        // A credential URL only matters where git can turn the token into a REMOTE. Restricting the
        // scan to those subcommands is what keeps a legitimate value - a commit message or a
        // 'log -S<text>' / '--grep=' search string that merely contains a URL - from being refused.
        // The remote-URL guards (credential URL, transport helper, unsafe scheme) run only where a
        // token can actually BECOME a remote. Elsewhere such a string is ordinary text - a commit
        // message may legitimately carry 'vscode://file/...' or an 'ext::' prefix, and rejecting it
        // would be a false alarm about a value git never resolves.
        // A clone's URL operand becomes the new repository's remote: the same guards apply to it.
        boolean scanUrls = REMOTE_SUBCOMMANDS.contains(tokens.get(0)) || CLONE.equals(tokens.get(0));
        boolean scanMessageFile = MESSAGE_FILE_SUBCOMMANDS.contains(tokens.get(0));
        // The SHORT spellings of the file-reading options, each meaningful only for one subcommand:
        // 'blame -S <revs-file>' and 'ls-files -X <exclude-file>'. Both letters mean something else
        // elsewhere ('log -S' is the pickaxe, 'merge -X' a strategy option), so they are scoped.
        // '-s' is the short --strategy for the merge-like subcommands; elsewhere ('log -s',
        // 'show -s') it means --no-patch, which is harmless.
        boolean scanStrategy = STRATEGY_SUBCOMMANDS.contains(tokens.get(0));
        String shortFileFlag = null;
        if ("blame".equals(tokens.get(0))) //$NON-NLS-1$
        {
            shortFileFlag = "-S"; //$NON-NLS-1$
        }
        else if ("ls-files".equals(tokens.get(0))) //$NON-NLS-1$
        {
            shortFileFlag = "-X"; //$NON-NLS-1$
        }
        for (String token : tokens)
        {
            // A URL can arrive as an option's VALUE ('--repo=https://host/r.git'), and the scheme
            // pattern is anchored, so every URL guard runs on the value rather than the raw token.
            String urlCandidate = urlCandidateOf(token);
            if (scanUrls && URL_SCHEME.matcher(urlCandidate).find(0)
                && (hasControlCharacter(urlCandidate) || authorityHasWhitespaceOrControl(urlCandidate)))
            {
                // ASCII whitespace inside the authority ends the '\\s'-based scanning of
                // CREDENTIAL_URL before the '@', so a credential URL would pass the guard AND be
                // persisted, and the output redaction - which stops at that same character - could
                // never mask it afterwards. Git itself still accepts the URL. A plain SPACE does all
                // of that and is NOT a control character (0x20), which is why the authority is
                // inspected separately: otherwise this tool could create the very remote the
                // stored-remote check then has to refuse. A control character that is not whitespace
                // ends none of those scans, but is rejected too (hasControlCharacter, whole URL) -
                // it cannot occur in a legitimate URL and must not reach git or the response.
                // The two guards therefore have two DIFFERENT scopes, and the message has to state
                // both: a plain SPACE is refused only in the authority (a space in the PATH is an
                // everyday spelling and nothing can hide there), while tab, newline and the other
                // control characters are refused anywhere in the URL. Naming one scope for both
                // would send a caller into a retry loop that cannot succeed.
                throw new CommandRejectedException("A remote URL must not contain whitespace or " //$NON-NLS-1$
                    + "control characters (a space, tab or newline in its host or credentials hides " //$NON-NLS-1$
                    + "the rest of the URL from this tool's checks, and a credential behind one " //$NON-NLS-1$
                    + "cannot be masked in git's output). Pass the URL on one line: no space " //$NON-NLS-1$
                    + "before the first '/' (a space further along the path is accepted), and no " //$NON-NLS-1$
                    + "tab, newline or other control character anywhere in the URL."); //$NON-NLS-1$
            }
            // 'rev-parse --git-dir' just PRINTS the resolved .git path - it redirects nothing, and
            // it is the documented way to ask where the repository is. Only the exact spelling, and
            // only for that subcommand; '--git-dir=<path>' stays blocked everywhere.
            boolean revParseGitDir = "rev-parse".equals(tokens.get(0)) && "--git-dir".equals(token); //$NON-NLS-1$ //$NON-NLS-2$
            if (!revParseGitDir && isBlockedFlag(token))
            {
                throw new CommandRejectedException("The option '" + safeToken(token) //$NON-NLS-1$
                    + "' is not allowed: it could make " //$NON-NLS-1$
                    + "git run an arbitrary program, read/write files outside the repository, or operate on " //$NON-NLS-1$
                    + "a different repository. Remove it and retry."); //$NON-NLS-1$
            }
            if (scanUrls && TRANSPORT_HELPER.matcher(urlCandidateOf(token)).find())
            {
                throw new CommandRejectedException("A transport-helper URL ('<helper>::...', e.g. 'ext::' / " //$NON-NLS-1$
                    + "'fd::') is not allowed: it runs an arbitrary command, and 'remote add'/'set-url' would " //$NON-NLS-1$
                    + "even persist it. Use a normal https:// or ssh remote."); //$NON-NLS-1$
            }
            java.util.regex.Matcher scheme = URL_SCHEME.matcher(urlCandidate);
            if (scanUrls && scheme.find() && !SAFE_URL_SCHEMES.contains(scheme.group(1)))
            {
                throw new CommandRejectedException("The URL scheme '" + scheme.group(1) + "://' is not " //$NON-NLS-1$ //$NON-NLS-2$
                    + "allowed: only lowercase http(s), ssh, git and ftp(s) remotes are accepted (git " //$NON-NLS-1$
                    + "treats any other/uppercase scheme as a remote-helper program, and a 'file://' " //$NON-NLS-1$
                    + "remote would read or WRITE a repository outside this project). Use a normal " //$NON-NLS-1$
                    + "remote URL, or a path inside the project."); //$NON-NLS-1$
            }
            if (scanMessageFile && (clusterCarries(token, 'F', tokens.get(0))
                || ("commit".equals(tokens.get(0)) && clusterCarries(token, 't', tokens.get(0)))))
            {
                throw new CommandRejectedException("This command carries '-F' (or 'commit -t'), " //$NON-NLS-1$
                    + "which reads the message or its template from a FILE and would copy a file " //$NON-NLS-1$
                    + "this tool does not govern into the repository. Pass the message inline with " //$NON-NLS-1$
                    + "-m instead."); //$NON-NLS-1$
            }
            if (scanStrategy && selectsStrategy(token, tokens.get(0)))
            {
                // Any single-dash token carrying 's', not just a leading '-s': git reads '-nspwn' as
                // '-n -s pwn'. Telling a clustered FLAG from a letter inside an attached value would
                // mean reimplementing git's per-subcommand option arity, so the whole cluster is
                // refused - pass the message separately (-m "...") if that is what carried the 's'.
                throw new CommandRejectedException("This command can select a merge STRATEGY ('-s', " //$NON-NLS-1$
                    + "possibly inside a cluster such as '-ns'), which git runs as the program " //$NON-NLS-1$
                    + "'git-<strategy>' from PATH - this tool does not run arbitrary programs. Drop " //$NON-NLS-1$
                    + "'-s' (git's default strategy needs no flag) and pass any message as a " //$NON-NLS-1$
                    + "separate -m \"...\" argument."); //$NON-NLS-1$
            }
            if (shortFileFlag != null && clusterCarries(token, shortFileFlag.charAt(1), tokens.get(0)))
            {
                throw new CommandRejectedException("This command carries '" + shortFileFlag //$NON-NLS-1$
                    + "', which takes a FILE whose contents git reports back, so the option is " //$NON-NLS-1$
                    + "refused whatever the path (a cluster such as '-w" + shortFileFlag.charAt(1) //$NON-NLS-1$
                    + "<file>' carries it too) - drop it, or read the file with read_module_source " //$NON-NLS-1$
                    + "if it belongs to the project."); //$NON-NLS-1$
            }
            if (scanUrls && scheme.find(0)
                && (urlCandidate.indexOf('?') >= 0 || urlCandidate.indexOf('#') >= 0))
            {
                throw new CommandRejectedException("A remote URL with a query string or fragment is " //$NON-NLS-1$
                    + "not accepted: a credential is commonly passed that way " //$NON-NLS-1$
                    + "('...repo.git?access_token=<secret>', '...repo.git#token=<secret>') and " //$NON-NLS-1$
                    + "'remote add' / 'set-url' would persist it in the repository config. Use a " //$NON-NLS-1$
                    + "credential helper or an ssh remote."); //$NON-NLS-1$
            }
            if (scanUrls && hasCredentialUrl(token))
            {
                throw new CommandRejectedException("A URL with an embedded 'username:password@' is not " //$NON-NLS-1$
                    + "accepted: git would persist it in the repository config and it would appear in the MCP " //$NON-NLS-1$
                    + "request history. Use your git credential helper or an ssh key instead."); //$NON-NLS-1$
            }
        }
        String subcommand = tokens.get(0);
        if (subcommand.startsWith("-")) //$NON-NLS-1$
        {
            throw new CommandRejectedException("Expected a git subcommand first, but got the option '" //$NON-NLS-1$
                + safeToken(subcommand)
                + "'. Global options (e.g. -c / -C) are not accepted; start with a subcommand " //$NON-NLS-1$
                + "such as 'status' or 'commit'."); //$NON-NLS-1$
        }
        if (!ALLOWED_SUBCOMMANDS.contains(subcommand))
        {
            throw new CommandRejectedException("git subcommand '" //$NON-NLS-1$
                + redactCredentialUrls(subcommand) + "' is not supported. " //$NON-NLS-1$
                + "Supported: " + String.join(", ", new TreeSet<>(ALLOWED_SUBCOMMANDS)) + "."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        if (INIT.equals(subcommand))
        {
            checkInitGrammar(tokens.subList(1, tokens.size()));
        }
        if (CLONE.equals(subcommand))
        {
            checkCloneGrammar(tokens.subList(1, tokens.size()));
        }
        List<String> argv = new ArrayList<>(tokens.size() + 1);
        argv.add("git"); //$NON-NLS-1$
        argv.addAll(tokens);
        return argv;
    }

    /**
     * Whether {@code token} IS a URL carrying userinfo, or carries one as an option VALUE
     * ({@code --repo=https://token@host/...}). Deliberately not a free substring search: a URL quoted
     * inside ordinary text - e.g. {@code commit -m "see https://user@example.com"} - is not a remote
     * this tool would ever persist, and rejecting it would block a legitimate commit message.
     *
     * @param token one parsed token
     * @return {@code true} when the token is (or directly carries) a userinfo URL
     */
    private static boolean hasCredentialUrl(String token)
    {
        // Normalized exactly like every other URL guard: strip() removes Unicode spaces that trim()
        // leaves behind, and a token padded with U+2003 would otherwise pass this check while the
        // scheme check (which uses strip()) saw the URL.
        token = token.strip();
        // Leading/trailing whitespace must not hide the URL: git would still persist the value.
        String value = token.trim();
        if (CREDENTIAL_URL.matcher(value).lookingAt())
        {
            return !isPlainSshUser(value);
        }
        // An option-attached URL: everything after the FIRST '=' of a '-'/'--' option.
        if (value.startsWith("-")) //$NON-NLS-1$
        {
            int eq = value.indexOf('=');
            if (eq >= 0 && eq + 1 < value.length())
            {
                String attached = value.substring(eq + 1).trim();
                return CREDENTIAL_URL.matcher(attached).lookingAt() && !isPlainSshUser(attached);
            }
        }
        return false;
    }

    /**
     * Whether the text carries a C0 control character or DEL.
     *
     * @param value the text to inspect
     * @return {@code true} when a control character is present
     */
    private static boolean hasControlCharacter(String value)
    {
        for (int i = 0; i < value.length(); i++)
        {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7F)
            {
                return true;
            }
        }
        return false;
    }

    // ==================== un-maskable credential URLs ====================

    /**
     * The AUTHORITY of a URL: everything from just after the first {@code ://} up to the first
     * {@code /}, {@code ?}, {@code #} or the end of the string.
     * <p>
     * Deliberately does NOT stop at whitespace, unlike every scanner the redaction uses to FIND a
     * credential ({@link #urlLimit} does not stop there either, but it only bounds where one URL
     * ends, it never locates a secret): finding the whitespace INSIDE the authority is the whole
     * point here. A string without a {@code ://} has no authority to inspect (the scp-like
     * {@code user@host:path} form included), so it yields {@code null}.
     * <p>
     * This is the RFC-shaped reading, used by the INPUT guard - where a URL carrying a {@code ?} or a
     * {@code #} is refused by the query/fragment rule anyway. The stored-remote refusal needs git's
     * wider reading instead: see {@link #unmaskableCredentialUrl}.
     *
     * @param url the candidate URL (may be {@code null})
     * @return the authority, or {@code null} when the string carries no {@code ://}
     */
    static String authorityOf(String url)
    {
        if (url == null)
        {
            return null;
        }
        int marker = url.indexOf(SCHEME_SEPARATOR);
        if (marker < 0)
        {
            return null;
        }
        int start = marker + SCHEME_SEPARATOR.length();
        int end = start;
        while (end < url.length())
        {
            char c = url.charAt(end);
            if (c == '/' || c == '?' || c == '#')
            {
                break;
            }
            end++;
        }
        return url.substring(start, end);
    }

    /**
     * Whether a URL's authority carries ASCII whitespace or a C0/DEL control character.
     * <p>
     * The two halves of that class are refused for DIFFERENT reasons, and merging them into one
     * sentence would invite narrowing - or widening - the check on a wrong premise. ASCII whitespace
     * really does end every scan {@link #redactCredentialUrls} makes FOR a credential:
     * {@link #userinfoEnd}, {@link #queryEnd} and the {@link #delimiterStart} behind
     * {@link #queryStart} / {@link #fragmentStart} all stop at {@link #isAsciiWhitespace}, so a
     * credential sitting behind one cannot be masked at all - that is the leak this guard exists for.
     * A C0 control that is not whitespace, and DEL, end NONE of those scans (such a URL is masked
     * correctly today); they are refused because they can never occur in a legitimate authority,
     * because what git resolves out of one is not something this tool models, and because a raw
     * control character must not travel into the response, the EDT log and the request history.
     * <p>
     * ASCII-only on purpose ({@link #isAsciiWhitespace}): a Unicode space such as U+2003 ends no scan
     * either, but unlike a control character it can legitimately sit inside a password, so a
     * credential carrying one is still REDACTED and must not be refused here.
     *
     * @param url the candidate URL (may be {@code null})
     * @return {@code true} when the authority carries ASCII whitespace or a control character
     */
    static boolean authorityHasWhitespaceOrControl(String url)
    {
        return hasWhitespaceOrControl(authorityOf(url));
    }

    /**
     * Whether a segment of a URL carries ASCII whitespace or a C0/DEL control character.
     *
     * @param segment the segment to inspect (may be {@code null})
     * @return {@code true} when one of those characters is present
     */
    private static boolean hasWhitespaceOrControl(String segment)
    {
        return segment != null && hasWhitespaceOrControl(segment, 0, segment.length());
    }

    /**
     * Whether {@code text[from, to)} carries ASCII whitespace or a C0/DEL control character.
     * <p>
     * Judged by index rather than on a substring: the stored-remote walk runs on configuration text
     * of unbounded length, and copying a slice out of it before deciding would let a hostile name
     * charge the check for its whole size.
     *
     * @param text the text to inspect
     * @param from the first index to look at
     * @param to the index to stop before
     * @return {@code true} when one of those characters is present
     */
    private static boolean hasWhitespaceOrControl(String text, int from, int to)
    {
        for (int i = from; i < to; i++)
        {
            char c = text.charAt(i);
            if (isAsciiWhitespace(c) || c < 0x20 || c == 0x7F)
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a URL carries a credential this tool cannot be trusted to mask - the single-URL
     * spelling of {@link #unmaskableAuthority}, which is where the rule itself lives.
     * <p>
     * The authority is taken as GIT delimits it: everything from just after the first {@code ://} up
     * to the first {@code /}, or to the end of the string. Wider than {@link #authorityOf} on
     * purpose. RFC 3986 ends an authority at {@code ?} and {@code #} as well; this scan runs on to
     * the first {@code /}. NOT because git would read such a URL as a credential - it does not: git
     * ends the host portion at the first of {@code /}, {@code ?} and {@code #} too, so for
     * {@code https://user:s3cr3t?x@example.com/r.git} it sends no credential at all and takes
     * {@code user:s3cr3t} for the HOST. The reason is the REDACTION: its userinfo scan
     * ({@link #userinfoEnd}) bails at that same {@code ?} and so finds no {@code @} at all, leaving
     * {@link #redactCredentialUrls} to mask what it takes for a query and emit
     * {@code https://user:s3cr3t?***} - the whole secret verbatim. Judging a stored URL by the RFC
     * shape would not even SEE the {@code @} of that one, and would let it past the refusal.
     * <p>
     * Production judges stored text through {@link #carriesUnmaskableCredential}, which walks it by
     * index and never copies a slice; this named form states the rule for one URL and is what the
     * tests use as a positive control.
     *
     * @param url the candidate URL (may be {@code null})
     * @return {@code true} when the URL carries a credential this tool cannot mask
     */
    static boolean unmaskableCredentialUrl(String url)
    {
        if (url == null)
        {
            return false;
        }
        int marker = url.indexOf(SCHEME_SEPARATOR);
        if (marker < 0)
        {
            return false;
        }
        int start = marker + SCHEME_SEPARATOR.length();
        return unmaskableAuthority(url, start, gitAuthorityEnd(url, start, url.length()), true);
    }

    /**
     * Whether an authority holds a userinfo the redaction cannot be trusted to mask. THE rule -
     * there is no second one anywhere in this check.
     * <p>
     * Every authority is judged here, wherever it sits, and by the same boundary
     * ({@link #gitAuthorityEnd}). A URL standing in another URL's path used to get its own,
     * slightly different, parallel version of this logic, and four review rounds in a row found the
     * next place where the two spellings disagreed. What position may change is one FACT, passed in
     * as {@code redactionScans}: whether {@link #redactCredentialUrls} looks at this URL at all. It
     * changes no rule.
     * <p>
     * In order, and each step is the same for every caller:
     * <ol>
     * <li>NO userinfo - no {@code @} before the authority ends - and there is nothing to protect,
     * whoever reads it. An authority with whitespace but no {@code @} is an odd host, not a
     * secret, and refusing it would be an outage for no gain. The {@code @} taken is the LAST one,
     * git's own reading: an email-style user name means
     * {@code user@corp.com:secret@host} closes its userinfo at the second.</li>
     * <li>ASCII whitespace or a control character in the authority - refused wherever it sits and
     * whoever is reading. Every scan {@link #redactCredentialUrls} makes FOR a credential stops
     * there, so {@code https://user@ho st:s3cr3t@example.com/r.git} is masked only to the FIRST
     * {@code @} and hands {@code :s3cr3t@} out verbatim; and no legitimate authority carries
     * either character.</li>
     * <li>git's documented SSH LOGIN ({@link #isPlainSshLogin}) - {@code ssh://git@host/r.git}, a
     * user name with no password marker. Not a secret, so nothing to mask and nothing to refuse.
     * The input guard accepts exactly this spelling; refusing it here would judge one form by two
     * rules.</li>
     * <li>What is left IS a credential, and it survives only if the redaction really will mask it.
     * That needs BOTH: that the redaction scans this URL ({@code redactionScans}), and that its own
     * walk reaches the {@code @} ({@link #redactionFindsUserinfo}) - a {@code ?} or {@code #} in
     * front of it stops {@link #userinfoEnd}, which then reports "no userinfo" while the query
     * branch masks only what FOLLOWS, so {@code https://user:s3cr3t?x@example.com/r.git} comes out
     * as {@code https://user:s3cr3t?***}. When the {@code @} comes first nothing is hidden and
     * {@code https://user:s3cr3t@host?to=a@b} is not refused.</li>
     * </ol>
     * Step 4 is about the REDACTION's reach, not about who owns the secret, so it also refuses a
     * credential-free {@code https://example.com?to=a@b}, whose verbatim prefix is a mere host.
     * Telling that prefix from {@code user:s3cr3t} would mean guessing; and the input guard in
     * {@link #parseCommand} rejects every remote URL carrying a {@code ?} or {@code #} anyway.
     * <p>
     * So the whole matrix reduces to one row per position, differing only where the FACT differs:
     * <table border="1">
     * <caption>authority x position</caption>
     * <tr><th>authority</th><th>top level (scanned)</th><th>nested (not scanned)</th></tr>
     * <tr><td>whitespace in it</td><td>REFUSE</td><td>REFUSE</td></tr>
     * <tr><td>{@code ssh://git@host} login</td><td>allow</td><td>allow</td></tr>
     * <tr><td>bare {@code <token>@host}</td><td>allow - masked</td><td>REFUSE - nothing masks it</td></tr>
     * <tr><td>{@code user:pass@host}</td><td>allow - masked</td><td>REFUSE - nothing masks it</td></tr>
     * <tr><td>whitespace in it, then a {@code ?} / {@code #}</td><td colspan="2">REFUSE - the
     * redaction's query scan cannot get past the whitespace, so the query it would have masked
     * whole is printed instead ({@link #unreachableDelimiter}). A query it CAN reach stays its
     * business.</td></tr>
     * </table>
     * A control character is refused by step 2 here and, when no userinfo makes this predicate fire
     * at all, by {@link #storedTextFlaw} one level up - see {@link #authorityHasWhitespaceOrControl}.
     *
     * @param text the text the authority sits in
     * @param start the first index of the authority
     * @param end the index the authority stops before
     * @param redactionScans whether {@link #redactCredentialUrls} scans the URL this authority
     *            belongs to - a fact about where it sits, never a different rule
     * @return {@code true} when the authority carries a credential this tool cannot mask
     */
    private static boolean unmaskableAuthority(String text, int start, int end, boolean redactionScans)
    {
        // The LAST '@' before the authority ends, the separator git itself reads: an email-style
        // user name means 'user@corp.com:secret@host' closes its userinfo at the second one.
        int lastAt = -1;
        for (int i = start; i < end; i++)
        {
            if (text.charAt(i) == '@')
            {
                lastAt = i;
            }
        }
        if (lastAt < 0)
        {
            // No userinfo: nothing here is a secret, whoever reads it.
            return false;
        }
        if (hasWhitespaceOrControl(text, start, end))
        {
            // No legitimate authority carries either, and every scan the redaction makes FOR a
            // credential stops at whitespace - so this is un-maskable wherever it sits.
            return true;
        }
        if (isPlainSshLogin(text, start - SCHEME_SEPARATOR.length(), start, lastAt))
        {
            // git's documented ssh remote. Not a secret, so there is nothing to mask or refuse.
            return false;
        }
        // What is left IS a credential. It survives only if the redaction will mask it, which takes
        // both: that the redaction scans this URL at all, and that its own walk reaches the '@'.
        return !redactionScans || !redactionFindsUserinfo(text, start, end);
    }

    /**
     * Where a URL's authority ends, as GIT delimits it - at the first {@code /}, or at
     * {@code limit}. The single boundary: every caller that judges an authority uses this one, so a
     * nested URL cannot end up measured differently from a top-level one.
     *
     * @param text the text being walked
     * @param authorityStart the first index after {@value #SCHEME_SEPARATOR}
     * @param limit the index this URL may not be scanned past
     * @return the index the authority stops before
     */
    private static int gitAuthorityEnd(String text, int authorityStart, int limit)
    {
        int slash = text.indexOf('/', authorityStart);
        return slash < 0 || slash > limit ? limit : slash;
    }

    /**
     * Whether {@link #redactCredentialUrls} would locate this authority's userinfo separator at all.
     * <p>
     * Mirrors {@link #userinfoEnd}'s stop set: that walk takes the LAST {@code @} it passes and gives
     * up at the first {@code /}, {@code ?}, {@code #} or whitespace, so an {@code @} behind one of
     * those is invisible to it. The {@code /} is absent here because the authority has already been
     * cut there.
     *
     * @param text the text the authority sits in
     * @param start the first index of the authority
     * @param end the index the authority stops before
     * @return {@code true} when an {@code @} is reachable before the walk would stop
     */
    private static boolean redactionFindsUserinfo(String text, int start, int end)
    {
        for (int i = start; i < end; i++)
        {
            char c = text.charAt(i);
            if (c == '@')
            {
                return true;
            }
            if (c == '?' || c == '#' || isAsciiWhitespace(c))
            {
                return false;
            }
        }
        return false;
    }

    /**
     * Why a stored remote may not be printed. Both reasons are derived from the same question - what
     * {@link #redactCredentialUrls} is able to do to the text before it reaches the caller - and they
     * are kept apart only so the refusal can say which one fired.
     */
    enum StoredRemoteFlaw
    {
        /** A credential the redaction would not mask (see {@link GitTool#unmaskableAuthority}). */
        UNMASKABLE_CREDENTIAL,

        /** A C0/DEL byte: the redaction masks credentials, it never removes a control character. */
        CONTROL_CHARACTER
    }

    /**
     * What, if anything, makes a piece of STORED configuration text unsafe to let git print - the one
     * predicate behind the stored-remote refusal, applied alike to a remote's name and to every URL
     * value stored for it, because {@code remote -v} puts them in the same output stream.
     * <p>
     * Derived from the output redaction's CAPABILITIES rather than from a list of URL shapes, which
     * is what keeps it from having to grow a case per spelling:
     * <ul>
     * <li>{@link #redactCredentialUrls} masks a userinfo only inside a {@code scheme://} URL whose
     * authority its own scan can walk, so a credential ANYWHERE else - or behind whitespace, or
     * behind a {@code ?} / {@code #} - is one it cannot mask, and is refused;</li>
     * <li>it never removes a control character, so a C0/DEL byte would reach the response verbatim
     * whatever else happens to the text - refused too, and for that different reason.</li>
     * </ul>
     * The credential half wins when both are present: it is the more specific diagnosis, and every
     * ASCII whitespace character except the plain space is itself a C0 byte, so testing controls
     * first would relabel the whitespace-split credentials this check was written for.
     *
     * @param text the stored text (may be {@code null})
     * @return the flaw, or {@code null} when the text may be printed
     */
    static StoredRemoteFlaw storedTextFlaw(String text)
    {
        if (text == null)
        {
            return null;
        }
        if (carriesUnmaskableCredential(text))
        {
            return StoredRemoteFlaw.UNMASKABLE_CREDENTIAL;
        }
        if (hasControlCharacter(text))
        {
            return StoredRemoteFlaw.CONTROL_CHARACTER;
        }
        return null;
    }

    /**
     * Walks stored text the way {@link #redactCredentialUrls} walks git's output, and asks of each
     * region whether a credential there could be masked.
     * <p>
     * The redaction recognises a URL only at a {@code ://} with a scheme in front of it
     * ({@link #hasSchemeBefore}); everything else is plain text it never touches. So the walk splits
     * the text the same way and judges the two kinds differently:
     * <ul>
     * <li>a URL's AUTHORITY - {@link #unmaskableAuthority}, the reach the redaction's own userinfo
     * scan has;</li>
     * <li>plain text - {@link #unmaskedRegionCarriesCredential}, where nothing is masked at all.</li>
     * </ul>
     * The ONLY thing skipped is what the redaction really does cover: a URL's query or fragment,
     * which it masks whole ({@code ...r.git?***}). Everything else - the URL's PATH, and whatever
     * follows the URL before the next one - goes back to the plain-text rule, because the redaction
     * does nothing there either. Skipping to a URL's {@link #urlLimit} instead would blind the walk
     * to a credential parked behind it: that bound deliberately runs past whitespace, so
     * {@code https://clean/r.git user:s3cr3t@host:path} would be swallowed whole by the first URL.
     * <p>
     * Judged by index throughout, never on a substring: the name of a subsection is untrusted text of
     * unbounded length, and copying its tail before deciding would let it charge the check for its
     * whole size. The walk is linear - the spans it judges are disjoint and the cursor only moves
     * forward, by at least one URL per turn.
     *
     * @param text the stored text
     * @return {@code true} when some credential in it would reach the caller unmasked
     */
    private static boolean carriesUnmaskableCredential(String text)
    {
        int plainFrom = 0;
        int cursor = 0;
        while (true)
        {
            int marker = nextUrlMarker(text, cursor);
            if (marker < 0)
            {
                return unmaskedRegionCarriesCredential(text, plainFrom, text.length());
            }
            if (unmaskedRegionCarriesCredential(text, plainFrom, marker))
            {
                return true;
            }
            int authorityStart = marker + SCHEME_SEPARATOR.length();
            // The same bound the redaction computes once per URL, and for the same reason: without
            // it a scan would run on into the NEXT URL.
            int limit = urlLimit(text, authorityStart);
            int authorityEnd = gitAuthorityEnd(text, authorityStart, limit);
            if (unmaskableAuthority(text, authorityStart, authorityEnd, true))
            {
                return true;
            }
            // Where the redaction looks for the query, computed the way IT computes it: from just
            // past a userinfo it managed to mask, else from the start of the authority. Starting
            // anywhere else - at the end of the authority, say - would find a '?' the redaction's
            // own scan never reaches, because that scan stops at the first whitespace: in
            // 'https://host name/r.git?user:pass@evil' it gives up at the space and masks NOTHING,
            // while a scan begun at the path would take the tail for a masked query and skip it.
            int userinfo = userinfoEnd(text, authorityStart, limit);
            int scanFrom = userinfo < 0 ? authorityStart : userinfo + 1;
            int query = earliest(queryStart(text, scanFrom, limit), fragmentStart(text, scanFrom, limit));
            if (query < 0)
            {
                if (unreachableDelimiter(text, scanFrom, limit))
                {
                    // There IS a query here and the redaction's own scan cannot get to it, so the
                    // whole of it would be printed. It masks a query WHOLESALE precisely because it
                    // will not tell one parameter from another; when it cannot do that at all, the
                    // same reasoning says refuse.
                    return true;
                }
                plainFrom = authorityEnd;
            }
            else
            {
                // The redaction copies the delimiter itself and replaces what follows it.
                int maskedFrom = query + 1;
                if (authorityEnd < maskedFrom
                    && unmaskedRegionCarriesCredential(text, authorityEnd, maskedFrom))
                {
                    return true;
                }
                // Masked whole by the redaction, so nothing in it can reach the caller unmasked.
                plainFrom = Math.max(authorityEnd, queryEnd(text, maskedFrom, limit));
            }
            cursor = limit;
        }
    }

    /**
     * Whether this URL carries a {@code ?} or {@code #} that {@link #redactCredentialUrls}'s own
     * query scan cannot get to.
     * <p>
     * That scan stops at the first ASCII whitespace ({@link #delimiterStart}), so whitespace in the
     * AUTHORITY blinds it to everything behind - including a query it would otherwise have masked
     * whole. {@code https://exa mple.com/repo.git?access_token=<secret>} is the shape: no
     * {@code @} anywhere, so the userinfo rule never fires, and the token is printed as it stands.
     * <p>
     * Asked only when the reachable scan found nothing, and answered by looking for the same two
     * delimiters WITHOUT stopping at whitespace. So the rule is not "a query is suspicious" - it is
     * the reach of the redaction again: a query it reaches stays its business (the declared
     * query/fragment boundary is untouched, {@code https://example.com/r.git?access_token=sec ret}
     * is still not refused here), and a query it cannot reach becomes ours.
     * <p>
     * No guess about the CONTENT is made, deliberately. The redaction masks a query wholesale
     * because telling {@code access_token} from {@code depth} would mean keeping a list of every
     * service's parameter names; a check that refused only the "token-looking" ones would be that
     * list by another name. So {@code https://exa mple.com/repo.git?depth=1} is refused too - and
     * that costs nothing real: whitespace before the first {@code /} is whitespace in the HOST, and
     * such a remote cannot fetch at all ({@code fatal: unable to access '...': URL using
     * bad/illegal format} - measured on git 2.35.1). There is no healthy value of this shape.
     *
     * @param text the text being walked
     * @param from where the redaction's own scan began
     * @param limit where this URL stops
     * @return {@code true} when a delimiter sits behind the point that scan gave up at
     */
    private static boolean unreachableDelimiter(String text, int from, int limit)
    {
        for (int i = from; i < limit; i++)
        {
            char c = text.charAt(i);
            if (c == '?' || c == '#')
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The next {@code ://} the redaction would treat as a URL - one with a scheme in front of it.
     *
     * @param text the text being walked
     * @param from the index to start looking at
     * @return the index of the separator, or {@code -1} when no URL follows
     */
    private static int nextUrlMarker(String text, int from)
    {
        for (int marker = text.indexOf(SCHEME_SEPARATOR, from); marker >= 0;
            marker = text.indexOf(SCHEME_SEPARATOR, marker + SCHEME_SEPARATOR.length()))
        {
            if (hasSchemeBefore(text, marker))
            {
                return marker;
            }
        }
        return -1;
    }

    /**
     * Whether {@code text[from, to)} - a run the redaction leaves untouched - carries a credential.
     * <p>
     * Two shapes count, and they are judged by DIFFERENT rules because they mark a credential
     * differently:
     * <ul>
     * <li>a {@code scheme://} URL sitting inside this run ({@link #urlUserinfoHere}): the redaction
     * skipped it - its per-URL bound had already run past it - so ANY {@code @} in that URL's
     * authority reaches the caller verbatim. That is the same rule
     * {@link #unmaskableAuthority} applies at the top level minus the "can the redaction reach it"
     * question, which here is already answered NO. Requiring a password marker here would judge the
     * very same text more leniently than the top level does, purely because of where it sits:
     * {@code https://clean/r/https://<token>@host/x.git} is printed whole, and a bare token is
     * exactly what a URL userinfo carries;</li>
     * <li>everything else - scp-like or plain text ({@link #schemelessCredential}), where a
     * {@code :} is what tells a login from a secret.</li>
     * </ul>
     *
     * @param text the text being walked
     * @param from the first index of the run
     * @param to the index the run stops before
     * @return {@code true} when the run carries a credential nothing would mask
     */
    private static boolean unmaskedRegionCarriesCredential(String text, int from, int to)
    {
        return urlUserinfoHere(text, from, to) || schemelessCredential(text, from, to);
    }

    /**
     * Whether some {@code scheme://} URL inside {@code text[from, to)} carries a userinfo.
     * <p>
     * Only reached for a region the redaction does not scan, so there is nothing to weigh: an
     * {@code @} before the authority ends is a credential that will be printed as it stands. The
     * authority ends where a URL's authority always ends - at {@code /}, {@code ?}, {@code #},
     * whitespace or the end of the run - and a {@code ://} with no scheme in front of it is not a
     * URL to the redaction, so it is not one here either.
     *
     * @param text the text being walked
     * @param from the first index of the run
     * @param to the index the run stops before
     * @return {@code true} when such a URL carries a userinfo
     */
    private static boolean urlUserinfoHere(String text, int from, int to)
    {
        // Two characters BACK, because a region can begin inside a separator: the URL before it
        // ends its authority at the first '/', and that slash can be the first one of a nested
        // '://'. Starting at 'from' would step over the marker in
        // 'https://https://<token>@host/x.git' and see nothing. Nothing earlier can be re-judged
        // this way - a region begins at least one character past its own URL's separator.
        int search = Math.max(0, from - (SCHEME_SEPARATOR.length() - 1));
        for (int marker = text.indexOf(SCHEME_SEPARATOR, search); marker >= 0 && marker < to;
            marker = text.indexOf(SCHEME_SEPARATOR, marker + SCHEME_SEPARATOR.length()))
        {
            if (!hasSchemeBefore(text, marker))
            {
                continue;
            }
            int authorityStart = marker + SCHEME_SEPARATOR.length();
            // The SAME judge and the SAME boundary the top level uses. The one thing this position
            // changes is a FACT, not a rule: the redaction never scans this URL, so the "would its
            // walk reach the '@'" half cannot save anything here.
            if (unmaskableAuthority(text, authorityStart, gitAuthorityEnd(text, authorityStart, to),
                false))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the userinfo of the URL at {@code separator} is git's documented SSH LOGIN rather
     * than a credential - the same question {@link #isPlainSshUser} answers for a whole token, asked
     * by index for a URL sitting inside other text.
     * <p>
     * It has to be asked here too, or the tool would judge one spelling by two rules: the input
     * guard accepts {@code ssh://git@host/repo.git} - it is the alternative the guide recommends -
     * while a refusal on every nested {@code @} would reject that very URL for standing in another
     * one's path. For http(s) any userinfo stays a credential, because that is where a token rides.
     *
     * @param text the text being walked
     * @param separator the index of this URL's {@value #SCHEME_SEPARATOR}
     * @param userinfoStart the first index after it
     * @param at the index of the {@code @} that closes the userinfo
     * @return {@code true} when this is a plain ssh user name
     */
    private static boolean isPlainSshLogin(String text, int separator, int userinfoStart, int at)
    {
        if (at <= userinfoStart || carriesPasswordMarker(text, userinfoStart, at))
        {
            return false;
        }
        int schemeStart = separator;
        while (schemeStart > 0 && isSchemeChar(text.charAt(schemeStart - 1)))
        {
            schemeStart--;
        }
        // Bounded before any copy: a scheme longer than the longest ssh spelling cannot be one, and
        // the run in front of a separator is untrusted text of any length.
        if (separator - schemeStart > LONGEST_SSH_SCHEME_CHARS)
        {
            return false;
        }
        return SSH_SCHEMES.contains(text.substring(schemeStart, separator).toLowerCase(Locale.ROOT));
    }

    /**
     * Whether {@code text[from, to)} - a run the redaction treats as plain text, not as a URL -
     * carries a credential. There it masks NOTHING, so the only question left is whether something
     * in it IS one.
     * <p>
     * The marker is the same one {@link #isPlainSshUser} already rules by on the input side: a
     * {@code :} (percent-encoded or not) between the {@code @} and the path separator in front of it.
     * That is what tells git's documented scp-like remote {@code git@github.com:owner/repo.git} - a
     * login, not a secret, and one the tool's own guide recommends - from
     * {@code user:s3 cr@example.com:path}, which git accepts just as readily and {@code remote -v}
     * prints verbatim because there is no {@code scheme://} for the redaction to find.
     * <p>
     * Whitespace deliberately does NOT end the candidate, where {@code /} and {@code \} do. A path
     * separator cannot occur inside a userinfo, so it really does start a new one - that is what
     * keeps a local remote such as {@code C:\repos\my@project} out of the refusal - while whitespace
     * INSIDE the candidate is the very thing that hides the rest of it from every scan the redaction
     * makes. Ending the run there would read {@code user:s3 cr@host} as the harmless {@code cr@host}.
     * <p>
     * A {@code :} with no {@code @} behind it is not judged at all: an scp-like remote and a Windows
     * path are both full of them, and it is the {@code @} that turns what precedes it into a
     * userinfo. What this cannot catch is the same thing nothing can - a secret that is not marked as
     * one, a bare token standing in for a login.
     * <p>
     * That last limit is also why the marker is not worth hardening against evasion. This asks what
     * a stored value IS, for the operator who parked a credential in it by accident; whoever can
     * WRITE the configuration can store the same secret unmarked ({@code ghp_token@host}), which no
     * predicate can tell from a login - so a spelling that dodges the {@code :} buys nothing the
     * unmarked one does not already give.
     *
     * @param text the text being walked
     * @param from the first index of the run
     * @param to the index the run stops before
     * @return {@code true} when the run carries a credential nothing would mask
     */
    private static boolean schemelessCredential(String text, int from, int to)
    {
        boolean password = false;
        for (int i = from; i < to; i++)
        {
            char c = text.charAt(i);
            if (c == '/' || c == '\\')
            {
                password = false;
            }
            else if (c == '@' && password)
            {
                return true;
            }
            else if (isPasswordMarkerAt(text, i, to))
            {
                password = true;
            }
        }
        return false;
    }

    /**
     * Refuses a command that would print or use a STORED remote this tool could not hand back safely
     * - one carrying a credential the output redaction cannot mask, or a raw control character it
     * would never remove ({@link #storedTextFlaw}).
     * <p>
     * Only the subcommands that can reach or print a remote are checked ({@link #REMOTE_SUBCOMMANDS});
     * everything else runs untouched, so a poisoned remote never blocks {@code log} or {@code status}.
     * The remotes are read from the {@link Repository} the call already holds - no {@code git config}
     * probe process is added - and both {@code remote.<name>.url} and {@code remote.<name>.pushurl}
     * are read as LISTS, because {@code url} is multi-valued and {@code remote -v} prints every value.
     * The subsection NAME is judged by the same predicate as those values
     * ({@link #storedTextFlaw}), because {@code remote -v} prints it too.
     * <p>
     * The configuration is re-read from DISK first ({@link #reloadFromDisk}): the repository object
     * is EGit's and outlives the call, and JGit refreshes its copy only when its snapshot notices a
     * change - which an in-place edit of the same size and mtime does not produce, while the native
     * git below re-reads the file anyway.
     * <p>
     * What {@code repo.getConfig()} covers is the MERGED configuration, base chain included: this
     * repository's config over the user config over the system config - and the user config is
     * itself a chain of git's two files, {@code ~/.gitconfig} over {@code $XDG_CONFIG_HOME/git/config}
     * (JGit's {@code SystemReader.openUserConfig} pairs them in a {@code UserConfigFile}; its own
     * {@code jgit/config} is a THIRD, JGit-only file, not a replacement for the XDG one). A remote
     * defined in any of them is enumerated here.
     * <p>
     * WHERE a remote URL is looked for, and where it is NOT - the list is git's own grammar, not a
     * guess, and what is missing from it is written down rather than left to be discovered:
     * <ul>
     * <li>READ: {@code remote.<name>.url} and {@code .pushurl} (both multi-valued), the subsection
     * NAME, the members of a remote GROUP ({@code [remotes] <group> = ...}), and git's legacy
     * {@code $GIT_COMMON_DIR/remotes/*} / {@code $GIT_COMMON_DIR/branches/*} files - measured: each
     * of those is printed verbatim by a command in {@link #REMOTE_SUBCOMMANDS}.</li>
     * <li>READ, and from the place git reads it rather than the place JGit does: inside a LINKED
     * worktree the configuration and both legacy directories live in the SHARED repository, which
     * JGit 6.8 cannot even name ({@link GitCommonDirectory}). Every source above is taken from
     * there, and the {@code <git dir>/config} JGit does read - which git ignores in a linked
     * worktree - is taken back out ({@link #inheritedChain}), so this check judges neither less nor
     * more than the command it is guarding.</li>
     * <li>NOT read: {@code remote.pushDefault} and {@code branch.<name>.remote} /
     * {@code .pushRemote}. They can hold a URL, but the only place git puts one is a transport
     * error, and there it strips the userinfo itself ({@code fatal: unable to access
     * 'https://example.com/r.git/'} - measured on git 2.35.1, the credential gone). Nothing to
     * leak, so nothing to refuse.</li>
     * <li>NOT read: {@code url.<base>.insteadOf} rewrites and conditional {@code [includeIf]}
     * sections, both below.</li>
     * </ul>
     * Two limits are deliberate and stated in the tool guide: a {@code url.<base>.insteadOf} or
     * {@code .pushInsteadOf} rewrite rule is NOT inspected - both rewrite the effective URL (the
     * second one for push only), and that URL is git's to compute - and of git's two include forms
     * JGit follows only the UNCONDITIONAL one: {@code Config} resolves an {@code [include] path}
     * entry through {@code FileBasedConfig.readIncludedConfig}, so remotes defined in such a file
     * ARE enumerated here, while a conditional {@code [includeIf "..."]} section is not evaluated at
     * all and a remote defined only there is invisible. Both remain covered by the best-effort
     * output redaction, not by this refusal.
     * <p>
     * Fails CLOSED: when the configuration cannot be read at all the command is refused with
     * {@link #CONFIG_UNREADABLE_REFUSAL}, and when a linked worktree's {@code commondir} pointer
     * cannot be resolved with {@link #commonDirRefusal}. Neither text embeds any file
     * content.
     * <p>
     * A limit worth stating, because it is not one this check can close: opening a linked worktree
     * as a JGit repository yields a BARE one (JGit derives the work tree from a configuration it
     * reads from the wrong place), and {@link #execute} needs a work tree before it gets here. So
     * on the versions this plug-in ships against, a linked worktree fails earlier with its own
     * error rather than reaching this check. The check is written for what git prints, not for what
     * the current opener happens to reach: the day a repository there opens with a work tree - a
     * newer JGit knows the common directory - the blindness would otherwise have shipped with it.
     *
     * @param repo the repository the command would run in (may be {@code null})
     * @param argv the command, with or without its leading {@code git} token (may be {@code null})
     * @return the refusal message, or {@code null} when the command may proceed
     */
    static String storedRemoteRefusal(Repository repo, List<String> argv)
    {
        if (repo == null || argv == null || argv.isEmpty())
        {
            return null;
        }
        // Accepts both spellings of the vector: parseCommand prepends 'git', while a caller that
        // already knows the subcommand passes it alone.
        String subcommand = argv.get(0);
        if ("git".equals(subcommand)) //$NON-NLS-1$
        {
            if (argv.size() < 2)
            {
                return null;
            }
            subcommand = argv.get(1);
        }
        if (!REMOTE_SUBCOMMANDS.contains(subcommand))
        {
            return null;
        }
        GitCommonDirectory common;
        try
        {
            common = GitCommonDirectory.of(repo.getDirectory());
        }
        catch (GitCommonDirectory.FaultException e)
        {
            // Its own refusal, not CONFIG_UNREADABLE_REFUSAL: the file at fault is not a
            // configuration file and the repair is a different one. It names THE fault this pointer
            // hit rather than every fault that exists - the exception carries it, so there is no
            // reason to hand back a list and make the operator work out which line applies to them.
            // That is also what keeps the guides honest: they can promise the refusal identifies the
            // fault because it does.
            Activator.logError(commonDirFailureLog(e.fault(), e), null);
            return commonDirRefusal(e.fault());
        }
        // NOSONAR fail closed: a commondir we cannot resolve hides the whole shared repository
        catch (RuntimeException e)
        {
            Activator.logError(commonDirFailureLog(null, e), null);
            return commonDirRefusal(null);
        }
        try
        {
            StoredConfig config = repo.getConfig();
            Config inherited = inheritedChain(repo, config, common);
            reloadFromDisk(inherited);
            Config effective = effectiveConfig(repo, inherited, common);
            for (String remote : effective.getSubsections(REMOTE_SECTION))
            {
                StoredRemoteFlaw flaw = remoteEntryFlaw(effective, REMOTE_SECTION, remote, remote);
                if (flaw != null)
                {
                    return unprintableRemoteRefusal(remote, flaw, RemoteSource.CONFIG);
                }
            }
            // git's other spelling of the same thing: '[remote.origin]' with a dot instead of a
            // subsection. Measured - native git prints such a remote in 'remote -v' like any
            // other, while JGit reports it as a SECTION named 'remote.origin' and
            // getSubsections("remote") returns nothing at all, so the walk above cannot see it.
            // Judged by the same predicate, so the two spellings cannot drift apart.
            for (String section : effective.getSections())
            {
                if (!section.regionMatches(true, 0, DOTTED_REMOTE_PREFIX, 0,
                    DOTTED_REMOTE_PREFIX.length()))
                {
                    continue;
                }
                String dotted = section.substring(DOTTED_REMOTE_PREFIX.length());
                StoredRemoteFlaw flaw = remoteEntryFlaw(effective, section, null, dotted);
                if (flaw != null)
                {
                    return unprintableRemoteRefusal(dotted, flaw, RemoteSource.CONFIG);
                }
            }
            // A remote GROUP: 'git fetch <group>' and 'git remote update' print 'Fetching <value>'
            // for each entry, and the value is a URL git never had a [remote] subsection for.
            // RECURSIVE: a group declared in an inherited configuration - or in the
            // config.worktree layer put underneath - is read by git all the same, and the
            // two-argument getNames() would stop at the top link.
            for (String group : effective.getNames(REMOTE_GROUP_SECTION, null, true))
            {
                for (String member : effective.getStringList(REMOTE_GROUP_SECTION, null, group))
                {
                    StoredRemoteFlaw flaw = storedTextFlaw(member);
                    if (flaw != null)
                    {
                        return unprintableRemoteRefusal(group, flaw, RemoteSource.GROUP);
                    }
                }
            }
            String legacy = legacyRemoteRefusal(common.directory());
            if (legacy != null)
            {
                return legacy;
            }
        }
        // NOSONAR fail closed: a configuration that cannot be read cannot be shown to be safe
        catch (IOException | ConfigInvalidException | RuntimeException e)
        {
            // The re-read below throws these two CHECKED; a lazy reload inside JGit wraps the same
            // pair in an unchecked exception. The THROWABLE is deliberately not handed on: its
            // message can quote the configuration (see configReadFailureLog), and the EDT error log
            // is permanent - writing it there would move the leak rather than close it.
            Activator.logError(configReadFailureLog(e), null);
            return CONFIG_UNREADABLE_REFUSAL;
        }
        return null;
    }

    /**
     * Judges git's LEGACY per-remote files, {@code $GIT_COMMON_DIR/remotes/*} and
     * {@code $GIT_COMMON_DIR/branches/*}, which hold a URL and are not configuration at all.
     * <p>
     * The COMMON directory, not the git directory, and the distinction is not pedantry: in a linked
     * worktree those two are different places, and git reads only the first. Measured on git 2.35.1
     * from inside such a worktree - a legacy file in the SHARED directory is printed by
     * {@code git remote get-url} verbatim, credential and all, while the same file in the worktree's
     * own git directory answers {@code No such remote}. Reading both would therefore refuse a
     * repository over a file git never looks at, which is the more expensive mistake of the two
     * (see {@link GitCommonDirectory}).
     * <p>
     * They are still live: {@code git remote get-url <name>} and {@code git remote show -n} print
     * what stands in them, verbatim - measured, credential and all - and JGit's configuration never
     * mentions them. A {@code remotes/} file is judged line by line; a {@code branches/} file holds
     * ONE record and only that one is judged, trimmed at both ends, because that is all git reads
     * from it (measured - a credential on a second line is printed by nothing). Only as much of
     * each format is honoured as it takes to find the value: a {@code remotes/} file carries {@code URL:} / {@code Push:} / {@code Pull:}
     * lines, a {@code branches/} file a bare URL. The key prefix HAS to come off - it ends in a
     * colon, and a colon in front of an {@code @} is exactly what marks a password, so judging the
     * raw line would refuse every legacy file ever written. The prefix is recognised by the KEY,
     * anchored at the start of the line and case-sensitively, with any run of indent after the
     * colon - or none at all: {@code URL:git@github.com:acme/repo.git} is an ordinary, healthy line
     * and demanding a space after the colon left the key on it, whose colon then read as the
     * password marker in front of the {@code @} and refused a working repository. A bare
     * {@code https://...} line matches no key ({@code https:} is not one of the three), so it keeps
     * its scheme and is judged as the URL it is rather than as plain text.
     * <p>
     * Bounded on both sides: at most {@value #MAX_LEGACY_REMOTE_FILES} files per directory and
     * {@value #MAX_LEGACY_REMOTE_BYTES} bytes each, because both are untrusted content in a
     * repository that may have been produced by someone else. Anything larger is refused rather
     * than read - it cannot be shown to be safe, and no genuine file of either kind is that big.
     *
     * @param commonDirectory where the SHARED part of the repository lives
     *            ({@link GitCommonDirectory#directory()}); may be {@code null}
     * @return the refusal message, or {@code null} when these files hold nothing un-printable
     * @throws IOException when a file cannot be read
     */
    private static String legacyRemoteRefusal(File commonDirectory) throws IOException
    {
        if (commonDirectory == null)
        {
            return null;
        }
        // KNOWN OVER-REFUSAL, measured and deliberately still here. git resolves a remote name as
        // configuration, then remotes/<name>, then branches/<name>, stopping at the first source
        // that answers (remote.c, remote_get_1): a clean 'origin' in the configuration makes
        // 'git remote get-url origin' print the configured URL while a credential in
        // remotes/origin or branches/origin is printed by nothing, and a valid remotes/x shadows
        // branches/x. This scan judges them all, so a stale legacy file under a name the
        // configuration has taken over refuses commands git would have run.
        //
        // The obvious repair - skip a name a higher-precedence source answers - was written and
        // withdrawn, because it turned this into the opposite defect: JGit's merged chain carries
        // a jgit/config that native git never reads (a clean remote there would shadow a REAL
        // legacy credential), git lower-cases the deprecated dotted [remote.X] where JGit keeps the
        // spelling, and a name must count as answered only once its source is shown to be
        // OPENABLE - a remotes/<name> directory does not shadow a reachable branches/<name>.
        // Getting that right means resolving sources the way git resolves them, with source
        // identity and answered/fell-through state, not adding a skip condition to a flat scan.
        // Tracked separately rather than half-done here.
        for (String directory : LEGACY_REMOTE_DIRECTORIES)
        {
            File parent = new File(commonDirectory, directory);
            if (!parent.isDirectory())
            {
                continue;
            }
            // Streamed, not listed: listFiles() builds one File per entry BEFORE anything can
            // look at how many there are, so a directory stuffed with entries would be paid for
            // in full just to find out it is over the bound. The stream stops at the bound.
            int seen = 0;
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(parent.toPath()))
            {
                for (Path entry : entries)
                {
                    if (++seen > MAX_LEGACY_REMOTE_FILES)
                    {
                        return unprintableRemoteRefusal(directory,
                            StoredRemoteFlaw.UNMASKABLE_CREDENTIAL, RemoteSource.LEGACY_FILE);
                    }
                    String refusal = legacyFileRefusal(entry.toFile(), directory);
                    if (refusal != null)
                    {
                        return refusal;
                    }
                }
            }
        }
        return null;
    }

    /**
     * Judges one legacy remote file - its NAME, which {@code git remote} lists, and its CONTENT,
     * which {@code git remote get-url} prints.
     *
     * @param file the file to judge
     * @return the refusal message, or {@code null}
     * @throws IOException when the file cannot be read
     */
    private static String legacyFileRefusal(File file, String directory) throws IOException
    {
        if (!file.isFile())
        {
            return null;
        }
        StoredRemoteFlaw nameFlaw = storedTextFlaw(file.getName());
        if (nameFlaw != null)
        {
            return unprintableRemoteRefusal(file.getName(), nameFlaw, RemoteSource.LEGACY_FILE);
        }
        if (file.length() > MAX_LEGACY_REMOTE_BYTES)
        {
            return unprintableRemoteRefusal(file.getName(),
                StoredRemoteFlaw.UNMASKABLE_CREDENTIAL, RemoteSource.LEGACY_FILE);
        }
        String content = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        // A branches/ file holds ONE record, and git reads only that one - measured: with a second
        // line carrying a credential, 'git remote get-url' and 'git remote show -n' both print the
        // first URL and the second appears nowhere. Judging the tail would refuse every remote
        // command of a repository over text no command can reach, which is the more expensive
        // mistake. A remotes/ file is different: its URL:/Push:/Pull: lines are all live, so it is
        // read whole.
        String[] lines = content.split("\n"); //$NON-NLS-1$
        int judged = LEGACY_BRANCHES_DIRECTORY.equals(directory) ? Math.min(1, lines.length)
            : lines.length;
        for (int at = 0; at < judged; at++)
        {
            String line = lines[at];
            for (String value : legacyValuesOf(line, directory))
            {
                StoredRemoteFlaw flaw = storedTextFlaw(value);
                if (flaw != null)
                {
                    return unprintableRemoteRefusal(file.getName(), flaw, RemoteSource.LEGACY_FILE);
                }
            }
        }
        return null;
    }

    /**
     * Trims a {@code branches/} record the way git trims it - both ends, over git's own whitespace
     * set.
     * <p>
     * Deliberately not {@link String#trim}: that removes every character up to {@code U+0020}, and
     * the vertical tab and form feed were measured NOT to be whitespace to git here (see
     * {@link #isLegacyIndent}). Removing them would delete exactly the control bytes this check
     * refuses on.
     *
     * @param value the record, without its line terminator
     * @return it with git's whitespace removed from both ends
     */
    private static String trimLegacyRecord(String value)
    {
        int from = 0;
        int to = value.length();
        while (from < to && isLegacyWhitespace(value.charAt(from)))
        {
            from++;
        }
        while (to > from && isLegacyWhitespace(value.charAt(to - 1)))
        {
            to--;
        }
        return value.substring(from, to);
    }

    /** The characters git strips around a legacy record - measured, one byte at a time. */
    private static boolean isLegacyWhitespace(char c)
    {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n';
    }

    /**
     * Whether git treats this character as INDENT after a legacy key - measured, one byte at a
     * time, because "whitespace" is not the same set here as anywhere else.
     * <p>
     * Consumed by git (the value comes back clean): space, tab, runs and mixtures of the two, and a
     * carriage return. NOT consumed: vertical tab and form feed - {@code URL:<VT>https://host/r.git}
     * comes back out of {@code git remote get-url} with the byte still on it. Treating those two as
     * indent would delete exactly the control byte this check refuses on, and hand the caller a
     * value git prints with it. So they are left where they are and judged.
     *
     * @param c the character after the key
     * @return {@code true} when git would skip it
     */
    private static boolean isLegacyIndent(char c)
    {
        return c == ' ' || c == '\t' || c == '\r';
    }

    /**
     * The value(s) of one line of a legacy remote file - everything on it that git will use as an
     * address or a ref, each piece judged on its own.
     * <p>
     * The KEY comes off first: {@code URL: } / {@code Push: } / {@code Pull: } in a
     * {@code remotes/} file. It has to, because it ends in a colon, and a colon in front of an
     * {@code @} is exactly what marks a password - the raw line would refuse every legacy file ever
     * written. The key is recognised by NAME, anchored at the start of the line and case-sensitively
     * - one of exactly three - with any run of indent after the colon, or none at all. A space is
     * NOT required, and demanding one was the bug: it left the key on the perfectly ordinary
     * {@code URL:git@github.com:acme/repo.git} and refused a healthy repository. A bare
     * {@code https://host/r.git} line survives on the other half of the same rule - {@code https:}
     * is not one of the three names - so it is still judged as the URL it is.
     * <p>
     * A {@code branches/} file then splits at {@code #}. There that character is NOT a URL
     * fragment: the documented format is {@code <url>#<head>}, and git turns the tail into a REF -
     * measured, {@code https://example.com/r.git#sec:ret@x} produced
     * {@code fatal: invalid refspec 'refs/heads/sec:ret@x:refs/heads/bh'}, the text printed as a
     * refspec with nothing masked. Judging it as a fragment would hand it to the redaction, which
     * never sees a URL there at all. This is not the query/fragment boundary of a URL - that one is
     * about a fragment the redaction DOES mask, and it stays where it is.
     * <p>
     * Nothing is trimmed beyond the line terminator IN A {@code remotes/} FILE. {@link String#trim}
     * removes every character up to {@code U+0020}, so it would eat exactly the control bytes this
     * check exists to catch, before {@link #storedTextFlaw} ever saw them; a lone trailing
     * {@code \r} is dropped because that is a line ending, not content.
     * <p>
     * A {@code branches/} record IS trimmed at both ends, over git's own set and not
     * {@link String#trim}'s - see {@link #trimLegacyRecord}. Measured: git ignores a file whose
     * record trims to nothing, and strips spaces, tabs and CRs around a healthy URL, so judging
     * that padding refused a repository over bytes no command prints.
     *
     * @param line one line of the file, terminator included
     * @param directory which legacy directory the file came from
     * @return the pieces to judge
     */
    private static List<String> legacyValuesOf(String line, String directory)
    {
        String value = line.endsWith("\r") ? line.substring(0, line.length() - 1) : line; //$NON-NLS-1$
        // ONLY for remotes/, whose format is 'key: value'. A branches/ file has no keys at all - its
        // line IS the value - so taking a prefix off there removes text git prints, and worse: the
        // thing removed ends in a colon, which is the password marker itself. 'user: sec ret@host'
        // in a branches/ file would lose the very ':' that condemns it and be waved through, while
        // 'git remote get-url' printed it whole. Two formats, two readings.
        if (LEGACY_REMOTES_DIRECTORY.equals(directory))
        {
            // Exactly git's own reading, measured rather than guessed: the line has to BEGIN with
            // one of three keys, case and all, and any run of SPACE, TAB or CR after the colon - or
            // none at all - is indent, not value. Not "whitespace": vertical tab and form feed were
            // measured NOT to be consumed by git (see isLegacyIndent), and treating them as indent
            // would delete the very control byte this check refuses on. Demanding a single space
            // instead ('URL: ' only) left the key
            // on an ordinary 'URL:git@github.com:acme/repo.git', and the colon of that key then
            // read as the password marker in front of the '@' - a REFUSAL on a healthy repository,
            // which is worse than a missed leak: a leak leaves things as they were, a false refusal
            // breaks what worked.
            int after = -1;
            for (String key : LEGACY_REMOTE_KEYS)
            {
                if (value.startsWith(key))
                {
                    after = key.length();
                    break;
                }
            }
            if (after < 0)
            {
                // git recognises nothing else here - 'url:' in lower case, an indented key and
                // 'URL :' were all measured to yield no address at all - so it prints nothing from
                // such a line, and judging it would only invent refusals.
                return List.of();
            }
            while (after < value.length() && isLegacyIndent(value.charAt(after)))
            {
                after++;
            }
            value = value.substring(after);
        }
        if (LEGACY_BRANCHES_DIRECTORY.equals(directory))
        {
            // git TRIMS this record, both ends - measured: a file holding one TAB gives
            // 'No such remote' (trimmed to nothing, the file ignored), and spaces, tabs or CRs
            // around a healthy URL come back off it. Judging the untrimmed text refused a working
            // repository over padding git never looks at. The set is git's own - space, tab, CR,
            // LF - and NOT String.trim(), which would also eat the vertical tab and form feed that
            // isLegacyIndent was measured to leave in place.
            value = trimLegacyRecord(value);
        }
        int head = LEGACY_BRANCHES_DIRECTORY.equals(directory) ? value.indexOf('#') : -1;
        return head < 0 ? List.of(value)
            : List.of(value.substring(0, head), value.substring(head + 1));
    }

    /**
     * Re-reads the configuration from DISK before anything is judged, rather than trusting the copy
     * JGit is holding.
     * <p>
     * The {@link Repository} is not ours and outlives the call - EGit hands out a cached,
     * reference-counted instance - and {@code getConfig()} refreshes only what JGit's
     * {@code FileSnapshot} NOTICES: a changed size, file key, or mtime. An in-place edit that keeps
     * all three is invisible to it, while the native {@code git} started below re-reads the file
     * regardless. The check would then judge yesterday's clean remote and {@code remote -v} would
     * print today's credential. Reading from disk here costs a few small file reads on the four
     * remote-reaching subcommands and removes that heuristic from the answer altogether.
     * <p>
     * The whole base chain is walked, because a remote can be inherited (repository - user -
     * system). THREE limits are real, and none of them is papered over:
     * <ul>
     * <li>{@code ~/.gitconfig} is held by JGit in a {@code UserConfigFile}, whose {@code load()}
     * OVERRIDE re-reads only when {@code isOutdated()} says so - a forced reload of that one link is
     * not reachable through the public API, so there it stays JGit's own detection. The
     * repository's own {@code .git/config}, the XDG file behind {@code ~/.gitconfig} and the system
     * file are plain {@code FileBasedConfig}s and are re-read unconditionally.</li>
     * <li>An {@code [include]}d file is re-read only when the file that INCLUDES it changed:
     * {@code load()} hashes the bytes it just read and skips the parse when the hash is what it
     * parsed last time, and an include is followed from inside that parse. Editing only the
     * included file therefore stays invisible here, exactly as it is to {@code isOutdated()}, which
     * keeps no snapshot for it either.</li>
     * <li>Nothing here closes the gap between this read and git's own: the configuration can be
     * rewritten after the check and before the process starts. No check-then-run can close that, and
     * the guide says so instead of implying otherwise.</li>
     * </ul>
     * That same hash check is why re-reading the SHARED user and system objects is safe to do on
     * every call: when the bytes on disk are unchanged - the ordinary case - nothing is re-parsed
     * and no in-memory state is replaced, so an unsaved change another part of the IDE is holding
     * survives. When the bytes DID change, the state is replaced - but then JGit's own
     * {@code isOutdated()} would have replaced it on the next read anyway.
     *
     * @param config the configuration to refresh, base chain included
     * @throws IOException when a configuration file cannot be read
     * @throws ConfigInvalidException when one cannot be parsed
     */
    private static void reloadFromDisk(Config config) throws IOException, ConfigInvalidException
    {
        for (Config link = config; link != null; link = link.getBaseConfig())
        {
            if (link instanceof FileBasedConfig)
            {
                ((FileBasedConfig)link).load();
            }
        }
    }

    /**
     * The inherited configuration to judge ON TOP OF - JGit's chain, minus the ONE link git does not
     * read in a linked worktree.
     * <p>
     * In the ordinary linked layout JGit's top link is {@code <git dir>/config}, which git ignores:
     * it reads the shared {@code <common dir>/config} instead ({@code rev-parse --git-path config}
     * resolves there, measured). Dropping the link and adding the shared file back is therefore the
     * same file in the one case where the two are the same directory - a {@code commondir} whose
     * content strips to nothing resolves back to the git directory - and the right file in every
     * other case. Either way the layer that ends up in the chain is the one git reads. Leaving that link in the chain would not be harmless-because-empty
     * - "it is empty" is an observation, not an invariant, and the chain does not merge the way a
     * single file does: {@link Config#getSubsections} and {@link Config#getSections} UNION every
     * link, and {@link Config#getStringList} CONCATENATES the base's values with the layer's own
     * (read from JGit's sources, not assumed). So an entry in a file git never opens would be
     * enumerated and could not be shadowed by a clean value above it - a refusal on a healthy
     * repository, the expensive direction.
     * <p>
     * The link is dropped ONLY when it can be IDENTIFIED, and identified by the very expression
     * {@code FileRepository} built it from ({@code getFS().resolve(getDirectory(), "config")}), so
     * on the shapes this plug-in is given the two {@link File}s are the same path by construction.
     * Anything else - a repository whose configuration is not a {@link FileBasedConfig}, or whose
     * top link is some other file - keeps the whole chain, unchanged. That is deliberately not
     * defensive noise:
     * <ul>
     * <li>a blind {@code getBaseConfig()} would, on an unexpected shape, drop the USER configuration
     * and stop judging remotes inherited from it - the same blindness this whole change removes;</li>
     * <li>and it is what keeps a future JGit right without a version check. JGit 7.1 gained
     * {@code Repository.getCommonDirectory()}; there the top link is no longer
     * {@code <git dir>/config}, the test simply fails, nothing is dropped, and the shared layer
     * added below becomes a duplicate - which a predicate that unions and concatenates VALUES
     * cannot be changed by.</li>
     * </ul>
     * Nothing here mutates {@code config}: the repository is EGit's, shared with
     * {@code list_git_branches} and the branch tools, and a check has no business changing what they
     * read. {@link Config#getBaseConfig()} is a plain accessor, and every layer built on top of it
     * is a fresh object private to this call.
     *
     * @param repo the repository the command would run in
     * @param config the merged configuration JGit hands out for it
     * @param common where the shared part of the repository lives
     * @return the configuration chain to build the judgement on
     */
    static Config inheritedChain(Repository repo, StoredConfig config, GitCommonDirectory common)
    {
        File gitDir = repo.getDirectory();
        if (!common.linked() || gitDir == null || !(config instanceof FileBasedConfig))
        {
            return config;
        }
        Config base = config.getBaseConfig();
        File ignored = repo.getFS().resolve(gitDir, REPOSITORY_CONFIG_FILE);
        return base != null && ignored.equals(((FileBasedConfig)config).getFile()) ? base : config;
    }

    /**
     * Adds the SHARED configuration of a linked worktree, and the PER-WORKTREE configuration on top
     * when the repository has it switched on, because JGit does neither - and a remote can live in
     * either and nowhere else.
     * <p>
     * <b>The shared file.</b> In a linked worktree git reads {@code <common dir>/config} as the
     * repository's configuration and never touches the {@code <git dir>/config} JGit reads
     * ({@link #inheritedChain} takes that one out). JGit 6.8 knows nothing about any of it, so
     * without this layer a remote declared in the shared configuration - which is where every remote
     * of every ordinary clone lives - is invisible here while {@code remote -v} prints it.
     * <p>
     * With {@code extensions.worktreeConfig = true} git reads {@code <git dir>/config.worktree}
     * after {@code config} ({@code git rev-parse --git-path config.worktree} resolves it, and for a
     * linked worktree that git dir is the {@code .git/worktrees/<name>} directory JGit already
     * hands back). JGit 6.8 knows nothing about the file: neither {@code config.worktree} nor
     * {@code worktreeConfig} occurs anywhere in its jar, and a live repository carrying the
     * extension opens fine while {@code getConfig().getSubsections("remote")} lists only what
     * {@code .git/config} declares. So {@code remote -v} would print a remote this check never saw.
     * <p>
     * Layered as a BASE-chained {@link FileBasedConfig}, which is how git reads it too: a remote
     * declared only there is enumerated. What happens to one declared in BOTH is not the scalar
     * override it looks like, and the difference matters here: {@link Config#getStringList} - which
     * is what a multi-valued {@code url} is read through - CONCATENATES the base's values with the
     * layer's own, so both are judged and a clean worktree value cannot hide an inherited poisoned
     * one. That is the direction this check wants; it is recorded because the opposite was assumed
     * once. Built fresh on every call, so it needs no place in {@link #reloadFromDisk} - a new
     * object has no cached content to go stale.
     * <p>
     * The switch is read from the SHARED file, never from the merged chain, and NOT gated on
     * {@code core.repositoryformatversion}. All three halves are what git was measured doing
     * (2.35.1), not what its documentation suggests:
     * <ul>
     * <li>the switch and the FILE it switches on live in different places in a linked worktree:
     * {@code extensions.worktreeConfig} in the SHARED config, {@code config.worktree} in the
     * worktree's own git directory. Measured - with the switch in the shared config and the remote
     * in the worktree's {@code config.worktree}, {@code remote -v} prints it from the linked
     * worktree and NOT from the main one. Reading the switch from {@code <git dir>/config} there
     * would find nothing and silently disable this whole layer;</li>
     * </ul>
     * and, unchanged from before:
     * <ul>
     * <li>with the switch only in a user's {@code ~/.gitconfig} - via {@code GIT_CONFIG_GLOBAL} -
     * {@code git remote -v} prints NOTHING from {@code config.worktree}. So an inherited one must
     * turn nothing on here either, or a stale file git ignores would take a repository off the
     * air;</li>
     * <li>with the switch in {@code .git/config} and {@code repositoryformatversion = 0} - the
     * default every ordinary repository carries - git prints the remote from
     * {@code config.worktree} all the same. A version gate here would therefore not be a second
     * belt but a hole: exactly the entries git reads and we would not.</li>
     * </ul>
     * The asymmetry is deliberate. Widening what is INSPECTED can only add refusals, which is the
     * safe direction; narrowing the condition that switches the file on is what keeps a stale
     * entry elsewhere from refusing a healthy repository.
     * <p>
     * The order this produces is git's own: {@code config.worktree} over the shared {@code config}
     * over the user's over the system's. Nothing here writes to the repository - every layer is a
     * fresh {@link FileBasedConfig} private to this call, so the instance EGit shares with
     * {@code list_git_branches} and the branch tools is left exactly as it was found.
     * <p>
     * Package-visible so a test can drive it with a base chain of its own: what it must NOT do -
     * lose the inherited configuration while adding the shared one - is invisible to any fixture
     * built out of files, because a test cannot plant a remote in the machine's {@code ~/.gitconfig}.
     *
     * @param repo the repository the command would run in
     * @param inherited the configuration chain to build on ({@link #inheritedChain})
     * @param common where the shared part of the repository lives
     * @return the configuration to judge - {@code inherited} itself for an ordinary clone with the
     *         extension off
     * @throws IOException when a configuration file cannot be read
     * @throws ConfigInvalidException when one cannot be parsed
     */
    static Config effectiveConfig(Repository repo, Config inherited, GitCommonDirectory common)
        throws IOException, ConfigInvalidException
    {
        File gitDir = repo.getDirectory();
        if (gitDir == null)
        {
            return inherited;
        }
        File sharedConfigFile = new File(common.directory(), REPOSITORY_CONFIG_FILE);
        Config effective = inherited;
        if (common.linked())
        {
            FileBasedConfig shared = new FileBasedConfig(inherited, sharedConfigFile, repo.getFS());
            // A missing file is not an error: load() clears and the layer simply adds nothing.
            shared.load();
            effective = shared;
        }
        if (!worktreeConfigSwitchedOn(sharedConfigFile))
        {
            return effective;
        }
        FileBasedConfig worktree =
            new FileBasedConfig(effective, new File(gitDir, WORKTREE_CONFIG_FILE), repo.getFS());
        // A missing file is not an error here: load() clears and the layer simply adds nothing.
        worktree.load();
        return worktree;
    }

    /**
     * The EDT-log line for the fail-closed path: what failed, and the exception TYPES behind it -
     * never their messages.
     * <p>
     * This path is reached exactly when the configuration file may hold a credential, and a JGit
     * configuration error can quote it, so passing the throwable to a permanent log would move the
     * leak from the response into the EDT error log instead of closing it. The rendering - and the
     * reason for it - lives in {@link GitFailureLog#typesOnly}, shared with the repository-opening
     * failure in {@link GitRepositoryResolver}, which reaches JGit's parser the same way.
     *
     * @param failure the exception the configuration read threw (may be {@code null})
     * @return the message to log; it embeds no configuration content
     */
    static String configReadFailureLog(Throwable failure)
    {
        return GitFailureLog.typesOnly(
            "git: reading the repository config to check stored remotes failed", failure); //$NON-NLS-1$
    }

    /**
     * The refusal for an unusable {@code commondir}, naming THE fault this pointer hit.
     * <p>
     * It names one fault rather than listing every fault that exists, and that is the whole point.
     * The earlier version pasted in every reason and left the operator to work out
     * which line was about their repository - which is also how the list ended up duplicated in two
     * guides, a constant's javadoc and a test, and drifted out of step three review rounds running.
     * The exception carries the fault; there was never a reason to enumerate.
     * <p>
     * Nothing here quotes the file: {@link GitCommonDirectory.Fault#reason()} is fixed text that
     * describes the FILE, never its content.
     *
     * Package-visible so the {@code null} branch is reachable from a test: it fires only on an
     * unchecked failure of the resolution itself, which a fixture cannot provoke, and it is exactly
     * the branch that must NOT borrow the confident head above.
     *
     * @param fault which way the pointer is unusable, or {@code null} when it failed in a way
     *            {@link GitCommonDirectory} does not classify (an unchecked failure)
     * @return the refusal
     */
    static String commonDirRefusal(GitCommonDirectory.Fault fault)
    {
        if (fault == null)
        {
            // Nothing has been established here - not even that this IS a linked worktree, because
            // the failure can come from the very call that would have told us. So this branch says
            // only what it knows, and does not borrow the head above, which asserts both.
            return UNEXAMINED_REPOSITORY_REFUSAL_HEAD
                + "The failure is of a kind this tool does not classify. " //$NON-NLS-1$
                + COMMON_DIR_UNREADABLE_REFUSAL_TAIL;
        }
        // No claim about git, on purpose and after measuring. This sentence used to name a side -
        // "this tool's limit" or "git fails too" - and five of the eleven were wrong against a real
        // git. The decisive one shows the claim was unfixable rather than merely wrong: '\shared'
        // in a commondir kills git on Windows and is an ordinary relative path on POSIX, so no
        // constant could be right on both. What this refusal reports is what this code did.
        String what = "The fault: " + fault.reason() + ". This tool refused rather than run " //$NON-NLS-1$ //$NON-NLS-2$
            + "blind; whether native git can use this repository is not something it determines - " //$NON-NLS-1$
            + "check that in a terminal. "; //$NON-NLS-1$
        if (!fault.confirmed())
        {
            // Nothing established: not that this is a linked worktree, not that it has a commondir.
            return UNEXAMINED_REPOSITORY_REFUSAL_HEAD + what + LAYOUT_REPAIR_TAIL;
        }
        if (fault == GitCommonDirectory.Fault.NOT_A_DIRECTORY)
        {
            // The pointer may be right and the target gone - a dangling link resolves to nothing
            // here just as a wrong path does. Telling the operator to repair the file would send
            // them to edit something that may be perfectly correct.
            return COMMON_DIR_UNREADABLE_REFUSAL_HEAD + what + MISSING_TARGET_REPAIR_TAIL;
        }
        if (fault == GitCommonDirectory.Fault.TARGET_UNREADABLE)
        {
            // The POINTER may be flawless here - one line, the right path - and what it names is
            // what could not be examined. Telling the operator to repair the file would send them
            // to edit something that is already correct, which is the retry loop repairClause holds
            // every other refusal in this tool to.
            return COMMON_DIR_UNREADABLE_REFUSAL_HEAD + what + TARGET_REPAIR_TAIL;
        }
        return COMMON_DIR_UNREADABLE_REFUSAL_HEAD + what + COMMON_DIR_UNREADABLE_REFUSAL_TAIL;
    }

    /**
     * Whether the SHARED configuration file itself switches the per-worktree file on.
     * <p>
     * Read WITHOUT following {@code [include]}, which is what git does - and the difference is not
     * theoretical. Measured on git 2.35.1 with the switch in an included file:
     * {@code git config --get extensions.worktreeConfig} answers {@code true}, and
     * {@code git remote -v} prints NOTHING from {@code config.worktree}; with the same switch
     * written directly in {@code .git/config}, {@code remote -v} prints it. The only difference is
     * where the switch sits, so an included one arms nothing.
     * <p>
     * A {@link FileBasedConfig} follows includes, so using one here armed the per-worktree file
     * where git leaves it alone, and a stale {@code config.worktree} then took every protected
     * command off a repository git considers clean. A plain {@link Config} parsed from the file's
     * own text does not follow includes - {@code readIncludedConfig} is the hook
     * {@code FileBasedConfig} overrides and the base class does not.
     *
     * @param sharedConfigFile the shared configuration file
     * @return {@code true} when that FILE turns the extension on
     * @throws IOException when it cannot be read
     * @throws ConfigInvalidException when it cannot be parsed
     */
    private static boolean worktreeConfigSwitchedOn(File sharedConfigFile)
        throws IOException, ConfigInvalidException
    {
        if (!sharedConfigFile.isFile())
        {
            return false;
        }
        String text = new String(Files.readAllBytes(sharedConfigFile.toPath()),
            StandardCharsets.UTF_8);
        // A UTF-8 BOM is accepted by git and stripped by FileBasedConfig.load(); a plain Config
        // parsed from raw text would choke on it before the first section and turn a perfectly
        // valid configuration into the unreadable-config refusal.
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF')
        {
            text = text.substring(1);
        }
        Config own = new Config();
        own.fromText(text);
        return own.getBoolean(EXTENSIONS_SECTION, WORKTREE_CONFIG_KEY, false);
    }

    /**
     * The EDT-log line for a git directory that could not be resolved - types only, for the same
     * reason as {@link #configReadFailureLog}.
     * <p>
     * The reason is narrower here but not absent: the exception's message carries the path this
     * pointer names, which is repository content and travels into a permanent log. There is no gain
     * in writing it there when the refusal already tells the caller which file to repair.
     * <p>
     * The HEAD is chosen the way the refusal's is, and for the same reason. It used to say
     * "resolving the linked worktree's commondir" unconditionally, which is false for a failure
     * that happened before anything established there was a linked worktree or a {@code commondir}
     * at all. A permanent log is the worst place to leave an assertion nobody checked: it outlives
     * the response that was carefully corrected not to make it.
     *
     * @param fault which way the resolution failed, or {@code null} when it was not classified
     * @param failure the exception the resolution threw (may be {@code null})
     * @return the message to log; it embeds no file content
     */
    static String commonDirFailureLog(GitCommonDirectory.Fault fault, Throwable failure)
    {
        String what = fault != null && fault.confirmed()
            ? "git: resolving the linked worktree's commondir to check stored remotes failed" //$NON-NLS-1$
            : "git: reading a repository's git-directory layout to check stored remotes failed"; //$NON-NLS-1$
        return GitFailureLog.typesOnly(what, failure);
    }

    /**
     * What makes one remote entry unsafe to print - judged over its NAME and over every URL stored
     * for it, by the one predicate {@link #storedTextFlaw}.
     * <p>
     * The name is judged like the values because git PRINTS it: a subsection name is free
     * configuration text, so {@code [remote "user:s3 cr@example.com"]} is a legal entry and
     * {@code remote -v} puts that name in the output beside a perfectly clean {@code url} - where
     * {@link #redactCredentialUrls} has exactly the blind spot it has on a value. Judging the values
     * alone would build no refusal at all for such an entry. The one difference is a consequence of
     * that predicate rather than a rule of its own: a {@code url} value is a single URL, a name is
     * free text that may merely CONTAIN one anywhere in it, and the walk covers both.
     * <p>
     * An everyday name reaches neither half: {@code origin} - or a Cyrillic one - has no {@code @}
     * at all, and a credential-shaped name the redaction DOES mask correctly is left alone too. This
     * refusal exists for what cannot be masked, not for every {@code @}.
     * <p>
     * The CREDENTIAL flaw outranks a control character found elsewhere in the same entry, so the
     * message names the more specific of the two; see {@link #storedTextFlaw}.
     *
     * @param config the repository configuration
     * @param remote the remote's subsection name
     * @return the flaw, or {@code null} when the entry may be printed
     */
    private static StoredRemoteFlaw remoteEntryFlaw(Config config, String section, String subsection,
        String name)
    {
        StoredRemoteFlaw flaw = storedTextFlaw(name);
        if (flaw == StoredRemoteFlaw.UNMASKABLE_CREDENTIAL)
        {
            return flaw;
        }
        for (String key : REMOTE_URL_KEYS)
        {
            for (String url : config.getStringList(section, subsection, key))
            {
                StoredRemoteFlaw urlFlaw = storedTextFlaw(url);
                if (urlFlaw == StoredRemoteFlaw.UNMASKABLE_CREDENTIAL)
                {
                    return urlFlaw;
                }
                if (flaw == null)
                {
                    flaw = urlFlaw;
                }
            }
        }
        return flaw;
    }

    /**
     * The refusal text for a remote this tool may not let git print.
     * <p>
     * The opening clause names WHICH of the two flaws fired ({@link StoredRemoteFlaw}) and the rest
     * of the message is shared: the repair is the same either way - the entry has to go - and an
     * unattended caller needs to know what to look for in a file whose content this message
     * deliberately never echoes.
     * <p>
     * Names the remote and the fix, and NOTHING else: no URL, no host, no configuration value. The
     * message travels back to the client, into the model's context and into the request history, so
     * echoing any part of the offending value would leak exactly what the refusal exists to protect.
     * <p>
     * The name is quoted ONCE, in the opening sentence, and no command carries it: where one needs
     * the name it is written as a literal {@code <name>} placeholder. A subsection name is untrusted
     * configuration text that git accepts shell metacharacters in, and these commands are meant to be
     * pasted into a terminal. That one quotation goes through {@link #safeRemoteName}, which withholds
     * a name that could itself be a credential URL rather than echoing it.
     * <p>
     * It says WHERE the repair has to happen. The check keys on the SUBCOMMAND, so
     * {@code remote set-url} and {@code remote remove} - the two commands that could clear the entry
     * - are refused by this very pre-flight while the entry is still there. A remedy phrased as if
     * this tool could run it would send an unattended caller into an endless retry of a command that
     * can never succeed, so the message points at a terminal instead and states that the four
     * remote-reaching subcommands stay refused until the entry is gone.
     * <p>
     * It names remove-and-re-add rather than {@code set-url}, because that pair is the one repair
     * that fits every shape {@link #remoteEntryFlaw} fires on. A plain
     * {@code git remote set-url <name> <url>} writes {@code url} only, so it would leave a poisoned
     * {@code pushurl} ({@link #REMOTE_URL_KEYS}) exactly where it is; and against a MULTI-valued
     * {@code url} ({@code remote set-url --add}, which is why that key is read as a list) it refuses
     * to run at all ("remote.&lt;name&gt;.url has multiple values"). Either way the poisoned value
     * survives and the next command earns this same refusal - the endless retry again.
     * <p>
     * And it names a SECOND remedy, scoped to a configuration FILE, because every {@code git remote}
     * command is repository-scoped while this check is not: {@link #storedRemoteRefusal} reads
     * {@code repo.getConfig()}, the MERGED configuration (JGit walks the base chain, and a file
     * repository chains repository - user - system), so a remote defined only in {@code ~/.gitconfig}
     * or the system file is refused here too. For that one the repository-scoped commands answer
     * "No such remote" and exit non-zero, which would leave the caller with no way out at all.
     *
     * @param remote the remote's subsection name (untrusted text)
     * @param flaw what makes the entry unprintable
     * @return the actionable, leak-free message
     */
    private static String unprintableRemoteRefusal(String remote, StoredRemoteFlaw flaw,
        RemoteSource source)
    {
        return "The remote '" + safeRemoteName(remote) + "' is stored with " + flawClause(flaw) //$NON-NLS-1$ //$NON-NLS-2$
            + " - in one of its URLs, or in the remote's " //$NON-NLS-1$
            + "own name - so the command is refused instead of run, and the offending value is not " //$NON-NLS-1$
            + "echoed here for the same reason. Repair it OUTSIDE this tool, " //$NON-NLS-1$
            + "in a terminal: " + repairClause(source) //$NON-NLS-1$
            + " Retrying through this tool cannot work: while the entry is stored, every " //$NON-NLS-1$
            + "remote, push, fetch and pull command here gets this same refusal."; //$NON-NLS-1$
    }

    /**
     * The repair to advise, chosen by WHERE the entry lives.
     * <p>
     * One clause per source, because the repository's rule is that an error names a fix that
     * actually works: {@code git remote remove} is right for a {@code [remote "<name>"]} section and
     * useless for the other two. Measured, not assumed - {@code git remote remove} against a group
     * leaves {@code remotes.<group>} exactly where it was, and against a remote that lives in
     * {@code config.worktree} it answers {@code error: Could not remove config section
     * 'remote.<name>'} and the remote is still listed afterwards. An advised command that leaves the
     * entry in place would send an unattended caller into the retry loop this text exists to
     * prevent.
     *
     * @param source where the offending entry lives
     * @return the sentence naming the repair, ending in a full stop
     */
    private static String repairClause(RemoteSource source)
    {
        if (source == RemoteSource.GROUP)
        {
            return "a remote GROUP is a plain configuration key, not a remote - " //$NON-NLS-1$
                + "'git remote remove' does not touch it. Drop the key that lists it: " //$NON-NLS-1$
                + "'git config --unset-all remotes.<name>' (add --global or --system when it is " //$NON-NLS-1$
                + "inherited, or --worktree when this repository uses extensions.worktreeConfig), " //$NON-NLS-1$
                + "then re-add the group with addresses that embed no credentials."; //$NON-NLS-1$
        }
        if (source == RemoteSource.LEGACY_FILE)
        {
            // The path is named INDIRECTLY on purpose: in a linked worktree '.git' is a FILE, and
            // these two directories live in the SHARED repository, so '.git/remotes/<name>' is a
            // path that does not exist there. 'rev-parse --git-path' prints the right one in every
            // layout, main worktree and linked alike.
            return "this one is git's LEGACY per-remote file, not configuration - " //$NON-NLS-1$
                + "'git remote remove' does not know it. Delete the file itself: it is " //$NON-NLS-1$
                + "'<name>' under the directory 'git rev-parse --git-path remotes' prints, or " //$NON-NLS-1$
                + "under 'git rev-parse --git-path branches' (in a plain clone those are " //$NON-NLS-1$
                + "'.git/remotes' and '.git/branches'; in a linked worktree they live in the " //$NON-NLS-1$
                + "SHARED repository, not beside the worktree). Then declare the remote with " //$NON-NLS-1$
                + "'git remote add' instead, pointing at a URL that embeds no credentials."; //$NON-NLS-1$
        }
        return "'git remote remove <name>', then 'git remote add' with a name and a " //$NON-NLS-1$
            + "URL that embed no credentials, and let a git credential helper or an ssh key supply " //$NON-NLS-1$
            + "the secret. If the entry is inherited from your user or system git configuration, " //$NON-NLS-1$
            + "those answer 'No such remote' - drop the 'remote.<name>' section from the file that " //$NON-NLS-1$
            + "defines it instead ('git config --global --remove-section remote.<name>', or " //$NON-NLS-1$
            + "--system); and if this repository uses extensions.worktreeConfig, the entry may sit " //$NON-NLS-1$
            + "in the file 'git rev-parse --git-path config.worktree' prints ('.git/config.worktree' " //$NON-NLS-1$
            + "in a plain clone; beside the worktree's own HEAD in a linked one, where '.git' is a " //$NON-NLS-1$
            + "FILE and that path does not exist), where 'git remote remove' answers 'Could not " //$NON-NLS-1$
            + "remove config section' - there it is 'git config --worktree --remove-section " //$NON-NLS-1$
            + "remote.<name>'."; //$NON-NLS-1$
    }

    /**
     * The opening clause that names the flaw: what to look for in the configuration, said without
     * quoting any of it.
     *
     * @param flaw what makes the entry unprintable
     * @return the clause the refusal opens with
     */
    private static String flawClause(StoredRemoteFlaw flaw)
    {
        if (flaw == StoredRemoteFlaw.CONTROL_CHARACTER)
        {
            return "a control character that cannot be masked out of git's output - only " //$NON-NLS-1$
                + "credentials are masked there, never a raw byte - and that must not be copied " //$NON-NLS-1$
                + "verbatim into this tool's response"; //$NON-NLS-1$
        }
        return "a credential that cannot be masked reliably in git's output"; //$NON-NLS-1$
    }

    /**
     * A config subsection name safe to quote back in an error: C0/DEL removed, a name that could
     * itself carry a credential withheld, and the length bounded.
     * <p>
     * Letters of ANY script survive - a Cyrillic remote name is legal, and reducing it to nothing
     * would make the message unactionable, so this is NOT one of the bundle's
     * {@code [^a-zA-Z0-9_-]} strippers.
     * <p>
     * A subsection name is untrusted configuration text, and git enumerates whatever stands there -
     * {@code [remote "https://user:s3cr3t@example.com"]} included. A name carrying {@code @},
     * {@code ?} or {@code #} is therefore withheld WHOLE ({@link #WITHHELD_REMOTE_NAME}) instead of
     * being redacted: those are the three places where a URL MARKS a credential (userinfo, query,
     * fragment), and {@link #redactCredentialUrls} is best-effort by design - it is exactly the
     * reach this refusal exists to stop depending on ({@link #unmaskableCredentialUrl}). The
     * everyday names - {@code origin}, {@code upstream}, a fork's - carry none of the three, so the
     * message stays actionable where it matters. What this cannot catch is a secret that is not
     * marked as one - a bearer token as a PATH segment, or as the whole name - and nothing could:
     * such a name is indistinguishable from an ordinary one.
     * <p>
     * When it is a CREDENTIAL in the name that earned the refusal, this always withholds it: that
     * half of {@link #storedTextFlaw} needs an {@code @}, so the name carries one. The other half -
     * a control character - is stripped instead and the rest of the name still quoted: a name that
     * carries no {@code @}, {@code ?} or {@code #} marks no credential, and withholding it would cost
     * the operator the one field that says which entry to repair.
     * <p>
     * The WHOLE name is inspected for those three, not just the part that would be printed: with a
     * long name the printed prefix is what a credential would sit in
     * ({@code https://user:<80 characters of secret>@host} is cut before its {@code @}), so deciding
     * on the prefix alone would hand back the secret and drop only the marker. The BUFFER stays
     * bounded to what may be printed - one character past the bound is enough to know the name is
     * longer - so an arbitrarily long name costs no allocation beyond that.
     *
     * @param name the raw subsection name (may be {@code null})
     * @return the name with C0/DEL removed, bounded to {@value #MAX_REMOTE_NAME_CHARS} characters,
     *         or {@link #WITHHELD_REMOTE_NAME} when it could carry a credential
     */
    static String safeRemoteName(String name)
    {
        if (name == null)
        {
            return ""; //$NON-NLS-1$
        }
        // One character past the bound is all that is ever kept: it proves the name is longer than
        // the message may print, which is the only thing the ellipsis branch needs to know.
        int kept = MAX_REMOTE_NAME_CHARS + 1;
        StringBuilder safe = new StringBuilder(Math.min(name.length(), kept));
        for (int i = 0; i < name.length(); i++)
        {
            char c = name.charAt(i);
            if (c < 0x20 || c == 0x7F)
            {
                continue;
            }
            if (c == '@' || c == '?' || c == '#')
            {
                return WITHHELD_REMOTE_NAME;
            }
            if (safe.length() < kept)
            {
                safe.append(c);
            }
        }
        if (safe.length() <= MAX_REMOTE_NAME_CHARS)
        {
            return safe.toString();
        }
        String ellipsis = "..."; //$NON-NLS-1$
        int cut = MAX_REMOTE_NAME_CHARS - ellipsis.length();
        // Never split a surrogate pair: a lone high surrogate serializes as a replacement character.
        if (Character.isHighSurrogate(safe.charAt(cut - 1)))
        {
            cut--;
        }
        return safe.substring(0, cut) + ellipsis;
    }

    /**
     * Whether a userinfo URL is the ordinary SSH remote form rather than an embedded credential.
     * <p>
     * {@code ssh://[user@]server/project.git} is how git documents an SSH remote, and an explicit
     * user (or a non-default port) needs exactly that spelling - refusing it would break the very
     * alternative this tool's guide recommends. A PASSWORD is still refused
     * ({@code ssh://user:secret@host}), and for http(s) any userinfo stays refused: that is where a
     * token rides, commonly as the user name itself.
     *
     * @param value the token being checked
     * @return {@code true} when this is a plain {@code user@} ssh URL
     */
    private static boolean isPlainSshUser(String value)
    {
        int marker = value.indexOf(SCHEME_SEPARATOR);
        if (marker < 0)
        {
            return false;
        }
        if (!SSH_SCHEMES.contains(value.substring(0, marker).toLowerCase(Locale.ROOT)))
        {
            return false;
        }
        int authorityStart = marker + SCHEME_SEPARATOR.length();
        // The userinfo runs to the LAST '@' before the authority ends: git accepts an email-style
        // user name, so 'ssh://user@example.com:secret@host/r.git' hides its password after the
        // first one. Taking the first '@' would let exactly that through.
        int authorityEnd = authorityStart;
        while (authorityEnd < value.length() && value.charAt(authorityEnd) != '/'
            && value.charAt(authorityEnd) != '?' && value.charAt(authorityEnd) != '#'
            && !isAsciiWhitespace(value.charAt(authorityEnd)))
        {
            authorityEnd++;
        }
        int at = value.lastIndexOf('@', authorityEnd - 1);
        if (at < authorityStart)
        {
            return false;
        }
        // A ':' anywhere in the userinfo is a password - a credential wherever it rides. Percent
        // encoding counts: git decodes '%3A' back to ':', so the encoded spelling is refused too.
        // The same marker rules the stored side (schemelessCredential), and deliberately so: one
        // doctrine about what tells a login from a secret, not two that could drift apart.
        return at > authorityStart && !carriesPasswordMarker(value, authorityStart, at);
    }

    /**
     * Whether {@code text[from, to)} - a candidate userinfo - is marked as carrying a PASSWORD.
     * <p>
     * The mark is a {@code :}, encoded or not. It is what separates git's documented
     * {@code ssh://user@host} and {@code git@github.com:owner/repo.git} - a login this tool's own
     * guide recommends - from {@code user:secret@host}. A secret that is not marked as one (a bare
     * token standing in for the login) cannot be told from an ordinary name by anything.
     *
     * @param text the text the candidate sits in
     * @param from the first index of the candidate
     * @param to the index the candidate stops before
     * @return {@code true} when a password marker is present
     */
    private static boolean carriesPasswordMarker(String text, int from, int to)
    {
        for (int i = from; i < to; i++)
        {
            if (isPasswordMarkerAt(text, i, to))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a password marker - a {@code :}, or its percent-encoded spelling - starts at
     * {@code at}. The one place the marker is spelled out; both sides of the tool ask here.
     * <p>
     * {@code %3A} counts for two different reasons on the two sides, and only the first is about
     * git's own parsing: in a {@code scheme://} URL git DECODES it back into a {@code :}, so
     * {@code ssh://user%3Apass@host} really does carry a password ({@link #isPlainSshUser}). In the
     * schemeless scp-like form it decodes nothing - the whole {@code user%3Apass@host} goes to ssh
     * as written - and the marker is kept there for what it says about the VALUE: a {@code :} that
     * someone escaped is still a {@code :} somebody wrote, and the text is printed either way.
     *
     * @param text the text being scanned
     * @param at the index to test
     * @param to the index the scan stops before
     * @return {@code true} when a marker starts here
     */
    private static boolean isPasswordMarkerAt(String text, int at, int to)
    {
        char c = text.charAt(at);
        return c == ':' || (c == '%' && at + 2 < to && text.charAt(at + 1) == '3'
            && (text.charAt(at + 2) == 'a' || text.charAt(at + 2) == 'A'));
    }

    /**
     * A token safe to quote back in an error: the option NAME without its attached value.
     * <p>
     * A refused command can carry a secret in that value
     * ({@code --config=http.extraHeader=Authorization:Bearer <token>}, a credential URL on
     * {@code --upload-pack=...}), and the error text travels back to the client, into the model's
     * context and into the request history. The name alone is what makes the message actionable, so
     * the value is dropped rather than reflected.
     *
     * @param token the rejected token
     * @return the option name with its value replaced, or the token itself when it carries none
     */
    private static String safeToken(String token)
    {
        if (token.length() > 2 && token.charAt(0) == '-' && token.charAt(1) != '-')
        {
            // A SHORT option carries its value attached, and that value may itself contain an '='
            // ('-FBearer_s3cret=x'), so the cut has to happen HERE, before any '=' is looked for.
            return token.substring(0, 2) + "***"; //$NON-NLS-1$
        }
        int equals = token.indexOf('=');
        if (equals >= 0)
        {
            return token.substring(0, equals + 1) + "***"; //$NON-NLS-1$
        }
        return token;
    }

    /**
     * The part of a token the URL guards must examine: a LONG option's value ({@code --repo=<url>}),
     * or the token itself. The scheme pattern is anchored, so an attached URL would otherwise slip
     * past every check that starts from it.
     *
     * @param token the raw token
     * @return the text to test as a URL
     */
    private static String urlCandidateOf(String token)
    {
        // Trimmed: a quoted operand keeps its spaces (' https://host/r.git?token=x'), and the scheme
        // pattern is anchored, so an untrimmed candidate would match nothing and pass every guard.
        String candidate = token.strip();
        if (candidate.startsWith("--")) //$NON-NLS-1$
        {
            int equals = candidate.indexOf('=');
            if (equals >= 0)
            {
                return candidate.substring(equals + 1).strip();
            }
        }
        return candidate;
    }

    /**
     * @return {@code true} when {@code token} is a blocked long flag - by exact name, its
     *         {@code --flag=value} form, OR an <b>abbreviation</b> of one. Git resolves any unambiguous
     *         prefix of a long option (so {@code --upload-pa} means {@code --upload-pack}); we therefore
     *         reject any {@code --<opt>} whose {@code <opt>} is a prefix of a blocked flag's name. Only
     *         {@code --} long options are inspected (the dangerous global {@code -c}/{@code -C} shorts are
     *         already rejected by the rule that the first token must be a bare subcommand).
     */
    private static boolean isBlockedFlag(String token)
    {
        if (!token.startsWith("--") || token.length() <= 2) //$NON-NLS-1$
        {
            return false;
        }
        int eq = token.indexOf('=');
        String opt = (eq >= 0 ? token.substring(2, eq) : token.substring(2)); // option name without "--"/"=value"
        if (opt.isEmpty())
        {
            return false;
        }
        for (String flag : BLOCKED_FLAGS)
        {
            if (flag.startsWith(opt, 2)) // opt is a (possibly full) prefix of this blocked long flag
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Splits a command string into tokens, honouring single and double quotes (which group whitespace,
     * e.g. a commit message) and are then stripped. NOT a shell: no variable expansion, no metacharacter
     * handling, no backslash escapes - metacharacters are ordinary literals (the command is executed via
     * an argument vector, never a shell). Package-visible for direct unit testing.
     *
     * @param command the command string
     * @return the tokens (never {@code null})
     * @throws CommandRejectedException on an unbalanced quote
     */
    static List<String> tokenize(String command) throws CommandRejectedException
    {
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inToken = false;
        char quote = 0;
        for (int i = 0; i < command.length(); i++)
        {
            char c = command.charAt(i);
            if (quote != 0)
            {
                if (c == quote)
                {
                    quote = 0; // close quote; token stays open (an empty "" is a real empty argument)
                }
                else
                {
                    current.append(c);
                }
            }
            else if (c == '\'' || c == '"')
            {
                quote = c;
                inToken = true;
            }
            else if (Character.isWhitespace(c))
            {
                if (inToken)
                {
                    tokens.add(current.toString());
                    current.setLength(0);
                    inToken = false;
                }
            }
            else
            {
                current.append(c);
                inToken = true;
            }
        }
        if (quote != 0)
        {
            throw new CommandRejectedException("Unbalanced quote in the git command."); //$NON-NLS-1$
        }
        if (inToken)
        {
            tokens.add(current.toString());
        }
        return tokens;
    }

    // ==================== exec ====================

    /**
     * Whether this command can rewrite the working tree, so the Eclipse workspace must be refreshed
     * afterwards. Keyed on the SUBCOMMAND (the first token after {@code git}), matching the set the
     * branch tools already treat as checkout-like.
     *
     * @param argv the parsed command ({@code git} first)
     * @return {@code true} for a worktree-changing subcommand
     */

    private static boolean changesWorkTree(List<String> argv)
    {
        if (argv.size() < 2)
        {
            return false;
        }
        return WORKTREE_CHANGING.contains(argv.get(1));
    }

    /**
     * Whether this command can change the branch the repository has checked out, so it runs under
     * {@link BranchBindingLock} (#656): a {@link #BRANCH_CHANGING} subcommand, or {@code stash} with
     * {@code branch} among its arguments. {@code git stash branch <name> [<stash>]} checks a new branch out
     * (measured on git 2.35.1: "Switched to a new branch"); there {@code branch} must come right after
     * {@code stash} (an option before it makes git refuse the command), but any {@code branch} argument is
     * taken, so a version that parses the subcommand later is covered too - a pathspec or message spelled
     * {@code branch} is then merely serialized with the binding changes, which is harmless.
     *
     * @param argv the parsed command ({@code git} first)
     * @return {@code true} for a command that can move the checked-out branch
     */
    static boolean changesBranch(List<String> argv)
    {
        if (argv.size() < 2)
        {
            return false;
        }
        String subcommand = argv.get(1);
        if (BRANCH_CHANGING.contains(subcommand))
        {
            return true;
        }
        return STASH.equals(subcommand) && argv.subList(2, argv.size()).contains(STASH_BRANCH);
    }
    /**
     * Whether this command switches the work tree to another branch - it can move the checked-out branch
     * ({@link #changesBranch}) AND rewrites the work tree ({@link #changesWorkTree}): {@code checkout}, {@code switch},
     * {@code pull}, {@code stash branch}. Such a command is a branch change of this server, with the reload lifecycle
     * of {@code switch_git_branch} (#922).
     *
     * @param argv the parsed command ({@code git} first)
     * @return {@code true} for a command that switches the work tree
     */
    static boolean switchesWorkTree(List<String> argv)
    {
        return changesBranch(argv) && changesWorkTree(argv);
    }

    /**
     * Refreshes every workspace project inside {@code workTree} so Eclipse - and the EDT model built
     * on it - picks up the files git changed on disk. Runs on ANY outcome, not just a successful one:
     * a merge or cherry-pick that hit conflicts, failed late or timed out has usually already updated
     * the worktree. Best-effort: a failure is logged and never turned into a failed git result.
     *
     * <p>
     * After a branch-changing command the refresh runs while the caller still holds {@link BranchBindingLock}
     * (#656): it is where EDT's workspace catches up with the new branch, so no detach is re-checked and written
     * in the middle of it. A refresh that outlives its bounded wait is recorded as still running for the
     * refreshed projects until it ends ({@link #awaitRefresh}), and a detach for them refuses meanwhile.
     *
     * @param workTree the repository work tree whose projects must be refreshed
     * @param startedAt the call's start timestamp, so the wait shares the command's own budget
     * @param change the branch change of this server the command made ({@link #changesBranch}), or {@code null}
     */
    private static void refreshWorkTree(File workTree, long startedAt, GitCheckoutSupport.BranchChange change)
    {
        try
        {
            if (change != null)
            {
                // A branch change of this server (#922): the shared refresh refreshes the projects checked out with
                // the work tree and concludes the reload registration made before the command ran.
                change.refresh(Math.min(REFRESH_WAIT_SECONDS * 1000L, remainingBudgetMillis(startedAt)));
                // The projects of nested repositories are refreshed as before, outside the registration: their
                // files belong to another repository, and a failed refresh of one must not pin the switch's own.
                refreshProjects(outsideTheChange(WorkTreeProjects.inside(workTree), change.projects()), startedAt,
                    true);
                return;
            }
            refreshProjects(WorkTreeProjects.inside(workTree), startedAt, false);
        }
        catch (RuntimeException e) // NOSONAR the git command already succeeded; a refresh never fails it
        {
            // Enumerating the workspace can throw while it is closing. The contract above says a
            // refresh failure is logged and never turned into a failed git result - without this it
            // would propagate into execute()'s catch and discard an ALREADY SUCCESSFUL command.
            Activator.logError("git: refreshing the work tree after the command failed", e); //$NON-NLS-1$
        }
    }

    /** What is left of the call's {@link #TIMEOUT_SECONDS} budget, started at {@code startedAt}. */
    private static long remainingBudgetMillis(long startedAt)
    {
        return TIMEOUT_SECONDS * 1000L - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
    }

    /**
     * The projects of {@code inside} that the branch change did not register - those of nested repositories, whose
     * files the outer command does not check out (#922). Package-visible for tests.
     *
     * @param inside every workspace project inside the work tree
     * @param registered the projects the change registered ({@link WorkTreeProjects#checkedOutWith})
     * @return the rest, in order
     */
    static List<IProject> outsideTheChange(List<IProject> inside, List<IProject> registered)
    {
        List<String> names = WorkTreeProjects.names(registered);
        List<IProject> rest = new ArrayList<>();
        for (IProject project : inside)
        {
            if (project != null && !names.contains(project.getName()))
            {
                rest.add(project);
            }
        }
        return rest;
    }

    private static void refreshProjects(List<IProject> projects, long startedAt, boolean branchChanging)
    {
        if (projects.isEmpty())
        {
            return;
        }
        Job refresh = new Job("Refresh projects after a git command") //$NON-NLS-1$
        {
            @Override
            protected IStatus run(IProgressMonitor monitor)
            {
                for (IProject project : projects)
                {
                    if (monitor.isCanceled())
                    {
                        return Status.CANCEL_STATUS;
                    }
                    refreshProject(project, monitor);
                }
                return Status.OK_STATUS;
            }
        };
        refresh.setUser(false);
        McpJobs.schedule(refresh);
        try
        {
            // Bounded by what is LEFT of the call's own budget, so a slow refresh cannot push the
            // response past the timeout the git process already respects. The Job keeps running
            // after the wait expires, so the workspace still catches up - the caller simply is not
            // made to wait for it.
            long waitMillis = Math.min(REFRESH_WAIT_SECONDS * 1000L, remainingBudgetMillis(startedAt));
            awaitRefresh(refresh, waitMillis, branchChanging, WorkTreeProjects.names(projects));
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
        catch (OperationCanceledException e) // NOSONAR the refresh is best-effort
        {
            Activator.logError("git: the post-command refresh was cancelled", e); //$NON-NLS-1$
        }
    }

    /**
     * Waits for the post-command refresh. After a branch-changing command the wait goes through
     * {@link BranchBindingLock#awaitOrTrack}: a refresh that outlives it ({@code waitMillis <= 0} waits not at
     * all) is recorded as still running for {@code projects} until it ends, before the caller releases the lock.
     * After any other command it is a plain bounded join.
     *
     * @param refresh the scheduled refresh Job
     * @param waitMillis what is left of the call's budget for the wait
     * @param branchChanging whether the command could change the checked-out branch
     * @param projects the names of the projects the Job refreshes
     * @throws InterruptedException when the waiting thread was interrupted (the refresh is recorded first)
     */
    static void awaitRefresh(Job refresh, long waitMillis, boolean branchChanging, List<String> projects)
        throws InterruptedException
    {
        if (branchChanging)
        {
            BranchBindingLock.awaitOrTrack(refresh, waitMillis, () -> projects);
        }
        else if (waitMillis > 0)
        {
            refresh.join(waitMillis, null);
        }
    }

    private static void refreshProject(IProject project, IProgressMonitor monitor)
    {
        if (project == null || !project.exists())
        {
            return;
        }
        try
        {
            project.refreshLocal(IResource.DEPTH_INFINITE, monitor);
        }
        catch (CoreException | RuntimeException e) // NOSONAR logged here, or it is lost in the Job
        {
            // RuntimeException too: inside a Job it would otherwise be swallowed by Eclipse's own
            // generic handler, and a shutdown-time failure would not show in THIS tool's log.
            Activator.logError("git: refreshing project '" + project.getName() //$NON-NLS-1$
                + "' after a worktree-changing command failed", e); //$NON-NLS-1$
        }
    }

    /**
     * Runs {@code argv} as a bounded external process in {@code workTree}, combining stdout+stderr,
     * capping the output and killing the process on a {@link #TIMEOUT_SECONDS} timeout. Never prompts
     * (auth failures fail fast). The output stream is drained on a separate thread so a large output can
     * never deadlock the wait.
     * <p>
     * Every exit path below - success, non-zero, timeout, interrupt - takes its text from
     * {@link #capture}, so what leaves here is credential-redacted and has its control bytes escaped
     * as {@code \xNN}. What that does and does not promise is stated at
     * {@link #escapeControlBytes}.
     * <p>
     * A command that can change the checked-out branch ({@link #changesBranch}) runs under
     * {@link BranchBindingLock}, taken here - after the consent prompt, never across it - and held for the bounded
     * process and its bounded post-process step; one that waits {@link BranchBindingLock#WAIT_SECONDS} for it is
     * not run.
     */
    String runGit(List<String> argv, File workTree)
    {
        return runGit(argv, workTree, null);
    }

    /**
     * {@link #runGit(List, File)}, then {@code afterProcess} (the workspace refresh, or {@code null}) once the
     * process has run, whatever its outcome - inside the lock when the command can change the checked-out branch,
     * so EDT's workspace catches up with the new branch before a detach can take the lock (#656). A command that
     * was not run, because the lock stayed busy, runs no step either.
     */
    String runGit(List<String> argv, File workTree, Runnable afterProcess)
    {
        return runGitWith(argv, workTree, change -> {
            if (afterProcess != null)
            {
                afterProcess.run();
            }
        });
    }

    /**
     * {@link #runGit(List, File, Runnable)} with a step that receives the command's branch change: a command that can
     * change the checked-out branch is a branch change of this server (#922), registered as reloading before the
     * process runs ({@link GitCheckoutSupport.BranchChange}) - the same lifecycle {@code switch_git_branch} uses. The
     * step gets that change to refresh through ({@link GitCheckoutSupport.BranchChange#refresh}); one that did not
     * refresh leaves it held until the expiry. Every other command's step gets {@code null}.
     */
    String runGitWith(List<String> argv, File workTree,
        java.util.function.Consumer<GitCheckoutSupport.BranchChange> afterProcess)
    {
        if (!changesBranch(argv))
        {
            String output = runGitProcess(argv, workTree);
            afterProcess.accept(null);
            return output;
        }
        if (!BranchBindingLock.tryLock())
        {
            String safeCommand = redactCredentialUrls(String.join(" ", argv)); //$NON-NLS-1$
            return ToolResult.error("'" + safeCommand + "' was not run: " + BranchBindingLock.busyReason() //$NON-NLS-1$ //$NON-NLS-2$
                + ". Nothing was changed; retry.") //$NON-NLS-1$
                .put(KEY_COMMAND, safeCommand).toJson();
        }
        try
        {
            if (!switchesWorkTree(argv))
            {
                // Moves a ref without rewriting the work tree (git branch -f / -m): nothing for EDT to reload.
                String output = runGitProcess(argv, workTree);
                afterProcess.accept(null);
                return output;
            }
            // Only the projects this repository checks out: a nested clone or submodule is another repository,
            // whose files the command does not rewrite (#922).
            GitCheckoutSupport.BranchChange change =
                GitCheckoutSupport.BranchChange.begin(WorkTreeProjects.checkedOutWith(workTree));
            return change.run(() -> {
                String output = runGitProcess(argv, workTree);
                afterProcess.accept(change);
                change.concludeWithoutRefresh();
                return output;
            });
        }
        finally
        {
            BranchBindingLock.unlock();
        }
    }

    /** {@link #runGit}'s process, under {@link BranchBindingLock} when the subcommand needs it. */
    private String runGitProcess(List<String> argv, File workTree)
    {
        return runGitProcess(argv, workTree, null);
    }

    /**
     * {@link #runGitProcess(List, File)}, with {@code onSuccess} given the result of a process that exited 0
     * before it is serialised - how a subcommand adds a field of its own ({@link #runInit}).
     */
    private String runGitProcess(List<String> argv, File workTree, Consumer<ToolResult> onSuccess)
    {
        return runGitProcess(argv, workTree, TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS), onSuccess, null);
    }

    /**
     * {@link #runGitProcess(List, File, Consumer)} with its own limit - {@code clone} runs far longer than
     * the {@link #TIMEOUT_SECONDS} of a call ({@link #CLONE_TIMEOUT_SECONDS}, inside a background job) - and,
     * for a clone, a {@link ProcessWatch} that records the process and the children seen (or {@code null}).
     */
    private String runGitProcess(List<String> argv, File workTree, long timeoutMillis, Consumer<ToolResult> onSuccess,
        ProcessWatch watch)
    {
        // Started BEFORE hardenEnv (inside processFor): that call may run the core.sshCommand probe,
        // whose own timeout would otherwise be added to the command's - a stalled config would push a
        // fetch past the 120 s the guide promises.
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        long timeoutSeconds = TimeUnit.MILLISECONDS.toSeconds(timeoutMillis);
        ProcessBuilder builder = processFor(argv, workTree);

        String shellForm = String.join(" ", argv); //$NON-NLS-1$
        // Echoed back in every result and error: redacted like the output, so a credential that
        // reached argv through a spelling the parser allows cannot ride the 'command' field out.
        String safeCommand = redactCredentialUrls(shellForm);
        Process process = null;
        Thread drain = null;
        // Snapshotted WHILE git runs: once the parent exits its children are re-parented and
        // process.descendants() no longer reports them, so a late capture would find nothing.
        List<ProcessHandle> descendants = new ArrayList<>();
        boolean drainFinished = false;
        OutputBuffer out = new OutputBuffer();
        try
        {
            process = builder.start();
            if (watch != null)
            {
                watch.started(process);
            }
            process.getOutputStream().close(); // no stdin
            final Process started = process;
            drain = new Thread(() -> drainBounded(started, out), "git-output-drain"); //$NON-NLS-1$
            drain.setDaemon(true);
            drain.start();

            if (!awaitExit(process, descendants, deadline))
            {
                killTree(process, deadline); // shares the call's budget, not a fresh one
                closeQuietly(process.getInputStream()); // unblock a drain a survivor still feeds
                drain.join(DRAIN_JOIN_MILLIS);
                drainFinished = !drain.isAlive();
                Capture captured = capture(out, drainFinished);
                ToolResult timeout = ToolResult.error("'" + safeCommand + "' timed out after " + timeoutSeconds //$NON-NLS-1$ //$NON-NLS-2$
                    + " seconds and was killed. Check network connectivity / the remote, or run a smaller " //$NON-NLS-1$
                    + "command.") //$NON-NLS-1$
                    .put(KEY_COMMAND, safeCommand).put(KEY_OUTPUT, captured.text);
                if (captured.truncated)
                {
                    timeout.put(KEY_TRUNCATED, true);
                }
                return timeout.toJson();
            }
            drain.join(DRAIN_JOIN_MILLIS);
            drainFinished = !drain.isAlive();
            int exitCode = process.exitValue();
            Capture captured = capture(out, drainFinished);
            ToolResult result = exitCode == 0
                ? ToolResult.success()
                : ToolResult.error("git exited with code " + exitCode + " for '" + safeCommand //$NON-NLS-1$ //$NON-NLS-2$
                    + "'. See 'output' for git's own message."); //$NON-NLS-1$
            result.put(KEY_EXIT_CODE, exitCode).put(KEY_COMMAND, safeCommand).put(KEY_OUTPUT, captured.text);
            if (captured.truncated)
            {
                result.put(KEY_TRUNCATED, true);
            }
            if (exitCode == 0 && onSuccess != null)
            {
                onSuccess.accept(result);
            }
            return result.toJson();
        }
        catch (IOException e)
        {
            Activator.logError(GitFailureLog.typesOnly("git: process failed", e), null); //$NON-NLS-1$
            return ToolResult.error("Failed to run git. Check the git installation and repository access.") //$NON-NLS-1$
                .put(KEY_COMMAND, safeCommand).put(KEY_OUTPUT, snapshot(out)).toJson();
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt(); // restore the interrupt flag
            // Carries the output like every other exit path: an interrupt can land AFTER git already
            // produced everything, and dropping it would hide what actually happened.
            Capture captured = capture(out, false);
            ToolResult interrupted = ToolResult.error("'" + safeCommand + "' was interrupted.") //$NON-NLS-1$ //$NON-NLS-2$
                .put(KEY_COMMAND, safeCommand).put(KEY_OUTPUT, captured.text);
            if (captured.truncated)
            {
                interrupted.put(KEY_TRUNCATED, true);
            }
            return interrupted.toJson();
        }
        finally
        {
            if (process != null)
            {
                captureDescendants(process, descendants);
                // Kill the parent when it is still running (an early return / exception), and in any
                // case the descendants captured while it ran: a hook, filter, credential helper or ssh
                // wrapper can BACKGROUND a child that inherits the output pipe and outlives git.
                if (process.isAlive())
                {
                    killTree(process, deadline);
                }
                // Always the captured handles too: a child that DETACHED before this point is no
                // longer a descendant of the parent, so killTree alone would leave it running.
                killAll(descendants, deadline);
                if (watch != null)
                {
                    watch.saw(descendants);
                }
                if (drain != null && drain.isAlive())
                {
                    // Something still holds the write end, so the drain would block forever. Closing
                    // our read end ends that thread; a re-parented grandchild we can no longer
                    // identify is out of reach, but it costs us no thread and no pipe from here on.
                    closeQuietly(process.getInputStream());
                }
            }
        }
    }

    /**
     * Force-kills every handle that is still alive, bounded by an EXISTING deadline so cleanup cannot
     * be added on top of a budget the call already spent. Best-effort: a process that is already gone,
     * or that we may not signal, is skipped.
     *
     * @param handles the process handles to kill
     * @param callDeadlineNanos the call's deadline in {@link System#nanoTime()} terms
     */
    private static void killAll(List<ProcessHandle> handles, long callDeadlineNanos)
    {
        long deadlineNanos = Math.min(callDeadlineNanos,
            System.nanoTime() + TimeUnit.SECONDS.toNanos(KILL_GRACE_SECONDS));
        for (ProcessHandle handle : handles)
        {
            try
            {
                if (handle.isAlive())
                {
                    handle.destroyForcibly();
                }
            }
            catch (RuntimeException e) // NOSONAR cleanup must never replace the command's result
            {
                Activator.logError("git: killing a child process failed", e); //$NON-NLS-1$
            }
        }
        // destroyForcibly() is ASYNCHRONOUS: without awaiting, the tool could return while a child it
        // did sample is still running. Bounded by one shared grace period for the whole list.
        for (ProcessHandle handle : handles)
        {
            awaitExitQuietly(handle, deadlineNanos);
        }
    }

    /** Closes a stream, ignoring any failure - used only to unblock a reader. */
    private static void closeQuietly(java.io.Closeable stream)
    {
        try
        {
            stream.close();
        }
        catch (IOException e) // NOSONAR closing is best-effort: the reader is what matters
        {
            Activator.logError("git: closing the output pipe failed", e); //$NON-NLS-1$
        }
    }

    /**
     * Returns the ssh command the repository's configuration asks for, or {@code null} when none is
     * configured. Read with a plain {@code git config --get} in the work tree, so it honours the same
     * repo / global / system precedence git itself would apply.
     * <p>
     * Only consulted to decide whether we may install our own non-interactive ssh command - never
     * executed here.
     *
     * @param workTree the repository work tree to read the configuration in
     * @param gitExecutable the main call's executable token, preserving the host's lookup
     * @return the configured command, or {@code null} when unset, empty or unreadable
     */
    private static String configuredSshCommand(File workTree, String gitExecutable)
    {
        Process process = null;
        try
        {
            ProcessBuilder probe =
                new ProcessBuilder(withNonInteractiveConfig(
                    List.of(gitExecutable, "config", "--get", "core.sshCommand"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            probe.directory(workTree);
            probe.redirectErrorStream(true);
            scrubInheritedGitEnv(probe.environment());
            process = probe.start();
            // Drain CONCURRENTLY with the timed wait. Reading first would hang forever on a git that
            // never returns (a config include on a stalled network path); waiting first would hang
            // git itself once an oversized value fills the pipe - and that false timeout would make
            // us install our own ssh command over the user's.
            AtomicReference<String> firstLine = new AtomicReference<>();
            Process reading = process;
            Thread drain = new Thread(() -> {
                try (BufferedReader reader =
                    new BufferedReader(new InputStreamReader(reading.getInputStream(), StandardCharsets.UTF_8)))
                {
                    firstLine.set(reader.readLine());
                    while (reader.readLine() != null)
                    {
                        // keep draining so git can finish writing
                    }
                }
                catch (IOException e) // NOSONAR the probe result is best-effort by design
                {
                    firstLine.set(null);
                }
            }, "git-config-probe"); //$NON-NLS-1$
            drain.setDaemon(true);
            drain.start();
            if (!process.waitFor(CONFIG_PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            {
                killTree(process);
                // killTree only signals the process - it never closes OUR read end, so a drain still
                // blocked on a pipe a surviving grandchild holds needs this to finish.
                joinDrain(drain);
                closeQuietly(process.getInputStream());
                return null;
            }
            if (!joinDrain(drain))
            {
                // Still stuck on the pipe: there is no value here we could trust - and the reader
                // must not be left blocked forever, so close our end the way runGit does.
                closeQuietly(process.getInputStream());
                return null;
            }
            String value = firstLine.get();
            if (process.exitValue() != 0 || value == null || value.isBlank())
            {
                return null;
            }
            return value.trim();
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return null;
        }
        catch (IOException | RuntimeException e) // NOSONAR the probe must never fail the git call
        {
            Activator.logError(GitFailureLog.typesOnly("git: reading core.sshCommand failed", e), null); //$NON-NLS-1$
            return null;
        }
        finally
        {
            if (process != null)
            {
                if (process.isAlive())
                {
                    killTree(process);
                }
                closeQuietly(process.getInputStream());
            }
        }
    }

    /**
     * Waits briefly for the probe's drain thread to finish.
     *
     * @param drain the drain thread
     * @return {@code true} when it finished, so its captured value is complete and visible here
     */
    private static boolean joinDrain(Thread drain)
    {
        try
        {
            drain.join(DRAIN_JOIN_MILLIS);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return false;
        }
        return !drain.isAlive();
    }

    /**
     * Asks the destructive-consent gate when the command is write-capable.
     *
     * @param argv the validated argument vector
     * @return an error JSON when consent was refused, or {@code null} when the command may run
     */
    private static String requireConsentFor(List<String> argv)
    {
        String destructiveForm = destructiveForm(argv);
        if (destructiveForm == null)
        {
            return null;
        }
        return requireConsent(destructiveForm, consentPreview(destructiveForm, argv));
    }

    /**
     * Asks the destructive-consent gate with {@code preview}.
     *
     * @param subcommand the validated subcommand for this session grant
     * @param preview what the human sees
     * @return an error JSON when consent was refused, or {@code null} when the command may run
     */
    private static String requireConsent(String subcommand, ConsentPreview preview)
    {
        String operation = NAME + ":" + subcommand; //$NON-NLS-1$
        DestructiveConsentGate.ConsentDecision decision =
            DestructiveConsentGate.getInstance().requireConsent(operation, preview);
        if (decision == DestructiveConsentGate.ConsentDecision.ALLOW)
        {
            return null;
        }
        return ToolResult.error(DestructiveConsentGate.consentDeniedMessage(decision, operation)).toJson();
    }

    /**
     * The preview a human sees before a write-capable git command runs - and which the unattended
     * bypass audits.
     * <p>
     * The arguments are always shown in FULL: deciding whether to allow
     * {@code push --force origin main} means reading it. Whether they may also be WRITTEN DOWN is
     * decided per subcommand by {@link #LOGGABLE_ARGUMENT_SUBCOMMANDS} - refs and paths are the
     * record of what was destroyed, a message is the caller's own text and may hold a token.
     * </p>
     * <p>
     * A credential URL is a separate and stricter story: {@code parseCommand} refuses one outright
     * (userinfo, a {@code ?}/{@code #} credential, a transport helper, an unsafe scheme), so it
     * never reaches this method at all.
     * </p>
     *
     * @param destructiveForm the write-capable subcommand, as named by {@link #destructiveForm}
     * @param argv the validated argument vector ({@code argv[0]} is git)
     * @return the preview to put in front of the gate
     */
    static ConsentPreview consentPreview(String destructiveForm, List<String> argv)
    {
        String title = "git " + destructiveForm; //$NON-NLS-1$
        String subtitle = "'git " + destructiveForm + "' is a write-capable subcommand."; //$NON-NLS-1$ //$NON-NLS-2$
        List<String> arguments = List.of(renderArguments(argv.subList(1, argv.size())));
        return LOGGABLE_ARGUMENT_SUBCOMMANDS.contains(destructiveForm)
            ? new ConsentPreview(title, subtitle, 1, arguments)
            : ConsentPreview.withUnloggableNames(title, subtitle, 1, arguments);
    }

    /**
     * Renders an argument vector as ONE line without losing where each argument ended.
     * <p>
     * A plain join cannot do that: restoring the single path {@code a b} and restoring the two
     * paths {@code a} and {@code b} both flatten to {@code restore -- a b}, and since the audit
     * line is the ONLY record those operations leave, it would not say which files were
     * overwritten. So a token that holds whitespace, a quote, a backslash - or nothing at all -
     * is quoted the way a shell would show it, and every other token is passed through unchanged
     * so the common line stays exactly what the caller sent.
     * </p>
     *
     * @param arguments the argument tokens, without the leading {@code git}
     * @return a single line in which each token's boundaries survive
     */
    private static String renderArguments(List<String> arguments)
    {
        StringBuilder line = new StringBuilder();
        for (String argument : arguments)
        {
            if (line.length() > 0)
            {
                line.append(' ');
            }
            if (argument.isEmpty() || argument.chars().anyMatch(
                c -> Character.isWhitespace(c) || c == '"' || c == '\\'))
            {
                line.append('"').append(argument.replace("\\", "\\\\").replace("\"", "\\\"")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                    .append('"');
            }
            else
            {
                line.append(argument);
            }
        }
        return line.toString();
    }

    /**
     * Names the subcommand when it is WRITE-CAPABLE, or {@code null} when it only reads.
     * <p>
     * The rule is deliberately coarse: every WRITE-CAPABLE subcommand asks, only the read-only ones
     * are silent - so a read-only FORM of a write-capable subcommand ({@code remote -v},
     * {@code branch --list}, {@code stash list}) prompts too. Whether a
     * given {@code push}, {@code checkout} or {@code merge} actually destroys work depends on options
     * git resolves per subcommand, with bundles ({@code -fq}), attached values ({@code -bfeature})
     * and accepted abbreviations ({@code --forc}); every attempt to classify at that level both
     * missed real forms ({@code push +main:main}, {@code merge --abort} discarding conflict
     * resolutions) and prompted for safe ones. Under-asking loses work that git cannot bring back;
     * over-asking costs one click - or none, once the operator sets the destructive-consent level
     * (the preference, or {@code EDT_MCP_DESTRUCTIVE_CONSENT} at launch) for unattended use.
     * <p>
     * Reading never asks, so an agent can inspect the repository freely; for listing branches there
     * is the dedicated {@code list_git_branches} tool.
     *
     * @param argv the validated argument vector ({@code argv[0]} is git, {@code argv[1]} the subcommand)
     * @return the subcommand when it writes, or {@code null} when it only reads
     */
    static String destructiveForm(List<String> argv)
    {
        if (argv.size() < 2)
        {
            return null;
        }
        String subcommand = argv.get(1);
        return READ_ONLY_SUBCOMMANDS.contains(subcommand) ? null : subcommand;
    }

    /**
     * Whether a single-dash token can carry {@code -s} (the strategy PROGRAM) for a merge-like
     * subcommand. The cluster is read left to right and STOPS at the first letter that takes a value
     * ({@code -m} a message, {@code -X} a strategy option): everything after it is that value, not
     * more flags, so {@code merge -Xours} and {@code merge -mfixes} stay accepted while
     * {@code merge -nspwn} (git reads {@code -n -s pwn}) does not.
     *
     * @param token the token to inspect
     * @return {@code true} when the token can select a strategy
     */
    private static boolean selectsStrategy(String token, String subcommand)
    {
        return clusterCarries(token, 's', subcommand);
    }

    /**
     * Whether a single-dash token carries {@code flag} as an OPTION - including inside a cluster
     * ({@code -qF<file>} is {@code -q -F <file>}).
     * <p>
     * The cluster is read left to right and STOPS at the first letter that takes a value
     * ({@link #VALUE_TAKING_SHORT_OPTIONS}): everything after such a letter is that value, not more
     * flags, so {@code merge -Xours}, {@code commit -mfixes} and {@code tag -mFine} are not mistaken
     * for it. Telling every value-taking letter of every subcommand apart would mean reimplementing
     * git's option arity; this short list covers the ones that can precede a file/strategy flag in
     * the subcommands where those flags exist, and an unexpected cluster is refused rather than
     * silently allowed.
     *
     * @param token the token to inspect
     * @param flag the option letter to look for
     * @param subcommand the git subcommand, which decides which letters take a value
     * @return {@code true} when the token can carry that option
     */
    private static boolean clusterCarries(String token, char flag, String subcommand)
    {
        if (token.length() < 2 || token.charAt(0) != '-' || token.charAt(1) == '-')
        {
            return false;
        }
        String valueTaking = VALUE_TAKING_SHORT_OPTIONS.getOrDefault(subcommand, ""); //$NON-NLS-1$
        for (int i = 1; i < token.length(); i++)
        {
            char c = token.charAt(i);
            if (c == flag)
            {
                return true;
            }
            if (valueTaking.indexOf(c) >= 0)
            {
                return false;
            }
        }
        return false;
    }

    /**
     * Rejects a token that would make git read a file OUTSIDE the repository.
     * <p>
     * Two spellings do that. {@code diff} applies its filesystem-compare form IMPLICITLY when a path
     * lies outside the work tree ({@code --no-index} is refused, but not needed), and several options
     * take a FILE as their value - {@code blame --contents}/{@code -S}, {@code commit -F},
     * {@code ls-files -X}, {@code diff -O}. The blocked-flag list refuses their separated spellings;
     * this guard is the structural backstop for the ATTACHED ones, examining every operand together
     * with the value carried by an option ({@code --opt=value}, and the tail that follows a
     * file-taking letter inside a short cluster).
     * <p>
     * A token is judged by what it could actually READ - refused only when an EXISTING file or
     * directory outside the work tree sits at that path - so revisions ({@code HEAD~1},
     * {@code main..feature}), messages and search strings pass untouched. Past the pathspec
     * {@code --} every token is a path, so one that leaves the work tree is refused outright.
     * <p>
     * Two limits are deliberate. Only the file options git documents are followed into a cluster: an
     * unknown short one that takes a file would be missed rather than guessed at, since guessing
     * means reimplementing git's per-option arity. And an existence check is not atomic with git's
     * open, so a path created or re-pointed in between is not covered - a strict guarantee would need OS-level
     * containment, which is out of scope for a tool the operator enables deliberately.
     *
     * @param argv the validated argument vector ({@code argv[0]} is git, {@code argv[1]} the subcommand)
     * @param workTree the repository work tree
     * @return an actionable error message, or {@code null} when every token stays inside
     */
    private static String outsideRepositoryOperand(List<String> argv, File workTree)
    {
        if (argv.size() < 2)
        {
            return null;
        }
        Path root;
        try
        {
            root = workTree.toPath().toRealPath();
        }
        catch (IOException e)
        {
            root = workTree.toPath().toAbsolutePath().normalize();
        }
        String subcommand = argv.get(1);
        boolean afterPathspecSeparator = false;
        for (int i = 2; i < argv.size(); i++)
        {
            String token = argv.get(i);
            if (!afterPathspecSeparator && "--".equals(token)) //$NON-NLS-1$
            {
                afterPathspecSeparator = true;
                continue;
            }
            String candidate = afterPathspecSeparator ? token : escapingCandidate(token, subcommand, root);
            if (candidate == null)
            {
                continue;
            }
            if (afterPathspecSeparator && !escapesRepository(candidate, root, true, true))
            {
                continue;
            }
            token = candidate;
            return "'" + redactCredentialUrls(token) + "' points outside the repository '" + root //$NON-NLS-1$ //$NON-NLS-2$
                + "'. git would read that file - 'diff' compares it on disk, and options such as " //$NON-NLS-1$
                + "'blame --contents' or 'commit -F' take it as their value - and this tool governs " //$NON-NLS-1$
                + "only the project. Pass a path inside the project."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * The part of a token that would make git read OUTSIDE the repository, or {@code null} when none
     * does.
     * <p>
     * An operand is tested as itself; a long option's value after its {@code =}; and, for a short
     * one, the tail that follows a FILE-taking letter of this subcommand ({@code diff -O<order-file>},
     * {@code blame -S<revs-file>}, {@code commit -F<message-file>}, {@code ls-files -X<exclude-file>}),
     * which git accepts inside a cluster ({@code diff -pO<file>} is {@code -p -O <file>}). Testing
     * every suffix instead would reject a legitimate value that merely CONTAINS a path
     * ({@code log -Sfoo/etc/passwd} is a pickaxe string), so the letter is what anchors the scan.
     *
     * @param token the raw token
     * @param subcommand the git subcommand, which decides which letters take a file
     * @param root the canonical repository work tree
     * @return the offending path, or {@code null} when the token stays inside
     */
    static String escapingCandidate(String token, String subcommand, Path root)
    {
        if (!token.startsWith("-")) //$NON-NLS-1$
        {
            // A plain operand: a path only if it resolves to something real outside the tree.
            return escapesRepository(token, root, false, false) ? token : null;
        }
        if (token.startsWith("--")) //$NON-NLS-1$
        {
            int equals = token.indexOf('=');
            String value = equals >= 0 ? token.substring(equals + 1) : ""; //$NON-NLS-1$
            // A long option's value is not necessarily a path either ('--grep=/api/v1').
            return escapesRepository(value, root, false, false) ? value : null;
        }
        String fileLetters = FILE_TAKING_SHORT_OPTIONS.getOrDefault(subcommand, ""); //$NON-NLS-1$
        String valueTaking = VALUE_TAKING_SHORT_OPTIONS.getOrDefault(subcommand, ""); //$NON-NLS-1$
        for (int i = 1; i < token.length(); i++)
        {
            char c = token.charAt(i);
            if (fileLetters.indexOf(c) >= 0)
            {
                String tail = token.substring(i + 1);
                // This one IS a path: the letter in front of it takes a file.
                return escapesRepository(tail, root, false, true) ? tail : null;
            }
            if (valueTaking.indexOf(c) >= 0)
            {
                // The rest is THIS option's value, not another flag: 'diff -SfooO<path>' searches for
                // the string "fooO<path>", it does not open an order file.
                return null;
            }
        }
        return null;
    }


    /**
     * Whether a candidate path resolves outside {@code root}.
     *
     * @param token the operand to test
     * @param root the canonical repository work tree
     * @param lexicalToo whether a path that leaves the repository is refused even when nothing
     *            exists there yet - true past the pathspec {@code --}, where every token IS a path
     * @param knownPath whether the token is KNOWN to be a path (a file-taking option's value, or an
     *            operand past {@code --}); an ordinary value that merely starts with {@code /} is
     *            not one, and must be judged by what it actually resolves to
     * @return {@code true} when the token is a path that leaves the repository
     */
    private static boolean escapesRepository(String token, Path root, boolean lexicalToo,
        boolean knownPath)
    {
        if (token.isEmpty())
        {
            return false;
        }
        char first = token.charAt(0);
        boolean rootRelative = first == '/' || first == '\\';
        try
        {
            Path candidate = Paths.get(token);
            if (rootRelative && !candidate.isAbsolute() && knownPath)
            {
                // Windows: '/etc/passwd' is not absolute for Java, but git resolves it against a root
                // of its own (the MSYS prefix) - a location outside this repository either way, and
                // one this JVM cannot test for existence. Only for a token that IS a path: an
                // ordinary value may start with '/' ('log --grep=/api/v1/users', a commit message
                // "/fix search") and reads nothing.
                return true;
            }
            Path resolved = candidate.isAbsolute() ? candidate : root.resolve(candidate);
            if (lexicalToo && !resolved.normalize().startsWith(root))
            {
                // After the pathspec '--' every token IS a path, so a path that leaves the repository
                // is refused even when nothing is there yet - closing the window in which the file
                // could appear between this check and git opening it.
                return true;
            }
            if (!Files.exists(resolved))
            {
                // Nothing to read: git's implicit --no-index would fail on its own, so this is a
                // revision or a search string, not an escape.
                return false;
            }
            // toRealPath, not normalize: an in-repository symlink or junction ('external' -> /etc)
            // is lexically inside the root while its content lives outside it.
            return !resolved.toRealPath().startsWith(root);
        }
        catch (InvalidPathException e)
        {
            // Not a filesystem path at all (a revision such as 'main..feature'): nothing to escape.
            return rootRelative;
        }
        catch (IOException e)
        {
            // The path exists but cannot be canonicalized - refuse rather than guess.
            return true;
        }
    }

    /**
     * Replaces the {@code userinfo@} of every URL in git's own output with {@code ***@}.
     * <p>
     * A repository can already hold a credential-bearing remote - {@code https://<token>@host/repo},
     * or {@code https://host/repo.git?access_token=<token>}, which carries no {@code @} at all -
     * and {@code remote -v} / {@code push} print it verbatim - handing an agent a token that was
     * merely stored on disk. The whole userinfo is redacted, not just a password - and the whole
     * query with it, harmless parameters included, since telling a secret one from the rest would
     * mean keeping a list of every service's parameter names: a bare
     * {@code https://ghp_xxx@host} carries the secret AS the user name. A plain ssh user name
     * ({@code ssh://git@host}) is redacted too - over-redacting a public name is the safe side of
     * that trade, and the host and path stay readable.
     * <p>
     * Best-effort, and knowingly incomplete in one direction: every scan below that LOOKS for a
     * credential ends at ASCII whitespace ({@link #userinfoEnd}, {@link #queryEnd} and the
     * {@link #delimiterStart} behind {@link #queryStart} / {@link #fragmentStart} all stop at
     * {@link #isAsciiWhitespace}; {@link #urlLimit} does NOT - it only bounds where one URL ends and
     * scans on past whitespace), so a credential hidden BEHIND a space, tab or newline inside the
     * authority cannot be masked here at all. A {@code ?} or {@code #} in front of the {@code @} ends
     * {@link #userinfoEnd} the same way; the query branch below then masks from that delimiter on,
     * which leaves what precedes it - the credential - verbatim. Neither case is patched into this
     * walk: both are refused upstream by {@link #storedRemoteRefusal} (stored remotes) and by the
     * input guard in {@link #parseCommand}, because no free-text predicate can fail closed on git's
     * output without also refusing ordinary text. A control character that is not whitespace ends none of these
     * scans and IS masked here; it is refused upstream for a different reason - it cannot occur in a
     * legitimate authority. It does not reach the caller raw in any case: {@link #escapeControlBytes}
     * spells every such byte {@code \xNN} AFTER this walk has run.
     *
     * Scanned by hand rather than with {@link #CREDENTIAL_URL}: a regex is restarted at every
     * position, so output that merely LOOKS like a scheme ("aaa...a:@") costs O(n^2) - measured at
     * 85 s for 100k characters. This walk visits each character a bounded number of times.
     *
     * @param text git's captured output (may be {@code null})
     * @return the output with every URL userinfo replaced
     */
    static String redactCredentialUrls(String text)
    {
        if (text == null || (text.indexOf('@') < 0 && text.indexOf('?') < 0 && text.indexOf('#') < 0))
        {
            return text;
        }
        StringBuilder redacted = null;
        int copiedUpTo = 0;
        int marker = text.indexOf(SCHEME_SEPARATOR);
        while (marker >= 0)
        {
            if (!hasSchemeBefore(text, marker))
            {
                marker = text.indexOf(SCHEME_SEPARATOR, marker + SCHEME_SEPARATOR.length());
                continue;
            }
            int authorityStart = marker + SCHEME_SEPARATOR.length();
            // Computed ONCE per URL and handed to every scanner below: recomputing it inside each of
            // them would rescan the rest of the output for every URL, which is quadratic on a long
            // one. The loop then jumps straight to this boundary, so each character is visited a
            // bounded number of times.
            int limit = urlLimit(text, authorityStart);
            int userinfoEnd = userinfoEnd(text, authorityStart, limit);
            if (userinfoEnd >= 0)
            {
                if (redacted == null)
                {
                    redacted = new StringBuilder(text.length());
                }
                redacted.append(text, copiedUpTo, authorityStart).append("***@"); //$NON-NLS-1$
                copiedUpTo = userinfoEnd + 1;
            }
            // A credential can also ride in the QUERY ('...repo.git?access_token=<secret>'), where
            // there is no '@' at all. The whole query is replaced: telling a secret parameter from a
            // harmless one would mean keeping a list of every service's parameter names.
            // From the EARLIEST of '?' and '#': a fragment hides a credential just as well
            // ('...repo.git#access_token=<secret>'), and a '?' INSIDE that fragment must not make the
            // redaction start after the secret.
            int scanFrom = Math.max(copiedUpTo, authorityStart);
            int queryStart = earliest(queryStart(text, scanFrom, limit), fragmentStart(text, scanFrom, limit));
            if (queryStart >= 0)
            {
                if (redacted == null)
                {
                    redacted = new StringBuilder(text.length());
                }
                redacted.append(text, copiedUpTo, queryStart + 1).append("***"); //$NON-NLS-1$
                copiedUpTo = queryEnd(text, queryStart + 1, limit);
            }
            marker = text.indexOf(SCHEME_SEPARATOR, Math.max(copiedUpTo, limit));
        }
        if (redacted == null)
        {
            return text;
        }
        return redacted.append(text, copiedUpTo, text.length()).toString();
    }

    /**
     * ASCII whitespace, exactly what a regex {@code \s} matches without {@code UNICODE_CHARACTER_CLASS}.
     * Deliberately NOT {@link Character#isWhitespace}: a Unicode space inside a URL's userinfo must not
     * end the scan, or {@code https://secret<U+2003>name@host} would keep its secret.
     *
     * @param c the character to test
     * @return {@code true} for space, tab, newline, vertical tab, form feed and carriage return
     */
    private static boolean isAsciiWhitespace(char c)
    {
        return c == ' ' || c == '\t' || c == '\n' || c == 0x0B || c == '\f' || c == '\r';
    }

    /**
     * Whether the characters immediately before {@code marker} form a URL scheme.
     *
     * @param text the output being scanned
     * @param marker the index of {@value #SCHEME_SEPARATOR}
     * @return {@code true} when a scheme run ending at {@code marker} contains a letter
     */
    private static boolean hasSchemeBefore(String text, int marker)
    {
        boolean sawLetter = false;
        for (int i = marker - 1; i >= 0; i--)
        {
            char c = text.charAt(i);
            if (!isSchemeChar(c))
            {
                break;
            }
            sawLetter = sawLetter || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
        }
        return sawLetter;
    }

    /**
     * The first of two optional indexes ({@code -1} meaning absent).
     *
     * @param first one index, or {@code -1}
     * @param second the other index, or {@code -1}
     * @return the smaller present index, or {@code -1} when both are absent
     */
    private static int earliest(int first, int second)
    {
        if (first < 0)
        {
            return second;
        }
        if (second < 0)
        {
            return first;
        }
        return Math.min(first, second);
    }

    /**
     * Finds the {@code ?} that opens this URL's query, or {@code -1} when it has none. The search
     * stops at whitespace and at the next URL: a query belongs to the URL being scanned.
     *
     * @param text the output being scanned
     * @param from the index to start at (inside the URL)
     * @param limit where this URL stops (see {@link #urlLimit})
     * @return the index of the {@code ?}, or {@code -1}
     */
    private static int queryStart(String text, int from, int limit)
    {
        return delimiterStart(text, from, limit, '?');
    }

    /**
     * Finds the {@code #} that opens this URL's fragment, or {@code -1} when it has none.
     *
     * @param text the output being scanned
     * @param from the index to start at (inside the URL)
     * @param limit where this URL stops (see {@link #urlLimit})
     * @return the index of the {@code #}, or {@code -1}
     */
    private static int fragmentStart(String text, int from, int limit)
    {
        return delimiterStart(text, from, limit, '#');
    }

    /**
     * Finds {@code delimiter} inside the current URL.
     *
     * @param text the output being scanned
     * @param from the index to start at (inside the URL)
     * @param limit where this URL stops (see {@link #urlLimit})
     * @param delimiter the character to find
     * @return its index, or {@code -1} when the URL ends first
     */
    private static int delimiterStart(String text, int from, int limit, char delimiter)
    {
        for (int i = from; i < limit; i++)
        {
            char c = text.charAt(i);
            if (c == delimiter)
            {
                return i;
            }
            if (isAsciiWhitespace(c))
            {
                return -1;
            }
        }
        return -1;
    }

    /**
     * Where the URL that starts at {@code from} must stop being scanned: at the scheme of the NEXT
     * URL, if one follows without whitespace between them ({@code https://a/x,https://b/y}), else at
     * the end of the text. Without this bound a query search would run into the next URL and swallow
     * it - along with the credential it may carry.
     *
     * @param text the output being scanned
     * @param from the index inside the current URL
     * @return the exclusive upper bound for this URL
     */
    private static int urlLimit(String text, int from)
    {
        // Whether the scan is already inside this URL's query/fragment: there '=' and '&' join the
        // value ('?token=secret://tail' is ONE url), while in the plain part of the text they
        // separate things ('a=https://tok@host' is TWO). Tracking that is what keeps the redaction
        // from either stopping before a secret or swallowing the next URL whole.
        boolean inQueryOrFragment = false;
        for (int i = from; i < text.length(); i++)
        {
            char c = text.charAt(i);
            if (isAsciiWhitespace(c))
            {
                // The URL ended: what follows is plain text again, where '=' separates rather than
                // joins. Without this reset, one '?' anywhere would hide every later URL.
                inQueryOrFragment = false;
                continue;
            }
            if (c == '?' || c == '#')
            {
                inQueryOrFragment = true;
                continue;
            }
            if (!text.startsWith(SCHEME_SEPARATOR, i))
            {
                continue;
            }
            int schemeStart = i;
            while (schemeStart > 0 && isSchemeChar(text.charAt(schemeStart - 1)))
            {
                schemeStart--;
            }
            if (schemeStart <= from)
            {
                continue;
            }
            char before = text.charAt(schemeStart - 1);
            if (isUrlSeparator(before) || (!inQueryOrFragment && (before == '=' || before == '&')))
            {
                return schemeStart;
            }
        }
        return text.length();
    }

    /** Whether a character can separate two URLs in git's output. */
    private static boolean isUrlSeparator(char c)
    {
        return isAsciiWhitespace(c) || c == ',' || c == ';' || c == '(' || c == ')' || c == '<'
            || c == '>' || c == '"' || c == '\'' || c == '[' || c == ']' || c == '|';
    }

    /** Whether a character may appear in a URL scheme. */
    private static boolean isSchemeChar(char c)
    {
        return (Character.isLetterOrDigit(c) && c < 128) || c == '+' || c == '.' || c == '-';
    }

    /**
     * Finds where a URL's query ends - at whitespace, at the start of the NEXT URL, or at the end of
     * the text.
     *
     * @param text the output being scanned
     * @param from the index just after the {@code ?}
     * @param limit where this URL stops (see {@link #urlLimit})
     * @return the index of the first character that is no longer part of the query
     */
    private static int queryEnd(String text, int from, int limit)
    {
        for (int i = from; i < limit; i++)
        {
            if (isAsciiWhitespace(text.charAt(i)))
            {
                return i;
            }
        }
        return limit;
    }

    /**
     * Finds the {@code @} that closes a URL's userinfo.
     *
     * @param text the output being scanned
     * @param from the index just after {@value #SCHEME_SEPARATOR}
     * @param limit where this URL stops (see {@link #urlLimit})
     * @return the index of the LAST {@code @} before the authority ends, or {@code -1} when this URL
     *         carries no userinfo
     */
    private static int userinfoEnd(String text, int from, int limit)
    {
        int lastAt = -1;
        for (int i = from; i < limit; i++)
        {
            char c = text.charAt(i);
            if (c == '@')
            {
                // Keep going: git accepts an email-style user name, so
                // 'https://user@example.com:token@host/r.git' has its REAL separator at the last '@'.
                // Stopping at the first would leave ':token' in the output.
                lastAt = i;
                continue;
            }
            if (c == '/' || c == '?' || c == '#' || isAsciiWhitespace(c))
            {
                return lastAt;
            }
        }
        return lastAt;
    }

    /** @return a thread-safe snapshot of the drained output so far. */
    private static String snapshot(OutputBuffer out)
    {
        return capture(out, false).text;
    }

    /**
     * The captured output AND the truncation flag that produced it, read under ONE lock.
     * <p>
     * Reading the flag separately after the snapshot has no happens-before edge to the drain thread
     * that sets it, so a late flip could report {@code truncated} for text the snapshot did not treat
     * as truncated.
     * <p>
     * This is also the ONE place where git's output is made safe to hand on, in this order: the
     * dangling-URL cut, the credential redaction, then {@link #escapeControlBytes}, then the budget.
     * <p>
     * <b>The escaping runs AFTER the redaction because that order is LOAD-BEARING</b>, not because it
     * is tidier. Escaping replaces a control byte with a backslash and three more characters, and
     * {@link #urlLimit} decides where one URL ends by finding the next {@code ://}, walking BACK over
     * its scheme characters and asking whether what stands in front of them separates two URLs. The
     * byte being replaced - VT, say - does separate them ({@link #isUrlSeparator}); the backslash put
     * in its place does not, and {@code x} plus the two hex digits are all scheme characters, so the
     * walk back runs into that backslash and the boundary is LOST. Escape first and
     * {@code https://public/path<VT>https://secret@host/repo} comes back with {@code secret} intact:
     * the second URL is swallowed into the first one's span, the first one's own scan stops at its
     * {@code /} having found no {@code @}, and the second URL is never examined at all. Pinned by
     * {@code GitToolTest.testEscapingRunsAfterRedactionSoASecondUrlsCredentialIsStillMasked}.
     * <p>
     * The budget is re-checked AFTER escaping because {@link #MAX_OUTPUT_CHARS} is enforced by the
     * drain on what git PRINTED, and one byte becomes four characters. The cap exists to bound the
     * caller's context, so it bounds what is SENT: text that crosses it only once escaped is cut
     * back by {@link #cutToEscapeBoundary} and reported as truncated.
     *
     * @param out the shared output buffer
     * @param complete whether the drain finished, i.e. the buffer cannot be mid-write
     * @return both values, consistent with each other
     */
    static Capture capture(OutputBuffer out, boolean complete)
    {
        synchronized (out.monitor)
        {
            // The flag is read under the SAME lock the drain thread appends (and sets it) with: a
            // plain read could still see 'false' for a drain that is alive past join(), and the
            // half-written URL that flag guards would then be returned unredacted.
            String text = out.text.toString();
            boolean cut = out.truncated;
            // The dangling tail is dropped for an INCOMPLETE drain too, not only for cap-truncated
            // output: a background child can be mid-write when we capture, and a half-written
            // 'https://<secret' carries no '@' for the redaction to recognise.
            String safe = escapeControlBytes(
                redactCredentialUrls(cut || !complete ? dropTruncatedUrlTail(text) : text));
            if (safe.length() > MAX_OUTPUT_CHARS)
            {
                // The escaping turned bytes into four characters each and pushed the text past the
                // cap the drain enforced on git's own output; the cap bounds what is SENT.
                safe = cutToEscapeBoundary(safe, MAX_OUTPUT_CHARS);
                cut = true;
            }
            return new Capture(safe, cut);
        }
    }

    /** Owns the output text, truncation flag and their shared monitor. */
    static final class OutputBuffer
    {
        private final Object monitor = new Object();
        final StringBuilder text = new StringBuilder();
        boolean truncated;
    }

    /** An output snapshot together with the truncation flag it was taken with. */
    static final class Capture
    {
        final String text;
        final boolean truncated;

        Capture(String text, boolean truncated)
        {
            this.text = text;
            this.truncated = truncated;
        }
    }

    /**
     * Escapes the control bytes git prints verbatim, as {@code \xNN} with two lowercase hex digits.
     * <p>
     * Git hands a commit message, an annotated-tag body, a diff hunk or a log line back BYTE FOR
     * BYTE - measured on git 2.35.1 - so an {@code ESC[31m} somebody committed is an ANSI command to
     * any client that renders this output in a terminal, and a {@code 0x01} is invisible to whatever
     * reads it. Every C0 character (0x00-0x1F) and DEL (0x7F) is escaped here EXCEPT tab, LF and CR:
     * those three ARE the structure of {@code status --short}, {@code diff} and {@code log}, and
     * escaping them would destroy the output instead of protecting it. Everything from 0x20 up
     * passes through untouched EXCEPT DEL: non-ASCII letters, emoji and surrogate pairs all survive
     * as they stand, and so do the C1 controls (0x80-0x9F), which this deliberately does not touch.
     * <p>
     * <b>The boundary</b>, stated the way {@code MarkdownUtils.inlineCode} states its own: the
     * backslash is NOT escaped. Output that literally spells the four characters {@code \x01} is
     * therefore indistinguishable from output that carried the byte, and no reader can tell them
     * apart. That ambiguity is accepted deliberately - escaping the backslash would rewrite every
     * Windows path and every literal {@code \n} in every commit message, which is far more invasive
     * than the ambiguity it would remove. This is a safeguard on how the output RENDERS, not a
     * reversible encoding: nothing here can be decoded back to the exact bytes git printed.
     *
     * @param text git's captured output, never {@code null}
     * @return the text with its control bytes escaped, or the SAME instance when none needed it
     */
    static String escapeControlBytes(String text)
    {
        int first = -1;
        for (int i = 0; i < text.length(); i++)
        {
            if (mustEscape(text.charAt(i)))
            {
                first = i;
                break;
            }
        }
        if (first < 0)
        {
            return text; // the ordinary case: no copy at all
        }
        StringBuilder escaped = new StringBuilder(text.length() + ESCAPE_HEADROOM_CHARS);
        escaped.append(text, 0, first);
        for (int i = first; i < text.length(); i++)
        {
            char c = text.charAt(i);
            if (mustEscape(c))
            {
                escaped.append(ESCAPE_PREFIX)
                    .append(Character.forDigit((c >> 4) & 0x0F, 16))
                    .append(Character.forDigit(c & 0x0F, 16));
            }
            else
            {
                escaped.append(c);
            }
        }
        return escaped.toString();
    }

    /**
     * @param c a character of git's output
     * @return whether it is a control byte that must not travel to the caller as it stands
     */
    private static boolean mustEscape(char c)
    {
        // Tab, LF and CR are git's own structure and are deliberately exempt - see
        // escapeControlBytes.
        return (c < 0x20 || c == 0x7F) && c != '\t' && c != '\n' && c != '\r';
    }

    /**
     * Cuts escaped output back to {@code budget} characters without ever splitting a {@code \xNN}
     * escape.
     * <p>
     * The walk back skips anything that could be HALF an escape - a trailing backslash, a trailing
     * {@code \x}, a trailing {@code \x} plus one hex digit - so a reader never has to guess whether
     * the tail is data or a cut-off escape. A run of trailing backslashes is walked off entirely: at
     * a cut boundary a backslash cannot be told from the start of an escape this class produced, and
     * the invariant is worth more than those few characters of an output that was being truncated
     * anyway. A trailing high surrogate goes the same way, for the reason
     * {@link #dropTruncatedUrlTail} gives: a lone one serializes as a replacement character.
     *
     * @param text the already-escaped output
     * @param budget the maximum number of characters that may be returned
     * @return {@code text} cut to at most {@code budget} characters at a safe boundary, or the SAME
     *         instance when it already fits
     */
    static String cutToEscapeBoundary(String text, int budget)
    {
        if (text.length() <= budget)
        {
            return text;
        }
        int cut = budget;
        while (cut > 0
            && (endsInHalfAnEscape(text, cut) || Character.isHighSurrogate(text.charAt(cut - 1))))
        {
            cut--;
        }
        return text.substring(0, cut);
    }

    /**
     * @param text the already-escaped output
     * @param end the exclusive end of the candidate cut, at least 1
     * @return whether {@code text[0, end)} ends in a prefix of a {@code \xNN} escape
     */
    private static boolean endsInHalfAnEscape(String text, int end)
    {
        char last = text.charAt(end - 1);
        if (last == '\\')
        {
            return true;
        }
        if (end >= 2 && last == 'x' && text.charAt(end - 2) == '\\')
        {
            return true;
        }
        // A hex digit of EITHER case ends the candidate: this class writes lowercase, so answering
        // conservatively here can only ever cost one character of a text that was being cut anyway.
        return end >= 3 && Character.digit(last, 16) >= 0 && text.charAt(end - 2) == 'x'
            && text.charAt(end - 3) == '\\';
    }

    /**
     * Cuts a URL that the output cap split in half.
     * <p>
     * The cap can fall between a credential and the {@code @} that ends it, leaving
     * {@code https://ghp_secret} with no separator behind - which the redaction scan cannot recognise
     * as userinfo, so the secret would be returned verbatim. When the output WAS truncated, any
     * trailing {@code scheme://...} whose authority never ended is therefore dropped before redaction
     * runs. An {@code @} does NOT count as an end here: a split
     * {@code https://user@example.com:ghp_secret} carries one and still hides a secret behind it.
     *
     * @param text the captured output
     * @return the output without a dangling, possibly half-written URL
     */
    private static String dropTruncatedUrlTail(String text)
    {
        // A cut that lands between the halves of a surrogate pair would leave a lone high surrogate,
        // which serializes as a replacement character - drop it before anything else looks at the
        // text.
        if (!text.isEmpty() && Character.isHighSurrogate(text.charAt(text.length() - 1)))
        {
            text = text.substring(0, text.length() - 1);
        }
        int marker = text.lastIndexOf(SCHEME_SEPARATOR);
        if (marker < 0)
        {
            return text;
        }
        for (int i = marker + SCHEME_SEPARATOR.length(); i < text.length(); i++)
        {
            char c = text.charAt(i);
            if (c == '/' || c == '?' || c == '#' || isAsciiWhitespace(c))
            {
                // The authority ended, so the URL is complete whatever follows.
                return text;
            }
        }
        return text.substring(0, marker) + "[... url truncated]"; //$NON-NLS-1$
    }

    /**
     * Waits for git to exit by the call's shared deadline, collecting its descendants as it runs.
     * <p>
     * The wait is POLLED rather than a single blocking one because a descendant can only be observed
     * while the parent is alive: once git exits, its children are re-parented and
     * {@link Process#descendants()} no longer reports them - and a hook, filter, credential helper or
     * ssh wrapper may background exactly such a child, which would then hold the output pipe forever.
     *
     * @param process the git process
     * @param descendants the collected handles, appended to as they appear
     * @param deadline the call's shared deadline in {@link System#nanoTime()} terms
     * @return {@code true} when git exited within the timeout
     */
    private static boolean awaitExit(Process process, List<ProcessHandle> descendants, long deadline)
        throws InterruptedException
    {
        for (long remaining = deadline - System.nanoTime(); remaining > 0;
            remaining = deadline - System.nanoTime())
        {
            captureDescendants(process, descendants);
            // The last slice is clamped to what is LEFT of the budget, so polling can never stretch
            // the timeout past TIMEOUT_SECONDS.
            long slice = Math.min(DESCENDANT_POLL_MILLIS, TimeUnit.NANOSECONDS.toMillis(remaining) + 1);
            if (process.waitFor(slice, TimeUnit.MILLISECONDS))
            {
                return true;
            }
        }
        return !process.isAlive();
    }

    /**
     * Adds the process' current descendants to {@code sink}, ignoring the ones already there.
     * Best-effort: on a platform (or under a security manager) where the JVM refuses to enumerate
     * them, the command's own result must not be lost over it.
     *
     * @param process the git process
     * @param sink the collected handles
     */
    private static void captureDescendants(Process process, List<ProcessHandle> sink)
    {
        try
        {
            process.descendants().forEach(handle -> {
                if (!sink.contains(handle))
                {
                    sink.add(handle);
                }
            });
        }
        catch (RuntimeException e) // NOSONAR cleanup is best-effort by contract
        {
            Activator.logError("git: listing child processes failed", e); //$NON-NLS-1$
        }
    }

    /**
     * Force-kills {@code process} AND every descendant captured at call time (a hook / ssh / helper child),
     * then awaits each against a shared deadline so the kill is real - and no orphan keeps holding the
     * output pipe - before we return. Best-effort and platform-dependent, but never throws.
     */
    private static void killTree(Process process)
    {
        killTree(process, System.nanoTime() + TimeUnit.SECONDS.toNanos(KILL_GRACE_SECONDS));
    }

    /**
     * As {@link #killTree(Process)}, but bounded by an EXISTING deadline so teardown cannot be added
     * on top of the budget the call already spent (the timeout path would otherwise pay 120 s plus a
     * fresh grace period, twice).
     *
     * @param process the process to kill together with its captured descendants
     * @param deadlineNanos the call's deadline in {@link System#nanoTime()} terms
     */
    private static void killTree(Process process, long deadlineNanos)
    {
        List<ProcessHandle> descendants = new ArrayList<>();
        try
        {
            process.descendants().forEach(descendants::add);
        }
        catch (RuntimeException e) // NOSONAR descendants() is best-effort and platform-dependent
        {
            Activator.logError("git: enumerating process descendants failed", e); //$NON-NLS-1$
        }
        // Acquire the parent handle ONCE inside a guard - toHandle() can throw
        // UnsupportedOperationException/SecurityException, which must not skip the parent kill.
        ProcessHandle parent = null;
        try
        {
            parent = process.toHandle();
        }
        catch (RuntimeException e) // NOSONAR fall back to the Process API below
        {
            Activator.logError("git: obtaining the process handle failed; using the Process API", e); //$NON-NLS-1$
        }

        // Destroy the parent INDEPENDENTLY of any descendant failure, and guard each descendant kill so
        // one platform hiccup cannot stop the loop before the rest (and the parent) are killed.
        if (parent != null)
        {
            destroyQuietly(parent);
        }
        else
        {
            destroyProcessQuietly(process);
        }
        for (ProcessHandle handle : descendants)
        {
            destroyQuietly(handle);
        }
        if (parent != null)
        {
            awaitExitQuietly(parent, deadlineNanos);
        }
        else
        {
            try
            {
                // The SAME deadline as the handle path: a fallback must not extend the budget either.
                long remaining = deadlineNanos - System.nanoTime();
                process.waitFor(Math.max(0, TimeUnit.NANOSECONDS.toMillis(remaining)),
                    TimeUnit.MILLISECONDS);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
        }
        for (ProcessHandle handle : descendants)
        {
            awaitExitQuietly(handle, deadlineNanos);
        }
    }

    /** {@code Process.destroyForcibly()} fallback that never propagates a failure (handle-less path). */
    private static void destroyProcessQuietly(Process process)
    {
        try
        {
            process.destroyForcibly();
        }
        catch (RuntimeException e) // NOSONAR best-effort: killing must not throw out of cleanup
        {
            Activator.logError("git: destroying the process failed", e); //$NON-NLS-1$
        }
    }

    /** {@code destroyForcibly()} that never propagates a platform/permission failure. */
    private static void destroyQuietly(ProcessHandle handle)
    {
        try
        {
            handle.destroyForcibly();
        }
        catch (RuntimeException e) // NOSONAR best-effort: killing must not throw out of cleanup
        {
            Activator.logError("git: destroying a process handle failed", e); //$NON-NLS-1$
        }
    }

    /** Waits for {@code handle} to exit, bounded by the shared {@code deadlineNanos}; never throws. */
    private static void awaitExitQuietly(ProcessHandle handle, long deadlineNanos)
    {
        long remaining = deadlineNanos - System.nanoTime();
        if (remaining <= 0)
        {
            return;
        }
        try
        {
            handle.onExit().get(remaining, TimeUnit.NANOSECONDS);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
        catch (Exception e) // NOSONAR timed out or already gone; best-effort cleanup
        {
            // cannot wait longer than the shared deadline
        }
    }

    /**
     * The hardening options this tool prepends to every git call, exposed so a unit test can assert
     * the non-interactive guarantees without spawning git. Package-private on purpose.
     *
     * @return the config tokens applied to a call
     */
    static List<String> nonInteractiveConfigForTest()
    {
        return withNonInteractiveConfig(List.of("git")); //$NON-NLS-1$
    }

    /**
     * Inserts {@code -c core.askPass=} right after the {@code git} executable, so a {@code core.askPass}
     * configured in the machine's gitconfig cannot pop a GUI credential dialog for this call. The
     * caller-supplied tokens are untouched (and {@code --config}/{@code --config-env} stay blocked for
     * them), so this adds no new injection surface.
     *
     * @param argv the parsed command ({@code git} first)
     * @return a new argv with the non-interactive config option applied
     */
    private static List<String> withNonInteractiveConfig(List<String> argv)
    {
        List<String> command = new ArrayList<>(argv.size() + 2);
        command.add(argv.get(0));
        command.add("-c"); //$NON-NLS-1$
        command.add("core.askPass="); //$NON-NLS-1$
        // GIT_TERMINAL_PROMPT / core.askPass cover git's own prompts, NOT a credential HELPER: a
        // GUI-capable one (Git Credential Manager) pops its own window when no credential is cached.
        // credential.interactive=false is the documented knob that keeps such a helper silent, so a
        // missing credential fails fast instead of blocking an unattended call on a dialog. Helpers
        // that do not know the key ignore it, so a cached credential still works as before.
        command.add("-c"); //$NON-NLS-1$
        command.add("credential.interactive=false"); //$NON-NLS-1$
        // A configured commit.gpgSign / tag.gpgSign would launch gpg-agent's pinentry - a GUI prompt
        // none of the other settings cover. Signing is work an unattended agent cannot complete, so it
        // is off for this call; the caller cannot force it back on (-S / --gpg-sign are blocked).
        command.add("-c"); //$NON-NLS-1$
        command.add("commit.gpgSign=false"); //$NON-NLS-1$
        command.add("-c"); //$NON-NLS-1$
        command.add("tag.gpgSign=false"); //$NON-NLS-1$
        command.add("-c"); //$NON-NLS-1$
        command.add("push.gpgSign=false"); //$NON-NLS-1$
        // tag.forceSignAnnotated=true signs an annotated tag even with tag.gpgSign=false.
        command.add("-c"); //$NON-NLS-1$
        command.add("tag.forceSignAnnotated=false"); //$NON-NLS-1$
        // THE signing guarantee: with no usable gpg program, any signing request - however it was
        // spelled, and whatever the repository config says - fails immediately with a git error
        // instead of opening the gpg-agent pinentry dialog an unattended session cannot answer.
        command.add("-c"); //$NON-NLS-1$
        command.add("gpg.program=" + SIGNING_DISABLED_PROGRAM); //$NON-NLS-1$
        command.add("-c"); //$NON-NLS-1$
        command.add("gpg.openpgp.program=" + SIGNING_DISABLED_PROGRAM); //$NON-NLS-1$
        command.add("-c"); //$NON-NLS-1$
        command.add("gpg.x509.program=" + SIGNING_DISABLED_PROGRAM); //$NON-NLS-1$
        command.add("-c"); //$NON-NLS-1$
        command.add("gpg.ssh.program=" + SIGNING_DISABLED_PROGRAM); //$NON-NLS-1$
        // With gpg.format=ssh and no user.signingKey, git runs this helper BEFORE the signing program
        // - a configured one could prompt. Empty it so key discovery cannot become interactive.
        command.add("-c"); //$NON-NLS-1$
        command.add("gpg.ssh.defaultKeyCommand="); //$NON-NLS-1$
        // Keep repository-specified helper programs out of unattended reads. Filters and
        // credential helpers remain a trust boundary. Git treats /dev/null as the disabled hooks path.
        command.addAll(List.of("-c", "safe.bareRepository=explicit", "-c", "core.fsmonitor=false", //$NON-NLS-1$
            "-c", "core.hooksPath=/dev/null")); //$NON-NLS-1$
        if (argv.size() > 1)
        {
            String subcommand = argv.get(1);
            command.add(subcommand);
            if ("diff".equals(subcommand) || "show".equals(subcommand) || "log".equals(subcommand)) //$NON-NLS-1$
            {
                command.add("--no-ext-diff"); //$NON-NLS-1$
                command.add("--no-textconv"); //$NON-NLS-1$
            }
            command.addAll(argv.subList(2, argv.size()));
        }
        return command;
    }

    /**
     * Sets the safe, non-interactive git environment and drops inherited {@code GIT_*} variables that
     * could redirect git to another repository, config, object store, exec-path or proxy program than the
     * resolved one. Auth-related variables (SSH, credential helpers, {@code HOME}, {@code PATH}) and the
     * machine's own {@code ~/.gitconfig} are deliberately KEPT: authentication and repository config are
     * the machine's, exactly like the developer's terminal.
     */
    private static void hardenEnv(Map<String, String> env, File workTree, String gitExecutable)
    {
        env.put("GIT_TERMINAL_PROMPT", "0"); // a missing credential fails fast, never a hanging prompt //$NON-NLS-1$ //$NON-NLS-2$
        env.put("GIT_PAGER", "cat"); // never invoke a pager (would block) //$NON-NLS-1$ //$NON-NLS-2$
        env.put("GIT_OPTIONAL_LOCKS", "0"); //$NON-NLS-1$ //$NON-NLS-2$
        // Restrict transports to the safe, well-known set so a remote like 'ext::sh -c <cmd>' / 'fd::'
        // (transport-helper protocols that run an arbitrary command) is refused regardless of config.
        // WITHOUT 'file': a remote already configured as 'file:///elsewhere' (a backup mirror, a
        // network drive, leftover config) would otherwise be reachable BY NAME - 'push backup' carries
        // no URL for any parser guard to inspect, and git would read, or on a push WRITE, a repository
        // outside the project. This env setting also overrides a repo-level protocol.file.allow.
        env.put("GIT_ALLOW_PROTOCOL", "git:ssh:http:https:ftp:ftps"); //$NON-NLS-1$ //$NON-NLS-2$
        // A command that needs an editor (e.g. 'commit' with no -m) fails fast instead of hanging on one.
        env.put("GIT_EDITOR", "false"); //$NON-NLS-1$ //$NON-NLS-2$
        env.put("GIT_SEQUENCE_EDITOR", "false"); //$NON-NLS-1$ //$NON-NLS-2$
        // OpenSSH >= 8.4: never fall back to a GUI askpass, whatever ssh command ends up running.
        env.put("SSH_ASKPASS_REQUIRE", "never"); //$NON-NLS-1$ //$NON-NLS-2$
        // GIT_TERMINAL_PROMPT=0 silences git's OWN prompt but not the ssh child: OpenSSH defaults to
        // BatchMode=no, so a key with a passphrase (or an unknown host) would block a push/fetch on an
        // interactive prompt. Force ssh non-interactive too - unattended safety, the project rule.
        // BUT only when the user has NOT configured an ssh command: GIT_SSH_COMMAND overrides
        // core.sshCommand, so setting it unconditionally would discard the custom identity / port /
        // wrapper that makes the remote work in the user's own terminal. When they configured one we
        // leave it alone and rely on the askpass settings above plus the call timeout.
        if (env.get("GIT_SSH_COMMAND") == null && configuredSshCommand(workTree, gitExecutable) == null) //$NON-NLS-1$
        {
            env.put("GIT_SSH_COMMAND", "ssh -oBatchMode=yes"); //$NON-NLS-1$ //$NON-NLS-2$
            // An inherited GIT_SSH_VARIANT (e.g. 'plink') would make git format the arguments for
            // another client than the OpenSSH one forced just above.
            env.put("GIT_SSH_VARIANT", "ssh"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        scrubInheritedGitEnv(env);
    }

    /**
     * Removes the inherited variables that would redirect git to another repository, feed it inline
     * configuration, or open an interactive credential dialog.
     * <p>
     * Applied to the {@link #configuredSshCommand} probe as well as the real call: the probe decides
     * whether an ssh command is configured, so it has to read the configuration the real call will
     * actually use - a {@code GIT_CONFIG_*} the real call drops must not steer that answer.
     *
     * @param env the process environment to scrub in place
     */
    private static void scrubInheritedGitEnv(Map<String, String> env)
    {
        for (String redirect : new String[]{
            "GIT_DIR", "GIT_WORK_TREE", "GIT_COMMON_DIR", "GIT_INDEX_FILE", "GIT_NAMESPACE", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "GIT_OBJECT_DIRECTORY", "GIT_ALTERNATE_OBJECT_DIRECTORIES", "GIT_EXEC_PATH", "GIT_SHALLOW_FILE", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "GIT_CONFIG", "GIT_CONFIG_GLOBAL", "GIT_CONFIG_SYSTEM", "GIT_CONFIG_COUNT", "GIT_CONFIG_PARAMETERS", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "GIT_EXTERNAL_DIFF", "GIT_PROXY_COMMAND", //$NON-NLS-1$ //$NON-NLS-2$
            // An askpass helper would pop a GUI credential dialog in a desktop EDT session (git tries
            // GIT_ASKPASS, then core.askPass, then SSH_ASKPASS) - drop the env ones here; the config
            // one is neutralized per-call with '-c core.askPass=' (see buildCommand).
            "GIT_ASKPASS", "SSH_ASKPASS"}) // interactive credential dialogs //$NON-NLS-1$ //$NON-NLS-2$
        {
            env.remove(redirect);
        }
        // The whole GIT_TRACE* family, not just the legacy variable: a Trace2 target
        // (GIT_TRACE2 / GIT_TRACE2_EVENT / GIT_TRACE2_PERF) may be an absolute path or a socket, so
        // an inherited one would write every command's argv outside the repository.
        // Case-insensitively: Windows environment lookup ignores case, so an inherited
        // 'Git_Trace2_Event' would survive an exact-prefix test and still write outside the repo.
        env.keySet().removeIf(name -> name.toUpperCase(Locale.ROOT).startsWith("GIT_TRACE")); //$NON-NLS-1$
    }

    /** Drains the process' combined output into {@code out}, stopping appends at {@link #MAX_OUTPUT_CHARS}. */
    private static void drainBounded(Process process, OutputBuffer out)
    {
        try (BufferedReader reader =
            new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)))
        {
            char[] buffer = new char[4096];
            int read;
            while ((read = reader.read(buffer)) != -1)
            {
                synchronized (out.monitor)
                {
                    int room = MAX_OUTPUT_CHARS - out.text.length();
                    if (room <= 0)
                    {
                        out.truncated = true;
                        continue; // keep draining (so the process does not block on a full pipe), but stop storing
                    }
                    out.text.append(buffer, 0, Math.min(read, room));
                    if (read > room)
                    {
                        out.truncated = true;
                    }
                }
            }
        }
        catch (IOException e)
        {
            // The process was killed or the stream closed; whatever was captured is returned as-is.
            Activator.logError("git: reading process output failed", e); //$NON-NLS-1$
        }
    }

    /** Thrown by the parser when a command is outside the safe contract; its message is the tool error. */
    static final class CommandRejectedException extends Exception
    {
        private static final long serialVersionUID = 1L;

        CommandRejectedException(String message)
        {
            super(message);
        }
    }

}
