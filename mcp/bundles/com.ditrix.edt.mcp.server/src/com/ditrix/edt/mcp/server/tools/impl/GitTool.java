/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolAnnotations;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.git.GitCommand;
import com.ditrix.edt.mcp.server.utils.BackgroundJobPolling;
import com.ditrix.edt.mcp.server.utils.git.GitCheckoutJobs;

/**
 * Runs a git command in a project's repository via the real {@code git} CLI - the non-UI equivalent of
 * typing it in a terminal. The agent sends a shell-style command STRING (e.g. {@code status},
 * {@code commit -m "fix"}, {@code push origin main}); the tool PARSES it, accepts only a safe
 * whitelist of subcommands, and executes {@code git} with a clean argument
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
 * visibility, does not turn it on). Runs on a bounded external process off the
 * UI thread (120 s; 30 minutes for the subcommands that run as a background job); a timeout kills the process tree.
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
    public static final String NAME = GitCommand.NAME;

    private static final String KEY_COMMAND = "command"; //$NON-NLS-1$

    private static final String KEY_WAIT_SECONDS = "waitSeconds"; //$NON-NLS-1$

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
            + "checkout, stash) change the repository. 'clone <url> <directory>' takes no projectName. clone, " //$NON-NLS-1$
            + "fetch, pull, push and merge run in background: an unfinished call returns a jobId - poll " //$NON-NLS-1$
            + "get_job_status, do not call again. " //$NON-NLS-1$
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
            .integerProperty(KEY_WAIT_SECONDS,
                "Per-call wait of clone, fetch, pull, push and merge, default 20, integer 0..45; expiry does not " //$NON-NLS-1$
                + "cancel the command. Other subcommands ignore it.", 0, GitCheckoutJobs.MAX_WAIT_SECONDS) //$NON-NLS-1$
            .build();
    }

    @Override
    public String getOutputSchema()
    {
        return JsonSchemaBuilder.object()
            .booleanProperty("success", "Whether git exited with code 0; true for a command still running " //$NON-NLS-1$ //$NON-NLS-2$
                + "in the background (status 'running')", true) //$NON-NLS-1$
            .stringProperty("error", "Actionable message when success is false (rejected command, git " //$NON-NLS-1$ //$NON-NLS-2$
                + "non-zero exit, timeout, or a run failure)") //$NON-NLS-1$
            .integerProperty(GitCommand.KEY_EXIT_CODE, "The git process exit code (0 = success); absent on a rejected " //$NON-NLS-1$
                + "command or a run/timeout failure") //$NON-NLS-1$
            .stringProperty(GitCommand.KEY_COMMAND, "Display form of the command that was run ('git ...', arguments " //$NON-NLS-1$
                + "joined by spaces - not an exact re-quoting)") //$NON-NLS-1$
            .stringProperty(GitCommand.KEY_OUTPUT, "Combined stdout+stderr from git (bounded); also present on " //$NON-NLS-1$
                + "timeout. C0 control bytes (0x00-0x1F) and DEL (0x7F) arrive escaped as \\xNN; tab, LF " //$NON-NLS-1$
                + "and CR are kept as-is, and C1 (0x80-0x9F) is not touched; text that literally spells " //$NON-NLS-1$
                + "\\x01 is indistinguishable from the byte") //$NON-NLS-1$
            .booleanProperty(GitCommand.KEY_TRUNCATED, "Present and true when 'output' was truncated to the size cap") //$NON-NLS-1$
            .stringProperty(GitCommand.KEY_NEXT_STEP, "Present while a job runs (how to follow it) and after a " //$NON-NLS-1$
                + "successful 'init' or 'clone': what is left to do in EDT (connect the repository / import the cloned " //$NON-NLS-1$
                + "projects)") //$NON-NLS-1$
            .stringProperty(GitCommand.KEY_JOB_ID, "The background job of a command still running (poll " //$NON-NLS-1$
                + "get_job_status), or of a 'clone'") //$NON-NLS-1$
            .stringProperty(GitCommand.KEY_STATUS, "The job's state: running; for an ended 'clone' done, " //$NON-NLS-1$
                + "failed or cancelled") //$NON-NLS-1$
            .stringProperty(GitCommand.KEY_DIRECTORY, "'clone' only: the directory cloned into, as '<root>/<path>'") //$NON-NLS-1$
            .stringArrayProperty(GitCommand.KEY_WARNINGS, "'clone' only: what the git integration bundled with EDT cannot " //$NON-NLS-1$
                + "use in the new repository (a SHA-256 or partial clone), or a staging directory left behind") //$NON-NLS-1$
            .booleanProperty(GitCommand.KEY_CLEANED_UP, "'clone' only, on failure: whether what the clone wrote was " //$NON-NLS-1$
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
        Integer waitSeconds = BackgroundJobPolling.readWaitSeconds(params, KEY_WAIT_SECONDS,
            GitCheckoutJobs.DEFAULT_WAIT_SECONDS, GitCheckoutJobs.MAX_WAIT_SECONDS);
        if (waitSeconds == null)
        {
            return BackgroundJobPolling.waitSecondsError(KEY_WAIT_SECONDS,
                params.get(KEY_WAIT_SECONDS), GitCheckoutJobs.DEFAULT_WAIT_SECONDS,
                GitCheckoutJobs.MAX_WAIT_SECONDS);
        }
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
        GitCommand invocation;
        try
        {
            invocation = new GitCommand(command);
        }
        catch (GitCommand.CommandRejectedException e)
        {
            return ToolResult.error(e.getMessage()).toJson();
        }

        if (invocation.requiresProject())
        {
            err = JsonUtils.requireArguments(params, McpKeys.PROJECT_NAME);
            if (err != null)
            {
                return err;
            }
        }
        return invocation.execute(projectName, waitSeconds.intValue());
    }
}
