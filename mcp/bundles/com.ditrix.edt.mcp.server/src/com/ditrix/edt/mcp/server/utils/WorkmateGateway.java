/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import com.ditrix.edt.mcp.server.protocol.ForwardedToolNames;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.utils.WorkmateConversation.TurnSender;

/**
 * Reflective adapter for the 1C:Workmate 1.0.5 and 1.0.7 API shapes.
 * <p>
 * Workmate is deliberately absent from EDT-MCP's target platform. Every class,
 * constructor, field and method belonging to Workmate is therefore named and
 * accessed by this adapter through OSGi/reflection. In particular, Workmate's
 * public {@code BaseActivator.injectMembers(Object)} cannot provide a
 * {@code ConversationFacade} without declaring a compile-time typed injection
 * point. Since there is no public injector/facade getter, this adapter reads the
 * single private {@code injectorRef} field and asks the live Guice injector for
 * the facade instance.
 * <p>
 * Workmate 1.0.5 wraps the EDT project in {@code ProjectId} and exposes a
 * two-argument {@code ConversationFacade.sendAsync}; 1.0.7 takes {@link IProject}
 * directly and adds a third progress-listener argument to {@code sendAsync}. The
 * adapter selects between those layouts by probing the installed public
 * constructors and methods, never by interpreting a bundle version string.
 */
public class WorkmateGateway
{
    public static final String PREFIX = ForwardedToolNames.PREFIX;

    public static boolean forwarded(String name)
    {
        return ForwardedToolNames.forwarded(name);
    }

    public record Specification(String name, String description, String schema) {}

    public java.util.List<Specification> specifications() throws GatewayException
    {
        return WorkmateToolCall.specifications(WorkmateToolCall.local());
    }

    public String forward(String name, String arguments, long timeoutMillis) throws GatewayException
    {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        return WorkmateToolCall.local().call(name, arguments, deadline, ignored -> {});
    }

    private final WorkmateSessions sessions = new WorkmateSessions();

    /** Answer-mode skill for the Eclipse project request layout. */
    public static final String DEFAULT_SKILL = "edt"; //$NON-NLS-1$

    /** Answer-mode skill for the legacy project wrapper request layout. */
    public static final String LEGACY_DEFAULT_SKILL = "custom"; //$NON-NLS-1$

    /**
     * Stable id under which {@link #ensureChatSession()} registers a JShell session.
     * <p>
     * Workmate's agentic chat has the {@code JShell} tool but NOT {@code JShellSession},
     * so it can execute code yet cannot obtain the session id that execution requires -
     * a deadlock only an outside party can break. Registering one session under a
     * constant id lets the project rules name it literally, with no file to read and no
     * value to pass around.
     */
    public static final String CHAT_SESSION_ID = "edt-mcp"; //$NON-NLS-1$

    /** Eclipse manual id present in Workmate 1.0.5/1.0.7 and verified on 1.0.8. */
    public static final String CHAT_MANUAL_ID = "active_workbench"; //$NON-NLS-1$

    /** Receives real milestones reached by the reflective Workmate adapter. */
    @FunctionalInterface
    public interface ProgressListener
    {
        /** @param message completed adapter milestone */
        void onProgress(String message);

        /**
         * Asks whether the irreversible step may still be taken, and marks it as taken.
         * <p>
         * The caller stops treating a later timeout as a retryable failure - a retry would ask
         * Workmate the same question twice - and a {@code false} answer means the caller has
         * ALREADY published a failure, so the question must not be sent at all.
         *
         * @return {@code true} when the adapter may proceed
         */
        default boolean onTryCommit()
        {
            // Callers that cannot retry anyway have nothing to lose either way.
            return true;
        }
    }

    /** Kinds of runtime failure that the MCP tool turns into actionable errors. */
    public enum FailureKind
    {
        NOT_INSTALLED,
        DISABLED,
        NO_CLIENT_TOKEN,
        INCOMPATIBLE,
        PROJECT_REQUIRED,
        NOT_READY,
        TIMED_OUT,
        /**
         * The wait ran out AFTER the request had already reached Workmate. Separate from
         * {@link #TIMED_OUT} because the advice differs in the way that matters: Workmate may
         * still be running the request, and its tools change this configuration, so "retry with
         * a larger budget" would run that work a second time.
         */
        TIMED_OUT_AFTER_DISPATCH,
        CALL_FAILED,
        /**
         * Workmate rejected the requested tool NAME before entering anything. Its own message
         * is complete and actionable, so the tool reports it as it stands rather than dressing
         * it in sign-in and network advice that has nothing to do with a mistyped name.
         */
        UNKNOWN_TOOL,
        /**
         * The call failed AFTER the request had reached Workmate. Same reason
         * {@link #TIMED_OUT_AFTER_DISPATCH} exists: that turn had already started and its
         * tools change this configuration, so the advice must not end in "retry".
         */
        FAILED_AFTER_DISPATCH
    }

    /** Checked adapter failure carrying a stable category and a diagnostic detail. */
    public static class GatewayException extends Exception
    {
        private static final long serialVersionUID = 1L;

        private final FailureKind kind;
        private final String detail;

        private GatewayException(FailureKind kind, String detail)
        {
            super(detail);
            this.kind = kind;
            this.detail = detail;
        }

        public FailureKind getKind()
        {
            return kind;
        }

        public String getDetail()
        {
            return detail;
        }

        public static GatewayException notInstalled(String detail)
        {
            return new GatewayException(FailureKind.NOT_INSTALLED, detail);
        }

        public static GatewayException disabled(String detail)
        {
            return new GatewayException(FailureKind.DISABLED, detail);
        }

        public static GatewayException noClientToken(String detail)
        {
            return new GatewayException(FailureKind.NO_CLIENT_TOKEN, detail);
        }

        public static GatewayException incompatible(String detail)
        {
            return new GatewayException(FailureKind.INCOMPATIBLE,
                detail + WorkmateBundles.installedWorkmateBundles());
        }

        public static GatewayException projectRequired(String detail)
        {
            return new GatewayException(FailureKind.PROJECT_REQUIRED, detail);
        }

        public static GatewayException notReady(String detail)
        {
            return new GatewayException(FailureKind.NOT_READY, detail);
        }

        public static GatewayException timedOut()
        {
            return new GatewayException(FailureKind.TIMED_OUT, "conversation future timed out"); //$NON-NLS-1$
        }

        /** @return timeout of a wait whose request was already sent and cannot be recalled */
        public static GatewayException timedOutAfterDispatch()
        {
            return new GatewayException(FailureKind.TIMED_OUT_AFTER_DISPATCH,
                "the request was sent and the wait for its result timed out"); //$NON-NLS-1$
        }

        public static GatewayException callFailed(String detail)
        {
            return new GatewayException(FailureKind.CALL_FAILED, detail);
        }

        /** @return rejection of a tool NAME, before anything ran */
        public static GatewayException unknownTool(String detail)
        {
            return new GatewayException(FailureKind.UNKNOWN_TOOL, detail);
        }

        /** @return failure of a turn that had already been sent and may have run tools */
        public static GatewayException failedAfterDispatch(String detail)
        {
            return new GatewayException(FailureKind.FAILED_AFTER_DISPATCH, detail);
        }
    }

    /** Immutable response returned to the tool after the reflective call succeeds. */
    public static class WorkmateResponse
    {
        private final String text;
        private final String reasoning;
        private final Integer assistantMessageCount;
        private final int continuations;
        private final boolean declaredFinal;
        private final boolean wentQuiet;
        private final boolean answerAccepted;

        public WorkmateResponse(String text, String reasoning)
        {
            this(text, reasoning, null);
        }

        public WorkmateResponse(String text, String reasoning, Integer assistantMessageCount)
        {
            this(text, reasoning, assistantMessageCount, 0);
        }

        public WorkmateResponse(String text, String reasoning, Integer assistantMessageCount,
            int continuations)
        {
            this(text, reasoning, assistantMessageCount, continuations, true, false);
        }

        public WorkmateResponse(String text, String reasoning, Integer assistantMessageCount,
            int continuations, boolean declaredFinal, boolean wentQuiet)
        {
            this(text, reasoning, assistantMessageCount, continuations, declaredFinal, wentQuiet,
                true);
        }

        public WorkmateResponse(String text, String reasoning, Integer assistantMessageCount, // NOSONAR the outcome needs every one of these to be reported honestly
            int continuations, boolean declaredFinal, boolean wentQuiet, boolean answerAccepted)
        {
            this.text = text;
            this.reasoning = reasoning;
            this.assistantMessageCount = assistantMessageCount;
            this.continuations = continuations;
            this.declaredFinal = declaredFinal;
            this.wentQuiet = wentQuiet;
            this.answerAccepted = answerAccepted;
        }

        public String getText()
        {
            return text;
        }

        public String getReasoning()
        {
            return reasoning;
        }

        /**
         * Returns Workmate's own assistant-message count. It is not relabelled as
         * a tool-round count because the reflective result does not prove those
         * concepts are identical.
         *
         * @return assistant-message count, or {@code null} when supplied by a test/older caller
         */
        public Integer getAssistantMessageCount()
        {
            return assistantMessageCount;
        }

        /**
         * How many times the conversation was pushed to continue before this answer. Zero means
         * the first turn WAS the answer - or that it could not be continued at all, e.g. because
         * the installed Workmate exposes no conversation handle. A caller that phrases "still
         * empty even after continuing" must consult this rather than assume it happened.
         *
         * @return the number of continuations actually sent, never negative
         */
        public int getContinuations()
        {
            return continuations;
        }

        /**
         * Whether Workmate itself marked the answer as final (the agreed end-of-answer marker).
         * When it did not, this text is the last thing it said - which may be complete, but was
         * not declared complete.
         *
         * @return {@code true} when the completion marker arrived
         */
        public boolean isDeclaredFinal()
        {
            return declaredFinal;
        }

        /**
         * Whether the conversation was wound up because a turn stopped answering, rather than
         * because Workmate finished.
         *
         * @return {@code true} when a turn timed out and ended the conversation
         */
        public boolean wentQuiet()
        {
            return wentQuiet;
        }

        /**
         * Whether this text was ever ACCEPTED as an answer. When it was not, it is the last
         * thing Workmate announced it was going to do - kept rather than thrown away because a
         * conversation that stopped mid-work still tells the caller where it stopped, but it is
         * not a result and must never be read as one.
         *
         * @return {@code true} when the text is an accepted answer
         */
        public boolean isAnswerAccepted()
        {
            return answerAccepted;
        }
    }

    /**
     * Sends one new conversation request through Workmate's own full tool loop.
     *
     * @param project optional EDT project; {@code null} selects {@code ProjectId.Default}
     *            only on Workmate layouts that provide it
     * @param question user message
     * @param maxToolRounds optional Workmate tool-round limit
     * @param skillName optional Workmate skill name
     * @param timeoutMillis wall-clock wait bound
     * @return Workmate text and optional reasoning
     * @throws GatewayException categorized runtime/compatibility failure
     */
    public WorkmateResponse ask(IProject project, String question, Integer maxToolRounds,
        String skillName, long timeoutMillis) throws GatewayException
    {
        return ask(project, question, maxToolRounds, skillName, timeoutMillis, message -> {
            // The compatibility overload has no progress consumer.
        });
    }

    /**
     * Sends one new conversation request and reports only milestones actually
     * completed by the reflective adapter.
     *
     * @param project optional EDT project; {@code null} selects {@code ProjectId.Default}
     *            only on Workmate layouts that provide it
     * @param question user message
     * @param maxToolRounds optional Workmate tool-round limit
     * @param skillName optional Workmate skill name
     * @param timeoutMillis total remaining job budget used to await Workmate
     * @param progress milestone listener
     * @return Workmate text, optional reasoning and assistant-message count
     * @throws GatewayException categorized runtime/compatibility failure
     */
    public WorkmateResponse ask(IProject project, String question, Integer maxToolRounds,
        String skillName, long timeoutMillis, ProgressListener progress) throws GatewayException
    {
        // Taken BEFORE the reflective setup, not after it: bundle lookup, injector resolution
        // and the authorization probe all spend the caller's budget, and a deadline started
        // afterwards would hand the conversation a fresh full one on top of what setup used.
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        // Declared outside the try because the catch at the bottom classifies by it: once a
        // request is out, even an unexpected error must not be answered with a retry.
        AtomicBoolean dispatched = new AtomicBoolean(false);
        try
        {
            TurnSender sender = WorkmatePrompts.prepareConversation(project, maxToolRounds, skillName, deadlineNanos,
                progress, dispatched);
            return WorkmateConversation.runConversation(question, sender, deadlineNanos, progress);
        }
        catch (RuntimeException | LinkageError e)
        {
            throw WorkmateFailures.dispatchedOrPlainFailure(dispatched.get(), WorkmateFailures.rootCauseMessage(e));
        }
    }

    /**
     * Invokes one of WORKMATE'S OWN tools directly, with no language model in the loop.
     * <p>
     * Workmate's cloud model decides for itself whether to use a tool, and live runs showed it
     * declining or inventing output instead. This path removes that decision: it goes straight to
     * Workmate's {@code IMcpToolInvoker}, the same component its skills use, so the tool either
     * runs or reports its own error. That also makes it the only way to obtain values the model
     * cannot get here - notably a {@code repl_session_id} from {@code JShellSession}, which
     * {@code JShell} requires and refuses to run without.
     *
     * @param toolName exact Workmate tool name, e.g. {@code JShellSession} or {@code JShell}
     * @param argsJson JSON OBJECT with that tool's arguments; blank means no arguments
     * @param timeoutMillis how long to wait for the tool
     * @param progress milestone listener
     * @return the tool's own textual result
     * @throws GatewayException categorized runtime/compatibility failure
     */
    public String callWorkmateTool(String toolName, String argsJson, long timeoutMillis,
        ProgressListener progress) throws GatewayException
    {
        // Taken BEFORE the reflective setup, not after it: bundle lookup, injector resolution,
        // the authorization probe and building the call all spend the caller's budget, and a
        // wait measured afterwards would hand the tool a fresh full budget on top of what setup
        // already used - so the job could outlive the timeoutSeconds it advertised (#442).
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        return WorkmateToolCall.call(toolName, argsJson, deadlineNanos, progress);
    }

    /**
     * Makes sure a JShell session is reachable under {@link #CHAT_SESSION_ID}, so
     * Workmate's chat can run code against this plugin's bridge without ever obtaining
     * a session id of its own.
     * <p>
     * The session itself is created through the public
     * {@code IJShellSessionManager.getOrCreateSession(null)}. Only the second step -
     * re-keying it - reaches into the manager's private {@code cache} field, because
     * the public API generates a random UUID and offers no way to choose one. The
     * value is put through Guava's PUBLIC {@code Cache} interface, and
     * {@code getSession} resolves ids as cache keys, so the constant id then behaves
     * like any other. Calling this repeatedly is cheap and idempotent: the session is
     * only rebuilt after Workmate evicts it (12 h idle, or 16 newer sessions).
     *
     * @return the constant session id, once it is live
     * @throws GatewayException when Workmate is missing, not ready, or its session
     *             manager no longer matches this adapter
     */
    public String ensureChatSession() throws GatewayException
    {
        return sessions.ensureChatSession();
    }

    /**
     * Drops the session published under {@link #CHAT_SESSION_ID}, so nothing outlives this
     * bundle.
     * <p>
     * A JShell session keeps whatever the snippets bound in it - including {@code mcp}, the
     * bridge object of the bundle that is stopping, along with its class loader. Left alive
     * across an update, the chat would go on calling the OLD bridge: unregistering an OSGi
     * service does not revoke a reference already handed out. Invalidating runs Workmate's
     * removal listener, which closes the session, so the next start publishes a fresh one
     * bound to the new bridge.
     * <p>
     * Best effort and silent: this runs during teardown, where nothing can be reported and
     * a missing or already-stopped Workmate is the normal case.
     */
    public void discardChatSession()
    {
        sessions.discardChatSession();
    }

    /**
     * Hands the question to Workmate's AGENTIC chat instead of the one-shot conversation facade.
     * <p>
     * {@code IChat.askQuestion} is what Workmate's own UI actions call: it opens the chat view and
     * drives the cloud-hosted chat app, which works the task with Workmate's tools and can search
     * and edit the configuration. The trade-off is that the method returns {@code void} - the
     * answer is rendered in the chat panel for a human and never comes back to Java - so this path
     * delivers a question, it does not produce an answer.
     * <p>
     * CALL IT FROM A CANCELLABLE BACKGROUND JOB, never from an MCP request thread. Once the SWT
     * hand-off is claimed this waits for the chat view without a bound of its own: only the
     * runnable knows whether the question was actually sent, and guessing either way is worse
     * than waiting (a guessed timeout invites a duplicate question, a guessed success can be a
     * lie). The caller's cancellation - the job deadline - is what ends the wait.
     *
     * @param project optional EDT project the chat should treat as context; {@code null} selects
     *            Workmate's default project only on layouts that provide one
     * @param question the user question, already validated as non-blank
     * @param progress milestone listener
     * @throws GatewayException categorized runtime/compatibility failure
     */
    public void pushToChat(IProject project, String question, ProgressListener progress)
        throws GatewayException
    {
        WorkmateChat.pushToChat(project, question, progress);
    }
}
