/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.List;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.swt.SWTException;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;

import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.HostKind;
import com.ditrix.edt.mcp.server.preferences.ConsentSettingsService;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.ui.DestructiveConsentDialog;

/**
 * The single decision point that asks the human for consent before a destructive
 * MCP write. Every gated tool calls {@link #requireConsent(String, ConsentPreview)}
 * at its confirm-point, AFTER it has computed its preview data and BEFORE the actual
 * mutation. On {@link ConsentDecision#REJECT} the caller returns an error and mutates
 * NOTHING; on {@link ConsentDecision#ALLOW} the behaviour is byte-identical to
 * before the gate existed.
 *
 * <p><b>Decision order</b> (each step reuses an existing plugin idiom):
 * <ol>
 *   <li>The explicit {@link HostKind#HEADLESS} host always allows, with or without the env override,
 *       and logs the same redacted tool/preview audit at INFO, naming the headless host.</li>
 *   <li><b>env {@code EDT_MCP_DESTRUCTIVE_CONSENT}</b> ({@code allow}/{@code ask},
 *       case-insensitive, read like {@code Toolsets.ENV_PROGRESSIVE_DISCLOSURE}) —
 *       {@code allow} WINS and returns {@link ConsentDecision#ALLOW} without any UI.
 *       This is the automated-run bypass the destructive e2e suite relies on, and the
 *       windowed unattended bypass; each such allow
 *       logs an audit line naming the tool and its preview.</li>
 *   <li><b>Windowed unattended</b>: if there is no live workbench display or no active shell
 *       (via {@link LaunchLifecycleUtils#workbenchDisplayOrNull()} /
 *       {@link LaunchLifecycleUtils#grabActiveShell()}) →
 *       {@link ConsentDecision#UNATTENDED} plus a logged info line. NEVER
 *       {@code syncExec} against a null/disposed display; NEVER block. This step
 *       REFUSES: with no human to ask, consent for an unattended run is the operator's
 *       to grant at launch (step 1), not the missing display's to grant for them.</li>
 *   <li><b>In-memory session-allow</b>: a per-tool {@link Set} populated by the
 *       dialog's "Allow for session" button. A gated tool the user allowed for the
 *       session this EDT run proceeds without a dialog.</li>
 *   <li><b>Preference level</b> via {@link ConsentSettingsService}:
 *       {@code ALLOW_ALL} → allow; {@code PER_TOOL} + the tool is in the allow-set →
 *       allow; otherwise ({@code ASK_ALWAYS}, or {@code PER_TOOL} + not allowed) →
 *       prompt.</li>
 *   <li><b>Dialog</b>: open {@link DestructiveConsentDialog}, time-bounded to
 *       {@link #promptWaitSeconds()} on BOTH threading paths. Allow = OK,
 *       Reject = CANCEL, "Allow for session" adds the tool to the session set.
 *       Already on the UI thread ({@code Display.getCurrent() != null}) — the NORMAL
 *       path for the gated tools whose whole {@code execute()} is marshalled onto the
 *       UI thread before the gate is ever reached ({@code delete_metadata} /
 *       {@code modify_metadata} via {@code AbstractMetadataWriteTool}'s
 *       {@code syncExec}, {@code rename_metadata_object} via its own) — the dialog
 *       opens directly and a pre-scheduled {@link Display#timerExec} closer fires
 *       inside {@code open()}'s nested event loop to auto-close it on timeout
 *       ({@link #promptOnUiThread}). Otherwise (an MCP worker thread —
 *       {@code delete_project} / {@code delete_infobase} / {@code update_database} /
 *       {@code infobase_sessions} / {@code merge_rules} call the gate straight from the worker)
 *       the dialog is opened via
 *       {@code display.asyncExec} (NOT {@code syncExec}, so the UI thread is never
 *       blocked waiting on the worker) and the worker awaits a decision up to the
 *       timeout ({@link #promptWithTimeout}). Both paths race through the same
 *       decide-once {@link ConsentArbiter}: whichever side decides first wins; on a
 *       timeout win the verdict is {@link ConsentDecision#TIMEOUT} and the dialog
 *       shell is closed (best-effort) so it does not linger.</li>
 * </ol>
 *
 * <p><b>Invariant:</b> every path is bounded, and the shell probe is what any of them can wait
 * on. Two never wait, whichever thread asks: the env bypass (step 1) and a display-less EDT (the
 * probe answers NO_SHELL at once when there is no display). On a live workbench the probe comes
 * first, and its cost depends on the CALLER's thread. Asked ON the UI thread it reads the shell
 * inline and waits for nothing — so a non-ASK path (level-2 / session / per-tool-allowed)
 * returns immediately, and nothing can deadlock. Asked from a worker it posts the question and
 * waits at most {@link #SHELL_PROBE_TIMEOUT_MS} ms — the non-ASK paths included, because the
 * probe deliberately precedes the policy (see step 2). Beyond the probe the dialog paths wait at
 * most {@link #promptWaitSeconds()} (issue #277); and a non-
 * {@link ConsentDecision#ALLOW} verdict ({@link ConsentDecision#REJECT},
 * {@link ConsentDecision#TIMEOUT}, {@link ConsentDecision#UNATTENDED} or
 * {@link ConsentDecision#UI_UNRESPONSIVE}) mutates nothing
 * (it only returns the decision, and the caller turns it into an error via
 * {@link #consentDeniedMessage(ConsentDecision, String)}).
 */
public final class DestructiveConsentGate // NOSONAR intentional singleton (Eclipse service / getInstance); a single instance is by design
{
    /**
     * Environment variable that overrides the consent gate for automated runs.
     * When set to {@code allow} (case-insensitive) the gate short-circuits to
     * {@link ConsentDecision#ALLOW} without any UI — the bypass the destructive e2e
     * suite sets on the EDT launch. Any other value (including {@code ask}) leaves
     * the normal decision order in effect. Mirrors {@code Toolsets.ENV_PROGRESSIVE_DISCLOSURE}.
     */
    static final String ENV_DESTRUCTIVE_CONSENT = "EDT_MCP_DESTRUCTIVE_CONSENT"; //$NON-NLS-1$

    /** The env value that forces allow. */
    private static final String ENV_VALUE_ALLOW = "allow"; //$NON-NLS-1$

    /**
     * How long the gate waits for a human to answer the consent dialog before auto-rejecting with
     * {@link ConsentDecision#TIMEOUT} - on both prompt paths (the worker's latch await in
     * {@link #promptWithTimeout} and the {@code timerExec} closer in {@link #promptOnUiThread}). It is
     * the "Confirmation wait" preference ({@link ConsentSettingsService#getPromptWaitSeconds()}, 45 s
     * by default): below the request budget of common MCP clients, so the caller receives the
     * actionable TIMEOUT text instead of its own transport giving up first (issue #997), and still
     * long enough for a human at the keyboard to read the preview and press a button. Before any
     * bound an unanswered dialog blocked the call indefinitely (issue #277). Read once per prompt.
     *
     * @return the wait in seconds
     */
    static int promptWaitSeconds()
    {
        return ConsentSettingsService.getInstance().getPromptWaitSeconds();
    }

    /**
     * Custom JFace button id for the dialog's "Allow for session" button (mirrors
     * {@code FilterByTagDialog}'s {@code TURN_OFF_ID = 1024}). Pressing it adds the
     * tool to {@link #sessionAllow} and closes the dialog with an ALLOW verdict.
     */
    public static final int ALLOW_FOR_SESSION_ID = 1024;

    /**
     * The frozen set of destructive tool NAMEs the gate protects: the six
     * always-destructive tools plus the conditionally destructive ones —
     * {@code modify_metadata} and {@code dcs} (gated only for a destructive retype),
     * {@code git} (gated per write-capable subcommand), {@code merge_rules} (gated only
     * for the same-path rewrite) and {@code evaluate_expression} (gated always, because
     * arbitrary BSL cannot be classified), {@code business_process_route_map} (gated for
     * replace/remove), plus {@code project_checks} (gated only for
     * set/switch that change something and create/copy/delete profile writes), and
     * {@code write_module_source} (only to delete a blank module file).
     * Each tool decides when to call, the gate does not.
     *
     * <p>Related to but deliberately NOT equal to
     * {@code ToolAnnotationClassifier.DESTRUCTIVE_TOOLS}: that MCP-hint list carries
     * {@code delete_launch_config} (which is cheap/recoverable and NOT gated) and
     * omits gated tools such as {@code modify_metadata}, {@code dcs}, {@code git},
     * {@code evaluate_expression}, {@code project_checks}, and {@code write_module_source}. {@code modify_metadata} and
     * {@code evaluate_expression} fall to the classifier's non-destructive-write default because
     * their typical call destroys nothing. {@code dcs}, {@code git} and {@code project_checks}
     * override {@code getAnnotations} with {@code destructiveHint:true} because one action can
     * discard data. The exact relationship is asserted by
     * {@code DestructiveConsentGateTest} so the two lists never silently drift.
     */
    public static final Set<String> GATED_TOOLS = Set.of(
        // Profiling exchange has its own write permission; the read tool never asks.
        "manage_profiling_results",
        "clone_metadata_object",
        "clone_metadata_set",
        "delete_metadata", //$NON-NLS-1$
        "apply_metadata_changes", //$NON-NLS-1$
        "rename_metadata_object", //$NON-NLS-1$
        "delete_project", //$NON-NLS-1$
        "delete_infobase", //$NON-NLS-1$
        "update_database", //$NON-NLS-1$
        "infobase_sessions",
        "infobase_extensions", //$NON-NLS-1$
        // Asks for stop/restart of a running server only; status, start and an already-stopped
        // server end nothing.
        "standalone_server", //$NON-NLS-1$
        "modify_metadata", //$NON-NLS-1$
        // deleteModule only, not source edits.
        "write_module_source", //$NON-NLS-1$
        "dcs", //$NON-NLS-1$
        "business_process_route_map", //$NON-NLS-1$
        // Settings/profile writes ask, including destructive deletion; reads and effective no-ops do not.
        "manage_tech_log",
        "project_checks", //$NON-NLS-1$
        // Conditionally destructive like modify_metadata: the tool asks for its WRITE-CAPABLE
        // subcommands (everything but status/diff/log/show/blame/ls-files/rev-parse/describe), since
        // whether one destroys work depends on git's per-subcommand option grammar - see
        // GitTool.destructiveForm.
        "git", //$NON-NLS-1$
        // Gated for the same-path rewrite only: the one write that replaces a file; a write to a
        // free path asks nothing — see MergeRulesTool#writeUnderMutex.
        "merge_rules", //$NON-NLS-1$
        // Arbitrary BSL in the running application: its own description says so ("executes
        // arbitrary code in the running application - it can change state, not just read it"),
        // and unlike every other entry here the damage is unbounded and undeclarable - the
        // expression can call anything the 1C session can, so no preview can enumerate what it
        // will touch. set_variable is deliberately NOT gated beside it: it assigns one named
        // variable in one suspended frame, which IS bounded and IS shown to the caller.
        "evaluate_expression" //$NON-NLS-1$
    );

    /**
     * How long the headless probe waits for the UI thread before giving up on it.
     * <p>
     * Short on purpose. This is not the human's thinking time - that is
     * {@link #promptWaitSeconds()}, and it starts later. This is only "is there a
     * workbench able to answer at all", a question a healthy UI thread answers in microseconds.
     * A wedged one never answers, and the wait for it used to be unbounded: the gate is called
     * from a worker thread that holds the caller's lock, so every later call for the same
     * resource queued behind a wait with no end.
     * </p>
     */
    public static final long SHELL_PROBE_TIMEOUT_MS = 5_000L;

    private static final DestructiveConsentGate INSTANCE = new DestructiveConsentGate();

    /**
     * The wait of a prompt that ended in {@link ConsentDecision#TIMEOUT}, handed from the gate to the
     * {@link #consentDeniedMessage} call that the same tool makes on the same thread right after, so
     * the refusal names the wait that prompt actually used even when the preference changed while it
     * was open. Cleared when a new consent request starts and consumed by the message, so a pooled
     * thread keeps at most one boxed number between the two calls.
     */
    private static final ThreadLocal<Integer> TIMED_OUT_WAIT = new ThreadLocal<>();

    /**
     * Tool names the user chose "Allow for session" for. In-memory only — cleared on
     * EDT restart. A concurrent set: the gate is called from MCP worker threads.
     */
    private final Set<String> sessionAllow = ConcurrentHashMap.newKeySet();

    private DestructiveConsentGate()
    {
        // Singleton
    }

    /**
     * @return the singleton instance
     */
    public static DestructiveConsentGate getInstance()
    {
        return INSTANCE;
    }

    /** The final consent verdict returned to a gated tool. */
    public enum ConsentDecision
    {
        /** Proceed with the mutation. */
        ALLOW,
        /** The user declined — the caller returns an error and mutates nothing. */
        REJECT,
        /**
         * Nobody answered the dialog within
         * {@link DestructiveConsentGate#promptWaitSeconds()} — a
         * REJECT-like verdict (the caller returns an error and mutates nothing) but
         * with its own actionable error text built by
         * {@link DestructiveConsentGate#consentDeniedMessage(ConsentDecision, String)},
         * distinct from a human's explicit {@link #REJECT}.
         */
        TIMEOUT,
        /** Windowed EDT without a live shell refuses; the explicit headless host always allows. */
        UNATTENDED,
        /**
         * The workbench exists but its UI thread did not answer the bounded shell probe within
         * {@link DestructiveConsentGate#SHELL_PROBE_TIMEOUT_MS} — so no dialog was ever shown.
         *
         * <p>Separate from {@link #TIMEOUT} because the remedies differ: that verdict means a
         * dialog WAS shown and nobody answered it within
         * {@link DestructiveConsentGate#promptWaitSeconds()}, so "answer it promptly"
         * and "allow the tool in Preferences" are the right advice. Here they are not: the probe
         * runs BEFORE the policy is read, so a preference allowance cannot get through a wedged
         * UI either — only freeing the UI thread, or the launch-time bypass, does.</p>
         */
        UI_UNRESPONSIVE
    }

    /**
     * Outcome of the pure, headless-testable decision core: either a final ALLOW, or
     * a signal that the caller must PROMPT the human (only reachable on a live UI
     * session). REJECT is never produced here — it can only come from the dialog.
     */
    enum Outcome
    {
        /** Allow without a dialog. */
        ALLOW,
        /** A dialog must be shown (live-UI path only). */
        PROMPT
    }

    /**
     * Asks for consent to run the given destructive tool, following the decision
     * order documented on this class. Safe to call for any tool: an ungated tool name
     * is not expected here (callers gate only {@link #GATED_TOOLS}), but the method
     * itself never inspects membership — it applies the same policy to whatever name
     * it is given.
     *
     * @param toolName the gated tool's name (e.g. {@code "delete_metadata"})
     * @param preview the compact preview to render if a dialog is shown; may be
     *            {@code null} (the dialog then shows only the tool name)
     * @return {@link ConsentDecision#ALLOW} to proceed, {@link ConsentDecision#REJECT}
     *         to abort
     */
    public ConsentDecision requireConsent(String toolName, ConsentPreview preview)
    {
        // #582: a step of an apply_metadata_changes batch whose person already consented to exactly this tool.
        BatchConsentGrant grant = BatchConsentGrant.coveringOrNull(toolName);
        if (grant != null)
        {
            Activator.logInfo("Destructive-consent gate: covered by apply_metadata_changes consent " //$NON-NLS-1$
                + grant.hash() + " (batch " + grant.batchId() + ") for '" + toolName + "' on " + grant.targets()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            return ConsentDecision.ALLOW;
        }
        HostKind host = HostKind.current();
        return ConsentOperationBudget.consent(() ->
            requireConsent(toolName, preview, host, host != HostKind.HEADLESS && isEnvAllow()));
    }

    ConsentDecision requireConsent(String toolName, ConsentPreview preview, HostKind host, boolean envAllow)
    {
        // A timeout this thread never reported belongs to an earlier request, not to this one.
        TIMED_OUT_WAIT.remove();
        // The explicit headless host has no interaction and always allows, regardless of consent settings.
        if (host == HostKind.HEADLESS)
        {
            auditAllow(toolName, preview, "headless host"); //$NON-NLS-1$
            return ConsentDecision.ALLOW;
        }

        // Windowed consent keeps its existing env, shell, session and preference order.
        if (envAllow)
        {
            auditAllow(toolName, preview, ENV_DESTRUCTIVE_CONSENT + "=allow"); //$NON-NLS-1$
            return ConsentDecision.ALLOW;
        }

        // A windowed host without a responsive shell still refuses, including during shutdown.
        Display display = LaunchLifecycleUtils.workbenchDisplayOrNull();
        LaunchLifecycleUtils.ShellProbe probe =
            LaunchLifecycleUtils.grabActiveShellWithin(SHELL_PROBE_TIMEOUT_MS);
        if (probe.outcome() == LaunchLifecycleUtils.ShellProbeOutcome.TIMED_OUT)
        {
            // NOT reported as headless: this workbench exists and simply did not answer, so the
            // remedy is to free the UI thread. TIMEOUT already says that in words, and says it
            // without claiming the operator is running without a display.
            Activator.logInfo("Destructive-consent gate: the UI thread did not answer within " //$NON-NLS-1$
                + SHELL_PROBE_TIMEOUT_MS + "ms — refusing '" + toolName //$NON-NLS-1$
                + "' rather than waiting on it."); //$NON-NLS-1$
            return ConsentDecision.UI_UNRESPONSIVE;
        }
        Shell shell = probe.shell();
        if (display == null || display.isDisposed() || shell == null)
        {
            Activator.logInfo("Destructive-consent gate: no active UI session — refusing '" //$NON-NLS-1$
                + toolName + "' (headless/unattended; set " + ENV_DESTRUCTIVE_CONSENT //$NON-NLS-1$
                + "=allow at launch to permit it)."); //$NON-NLS-1$
            return ConsentDecision.UNATTENDED;
        }

        // Steps 3-5 — pure decision from the resolved sources.
        ConsentSettingsService settings = ConsentSettingsService.getInstance();
        Outcome outcome = decide(sessionAllow.contains(toolName), settings.getLevel(),
            settings.isToolAllowed(toolName));
        if (outcome == Outcome.ALLOW)
        {
            return ConsentDecision.ALLOW;
        }

        // Step 6 — prompt on a live UI session (the SWT seam).
        return promptForConsent(toolName, preview, display, shell);
    }

    private static void auditAllow(String toolName, ConsentPreview preview, String reason)
    {
        Activator.logInfo("Destructive-consent gate: " + reason //$NON-NLS-1$
            + " bypassed the prompt for '" + toolName + "' — " + describe(preview)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Builds the {@link ToolResult#error(String)} text for a non-{@link ConsentDecision#ALLOW}
     * verdict from {@link #requireConsent}. Called at each gated tool's confirm-point in
     * place of the previously-inlined literal, so all three texts live in one place:
     * {@link ConsentDecision#UNATTENDED} names the launch bypass that would have let the
     * call through and the workbench that could confirm it;
     * {@link ConsentDecision#REJECT} keeps the original, unchanged
     * {@code "Operation declined by user"} text; {@link ConsentDecision#TIMEOUT} gets
     * its own actionable text ({@link #timeoutMessage}) naming the tool, the
     * {@link #promptWaitSeconds()} budget and the ways on (repeat the call while the user
     * watches EDT, allow via Preferences, or the {@link #ENV_DESTRUCTIVE_CONSENT} launch
     * bypass) so an unattended caller can self-diagnose instead of retrying blind
     * against the same wall.
     *
     * @param decision the verdict from {@link #requireConsent}; must not be
     *            {@link ConsentDecision#ALLOW}
     * @param toolName the gated tool's name, echoed into the {@code TIMEOUT} text
     * @return the ready {@link ToolResult#error(String)} message text
     */
    public static String consentDeniedMessage(ConsentDecision decision, String toolName)
    {
        if (decision == ConsentDecision.UNATTENDED)
        {
            return "Destructive operation '" + toolName + "' needs a human to confirm it, and this " //$NON-NLS-1$ //$NON-NLS-2$
                + "EDT has no UI session to ask (headless or shutting down), so it was refused and " //$NON-NLS-1$
                + "nothing was changed. To run it unattended, set " + ENV_DESTRUCTIVE_CONSENT //$NON-NLS-1$
                + "=allow on the EDT process at launch; otherwise re-run it on an EDT workbench " //$NON-NLS-1$
                + "with a window open and answer the confirmation dialog."; //$NON-NLS-1$
        }
        if (decision == ConsentDecision.UI_UNRESPONSIVE)
        {
            // No dialog was ever shown, and the wait was the probe's, not the prompt's: naming the
            // prompt budget or the Preferences allowance here would send the operator after a
            // dialog that does not exist and a setting the wedged probe never reaches.
            return "Destructive operation '" + toolName + "' was refused because the EDT workbench " //$NON-NLS-1$ //$NON-NLS-2$
                + "did not answer within " + SHELL_PROBE_TIMEOUT_MS + " ms: its UI thread is busy " //$NON-NLS-1$ //$NON-NLS-2$
                + "or wedged, so no confirmation dialog could be shown and nothing was changed. " //$NON-NLS-1$
                + "Free the UI thread (finish or cancel what the workbench is doing, or restart " //$NON-NLS-1$
                + "it) and re-run; for an unattended run set " + ENV_DESTRUCTIVE_CONSENT //$NON-NLS-1$
                + "=allow on the EDT process at launch. A Preferences allowance does NOT help " //$NON-NLS-1$
                + "here - the gate asks for the workbench before it reads the policy."; //$NON-NLS-1$
        }
        if (decision == ConsentDecision.TIMEOUT)
        {
            Integer used = TIMED_OUT_WAIT.get();
            TIMED_OUT_WAIT.remove();
            int waitSeconds = used != null ? used.intValue() : promptWaitSeconds();
            return timeoutMessage(toolName, waitSeconds, INSTANCE.isSessionAllowed(toolName));
        }
        return "Operation declined by user"; //$NON-NLS-1$
    }

    /** The ways on that every {@link ConsentDecision#TIMEOUT} text ends with, up to the tool name. */
    private static final String WAYS_ON_HEAD = "To proceed without the dialog: Preferences -> MCP Server -> " //$NON-NLS-1$
        + "Destructive operations ('Allow all', or allow '"; //$NON-NLS-1$

    /**
     * The {@link ConsentDecision#TIMEOUT} text: nobody answered and nothing was applied - a click
     * after the timeout cannot apply the operation any more, because the timeout already won the
     * {@link ConsentArbiter} and the dialog is closed or never opens - then what repeating the call
     * does, then the ways to proceed without the dialog. Worded to be true also when the dialog never
     * got to open because EDT's UI thread stayed busy for the whole wait.
     *
     * <p>What a repeat does depends on the tool's "Allow for session" allowance, which belongs to the
     * TOOL, not to a prompt: any dialog of that tool may have granted it - another request's, before
     * this prompt's cutoff, as well as this one's, after it (#277 keeps a late press). So the text says
     * only whether the tool is allowed for the session NOW, never when or in which dialog that
     * happened; and while it is not, the promise of another dialog carries that exception.</p>
     *
     * @param toolName the gated tool's name
     * @param waitSeconds the wait that elapsed, in seconds
     * @param sessionAllowed whether the tool is allowed for this EDT session when the text is built
     * @return the message text
     */
    static String timeoutMessage(String toolName, int waitSeconds, boolean sessionAllowed)
    {
        String head = "Destructive operation '" + toolName + "' was not confirmed within " + waitSeconds //$NON-NLS-1$ //$NON-NLS-2$
            + " s: nobody answered the confirmation dialog in EDT, so the call was refused, the dialog " //$NON-NLS-1$
            + "does not stay open, and nothing was changed. "; //$NON-NLS-1$
        String repeat = sessionAllowed
            ? "'" + toolName + "' is allowed for this EDT session ('Allow for session'), so repeating the " //$NON-NLS-1$ //$NON-NLS-2$
                + "same call now runs it WITHOUT a dialog: repeat it only if the operation is still wanted. " //$NON-NLS-1$
            : "Ask the user to watch the EDT window, then repeat the same call - the dialog opens again " //$NON-NLS-1$
                + "unless '" + toolName + "' is allowed for this EDT session before the repeat ('Allow for " //$NON-NLS-1$ //$NON-NLS-2$
                + "session' in any of its dialogs): then it runs without one, so repeat only if the " //$NON-NLS-1$
                + "operation is still wanted. "; //$NON-NLS-1$
        return head + repeat + WAYS_ON_HEAD
            + toolName + "' per tool), or " + ENV_DESTRUCTIVE_CONSENT //$NON-NLS-1$
            + "=allow on the EDT process at launch. The wait itself is " //$NON-NLS-1$
            + "'Confirmation wait' on the same page; keep it below your MCP client's request timeout."; //$NON-NLS-1$
    }

    /**
     * The pure decision core (steps 3-5): given the already-resolved session-allow
     * flag, the preference {@link ConsentSettingsService.Level} and the per-tool
     * allow flag, decides whether to allow outright or to prompt. Contains NO SWT and
     * NO service lookups, so the whole decision table is unit-testable headlessly.
     *
     * @param sessionAllowed whether the tool is in the in-memory session-allow set
     * @param level the current preference consent level (never {@code null})
     * @param perToolAllowed whether the per-tool allow-set contains the tool
     * @return {@link Outcome#ALLOW} to proceed without a dialog, {@link Outcome#PROMPT}
     *         to show the dialog
     */
    static Outcome decide(boolean sessionAllowed, ConsentSettingsService.Level level,
        boolean perToolAllowed)
    {
        // Step 3 — session-allow (the "Allow for session" button).
        if (sessionAllowed)
        {
            return Outcome.ALLOW;
        }
        // Step 4/5 — preference level.
        if (level == ConsentSettingsService.Level.ALLOW_ALL)
        {
            return Outcome.ALLOW;
        }
        if (level == ConsentSettingsService.Level.PER_TOOL && perToolAllowed)
        {
            return Outcome.ALLOW;
        }
        // ASK_ALWAYS, or PER_TOOL without an allow entry → prompt.
        return Outcome.PROMPT;
    }

    /**
     * Reads the {@link #ENV_DESTRUCTIVE_CONSENT} environment variable and reports
     * whether it forces allow. Delegates to the pure {@link #envForcesAllow(String)}
     * so the classification is unit-testable without touching the process environment.
     */
    static boolean isEnvAllow()
    {
        return envForcesAllow(System.getenv(ENV_DESTRUCTIVE_CONSENT));
    }

    /**
     * Pure classifier for the {@link #ENV_DESTRUCTIVE_CONSENT} value: {@code allow}
     * (case-insensitive, trimmed) forces allow; any other value — including
     * {@code ask}, blank or {@code null} — leaves the normal decision order in effect.
     *
     * @param rawEnvValue the raw environment value (may be {@code null})
     * @return {@code true} iff the value forces the allow bypass
     */
    static boolean envForcesAllow(String rawEnvValue)
    {
        return rawEnvValue != null && ENV_VALUE_ALLOW.equalsIgnoreCase(rawEnvValue.trim());
    }

    /**
     * Opens {@link DestructiveConsentDialog} on the live UI session, time-bounded on
     * BOTH threading paths (issue #277):
     * <ul>
     *   <li><b>already on the UI thread</b> — the NORMAL path for
     *       {@code delete_metadata}, {@code modify_metadata} and
     *       {@code rename_metadata_object}, whose whole {@code execute()} is
     *       marshalled onto the UI thread ({@code AbstractMetadataWriteTool}'s
     *       {@code syncExec} / {@code RenameMetadataObjectTool}'s own) before the
     *       gate is ever reached, NOT just a safety net — which is exactly why it
     *       needs its own bound: there is no separate worker thread to time out
     *       against, so {@link #promptOnUiThread} bounds it with a
     *       {@link Display#timerExec} closer instead;</li>
     *   <li><b>a worker thread</b> — {@code delete_project} / {@code delete_infobase}
     *       / {@code update_database} / {@code merge_rules} call the gate straight from the MCP
     *       worker — bounded by {@link #promptWithTimeout}'s latch await.</li>
     * </ul>
     */
    private ConsentDecision promptForConsent(String toolName, ConsentPreview preview, Display display,
        Shell shell)
    {
        int waitSeconds = ConsentOperationBudget.promptWaitSeconds(toolName, promptWaitSeconds());
        if (Display.getCurrent() != null)
        {
            return finishPrompt(promptOnUiThread(toolName, preview, display, shell, waitSeconds), waitSeconds);
        }

        // Windowed shutdown can dispose the display after admission; it still refuses.
        // Explicit headless admission returns ALLOW before any display access.
        if (display.isDisposed())
        {
            return refuseOnDisposedDisplay(toolName);
        }
        return finishPrompt(promptWithTimeout(toolName, preview, display, shell, waitSeconds), waitSeconds);
    }

    /**
     * Leaves the wait of a timed-out prompt for the refusal text (see {@link #TIMED_OUT_WAIT}). Runs on
     * the thread that asked for consent - both prompt paths return their verdict there.
     *
     * @param decision the prompt's verdict
     * @param waitSeconds the wait the prompt used
     * @return {@code decision}
     */
    static ConsentDecision finishPrompt(ConsentDecision decision, int waitSeconds)
    {
        if (decision == ConsentDecision.TIMEOUT)
        {
            TIMED_OUT_WAIT.set(waitSeconds);
        }
        return decision;
    }

    /**
     * The bounded UI-thread prompt (issue #277): schedules a {@link Display#timerExec}
     * closer for {@link #promptWaitSeconds()} BEFORE opening the dialog,
     * then opens it and blocks in {@code open()}'s nested {@code readAndDispatch}
     * loop. That nested loop DOES dispatch {@code timerExec} runnables, so the closer
     * fires INSIDE {@code open()}: it publishes {@link ConsentDecision#TIMEOUT}
     * through the decide-once {@link ConsentArbiter} (a no-op if the human already
     * answered) and closes the dialog shell, which unblocks {@code open()}.
     *
     * <p>NB: a forced {@code Dialog.close()} does NOT set a CANCEL return code —
     * JFace {@code Window.returnCode} defaults to {@code OK} — so the post-open code
     * must NOT trust the return code alone. It maps the outcome through the arbiter
     * instead: {@link #recordDialogAnswer} submits the code-derived candidate, which
     * LOSES to an already-published TIMEOUT (and still records a late "Allow for
     * session"); the arbiter's decision is what is returned.
     *
     * <p>When the human answers first, the still-pending closer is cancelled by
     * re-scheduling it with a negative delay ({@code timerExec(-1, closer)} — SWT's
     * documented cancel idiom). If the closer already fired, that call is a harmless
     * no-op, and the arbiter guard makes a late closer harmless in every other
     * interleaving too — the cancel is an optimisation, not a correctness need.
     */
    private ConsentDecision promptOnUiThread(String toolName, ConsentPreview preview, Display display,
        Shell shell, int waitSeconds)
    {
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(waitSeconds);
        ConsentArbiter arbiter = ConsentArbiter.until(deadlineNanos);
        DestructiveConsentDialog dialog = new DestructiveConsentDialog(shell, toolName, preview,
            remainingSeconds(deadlineNanos, System.nanoTime()));
        // Past the cutoff the open-dialog list drops the dialog, even while a busy UI thread delays the closer.
        dialog.setCutoffNanos(deadlineNanos);
        // The closer is tied to the arbiter's absolute cutoff, not to a delay counted from when it was
        // scheduled: it re-reads the time left and re-arms itself in short slices until the cutoff, so a
        // UI thread that stalled after scheduling does not keep the dialog open past it.
        Runnable[] closer = new Runnable[1];
        closer[0] = () -> {
            long left = arbiter.remainingMillis();
            if (left > 0 && arbiter.peek() == null)
            {
                display.timerExec((int)Math.min(left, ConsentArbiter.AWAIT_SLICE_MILLIS), closer[0]);
                return;
            }
            if (arbiter.tryDecide(ConsentDecision.TIMEOUT))
            {
                logTimeoutWin(toolName, waitSeconds);
                closeOnUiThread(dialog);
            }
        };
        // The answer is judged at the press, before the dialog tears down (see recordDialogAnswer).
        dialog.setAnswerListener((buttonId, atNanos) ->
            recordDialogAnswer(arbiter, toolName, buttonId, OptionalLong.of(atNanos)));
        // Checked last, right before the dialog would show: an expired prompt is never opened.
        if (arbiter.remainingMillis() <= 0)
        {
            closer[0].run();
            return arbiter.peek();
        }
        display.timerExec((int)Math.min(arbiter.remainingMillis(), ConsentArbiter.AWAIT_SLICE_MILLIS), closer[0]);
        int code = dialog.open();
        // Cancel the closer if it is still pending (negative delay = SWT's cancel idiom);
        // harmless when it already fired or the display is shutting down.
        try
        {
            display.timerExec(-1, closer[0]);
        }
        catch (SWTException e) // NOSONAR display disposed while the dialog was up -> nothing left to cancel
        {
            // No-op: the workbench is shutting down; the arbiter guard already covers the late closer.
        }
        if (dialog.answeredAtNanos().isEmpty())
        {
            // Closed without a press or a close-box event: by the closer.
            recordDialogAnswer(arbiter, toolName, code, OptionalLong.empty());
        }
        return arbiter.peek();
    }

    /**
     * The bounded-wait MCP-worker path (issue #277): opens {@link DestructiveConsentDialog}
     * via {@code display.asyncExec} (never {@code syncExec} — the UI thread must stay
     * free to keep pumping its event loop while this thread waits) and blocks the
     * CALLING (worker) thread on a {@link ConsentArbiter} for at most
     * {@link #promptWaitSeconds()}. The dialog's eventual answer (UI thread,
     * inside the async runnable, mapped by {@link #recordDialogAnswer}) and this
     * method's timeout (worker thread) race to decide first via
     * {@link ConsentArbiter#tryDecide}; whichever side wins is final, the other is
     * ignored — EXCEPT "Allow for session", which {@link #recordDialogAnswer} records
     * into {@link #sessionAllow} unconditionally, even when the dialog answers after
     * the timeout already won (a human who eventually clicks it should not be
     * re-prompted on the next call). On a worker-side timeout win, the dialog shell is
     * closed best-effort so it does not linger answering nobody.
     *
     * <p>The open runnable may run LATE: when the UI thread was busy for the whole wait, the
     * worker has already timed out, found no dialog to close, and returned. Such a dialog would
     * answer nobody (a click on it could no longer change the verdict), so the runnable asks
     * {@link #mayOpenDialog} before creating the dialog and again after publishing it to
     * {@code dialogRef}: the worker publishes TIMEOUT before it reads {@code dialogRef}, so either
     * the worker sees the dialog and closes it, or the second check sees the verdict.</p>
     */
    private ConsentDecision promptWithTimeout(String toolName, ConsentPreview preview, Display display,
        Shell shell, int waitSeconds)
    {
        // ONE cutoff for the prompt: the dialog's advertised expiry, this thread's wait and the verdict all
        // use it, so neither a late UI queue nor a descheduled worker can stretch it.
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(waitSeconds);
        ConsentArbiter arbiter = ConsentArbiter.until(deadlineNanos);
        AtomicReference<DestructiveConsentDialog> dialogRef = new AtomicReference<>();
        // A dialog that opens late (a busy UI queue) shows only what is left.
        Runnable openDialog = () -> {
            int secondsLeft = remainingSeconds(deadlineNanos, System.nanoTime());
            if (secondsLeft <= 0 || !mayOpenDialog(shell.isDisposed(), arbiter))
            {
                return;
            }
            DestructiveConsentDialog dialog = new DestructiveConsentDialog(shell, toolName, preview, secondsLeft);
            // Past the cutoff the open-dialog list drops the dialog, before the queued close runs.
            dialog.setCutoffNanos(deadlineNanos);
            // create() BEFORE open() so dialogRef is populated before open()'s blocking nested event
            // loop starts — a close request queued while that loop is pumping is what lets the
            // worker's timeout close the shell (see closeDialogIfOpen).
            dialog.create();
            dialogRef.set(dialog);
            if (!mayOpenDialog(shell.isDisposed(), arbiter))
            {
                closeOnUiThread(dialog);
                return;
            }
            // Published at the press, before teardown: a waking worker then finds the answer decided.
            dialog.setAnswerListener((buttonId, atNanos) ->
                recordDialogAnswer(arbiter, toolName, buttonId, OptionalLong.of(atNanos)));
            int code = dialog.open();
            if (dialog.answeredAtNanos().isEmpty())
            {
                recordDialogAnswer(arbiter, toolName, code, OptionalLong.empty());
            }
        };
        try
        {
            display.asyncExec(openDialog);
        }
        catch (SWTException e) // NOSONAR display disposed in the gap between the check above and this call -> refuse (windowed shutdown)
        {
            return refuseOnDisposedDisplay(toolName);
        }

        boolean decidedInTime;
        try
        {
            decidedInTime = arbiter.awaitUntilDeadline();
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            decidedInTime = false;
        }
        if (decidedInTime)
        {
            return arbiter.peek();
        }

        // The wait elapsed with no answer recorded yet. Publish the timeout verdict; tryDecide is a
        // CAS, so if the dialog answers in this same instant exactly one side wins.
        if (arbiter.tryDecide(ConsentDecision.TIMEOUT))
        {
            logTimeoutWin(toolName, waitSeconds);
            closeDialogIfOpen(display, dialogRef.get());
            return ConsentDecision.TIMEOUT;
        }
        // Lost the race: the dialog answered right as the wait elapsed.
        return arbiter.peek();
    }

    /**
     * The single post-dialog mapper for BOTH prompt paths (worker-thread
     * {@link #promptWithTimeout} and UI-thread {@link #promptOnUiThread}): maps the
     * JFace button {@code code} to a candidate decision and submits it to
     * {@code arbiter}. "Allow for session" is recorded into {@link #sessionAllow}
     * UNCONDITIONALLY — even when {@code arbiter.tryDecide} loses (the timeout
     * already won) — so a human who eventually clicks it is not re-prompted on the
     * next call. Takes no SWT types, so this exact behaviour (particularly the
     * unconditional session recording and the candidate losing to an
     * already-published TIMEOUT) is headlessly unit-testable without a live
     * {@link Display}.
     *
     * @param arbiter the race arbiter for this dialog invocation
     * @param toolName the gated tool's name, for logging/session-recording
     * @param code the JFace button id the dialog closed with (NB: after a forced
     *            timeout close this is JFace's default {@code OK} — the arbiter, not
     *            the code, carries the real verdict)
     */
    void recordDialogAnswer(ConsentArbiter arbiter, String toolName, int code)
    {
        recordDialogAnswer(arbiter, toolName, code, OptionalLong.empty());
    }

    /**
     * {@link #recordDialogAnswer(ConsentArbiter, String, int)} judged at the moment the button was
     * PRESSED, not when the dialog finished closing: disposing the shell and cancelling the closer
     * can cross the cutoff, and a timely press must not turn into a timeout on the way out.
     *
     * @param arbiter the race arbiter for this dialog invocation
     * @param toolName the gated tool's name
     * @param code the JFace button id the dialog closed with
     * @param answeredAtNanos when the button was pressed ({@link System#nanoTime()}); empty when the
     *            dialog closed without a press, which is then judged now
     */
    void recordDialogAnswer(ConsentArbiter arbiter, String toolName, int code, OptionalLong answeredAtNanos)
    {
        boolean sessionButton = code == ALLOW_FOR_SESSION_ID;
        ConsentDecision candidate =
            sessionButton || code == IDialogConstants.OK_ID ? ConsentDecision.ALLOW : ConsentDecision.REJECT;
        if (sessionButton)
        {
            sessionAllow.add(toolName);
            Activator.logInfo("Destructive-consent gate: user allowed '" + toolName //$NON-NLS-1$
                + "' for the rest of this EDT session."); //$NON-NLS-1$
        }
        if (arbiter.isPast(answeredAtNanos))
        {
            // Answered after the cutoff: the timeout decides, and is logged like the other timeout wins.
            if (arbiter.tryDecide(ConsentDecision.TIMEOUT))
            {
                Activator.logInfo("Destructive-consent gate: '" + toolName //$NON-NLS-1$
                    + "' was answered after its confirmation wait ended; auto-rejecting."); //$NON-NLS-1$
            }
            return;
        }
        if (arbiter.tryDecide(candidate) && candidate == ConsentDecision.REJECT)
        {
            Activator.logInfo("Destructive-consent gate: user declined '" + toolName + "'."); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Best-effort close of a timed-out dialog from the WORKER thread: asks the UI
     * thread (via {@code asyncExec}, never blocking the caller) to run
     * {@link #closeOnUiThread(DestructiveConsentDialog)}. Never throws — a workbench
     * shutdown racing this close is not a reason to fail the timeout verdict that
     * already won.
     *
     * <p>The close only runs when the UI thread gets to it, while this call's TIMEOUT response - and
     * the response of any call made meanwhile - is assembled at once and carries the open-dialog
     * notice. The dialog is out of that notice already: its shell carries the prompt's cutoff
     * ({@link DestructiveConsentDialog#setCutoffNanos}), past which {@link EdtDialogs} no longer lists it.</p>
     *
     * @param display the workbench display
     * @param dialog the dialog instance captured by {@link #promptWithTimeout}, or
     *            {@code null} if the async open never ran
     */
    private static void closeDialogIfOpen(Display display, DestructiveConsentDialog dialog)
    {
        if (dialog == null)
        {
            return;
        }
        try
        {
            display.asyncExec(() -> closeOnUiThread(dialog));
        }
        catch (SWTException e) // NOSONAR display disposed meanwhile -> nothing left to close
        {
            // No-op: the workbench is shutting down, so the shell is gone regardless.
        }
    }

    /**
     * Closes the dialog if its shell is still open. MUST run on the UI thread (called
     * directly by {@link #promptOnUiThread}'s timer closer, and inside
     * {@link #closeDialogIfOpen}'s {@code asyncExec} for the worker path). Guards
     * every disposal step and never throws — closing an already-decided timed-out
     * dialog is best-effort only.
     *
     * @param dialog the dialog to close (never {@code null})
     */
    private static void closeOnUiThread(DestructiveConsentDialog dialog)
    {
        try
        {
            Shell dialogShell = dialog.getShell();
            if (dialogShell != null && !dialogShell.isDisposed())
            {
                dialog.close();
            }
        }
        catch (SWTException e) // NOSONAR best-effort close of an already-decided timeout; never fail
        {
            Activator.logInfo(
                "Destructive-consent gate: could not close the timed-out dialog shell (already closing)."); //$NON-NLS-1$
        }
    }

    /**
     * Whether the worker path's open runnable may still show the dialog: not when the parent shell
     * is gone, and not when the verdict is already decided - after a timeout the call has returned,
     * so the dialog would answer nobody (see {@link #promptWithTimeout}).
     *
     * @param parentDisposed whether the parent shell is disposed
     * @param arbiter the arbiter of this prompt
     * @return {@code true} when the dialog may be shown
     */
    static boolean mayOpenDialog(boolean parentDisposed, ConsentArbiter arbiter)
    {
        return !parentDisposed && arbiter.peek() == null && arbiter.remainingMillis() != 0;
    }

    /**
     * The whole seconds left until {@code deadlineNanos}, rounded up, never negative: what the worker
     * path's dialog shows when the UI thread opens it after part of the wait has passed.
     *
     * @param deadlineNanos the {@link System#nanoTime()} at which the worker stops waiting
     * @param nowNanos the current {@link System#nanoTime()}
     * @return the seconds left, {@code 0} when the wait is over
     */
    static int remainingSeconds(long deadlineNanos, long nowNanos)
    {
        long left = deadlineNanos - nowNanos;
        if (left <= 0)
        {
            return 0;
        }
        long perSecond = TimeUnit.SECONDS.toNanos(1);
        return (int)((left + perSecond - 1) / perSecond);
    }

    /**
     * Logs the timeout-win line shared by both prompt paths.
     *
     * @param toolName the gated tool that timed out
     * @param waitSeconds the wait that elapsed, in seconds
     */
    private static void logTimeoutWin(String toolName, int waitSeconds)
    {
        Activator.logInfo("Destructive-consent gate: '" + toolName + "' timed out after " //$NON-NLS-1$ //$NON-NLS-2$
            + waitSeconds + " s waiting for a human to confirm; auto-rejecting."); //$NON-NLS-1$
    }

    /** Refuse windowed shutdown races; explicit headless admission happened before shell probing. */
    private static ConsentDecision refuseOnDisposedDisplay(String toolName)
    {
        Activator.logInfo("Destructive-consent gate: display disposed before/while prompting for '" //$NON-NLS-1$
            + toolName + "'; refusing (nothing was confirmed)."); //$NON-NLS-1$
        return ConsentDecision.UNATTENDED;
    }

    /** Names listed in the audit line before it says "and N more". */
    private static final int AUDIT_MAX_NAMES = 5;

    /** Longest a single audited value may be before it is elided. */
    private static final int AUDIT_MAX_NAME_CHARS = 120;

    /**
     * A one-line, bounded rendering of a {@link ConsentPreview} for the env-bypass audit line.
     * <p>
     * A preview's item names are CALLER-SUPPLIED, and that cuts two ways. Every value goes
     * through {@link #auditSafe} (control characters folded to spaces, elided past
     * {@link #AUDIT_MAX_NAME_CHARS}) so a huge value cannot bloat the log and an embedded
     * newline cannot forge what looks like a fresh {@code !ENTRY}; only the first
     * {@link #AUDIT_MAX_NAMES} are listed.
     * </p>
     * <p>
     * Sanitising is not enough when the names are the caller's own TEXT rather than identifiers
     * this server chose - {@code evaluate_expression} sends BSL that may carry a password or a
     * token, and a bounded, single-line secret is still a secret written to disk. Such a preview
     * says so ({@link ConsentPreview#areNamesLoggable()}), and then the line records how many
     * characters were allowed to run instead of any part of them.
     * </p>
     * <p>
     * Either way the line stays an INDEX into what happened - the tool, the scale, and the
     * targets when the targets are nameable - never a transcript of it. Package-visible so a
     * test can pin the composed line, not just its parts.
     * </p>
     *
     * @param preview the preview the gated tool computed, or {@code null}
     * @return a single line describing the pending operation; never {@code null}
     */
    static String describe(ConsentPreview preview)
    {
        if (preview == null)
        {
            return "no preview supplied"; //$NON-NLS-1$
        }
        StringBuilder sb = new StringBuilder();
        if (preview.getTitle() != null)
        {
            sb.append(auditSafe(preview.getTitle()));
        }
        if (preview.getSubtitle() != null)
        {
            sb.append(sb.length() > 0 ? ": " : "").append(auditSafe(preview.getSubtitle())); //$NON-NLS-1$ //$NON-NLS-2$
        }
        sb.append(sb.length() > 0 ? " " : "").append('(').append(preview.getTotalCount()) //$NON-NLS-1$ //$NON-NLS-2$
            .append(" item(s)"); //$NON-NLS-1$
        List<String> names = preview.getTopNames();
        if (!names.isEmpty())
        {
            sb.append(": "); //$NON-NLS-1$
            if (preview.areNamesLoggable())
            {
                int listed = Math.min(names.size(), AUDIT_MAX_NAMES);
                for (int i = 0; i < listed; i++)
                {
                    sb.append(i > 0 ? ", " : "").append(auditSafe(names.get(i))); //$NON-NLS-1$ //$NON-NLS-2$
                }
                if (names.size() > listed)
                {
                    sb.append(", and ").append(names.size() - listed).append(" more"); //$NON-NLS-1$ //$NON-NLS-2$
                }
            }
            else
            {
                int chars = 0;
                for (String name : names)
                {
                    chars += name == null ? 0 : name.length();
                }
                sb.append("content not logged, ").append(chars).append(" chars"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return sb.append(')').toString();
    }

    /**
     * Makes one caller-supplied value safe to put on a single log line: every control character
     * (newline included) becomes a space, and anything past {@link #AUDIT_MAX_NAME_CHARS} is
     * replaced by an explicit elision that keeps the original length visible.
     *
     * @param value the value to render; may be {@code null}
     * @return a single-line, length-bounded rendering
     */
    static String auditSafe(String value)
    {
        if (value == null)
        {
            return ""; //$NON-NLS-1$
        }
        StringBuilder out = new StringBuilder(Math.min(value.length(), AUDIT_MAX_NAME_CHARS));
        int kept = Math.min(value.length(), AUDIT_MAX_NAME_CHARS);
        for (int i = 0; i < kept; i++)
        {
            char c = value.charAt(i);
            out.append(Character.isISOControl(c) ? ' ' : c);
        }
        if (value.length() > kept)
        {
            out.append("\u2026 (").append(value.length()).append(" chars)"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return out.toString();
    }

    /**
     * Whether the given tool has been "Allow for session"-ed this EDT run. Test/UI
     * helper — the gate itself consults the set inside {@link #requireConsent}.
     *
     * @param toolName the tool name
     * @return {@code true} if the tool is in the in-memory session-allow set
     */
    boolean isSessionAllowed(String toolName)
    {
        return sessionAllow.contains(toolName);
    }

    /**
     * Records a tool as allowed for the rest of this EDT session. Exposed for tests;
     * production code only adds via the dialog's "Allow for session" button.
     *
     * @param toolName the tool name
     */
    void allowForSession(String toolName)
    {
        if (toolName != null)
        {
            sessionAllow.add(toolName);
        }
    }

    /**
     * Clears the in-memory session-allow set. Exposed for tests to keep them isolated;
     * production code never clears it (it lives for the whole EDT session).
     */
    void clearSessionAllow()
    {
        sessionAllow.clear();
    }

    /**
     * The decide-once arbiter shared by both prompt paths: the dialog's eventual
     * answer races the timeout to decide the verdict for one dialog invocation. On
     * the worker path ({@link #promptWithTimeout}) the two sides run on different
     * threads (dialog on UI, timeout on the worker); on the UI-thread path
     * ({@link #promptOnUiThread}) both run sequentially on the UI thread (the
     * {@code timerExec} closer fires inside {@code open()}'s nested event loop).
     * Either way, whichever side calls {@link #tryDecide} FIRST wins — its value
     * becomes the permanent decision, and every later call (from either side, in
     * either order) is a no-op. Package-private, holds no SWT or gate state, so the
     * race itself is unit-testable headlessly without a live {@link Display}.
     */
    static final class ConsentArbiter
    {
        private final AtomicReference<ConsentDecision> decision = new AtomicReference<>();

        private final CountDownLatch latch = new CountDownLatch(1);

        /** {@link #remainingMillis()} of an arbiter without a cutoff. */
        static final long NO_DEADLINE = -1L;

        /** The longest single wait inside {@link #awaitUntilDeadline()} before the clock is read again. */
        static final long AWAIT_SLICE_MILLIS = 250L;

        /** The {@link System#nanoTime()} cutoff of the prompt, or {@code null} for none. */
        private final Long deadlineNanos;

        private final LongSupplier clock;

        /** An arbiter without a cutoff: an answer can decide whenever it comes. */
        ConsentArbiter()
        {
            this(null, System::nanoTime);
        }

        /**
         * An arbiter whose answers count only before {@code deadlineNanos}.
         *
         * @param deadlineNanos the cutoff on {@code clock}'s scale, or {@code null} for none
         * @param clock the time source (the gate passes {@link System#nanoTime()})
         */
        ConsentArbiter(Long deadlineNanos, LongSupplier clock)
        {
            this.deadlineNanos = deadlineNanos;
            this.clock = clock;
        }

        /**
         * @param deadlineNanos the prompt's {@link System#nanoTime()} cutoff
         * @return an arbiter for that cutoff on the real clock
         */
        static ConsentArbiter until(long deadlineNanos)
        {
            return new ConsentArbiter(deadlineNanos, System::nanoTime);
        }

        /**
         * @param answeredAtNanos when an answer was given on this arbiter's clock; empty means now
         * @return {@code true} when that is at or after the cutoff
         */
        boolean isPast(OptionalLong answeredAtNanos)
        {
            return pastDeadline(answeredAtNanos.orElse(clock.getAsLong()));
        }

        private boolean pastDeadline(long atNanos)
        {
            return deadlineNanos != null && atNanos - deadlineNanos.longValue() >= 0;
        }


        /**
         * Attempts to record the final decision. The first call across both threads
         * wins and releases {@link #await(long)}; every subsequent call is a no-op.
         *
         * @param candidate the decision this side wants to record (never {@code null})
         * @return {@code true} if this call won the race and set the decision,
         *         {@code false} if another call already decided first
         */
        boolean tryDecide(ConsentDecision candidate)
        {
            boolean won = decision.compareAndSet(null, candidate);
            if (won)
            {
                latch.countDown();
            }
            return won;
        }

        /**
         * @return the recorded decision, or {@code null} if {@link #tryDecide} has not
         *         been called (successfully) yet
         */
        ConsentDecision peek()
        {
            return decision.get();
        }

        /**
         * Blocks the calling thread until a decision is recorded or the timeout
         * elapses, whichever comes first.
         *
         * @param timeoutSeconds how long to wait, in seconds
         * @return {@code true} if a decision was recorded before the timeout elapsed,
         *         {@code false} if the wait timed out with no decision yet
         * @throws InterruptedException if the calling thread is interrupted while
         *             waiting
         */
        boolean await(long timeoutSeconds) throws InterruptedException
        {
            return BoundedUiCall.awaitInterruptibly(latch, TimeUnit.SECONDS.toMillis(timeoutSeconds));
        }

        /**
         * Blocks until a decision is recorded or the cutoff passes - only for the time LEFT, so a
         * thread that arrives late does not get a fresh full wait.
         *
         * @return {@code true} if a decision was recorded before the cutoff
         * @throws InterruptedException if the calling thread is interrupted while waiting
         */
        boolean awaitUntilDeadline() throws InterruptedException
        {
            // In slices, re-reading the clock each time: a thread paused between reading the time left
            // and starting to wait must not then wait that whole span past the cutoff.
            long millis = remainingMillis();
            while (millis > 0)
            {
                if (BoundedUiCall.awaitInterruptibly(latch, Math.min(millis, AWAIT_SLICE_MILLIS)))
                {
                    return true;
                }
                millis = remainingMillis();
            }
            return latch.getCount() == 0;
        }

        /**
         * @return the whole milliseconds left until the cutoff, rounded up; {@code 0} once it has passed;
         *         {@link #NO_DEADLINE} when there is no cutoff
         */
        long remainingMillis()
        {
            if (deadlineNanos == null)
            {
                return NO_DEADLINE;
            }
            long left = deadlineNanos.longValue() - clock.getAsLong();
            return left <= 0 ? 0L : TimeUnit.NANOSECONDS.toMillis(left + 999_999L);
        }
    }
}
