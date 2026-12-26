/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.lang.reflect.InvocationTargetException;
import java.nio.channels.ClosedByInterruptException;
import java.util.IdentityHashMap;
import java.util.concurrent.ExecutionException;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.debug.core.DebugException;
import org.eclipse.emf.common.util.WrappedException;

import com._1c.g5.v8.bm.core.BmLockWaitInterruptedException;
import com._1c.g5.v8.bm.core.BmLockWaitTimeoutException;
import com.e1c.g5.dt.applications.ApplicationException;

/**
 * Turns a platform failure into a message a caller can actually read.
 *
 * <h2>Why</h2>
 * EDT reports failures as {@link IStatus} objects and only then wraps them in exceptions, so
 * {@code getMessage()} — what tools naturally concatenate into an error — is frequently the
 * LEAST informative part of the failure:
 * <ul>
 *   <li>{@code new ApplicationException(status)} takes {@code status.getMessage()}, which is the
 *       EMPTY STRING for a cancellation ({@code Status.CANCEL_STATUS}); the tool then emits a
 *       sentence that stops at the colon;</li>
 *   <li>a wrapper status often carries a generic message while the real reason sits in a CHILD
 *       status (EDT builds {@code MultiStatus} results) or in the status's own exception;</li>
 *   <li>an exception whose message is {@code null} renders as the literal "null".</li>
 * </ul>
 * All three read as "the tool broke" rather than "the platform refused, and here is why".
 *
 * <h2>What it does</h2>
 * {@link #describe(Throwable)} walks the failure — the exception chain, and for each hop the
 * {@link IStatus} it carries (failing children first, then other children, its message, and its
 * own exception) — and
 * returns the first non-blank message it finds. When the whole failure genuinely carries no text
 * it says so, naming the exception type and the status severity, because "CANCEL, no message" is
 * itself the diagnosis: something aborted the operation rather than failing it.
 * Debug failures prefer the status's own exception message before the wrapper or child text.
 *
 * <p>{@link #rootCause(Throwable)} answers a separate, complementary question: after
 * {@code describe} has selected the headline, what does the deepest distinct bounded
 * {@code getCause()} hop say? Child statuses are aggregate detail and are interpreted only by the
 * per-hop selection rule at their owning throwable. {@link #describeStatus(IStatus)} composes both
 * for status callers without changing {@code describe}'s selection rule or inventing an ordering
 * among aggregate statuses.
 *
 * <p>{@link #withoutObjectIdentity(String)} answers a SEPARATE question and is meant to be
 * COMPOSED with {@code describe}, never substituted for it. {@code describe} selects the most
 * informative message the failure carries, and that selection is exactly why it cannot cure a
 * leaking one: for the platform's "Failed to persist reference value
 * com...RoleDescriptionImpl@3f2a1b" the most informative message IS the message that leaks an
 * implementation object's identity. Choosing a different message would throw the diagnosis
 * away; choosing that one keeps the heap address. Selecting the text and cleaning the text are
 * two questions, answered by two methods, in that order.
 *
 * <p>{@link #isContextRestartArtifact(Throwable)} answers yet another question: is this failure
 * the known transient signature of EDT restarting a project context (an {@code NPE} inside
 * Xtext's {@code CurrentDescriptions$ResourceSetAware.getExportedObjects}, whose index delegate
 * is missing: not wired yet, or gone from scopes EDT cached, which {@link BslModuleModels} repairs)? It is a
 * recogniser, not a message selector, and is deliberately narrow: an ordinary
 * {@code NullPointerException} stays an ordinary failure.
 *
 * <p>{@link #restartReason(Throwable, String)} also recognises a stackless NPE when a scoped
 * lifecycle event supplies evidence, including first-attempt evidence retained for one read retry.
 * Logging stays with the caller. Message/shape helpers are pure; evidence-aware classification
 * only reads the journal, without EDT state queries or waits, and has a deterministic test seam.
 */
public final class PlatformFailures
{
    /** Cap on how many {@code getCause()} hops are walked, guarding against a cyclical chain. */
    private static final int MAX_CAUSE_CHAIN_DEPTH = 10;

    /**
     * The Xtext frame class that marks the transient context-restart NPE.
     *
     * <p>Verified against EDT 2026.2.2, jar org.eclipse.xtext.builder_2.41.0.v20251124-0739.jar:
     * the failing frame is the nested class
     * {@code org.eclipse.xtext.builder.clustering.CurrentDescriptions$ResourceSetAware}
     * (NOT {@code org.eclipse.xtext.resource.*}), method {@code getExportedObjects()}, which calls
     * {@code delegate.getExportedObjects()} on a not yet wired delegate. Compared exactly.
     */
    private static final String XTEXT_RESTART_FRAME_CLASS =
        "org.eclipse.xtext.builder.clustering.CurrentDescriptions$ResourceSetAware"; //$NON-NLS-1$

    /** The method of that frame. */
    private static final String XTEXT_RESTART_FRAME_METHOD = "getExportedObjects"; //$NON-NLS-1$

    /** BM's delegate of an object whose transaction was rolled back; in EDT 2026.2.2 it throws on every access. */
    private static final String BM_GARBAGE_DELEGATE =
        "com._1c.g5.v8.bm.core.internal.transaction.GarbageObjectDelegate"; //$NON-NLS-1$

    /** Cap on how deep a {@link IStatus} child tree is walked. */
    private static final int MAX_STATUS_DEPTH = 4;

    /**
     * A Java object identity the way {@code Object.toString()} renders it: a possibly qualified
     * type name, an at-sign, and the identity hash in hex. Group 1 is the type name.
     *
     * <p><b>What makes this safe to run over arbitrary prose is the RIGHT-HAND BOUNDARY, not a
     * floor on the hash length.</b> A length floor is wrong in both directions at once. It is too
     * NARROW upwards: the hash is {@code Integer.toHexString(hashCode())}, which is one to eight
     * digits, so a floor of four silently lets a real
     * {@code RoleDescriptionImpl@abc} through. And it is too WIDE downwards, because length says
     * nothing about whether the hex run is a hash at all: in "john@face.book" the four letters
     * "face" are every one of them hex digits, and a floor-only pattern matches "john@face" and
     * hands the caller back the corrupted "john.book".
     *
     * <p>A real identity's hex run is TERMINAL - the object's {@code toString()} ends there, so
     * what follows is the end of the text or a separator, never the continuation of a name. That
     * is what the two lookaheads assert: the run may not be followed by another name character,
     * and may not be followed by a dot that itself continues into one (which is exactly the shape
     * of a domain, a package tail or a file extension). Both halves are needed - the first alone
     * still eats "john@face" out of "john@face.book"; the second alone still eats "user@e" out of
     * "user@example.com".
     *
     * <p>Because the boundary carries the safety, the hash may be as short as ONE digit. The
     * knowing cost of that is a bare "X@1" - a legal, if unusual, identity rendering - being
     * scrubbed to "X" wherever it is genuinely something else.
     */
    private static final Pattern OBJECT_IDENTITY = Pattern
        .compile("([A-Za-z_$][A-Za-z0-9_$.]*)@[0-9a-fA-F]+(?![0-9A-Za-z_$])(?!\\.[0-9A-Za-z_$])"); //$NON-NLS-1$

    private PlatformFailures()
    {
        // Utility class
    }

    /**
     * Restores the thread's interrupt status when a caught failure is the interruption itself.
     *
     * @param failure the caught exception (may be {@code null})
     */
    public static void restoreInterrupt(Throwable failure)
    {
        if (failure instanceof InterruptedException)
        {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Known transient EDT context-restart signature: a {@link NullPointerException} whose top
     * stack frame is exactly {@code CurrentDescriptions$ResourceSetAware.getExportedObjects}
     * in Xtext's builder (its index delegate is not wired yet while the project context
     * restarts). Pure.
     *
     * <p>The match is by signature, not by class prefix: another method of that class, or the
     * outer {@code CurrentDescriptions} class, is not recognised. The cause chain is followed
     * only through transparent wrappers: an {@link InvocationTargetException}, an
     * {@link ExecutionException}, an EMF {@link WrappedException}, or any throwable that adds no
     * message of its own (a {@code null} message, or one equal to {@code cause.toString()} as
     * {@code new RuntimeException(cause)} produces), including the copy {@code ForkJoinTask} makes of a
     * worker's NPE. A wrapper with a meaningful message of its
     * own stops the recognition: it is a different failure that merely carries the NPE. Any
     * other NPE (ours or the platform's) is not recognised. Add new signatures only for an
     * observed log entry.
     *
     * @param failure the exception to inspect (may be {@code null})
     * @return {@code true} when the failure is, or transparently wraps, the known restart NPE
     */
    public static boolean isContextRestartArtifact(Throwable failure)
    {
        NullPointerException npe = transparentNpe(failure);
        StackTraceElement[] trace = npe == null ? null : npe.getStackTrace();
        return trace != null && trace.length > 0
            && XTEXT_RESTART_FRAME_CLASS.equals(trace[0].getClassName())
            && XTEXT_RESTART_FRAME_METHOD.equals(trace[0].getMethodName());
    }

    /**
     * Recognises only the shape of a HotSpot fast-throw NPE, without claiming a restart.
     * Uses exactly the transparent-wrapper rules of {@link #isContextRestartArtifact(Throwable)}.
     *
     * @param failure the failure to inspect, possibly null
     * @return whether the first transparently reached NPE has neither message nor frames
     */
    public static boolean isStacklessNpe(Throwable failure)
    {
        NullPointerException npe = transparentNpe(failure);
        if (npe == null || npe.getMessage() != null)
        {
            return false;
        }
        StackTraceElement[] trace = npe.getStackTrace();
        return trace == null || trace.length == 0;
    }

    /**
     * Classifies a restart by its known signature or by stackless shape plus restart evidence: a recent lifecycle
     * event for the scope, or, during the single retry of a read dispatch, the event that admitted the first attempt
     * (retained for that retry even if it has since left the evidence window).
     * Inner catches check only the read dispatcher's captured requested/base names, without querying EDT
     * or adding the module's owner. Outside a dispatcher, only the supplied project name is checked.
     * Retained evidence labels its event age as observed at the first attempt.
     *
     * @param failure the caught failure
     * @param scopeProject the known project name (the dispatcher also includes its settle base)
     * @return a short restart reason, or null when a restart has not been proved
     */
    public static String restartReason(Throwable failure, String scopeProject)
    {
        return restartReason(failure, scopeProject,
            name -> ProjectRestartEvidence.inReadScope(name, ProjectRestartEvidence::forProject));
    }

    /** Classification seam: evidence is queried only for a stackless candidate. */
    static String restartReason(Throwable failure, String scopeProject,
        java.util.function.UnaryOperator<String> evidence)
    {
        if (isContextRestartArtifact(failure))
        {
            return "known EDT context-restart signature"; //$NON-NLS-1$
        }
        return isStacklessNpe(failure) ? evidence.apply(scopeProject) : null;
    }

    /**
     * Whether the failure is, or transparently wraps, an access to a BM object whose transaction was rolled back:
     * the object has no state left to read. Recognised by the top frame of the {@code IllegalStateException}, through
     * the wrappers of {@link #isContextRestartArtifact(Throwable)}.
     *
     * @param failure the failure to inspect, possibly null
     * @return whether the first transparently reached {@code IllegalStateException} comes from BM's garbage delegate
     */
    public static boolean isRolledBackObjectAccess(Throwable failure)
    {
        IllegalStateException access = transparent(failure, IllegalStateException.class);
        StackTraceElement[] trace = access == null ? null : access.getStackTrace();
        return trace != null && trace.length > 0 && BM_GARBAGE_DELEGATE.equals(trace[0].getClassName());
    }

    /**
     * The BM lock-wait timeout this failure is or carries as a cause, recognised by type; a bounded walk of
     * {@code getCause()} through any wrapper.
     *
     * @param failure the failure to inspect, possibly null
     * @return the timeout, or {@code null} when the chain holds none
     */
    public static BmLockWaitTimeoutException lockWaitTimeout(Throwable failure)
    {
        return (BmLockWaitTimeoutException)inChain(failure, BmLockWaitTimeoutException.class::isInstance);
    }

    /**
     * Whether the failure is, or carries as a cause, a cancelled monitor or an interrupted thread; recognised by type,
     * through any wrapper. It does not say who cancelled.
     *
     * @param failure the failure to inspect, possibly null
     * @return whether the work was stopped rather than failed
     */
    public static boolean isCancellation(Throwable failure)
    {
        return inChain(failure, current -> current instanceof OperationCanceledException
            || current instanceof InterruptedException || current instanceof ClosedByInterruptException
            || current instanceof BmLockWaitInterruptedException) != null;
    }

    /** The first throwable of the bounded {@code getCause()} chain that {@code wanted} accepts, or {@code null}. */
    private static Throwable inChain(Throwable failure, Predicate<Throwable> wanted)
    {
        Throwable current = failure;
        for (int depth = 0; current != null && depth < MAX_CAUSE_CHAIN_DEPTH; depth++)
        {
            if (wanted.test(current))
            {
                return current;
            }
            Throwable cause = current.getCause();
            current = cause == current ? null : cause;
        }
        return null;
    }

    /** The first NPE reached through the shared bounded transparent-wrapper walk. */
    private static NullPointerException transparentNpe(Throwable failure)
    {
        return transparent(failure, NullPointerException.class);
    }

    /** The first {@code type} reached through the shared bounded transparent-wrapper walk. */
    private static <T extends Throwable> T transparent(Throwable failure, Class<T> type)
    {
        Throwable current = failure;
        for (int depth = 0; current != null && depth < MAX_CAUSE_CHAIN_DEPTH; depth++)
        {
            Throwable cause = current.getCause();
            if (type.isInstance(current) && !isRethrownCopy(current, cause))
            {
                return type.cast(current);
            }
            if (cause == null || cause == current || !isTransparentWrapper(current, cause))
            {
                return null;
            }
            current = cause;
        }
        return null;
    }

    /**
     * Whether {@code failure} only repeats {@code cause}: {@code ForkJoinTask} rethrows a worker's exception
     * as a new one of the same class with the original as its cause, so the original's frames are one hop down.
     */
    private static boolean isRethrownCopy(Throwable failure, Throwable cause)
    {
        return cause != null && cause != failure && failure.getClass() == cause.getClass()
            && isTransparentWrapper(failure, cause);
    }

    /** Whether {@code wrapper} only forwards {@code cause} and adds no message of its own. */
    private static boolean isTransparentWrapper(Throwable wrapper, Throwable cause)
    {
        if (wrapper instanceof InvocationTargetException || wrapper instanceof ExecutionException
            || wrapper instanceof WrappedException)
        {
            return true;
        }
        String message = wrapper.getMessage();
        if (SWT_EXCEPTION.equals(wrapper.getClass().getName()) && message != null
            && message.startsWith(SWT_FAILED_EXEC_MESSAGE))
        {
            // Display.syncExec rethrows the runnable's failure as SWTException(ERROR_FAILED_EXEC)
            // whose message is "Failed to execute runnable (<cause>)": a pure wrapper. Matched by
            // name so this class stays free of SWT for headless hosts.
            return true;
        }
        return message == null || message.equals(cause.toString());
    }

    private static final String SWT_EXCEPTION = "org.eclipse.swt.SWTException"; //$NON-NLS-1$
    private static final String SWT_FAILED_EXEC_MESSAGE = "Failed to execute runnable"; //$NON-NLS-1$

    /**
     * The most informative message the failure carries.
     *
     * @param failure the exception to describe (may be {@code null})
     * @return a non-blank description, never {@code null}
     */
    public static String describe(Throwable failure)
    {
        if (failure == null)
        {
            return "no failure was reported"; //$NON-NLS-1$
        }
        Throwable current = failure;
        for (int depth = 0; current != null && depth < MAX_CAUSE_CHAIN_DEPTH; depth++)
        {
            FailureMessage atHop = failureMessageAt(current);
            if (atHop != null)
            {
                return atHop.message;
            }
            current = current.getCause();
        }
        return describeTextless(failure);
    }

    /**
     * The deepest diagnosis on the bounded {@link Throwable#getCause()} path below the failure,
     * when it adds information to {@link #describe(Throwable)}'s headline.
     *
     * <p>The walk follows only {@link Throwable#getCause()} and is capped at
     * {@link #MAX_CAUSE_CHAIN_DEPTH}. At each cause hop, failing status children come first, then the
     * throwable's own message and status fallback. Unlike {@code describe}, causation never falls
     * back to a non-failing aggregate child merely because it has text. Messages whose raw or
     * formatted form equals the headline are skipped at that hop, so a deeper repeat cannot erase
     * the last distinct diagnosis. A short generic message (40 characters or fewer and no more than
     * four words) is prefixed only when a terminal exception genuinely owns it. Text selected from a
     * status carries no wrapper provenance.
     *
     * <p>A status-carried failure still reaches this walk, by two separate routes.
     * {@link ApplicationException}, the shape the update path actually throws, passes its status's
     * exception to its own cause when built from an {@link IStatus}; {@link CoreException#getCause()}
     * exposes the same edge for that shape. EDT aggregate statuses in turn synthesize their exception
     * from failing children when they have none of their own, and the publishing path returns exactly
     * such an aggregate. Any exception known to those statuses is therefore already represented on the
     * {@code getCause()} chain. As a known limitation, a plain {@code MultiStatus} with no exception of
     * its own contributes no cause clause, even when its children carry one.
     *
     * <p>This method returns only the diagnosis; {@link #describeStatus(IStatus)} composes it with
     * the headline for status callers.
     *
     * @param failure the exception to inspect (may be {@code null})
     * @return the deepest distinct diagnosis, or the empty string when there is no additional text
     */
    public static String rootCause(Throwable failure)
    {
        if (failure == null)
        {
            return ""; //$NON-NLS-1$
        }
        String selected = describe(failure);
        String deepest = ""; //$NON-NLS-1$
        Throwable current = failure.getCause();
        for (int depth = 1; current != null && depth < MAX_CAUSE_CHAIN_DEPTH; depth++)
        {
            FailureMessage atHop = causalFailureMessageAt(current);
            if (atHop != null)
            {
                String candidate = formatted(atHop);
                // Both forms are compared HERE, not after the walk: a deeper hop whose formatted
                // text recreates the headline must be skipped, leaving the last distinct candidate
                // standing, rather than replacing it and then being dropped as a repeat.
                if (!selected.equals(atHop.message) && !selected.equals(candidate))
                {
                    deepest = candidate;
                }
            }
            current = current.getCause();
        }
        return deepest;
    }

    /** Describes a failure and appends its deepest distinct cause when one exists. */
    public static String describeWithRootCause(Throwable failure)
    {
        String headline = describe(failure);
        String cause = rootCause(failure);
        return appendRootCause(headline, cause);
    }

    /** Describes a status and appends its deepest distinct cause when one exists. */
    public static String describeStatus(IStatus status)
    {
        if (status == null)
        {
            return describe((Throwable)null);
        }
        return describeWithRootCause(new CoreException(status));
    }

    /** Appends a cause only when it adds information beyond the headline. */
    private static String appendRootCause(String headline, String cause)
    {
        return cause.isEmpty() || headline.equals(cause)
            ? headline : headline + " Caused by: " + cause; //$NON-NLS-1$
    }

    /**
     * The message with its exception type prefixed when a terminal exception genuinely owns a
     * short generic text: "Auth fail" alone is not actionable, "com.jcraft.jsch.JSchException:
     * Auth fail" is. Text selected from a status carries no wrapper provenance.
     *
     * @param message the selected message and its source (never {@code null})
     * @return the text to present
     */
    private static String formatted(FailureMessage message)
    {
        if (message.source != null && message.source.getCause() == null
            && message.message.equals(trimToNull(message.source.getMessage()))
            && isShortGenericMessage(message.message))
        {
            return message.source.getClass().getName() + ": " + message.message; //$NON-NLS-1$
        }
        return message.message;
    }

    /** The exact per-hop display rule used by {@link #describe(Throwable)}. */
    private static FailureMessage failureMessageAt(Throwable failure)
    {
        return failureMessageAt(failure, true);
    }

    /** The per-hop causal rule: no unrelated non-failing child fallback. */
    private static FailureMessage causalFailureMessageAt(Throwable failure)
    {
        return failureMessageAt(failure, false);
    }

    /** Shared per-hop selection, with message provenance. */
    private static FailureMessage failureMessageAt(Throwable failure,
            boolean allowNonFailingChildren)
    {
        IStatus status = statusOf(failure);
        if (failure instanceof DebugException && status != null)
        {
            Throwable carried = status.getException();
            String carriedMessage = carried == null ? null : trimToNull(carried.getMessage());
            if (carriedMessage != null)
            {
                return new FailureMessage(carriedMessage, null);
            }
        }
        return nestedFailureMessage(failure, allowNonFailingChildren, status);
    }

    private static FailureMessage nestedFailureMessage(Throwable failure, boolean allowNonFailingChildren,
        IStatus status)
    {
        if (hasChildren(status))
        {
            String fromChildren = statusMessage(status, 0, allowNonFailingChildren);
            if (fromChildren != null)
            {
                return new FailureMessage(fromChildren, null);
            }
        }
        String own = trimToNull(failure.getMessage());
        if (own != null)
        {
            boolean copiedFromStatus = status != null
                && own.equals(trimToNull(status.getMessage()));
            return new FailureMessage(own, copiedFromStatus ? null : failure);
        }
        String fromStatus = statusMessage(status, 0, allowNonFailingChildren);
        return fromStatus == null ? null : new FailureMessage(fromStatus, null);
    }

    /** Deterministic proxy for a terse generic message that benefits from its exception type. */
    private static boolean isShortGenericMessage(String message)
    {
        if (message.length() > 40)
        {
            return false;
        }
        int words = 0;
        boolean inWord = false;
        for (int index = 0; index < message.length(); index++)
        {
            boolean whitespace = Character.isWhitespace(message.charAt(index));
            if (!whitespace && !inWord)
            {
                words++;
            }
            inWord = !whitespace;
        }
        return words <= 4;
    }

    /** Message plus the source needed for deterministic terminal formatting. */
    private static final class FailureMessage
    {
        final String message;
        final Throwable source;

        FailureMessage(String message, Throwable source)
        {
            this.message = message;
            this.source = source;
        }
    }

    /**
     * The first message ANYWHERE in the failure — the exception chain and, at every hop, the
     * {@link IStatus} tree it carries — that satisfies {@code filter}.
     *
     * <p>Separate from {@link #describe(Throwable)} because the two questions are opposites.
     * {@code describe} answers "what do I show a human", and deliberately stops at the most
     * informative message it meets. Code that must RECOGNISE one specific platform refusal has
     * to look everywhere instead: EDT reports, for example, a refused standalone-server start as
     * a generic "An internal error occurred during …" status whose cause — three hops down —
     * carries the sentence that actually names the reason. Searching only the headline would
     * never see it.
     *
     * @param failure the exception to search (may be {@code null})
     * @param filter the predicate a message must satisfy (never {@code null})
     * @return the first matching message, or {@code null} when the failure carries none
     */
    public static String firstMessageMatching(Throwable failure, Predicate<String> filter)
    {
        Throwable current = failure;
        for (int depth = 0; current != null && depth < MAX_CAUSE_CHAIN_DEPTH; depth++)
        {
            String own = trimToNull(current.getMessage());
            if (own != null && filter.test(own))
            {
                return own;
            }
            String fromStatus = matchInStatus(statusOf(current), filter, 0);
            if (fromStatus != null)
            {
                return fromStatus;
            }
            current = current.getCause();
        }
        return null;
    }

    /**
     * The first matching message in a status tree: the status's own message, then its children,
     * then the message of the exception the status carries.
     *
     * @param status the status to search (may be {@code null})
     * @param filter the predicate a message must satisfy
     * @param depth current recursion depth
     * @return the matching message, or {@code null}
     */
    private static String matchInStatus(IStatus status, Predicate<String> filter, int depth)
    {
        if (status == null || depth > MAX_STATUS_DEPTH)
        {
            return null;
        }
        String own = trimToNull(status.getMessage());
        if (own != null && filter.test(own))
        {
            return own;
        }
        return matchChildStatus(status, filter, depth);
    }

    private static String matchChildStatus(IStatus status, Predicate<String> filter, int depth)
    {
        IStatus[] children = status.getChildren();
        if (children != null)
        {
            for (IStatus child : children)
            {
                String fromChild = matchInStatus(child, filter, depth + 1);
                if (fromChild != null)
                {
                    return fromChild;
                }
            }
        }
        Throwable carried = status.getException();
        // The carried exception's own message only: its cause chain is walked by the caller's
        // loop, and recursing into it here could bounce between a status and its exception.
        String carriedMessage = carried == null ? null : trimToNull(carried.getMessage());
        return carriedMessage != null && filter.test(carriedMessage) ? carriedMessage : null;
    }

    /** Returns whether the entire text is one Java object identity. */
    public static boolean isObjectIdentity(String text)
    {
        return text != null && OBJECT_IDENTITY.matcher(text).matches();
    }

    /**
     * The message with every embedded Java object identity reduced to the SIMPLE type name:
     * "Failed to persist reference value com...impl.RoleDescriptionImpl@3f2a1b" comes back as
     * "Failed to persist reference value RoleDescriptionImpl". WHICH kind of object the platform
     * refused is the diagnosis and survives; the heap address of one particular run says nothing
     * to a caller who cannot inspect that heap, and does not.
     *
     * <p>Compose it with {@link #describe(Throwable)} - the class comment says why it cannot
     * replace it.
     *
     * @param message the text to scrub (may be {@code null})
     * @return the scrubbed text; {@code null} for {@code null} input, and the very same string
     *     instance when the text carries no object identity at all
     */
    public static String withoutObjectIdentity(String message)
    {
        if (message == null)
        {
            return null;
        }
        Matcher matcher = OBJECT_IDENTITY.matcher(message);
        if (!matcher.find())
        {
            // Hand back the very same instance rather than a copy: this runs on EVERY failure of
            // the paths that use it, and a message needing no scrubbing must be unchanged by
            // construction, not merely equal.
            return message;
        }
        StringBuilder scrubbed = new StringBuilder(message.length());
        do
        {
            // quoteReplacement: an inner class name carries '$', which a replacement string reads
            // as a group reference - unquoted it would throw instead of scrubbing.
            matcher.appendReplacement(scrubbed,
                Matcher.quoteReplacement(simpleTypeName(matcher.group(1))));
        }
        while (matcher.find());
        matcher.appendTail(scrubbed);
        return scrubbed.toString();
    }

    /**
     * The simple name of a possibly qualified Java type name: everything after the last dot, or
     * the whole name when it has none (or ends with one).
     *
     * @param typeName the matched type name (never {@code null}, never empty)
     * @return the simple type name
     */
    private static String simpleTypeName(String typeName)
    {
        int lastDot = typeName.lastIndexOf('.');
        if (lastDot < 0 || lastDot == typeName.length() - 1)
        {
            return typeName;
        }
        return typeName.substring(lastDot + 1);
    }

    /**
     * The fallback used when neither the exception chain nor its statuses carry any text: name
     * what failed and, when a status is available, its SEVERITY — a message-less {@code CANCEL}
     * is a different (and far more actionable) event than a message-less error.
     *
     * @param failure the exception (never {@code null})
     * @return the description
     */
    private static String describeTextless(Throwable failure)
    {
        IStatus status = statusOf(failure);
        String severity = status == null ? null : severityToken(status);
        return failure.getClass().getSimpleName() + " (the platform reported no message" //$NON-NLS-1$
            + (severity == null ? "" : "; status severity: " + severity) + ")"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * First non-blank message among {@code children}, optionally restricted to those that FAILED
     * ({@code ERROR}/{@code CANCEL}). Two passes over the same array rather than sorting it — the
     * array belongs to the platform.
     *
     * @param children the child statuses (never {@code null})
     * @param depth the parent's recursion depth
     * @param failingOnly {@code true} to consider only failing children
     * @param allowNonFailingChildren whether nested aggregates may use their display fallback
     * @param visitedStatuses shallowest depth already visited for each status identity
     * @return the message, or {@code null} when none of the considered children carries one
     */
    private static String firstChildMessage(IStatus[] children, int depth, boolean failingOnly,
            boolean allowNonFailingChildren,
            IdentityHashMap<IStatus, Integer> visitedStatuses)
    {
        for (IStatus child : children)
        {
            if (child == null || (failingOnly && !child.matches(IStatus.ERROR | IStatus.CANCEL)))
            {
                continue;
            }
            String message = statusMessage(child, depth + 1, allowNonFailingChildren,
                visitedStatuses);
            if (message != null)
            {
                return message;
            }
        }
        return null;
    }

    /** Whether the status carries child statuses worth searching before its own headline. */
    private static boolean hasChildren(IStatus status)
    {
        return status != null && status.getChildren() != null && status.getChildren().length > 0;
    }

    /**
     * First non-blank message in a status tree: its children (depth-first, bounded), then the
     * status's own message
     * (depth-first, bounded), then the message of the exception the status carries.
     *
     * @param status the status to search (may be {@code null})
     * @param depth current recursion depth
     * @return the message, or {@code null} when the tree carries none
     */
    static String statusMessage(IStatus status, int depth)
    {
        return statusMessage(status, depth, true);
    }

    /** Selects status text while optionally disabling display's non-failing child fallback. */
    private static String statusMessage(IStatus status, int depth, boolean allowNonFailingChildren)
    {
        return statusMessage(status, depth, allowNonFailingChildren,
            new IdentityHashMap<IStatus, Integer>());
    }

    /** Alias-aware implementation; a shallower path may expose children hidden by the depth cap. */
    private static String statusMessage(IStatus status, int depth, boolean allowNonFailingChildren,
            IdentityHashMap<IStatus, Integer> visitedStatuses)
    {
        if (status == null || depth > MAX_STATUS_DEPTH)
        {
            return null;
        }
        Integer previousDepth = visitedStatuses.get(status);
        if (previousDepth != null && previousDepth.intValue() <= depth)
        {
            return null;
        }
        visitedStatuses.put(status, Integer.valueOf(depth));
        return childStatusMessage(status, depth, allowNonFailingChildren, visitedStatuses);
    }

    private static String childStatusMessage(IStatus status, int depth,
        boolean allowNonFailingChildren, IdentityHashMap<IStatus, Integer> visitedStatuses)
    {
        // CHILDREN FIRST when there are any. EDT wraps its results in a MultiStatus whose own
        // message is the generic headline ("Database update failed") while the reason — the busy
        // port, the rejected object — sits in a child. Returning the root first made this helper
        // hand back exactly the uninformative text it exists to replace.
        IStatus[] children = status.getChildren();
        if (children != null)
        {
            // "Failing" deliberately matches statusMessage's established display pass exactly:
            // IStatus.matches(ERROR | CANCEL). Display and causation agree on that term; causation
            // alone stops after this pass so an INFO/OK sibling cannot be presented as a cause.
            String fromFailing = firstChildMessage(children, depth, true,
                allowNonFailingChildren, visitedStatuses);
            if (fromFailing != null)
            {
                return fromFailing;
            }
            if (allowNonFailingChildren)
            {
                String fromAny = firstChildMessage(children, depth, false,
                    allowNonFailingChildren, visitedStatuses);
                if (fromAny != null)
                {
                    return fromAny;
                }
            }
        }
        String own = trimToNull(status.getMessage());
        if (own != null)
        {
            return own;
        }
        Throwable carried = status.getException();
        // Only the carried exception's OWN message: recursing into describe() here could bounce
        // between a status and the exception that carries it.
        return carried == null ? null : trimToNull(carried.getMessage());
    }

    /**
     * The {@link IStatus} a throwable carries, for the two platform exception shapes this plugin
     * meets. Deliberately an explicit type test rather than a reflective {@code getStatus()}
     * probe: an accessor found by name on an unrelated type would be read as a platform status
     * it is not.
     *
     * @param failure the exception (may be {@code null})
     * @return the status, or {@code null} when the exception carries none
     */
    static IStatus statusOf(Throwable failure)
    {
        if (failure instanceof CoreException)
        {
            return ((CoreException)failure).getStatus();
        }
        if (failure instanceof ApplicationException)
        {
            return ((ApplicationException)failure).getStatus();
        }
        return null;
    }

    /** The severity of a status as a stable token (never localized). */
    static String severityToken(IStatus status)
    {
        switch (status.getSeverity())
        {
        case IStatus.CANCEL:
            return "CANCEL"; //$NON-NLS-1$
        case IStatus.ERROR:
            return "ERROR"; //$NON-NLS-1$
        case IStatus.WARNING:
            return "WARNING"; //$NON-NLS-1$
        case IStatus.INFO:
            return "INFO"; //$NON-NLS-1$
        default:
            return "OK"; //$NON-NLS-1$
        }
    }

    /** {@code null} for a {@code null}/blank string, the trimmed value otherwise. */
    private static String trimToNull(String value)
    {
        if (value == null)
        {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
