/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import static com.ditrix.edt.mcp.server.tools.rename.RenameChangeIdentity.identityPart;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.ltk.core.refactoring.Change;
import org.eclipse.ltk.core.refactoring.CompositeChange;

import com._1c.g5.v8.dt.common.StringUtils;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.refactoring.core.IRefactoringItem;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.RenameEditorGuard;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;

/**
 * Domain service backing {@code rename_metadata_object}: resolves the target, builds the LTK
 * refactoring, renders the preview, and performs the rename (applying disabled change-point
 * indices).
 * <p>
 * Two targets, two branches, one contract: a managed-form ELEMENT FQN goes through
 * {@code IFormRefactoringService}, everything else through {@code IMdRefactoringService}, and
 * both end in the same preview rendering and the same consent-gated apply.
 * <p>
 * Two-phase workflow:
 * 1. Preview mode (confirm=false, default): Returns list of affected refactoring items and problems.
 * 2. Execute mode (confirm=true): Performs the rename with all cascading code updates.
 * <p>
 * The tool adapter owns the thread boundary: a CONFIRM runs on EDT's UI thread (EDT's own rename
 * wizard performs there too), while a PREVIEW runs on a background job thread, the way EDT's own
 * rename builds its refactoring on a forked worker (issue #975). Model reads go through BM read
 * transactions on either thread; the platform code that needs the UI thread (saving or reconciling
 * an open editor) dispatches itself there. A preview polls the monitor given to
 * {@link #rename(String, String, String, RenameRun, IProgressMonitor)}
 * between its passes and between its leaves, and stops with {@link org.eclipse.core.runtime.OperationCanceledException}.
 */
public class MetadataRenameService
{
    private static final String OBJECT_NOT_FOUND = "Object not found: "; //$NON-NLS-1$

    final RenamePreview preview = new RenamePreview(this);
    final RenameChanges changes = new RenameChanges(this);
    final RenameSignature signature = new RenameSignature(this);
    final RenameXtext xtext = new RenameXtext(this);
    final RenameModules modules = new RenameModules();
    final RenameMatchReader matches = new RenameMatchReader(modules);

    /** MCP operation name used in actionable preflight refusals. */
    static final String TOOL_NAME = "rename_metadata_object"; //$NON-NLS-1$

    /** Change-point type tag for BSL reference changes. */
    static final String BSL_REF = "bslRef"; //$NON-NLS-1$

    /** Reflective method name: file accessor on a modified element / search match. */
    static final String GET_FILE = "getFile"; //$NON-NLS-1$

    final RenameTextOccurrences texts = new RenameTextOccurrences(this);
    final RenameTextPolicy textPolicy;
    final java.util.function.BiFunction<IProject, Collection<IProject>, RenameEditorGuard.Verification> verifyEditors;

    /**
     * The monitor this call's preview passes poll; a never-cancelled one unless the adapter handed
     * in its job's monitor. A confirm keeps the never-cancelled default: its apply path is not cut
     * short by a deadline (see the tool adapter).
     */
    final RenameControl control = new RenameControl();

    /** The tool's default text policy. */
    public MetadataRenameService()
    {
        this(RenameTextPolicy.DEFAULT);
    }

    /** Per-call policy; each adapter action owns its own service instance. */
    public MetadataRenameService(RenameTextPolicy textPolicy)
    {
        this(textPolicy, RenameEditorGuard::verify);
    }

    MetadataRenameService(RenameTextPolicy textPolicy, java.util.function.Function<IProject, String> editorRefusal)
    {
        this(textPolicy, (project, dependents) ->
            new RenameEditorGuard.Verification(List.copyOf(dependents), editorRefusal.apply(project)));
    }

    MetadataRenameService(RenameTextPolicy textPolicy,
        java.util.function.BiFunction<IProject, Collection<IProject>, RenameEditorGuard.Verification> verifyEditors)
    {
        this.textPolicy = textPolicy;
        this.verifyEditors = verifyEditors;
    }

    /**
     * Runs the rename (preview or execute), reporting how far it got to {@code progress}, with preview passes
     * that poll {@code monitor}: the reference passes EDT's refactoring lets us drive, our text search and
     * the leaf walk that renders the change points stop at the next check once it is cancelled, by throwing
     * {@link org.eclipse.core.runtime.OperationCanceledException}. EDT's own
     * {@code createMdObjectRenameRefactoring} pass takes no monitor and runs to its end regardless.
     *
     * @param projectName the EDT project holding the object
     * @param objectFqn the FQN of the object, member or managed-form element to rename
     * @param newName the new programmatic Name
     * @param run preview or apply, what an apply skips, the preview's lock token, the cap on the change
     *     points listed, and the sink this method publishes its {@link RenameProgress.Phase} to, so a
     *     caller whose deadline elapsed can say what the model was left in (issue #365)
     * @param monitor the monitor to poll; a confirm passes a never-cancelled one
     * @return the Markdown report, or a {@link com.ditrix.edt.mcp.server.protocol.ToolResult#error} JSON payload
     * @throws org.eclipse.core.runtime.OperationCanceledException when {@code monitor} was cancelled before the preview finished
     */
    public String rename(String projectName, String objectFqn, String newName, RenameRun run,
        IProgressMonitor monitor)
    {
        control.useMonitor(monitor);
        // Reported as the FIRST thing the rename thread does: it is what separates "the thread never
        // picked the work up" from "the work started" for a caller that gave up on its deadline.
        run.progress().enter(RenameProgress.Phase.PREPARING);
        // A preview stopped before it got here starts nothing, so its place comes back at once.
        control.checkCanceled();

        return new RenameRequest(this).resolve(projectName, objectFqn, newName, run);
    }

    /**
     * The refusal for a {@code newName} that is not a legal 1C identifier, or {@code null} when it
     * is one. Applies to EVERY rename target - top object, member, form element - because the rule
     * belongs to the identifier, not to where it is stored.
     * <p>
     * The verdict is the PLATFORM'S OWN, {@link StringUtils#isValidName(String)}: a non-empty string
     * whose first code point is alphabetic or {@code '_'} and whose remaining code points are
     * alphabetic, decimal digits or {@code '_'} (Cyrillic included - it asks
     * {@code Character.isAlphabetic}, not an ASCII range; read off its bytecode, not guessed).
     * Deferring to it rather than writing another rule is the whole point: an invented predicate
     * would refuse names the platform accepts, and a false refusal on a legal rename is worse than
     * the miss it was meant to prevent. Note what it therefore does NOT judge - length, for one:
     * an over-long name is a validation MARKER for the platform to raise, not grounds for this tool
     * to refuse a rename.
     * <p>
     * Without this an agent could rename an element to something like {@code Bad.Name}: the write
     * itself succeeds, but the result is addressable by no FQN (the dot is the FQN separator) and
     * the form module it cascades into no longer parses. The old name is gone by then, so the
     * damage is not undoable through this tool.
     * <p>
     * PUBLIC because the tool adapter calls the SAME predicate before it drains the derived-data
     * pipeline: a malformed name is a deterministic argument error and answering it should not cost
     * a settle wait (or be masked by a BUILDING refusal). The check stays here as well, so the
     * domain guarantee does not depend on which adapter reached it.
     *
     * @param newName the requested new name
     * @return the refusal message, or {@code null} when the name is a legal identifier
     */
    public static String invalidNewNameError(String newName)
    {
        if (newName != null && StringUtils.isValidName(newName))
        {
            return null;
        }
        return "'" + newName + "' is not a valid 1C name. A name must start with a letter or " //$NON-NLS-1$ //$NON-NLS-2$
            + "underscore and contain only letters, digits and underscores - no dots, spaces or " //$NON-NLS-1$
            + "punctuation (Cyrillic letters are allowed). Pass only the new NAME here, not an FQN."; //$NON-NLS-1$
    }

    /** What the exact-match pass produced: EDT's text-search matches for the plain rename change. */
    static final class ExactPass
    {
        /** No matches: the pass found none or could not run. */
        static final ExactPass NONE = new ExactPass(null);

        final Collection<?> matches;

        ExactPass(Collection<?> matches)
        {
            this.matches = matches;
        }
    }

    /**
     * The two Xtext passes of an mdclass preview - the ones that may dispatch to EDT's UI thread.
     * Package-visible so a test can observe that they run with no BM read of ours open.
     */
    interface XtextPasses
    {
        /** Runs the plain Xtext rename and EDT's text search; never throws but on a stopped preview. */
        ExactPass exactMatches(IProject project, MdObject targetObject, String newName);

        /** Builds EDT's BSL rename change, or {@code null}; never throws but on a stopped preview. */
        Change edtBslChange(IProject project, MdObject targetObject, String newName);
    }

    /** Production passes; replaced only by tests. */
    XtextPasses xtextPasses = new XtextPasses()
    {
        @Override
        public ExactPass exactMatches(IProject project, MdObject targetObject, String newName)
        {
            return xtext.exactMatchPass(project, targetObject, newName);
        }

        @Override
        public Change edtBslChange(IProject project, MdObject targetObject, String newName)
        {
            return xtext.edtBslPass(project, targetObject, newName);
        }
    };

    /** How many read boundaries of this service are open on the calling thread right now. */
    private int readDepth;

    /**
     * Runs {@code work} inside a BM read transaction of {@code project}, counting it so tests can
     * see which work runs inside one.
     */
    <T> T readBoundary(IProject project, String taskName, java.util.function.Supplier<T> work)
    {
        readDepth++;
        try
        {
            return ReadToolExecution.readOnHost(project, taskName, work);
        }
        finally
        {
            readDepth--;
        }
    }

    /** @return how many read boundaries of this service are open now; package-visible for tests */
    int readDepth()
    {
        return readDepth;
    }

    /**
     * Immutable holder for the source-location coordinates of a preview row / exact match:
     * the owning object FQN and project plus the (1-based) line/column, the surrounding code
     * snippet, the containing method name and the matched line itself. Bundled so the {@link ChangePoint} and
     * {@link ExactMatchInfo} constructors stay within the parameter limit while reading the
     * same values in the same order. A "no location" instance uses {@code -1}/{@code null}.
     */
    static final class CodeLocation
    {
        final String fqn;
        final String project;
        final int lineNumber;
        final int columnNumber;
        final String codeContext;
        final String methodName;
        /** The matched source line, cut to one table cell. */
        final String sourceLine;

        CodeLocation(String fqn, String project, int lineNumber, int columnNumber, String codeContext,
            String methodName, String sourceLine)
        {
            this.fqn = fqn;
            this.project = project;
            this.lineNumber = lineNumber;
            this.columnNumber = columnNumber;
            this.codeContext = codeContext;
            this.methodName = methodName;
            this.sourceLine = sourceLine;
        }

        /** Location carrying only fqn/project (no line/column/context/method). */
        static CodeLocation of(String fqn, String project)
        {
            return new CodeLocation(fqn, project, -1, -1, null, null, null);
        }
    }

    /**
     * Signature-only identity evidence for the operation behind a row. The stable value is
     * deliberately not rendered: when present, it stops two equal-looking leaves from exchanging
     * preview indices. A {@code null} stable value means the native leaf exposes no stable target;
     * the signature records that absence explicitly, the row is non-skippable, and other rows retain
     * their usable preview token.
     */
    static final class ChangePointIdentity
    {
        final String stableValue;

        ChangePointIdentity(String stableValue)
        {
            this.stableValue = stableValue;
        }

        static ChangePointIdentity forPlainItem(IRefactoringItem item)
        {
            String itemClass = item.getClass().getName();
            return new ChangePointIdentity(identityPart("plainItemClass", itemClass)); //$NON-NLS-1$
        }
    }

    /**
     * The apply state of a change point: whether a caller may skip it, whether it is applied by default, and
     * the owning native item's checked state ({@code null} for a plain item change point).
     */
    record ChangePointState(boolean optional, boolean enabled, Boolean nativeItemChecked)
    {
    }

    /** Simple data holder for a single change point in preview. */
    static class ChangePoint
    {
        final int index;
        final String type;
        final String kind;
        final String fqn;
        final String project;
        final String description;
        final boolean optional;
        final boolean enabled;
        /** Owning native item's checked state; absent for a plain item change point. */
        final Boolean nativeItemChecked;
        final int lineNumber;
        final int columnNumber;
        final String codeContext;
        final String methodName;
        final String sourceLine;
        final ChangePointIdentity signatureIdentity;

        ChangePoint(int index, String type, String kind, String description, ChangePointState state,
            CodeLocation location, ChangePointIdentity signatureIdentity)
        {
            this.index = index;
            this.type = type;
            this.kind = kind;
            this.fqn = location.fqn;
            this.project = location.project;
            this.description = description;
            this.optional = state.optional();
            this.enabled = state.enabled();
            this.nativeItemChecked = state.nativeItemChecked();
            this.lineNumber = location.lineNumber;
            this.columnNumber = location.columnNumber;
            this.codeContext = location.codeContext;
            this.methodName = location.methodName;
            this.sourceLine = location.sourceLine;
            this.signatureIdentity = signatureIdentity;
        }
    }

    static class ExactMatchInfo
    {
        final String filePath;
        final int matchOffset;
        final int lineNumber;
        final int columnNumber;
        final String codeContext;
        final String methodName;
        final String sourceLine;
        final String fqn;
        final String project;

        ExactMatchInfo(String filePath, int matchOffset, CodeLocation location)
        {
            this.filePath = filePath;
            this.matchOffset = matchOffset;
            this.lineNumber = location.lineNumber;
            this.columnNumber = location.columnNumber;
            this.codeContext = location.codeContext;
            this.methodName = location.methodName;
            this.sourceLine = location.sourceLine;
            this.fqn = location.fqn;
            this.project = location.project;
        }
    }

    /**
     * Mutable accumulator threaded through the per-leaf scan helpers so they can
     * report back the resolved {@code fqn}/{@code project} (refined from the change
     * itself) and whether they already added one or more change points for the leaf.
     */
    static final class LeafScan
    {
        String fqn;
        String project;
        /** The kind every row of the leaf shows. */
        String kind = RenameTextOccurrences.KIND_REFERENCE;
        boolean addedFallbackChange;
        ChangePointIdentity signatureIdentity;

        LeafScan(String fqn, String project)
        {
            this.fqn = fqn;
            this.project = project;
        }
    }

    /**
     * State shared by the leaves of one native refactoring item. All items share a single
     * counter so preview indices and confirm-side numbering remain aligned. Compared by content;
     * {@code toString} names only sizes and the counter's value.
     */
    record ScanContext(Map<String, ExactMatchInfo> exactMatches, List<ChangePoint> result,
        int[] indexCounter, boolean optional, boolean nativeItemChecked)
    {
        /** The state of a change point of {@code change}, a leaf of this item. */
        ChangePointState stateOf(Change change)
        {
            return new ChangePointState(optional, change.isEnabled(), Boolean.valueOf(nativeItemChecked));
        }

        @Override
        public boolean equals(Object other)
        {
            return other instanceof ScanContext that && Objects.equals(exactMatches, that.exactMatches)
                && Objects.equals(result, that.result) && Arrays.equals(indexCounter, that.indexCounter)
                && optional == that.optional && nativeItemChecked == that.nativeItemChecked;
        }

        @Override
        public int hashCode()
        {
            return 31 * Objects.hash(exactMatches, result, optional, nativeItemChecked) + Arrays.hashCode(indexCounter);
        }

        @Override
        public String toString()
        {
            return "ScanContext[exactMatches=" + (exactMatches == null ? 0 : exactMatches.size()) + ", result="
                + (result == null ? 0 : result.size()) + ", indexCounter=" + Arrays.toString(indexCounter)
                + ", optional=" + optional + ", nativeItemChecked=" + nativeItemChecked + "]";
        }
    }

    /**
     * The missing-token refusal shared by the cheap tool-adapter preflight and the service guard.
     * Public so the adapter does not grow a second copy of this safety-critical wording.
     */
    public static String missingExpectedHashError()
    {
        return "expectedHash is required when disableIndices is non-empty. Nothing was renamed. " //$NON-NLS-1$
            + "Run rename_metadata_object without confirm to read the current preview, then pass " //$NON-NLS-1$
            + "its contentHash as expectedHash together with those indices."; //$NON-NLS-1$
    }

    /**
     * What each requested {@code disableIndices} entry actually did, so the executed report can state the
     * REAL number of skipped change points instead of echoing the size of the request (#394).
     * <p>
     * Every index the confirm-side walk hands out is classified at most once - the counter issues each
     * value exactly once - so the buckets are disjoint by construction, and a single
     * {@code index -> status} map keeps them that way rather than trusting three sets to stay exclusive.
     * {@code UNKNOWN} is derived, not recorded: it is whatever the caller asked for that the walk never
     * reached at all (out of range, or an index that no longer exists in the tree confirm rebuilt).
     * <p>
     * Entries that never became indices at all are NOT here: the tool refuses them before the cascade
     * starts, so they cannot reach this walk or this report (#401).
     * <p>
     * The counts describe the LTK flags this call set before {@code perform()} ran. A refactoring that
     * then fails is reported separately, under {@code errors} - "disabled" here never means "the edit is
     * proven to have been left alone on disk".
     */
    static final class DisableOutcome
    {
        int textOccurrencesSkipped = -1;
        /** The text matches the rename changes and leaves; {@code null} when nothing counted them. */
        RenameTextCounts texts;
        private enum Status
        {
            /**
             * The index named a leaf under a skippable item, which is disabled once the pass is done.
             * A leaf that ARRIVED disabled counts too - the caller asked for it and got it; the report
             * describes the state the request produced, not how far the flag had to travel.
             */
            DISABLED,
            /**
             * The index named a real change point that the REFACTORING deems mandatory, so it stayed in
             * the rename. Whether it then SUCCEEDED is a different question, answered by
             * {@code performedCount} and {@code errors} - this pass runs before {@code perform()}.
             */
            NOT_SKIPPABLE,
            /**
             * The index named a change point THIS TOOL cannot switch off, whatever the refactoring
             * thinks of it: a plain item owns no leaf {@code Change} to disable, and the only lever it
             * has - unchecking the item - this branch does not pull. Kept apart from
             * {@link #NOT_SKIPPABLE} because the two are different facts and the caller acts on them
             * differently: one says the rename requires this edit, the other says we cannot honour the
             * request. Reporting the second as the first is the report telling an untruth (#394's rule).
             * <p>
             * Since #400 the preview no longer invites the request either - it prints {@code Skippable:
             * no} for every regular item - so reaching this status means the caller guessed an index
             * rather than read one. It stays because the guess deserves the accurate answer.
             */
            UNSUPPORTED
        }

        private final SortedSet<Integer> requested;
        private final TreeMap<Integer, Status> classified = new TreeMap<>();

        DisableOutcome(DisableRequest request)
        {
            this.requested = new TreeSet<>(request.indices());
        }

        void recordDisabled(int index)
        {
            classified.put(index, Status.DISABLED);
        }

        void recordNotSkippable(int index)
        {
            classified.put(index, Status.NOT_SKIPPABLE);
        }

        void recordUnsupported(int index)
        {
            classified.put(index, Status.UNSUPPORTED);
        }

        /**
         * How many change points this request left switched off - deliberately not "switched off",
         * which would exclude a leaf that arrived disabled and was named anyway (see {@link #DISABLED}).
         */
        int disabledCount()
        {
            return countOf(Status.DISABLED);
        }

        /** Requested indices that named a change point the rename keeps regardless. */
        SortedSet<Integer> notSkippableIndices()
        {
            return indicesOf(Status.NOT_SKIPPABLE);
        }

        /** Requested indices the walk never reached - nothing in the tree carries them. */
        SortedSet<Integer> unknownIndices()
        {
            TreeSet<Integer> unknown = new TreeSet<>(requested);
            unknown.removeAll(classified.keySet());
            return unknown;
        }

        /** Requested indices naming a change point this tool has no way to switch off. */
        SortedSet<Integer> unsupportedIndices()
        {
            return indicesOf(Status.UNSUPPORTED);
        }

        private int countOf(Status status)
        {
            int count = 0;
            for (Status value : classified.values())
            {
                if (value == status)
                {
                    count++;
                }
            }
            return count;
        }

        private SortedSet<Integer> indicesOf(Status status)
        {
            TreeSet<Integer> result = new TreeSet<>();
            for (Map.Entry<Integer, Status> entry : classified.entrySet())
            {
                if (entry.getValue() == status)
                {
                    result.add(entry.getKey());
                }
            }
            return result;
        }
    }

    /**
     * Walks the LTK change tree in canonical order, invoking {@code leafConsumer}
     * for every leaf (non-{@link CompositeChange}) change with its global index.
     * Composites are recursed into but never assigned an index - this walk DEFINES
     * the change-point numbering. The preview side ({@link RenameChanges#collectFlatChanges}) does
     * not delegate to it: it MIRRORS it, and must assign exactly one index per leaf in
     * the same order, so that a preview {@code #index} maps back to the same leaf here
     * when {@code disableIndices} is applied on execute. (card A2)
     * <p>
     * Because it is a mirror rather than a delegation, the two can drift silently - so
     * the parity is pinned by a test that drives BOTH walks over the same synthetic
     * change tree and compares them leaf by leaf (issue #388), not by this walk alone.
     * <p>
     * Public and static so the leaf numbering can be unit-tested headless.
     */
    public static void walkLeafChanges(Change change, int[] indexCounter,
        java.util.function.ObjIntConsumer<Change> leafConsumer)
    {
        if (change instanceof CompositeChange composite)
        {
            Change[] children = composite.getChildren();
            if (children != null)
            {
                for (Change child : children)
                {
                    walkLeafChanges(child, indexCounter, leafConsumer);
                }
            }
        }
        else
        {
            leafConsumer.accept(change, indexCounter[0]++);
        }
    }

    /**
     * The refusal of an address with an EMPTY segment (a doubled, leading or trailing '.') or a PADDED
     * one (whitespace at either end), or {@code null} when every segment is clean. Purely syntactic, so
     * the rename asks it before choosing a branch: a subsystem address gets the refusal every subsystem
     * write gives ({@link SubsystemUtils#malformedSegmentError}), any other address its own.
     *
     * @param fqn the normalized address (not {@code null})
     * @return the refusal message, or {@code null}
     */
    public static String malformedAddressRefusal(String fqn)
    {
        String[] head = fqn.split("\\.", 2); //$NON-NLS-1$
        String subsystemSegment = SubsystemUtils.isSubsystemTypeToken(head[0].trim())
            ? SubsystemUtils.malformedSegmentError(fqn) : null;
        if (subsystemSegment != null)
        {
            // The one refusal every subsystem write gives an empty or padded segment.
            return OBJECT_NOT_FOUND + fqn + ". " + subsystemSegment; //$NON-NLS-1$
        }
        if (RenameTargets.hasEmptySegment(fqn))
        {
            return OBJECT_NOT_FOUND + fqn + ". The address has an empty segment (a doubled, leading or " //$NON-NLS-1$
                + "trailing '.'); write it as 'Type.Name' or 'Type.Name.Kind.Name'."; //$NON-NLS-1$
        }
        String padded = RenameTargets.paddedSegment(fqn);
        if (padded != null)
        {
            return OBJECT_NOT_FOUND + fqn + ". The address has a padded segment '" + padded //$NON-NLS-1$
                + "'. A Name is matched exactly as written, so remove the whitespace around it."; //$NON-NLS-1$
        }
        return null;
    }
}
