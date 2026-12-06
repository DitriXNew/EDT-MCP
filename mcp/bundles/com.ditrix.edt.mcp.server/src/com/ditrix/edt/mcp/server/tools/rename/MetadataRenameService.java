/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Platform;
import org.osgi.framework.Bundle;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.common.StringUtils;
import com._1c.g5.v8.dt.form.refactoring.IFormRefactoringService;
import com._1c.g5.v8.dt.mcore.NamedElement;
import com._1c.g5.v8.dt.lcore.refactoring.IFullTextSearchChange;
import com._1c.g5.v8.dt.md.refactoring.core.IMdRefactoringService;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.PredefinedItem;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.ltk.core.refactoring.Change;
import org.eclipse.ltk.core.refactoring.CompositeChange;
import org.eclipse.ltk.core.refactoring.participants.CheckConditionsContext;
import org.eclipse.text.edits.TextEdit;

import com._1c.g5.v8.dt.refactoring.core.ltk.BmObjectTextContentCompositeChange;
import com._1c.g5.v8.dt.refactoring.core.ltk.BmObjectTextContentChange;
import com._1c.g5.v8.dt.refactoring.core.CleanReferenceProblem;
import com._1c.g5.v8.dt.refactoring.core.INativeChangeRefactoringItem;
import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com._1c.g5.v8.dt.refactoring.core.IRefactoringItem;
import com._1c.g5.v8.dt.refactoring.core.IRefactoringProblem;
import com._1c.g5.v8.dt.refactoring.core.RefactoringStatus;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.ToolWaitBudget;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmObjectAddress;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter;
import com.ditrix.edt.mcp.server.utils.FormValidationException;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.ReferencedTopObjects;
import com.ditrix.edt.mcp.server.utils.RenameEditorGuard;
import com.ditrix.edt.mcp.server.utils.BslModuleUtils;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.SpreadsheetRenameGuard;
import com.ditrix.edt.mcp.server.utils.SpreadsheetRenameRepair;
import com.ditrix.edt.mcp.server.utils.SpreadsheetRenameOwners;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;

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
 * {@link #rename(String, String, String, boolean, DisableRequest, String, int, RenameProgress, IProgressMonitor)}
 * between its passes and between its leaves, and stops with {@link OperationCanceledException}.
 */
public class MetadataRenameService
{
    private static final Set<String> WARNED_REFLECTION_MEMBERS = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private int droppedMatchCount;
    private final Map<String, Integer> droppedMatchSites = new LinkedHashMap<>();
    private Exception firstDroppedMatchFailure;

    private ExactMatchInfo droppedMatch(String memberName, Exception failure)
    {
        droppedMatchCount++;
        droppedMatchSites.merge(memberName, 1, Integer::sum);
        if (firstDroppedMatchFailure == null) firstDroppedMatchFailure = failure;
        return null;
    }
    /** MCP operation name used in actionable preflight refusals. */
    private static final String TOOL_NAME = "rename_metadata_object"; //$NON-NLS-1$

    /** Em dash placeholder rendered in markdown table cells with no value. */
    private static final String DASH = "\u2014"; //$NON-NLS-1$

    /**
     * Form-model EClasses the DESIGNER owns: the platform derives each one's name from the element
     * that owns it and refuses a direct rename ({@code FormItemNamingService} rejects a predefined
     * item). Addressable through their kind tokens (an AutoCommandBar / ContextMenu IS a Group, an
     * ExtendedTooltip IS a Decoration), so the rename branch has to recognize and refuse them by
     * EClass rather than by address (issue #381).
     */
    private static final Set<String> DESIGNER_OWNED_ECLASSES =
        Set.of("AutoCommandBar", "ContextMenu", "ExtendedTooltip"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /** Change-point type tag for BSL reference changes. */
    private static final String BSL_REF = "bslRef"; //$NON-NLS-1$

    /** Separates fields in the canonical change-point signature; not legal in the rendered values. */
    private static final char HASH_FIELD_SEPARATOR = '\u001f';

    /** Separates points in the canonical change-point signature; not legal in the rendered values. */
    private static final char HASH_POINT_SEPARATOR = '\u001e';

    /** Reflective method name: Guice injector instance lookup. */
    private static final String GET_INSTANCE = "getInstance"; //$NON-NLS-1$

    /** Reflective method name: file accessor on a modified element / search match. */
    private static final String GET_FILE = "getFile"; //$NON-NLS-1$

    /** Xtext rename element context interface class name. */
    private static final String IRENAME_ELEMENT_CONTEXT_CLASS =
        "org.eclipse.xtext.ui.refactoring.ui.IRenameElementContext"; //$NON-NLS-1$

    /** EDT search-core SearchIn enum class name. */
    private static final String SEARCH_IN_CLASS = "com._1c.g5.v8.dt.search.core.SearchIn"; //$NON-NLS-1$

    private final boolean excludeTextOccurrences;
    private final java.util.function.BiFunction<IProject, Collection<IProject>, RenameEditorGuard.Verification> verifyEditors;

    /**
     * The monitor this call's preview passes poll; a never-cancelled one unless the adapter handed
     * in its job's monitor. A confirm keeps the never-cancelled default: its apply path is not cut
     * short by a deadline (see the tool adapter).
     */
    private IProgressMonitor monitor = new NullProgressMonitor();

    /** Default preserves EDT's checked text occurrences. */
    public MetadataRenameService()
    {
        this(false);
    }

    /** Per-call policy; each adapter action owns its own service instance. */
    public MetadataRenameService(boolean excludeTextOccurrences)
    {
        this(excludeTextOccurrences, RenameEditorGuard::verify);
    }

    MetadataRenameService(boolean excludeTextOccurrences, java.util.function.Function<IProject, String> editorRefusal)
    {
        this(excludeTextOccurrences, (project, dependents) ->
            new RenameEditorGuard.Verification(List.copyOf(dependents), editorRefusal.apply(project)));
    }

    MetadataRenameService(boolean excludeTextOccurrences,
        java.util.function.BiFunction<IProject, Collection<IProject>, RenameEditorGuard.Verification> verifyEditors)
    {
        this.excludeTextOccurrences = excludeTextOccurrences;
        this.verifyEditors = verifyEditors;
    }

    /**
     * Sets the monitor this call's preview passes poll. Package-visible so the cancellation checks
     * can be exercised without a workbench.
     *
     * @param callMonitor the monitor to poll, or {@code null} for a never-cancelled one
     */
    void useMonitor(IProgressMonitor callMonitor)
    {
        monitor = callMonitor == null ? new NullProgressMonitor() : callMonitor;
    }

    /** Stops the preview between two steps once its monitor is cancelled. */
    private void checkCanceled()
    {
        if (monitor.isCanceled())
        {
            throw new OperationCanceledException();
        }
    }

    /**
     * Called first in a catch that degrades a failed pass to "no data": when the failure came from the
     * preview being stopped - EDT raises its own {@link OperationCanceledException}, which reflection
     * wraps - it stops the preview instead of being logged as an error and carried on past.
     */
    private void rethrowIfCanceled()
    {
        checkCanceled();
    }

    /**
     * A monitor to hand one platform pass: it reports progress nowhere (several passes share a job,
     * and its own monitor takes {@code beginTask} once) but answers {@code isCanceled()} from this
     * call's monitor, so a pass that polls it unwinds when the preview is stopped.
     *
     * @return the monitor for one pass
     */
    IProgressMonitor passMonitor()
    {
        IProgressMonitor outer = monitor;
        return new NullProgressMonitor()
        {
            @Override
            public boolean isCanceled()
            {
                return super.isCanceled() || outer.isCanceled();
            }
        };
    }

    /**
     * The only text-policy mutation point, shared by preview and confirm before either signs the
     * tree. The existing leaf walk preserves numbering and never disables composites or plain items.
     * EDT makes every whole-word match its own leaf: the file-level composite that groups a file's
     * matches carries no full-text marker, and each child edit becomes a separate full-text leaf
     * with its own '#' index, so the policy (like disableIndices) skips matches one by one.
     * Ambiguous model-side text edits stay references.
     *
     * @return excluded leaf count, or -1 when the caller kept the default include policy
     */
    private int applyTextOccurrencePolicy(Collection<IRefactoring> refactorings)
    {
        if (!excludeTextOccurrences)
        {
            return -1;
        }
        int[] skipped = {0};
        int[] index = {0};
        for (IRefactoring refactoring : refactorings)
        {
            Collection<IRefactoringItem> items = refactoring.getItems();
            if (items == null)
            {
                continue;
            }
            for (IRefactoringItem item : items)
            {
                if (item instanceof INativeChangeRefactoringItem nativeItem
                    && nativeItem.getNativeChange() != null)
                {
                    walkLeafChanges(nativeItem.getNativeChange(), index, (leaf, idx) -> {
                        if (isTextOccurrence(leaf))
                        {
                            leaf.setEnabled(false);
                            skipped[0]++;
                        }
                    });
                }
            }
        }
        return skipped[0];
    }

    /**
     * EDT also marks BmObjectTextContentChange as full text; that class cannot distinguish
     * model-side textual hits from semantic edits. Keep those leaves as references on every version.
     */
    private static boolean isTextOccurrence(Change leaf)
    {
        return leaf instanceof IFullTextSearchChange && !(leaf instanceof BmObjectTextContentChange<?>);
    }

    /** Marker is asserted per leaf, subject to the model-side ambiguity above. */
    private static String changeKind(Change leaf)
    {
        return isTextOccurrence(leaf) ? "text" : "reference"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Runs the rename (preview or execute), reporting how far it got to {@code progress}.
     *
     * @param projectName the EDT project holding the object
     * @param objectFqn the FQN of the object, member or managed-form element to rename
     * @param newName the new programmatic Name
     * @param confirm {@code false} previews, {@code true} applies
     * @param disableRequest what the caller asked to skip: the preview '#' indices of optional
     *     change points
     * @param expectedHash the preview's optimistic-lock token; required when applying disableIndices
     * @param maxResults cap on the change points listed in the preview (0 = no limit)
     * @param progress the sink this method publishes its {@link RenameProgress.Phase} to, so a
     *     caller whose deadline elapsed can say what the model was left in (issue #365)
     * @return the Markdown report, or a {@link ToolResult#error} JSON payload
     */
    public String rename(String projectName, String objectFqn, String newName,
        boolean confirm, DisableRequest disableRequest, String expectedHash, int maxResults,
        RenameProgress progress)
    {
        return rename(projectName, objectFqn, newName, confirm, disableRequest, expectedHash, maxResults,
            progress, new NullProgressMonitor());
    }

    /**
     * {@link #rename(String, String, String, boolean, DisableRequest, String, int, RenameProgress)}
     * whose preview passes poll {@code monitor}: the reference passes EDT's refactoring lets us drive,
     * our text search and the leaf walk that renders the change points stop at the next check once it
     * is cancelled, by throwing {@link OperationCanceledException}. EDT's own
     * {@code createMdObjectRenameRefactoring} pass takes no monitor and runs to its end regardless.
     *
     * @param monitor the monitor to poll; a confirm passes a never-cancelled one
     * @return the Markdown report, or a {@link ToolResult#error} JSON payload
     * @throws OperationCanceledException when {@code monitor} was cancelled before the preview finished
     */
    public String rename(String projectName, String objectFqn, String newName,
        boolean confirm, DisableRequest disableRequest, String expectedHash, int maxResults,
        RenameProgress progress, IProgressMonitor monitor)
    {
        useMonitor(monitor);
        // Reported as the FIRST thing the rename thread does: it is what separates "the thread never
        // picked the work up" from "the work started" for a caller that gave up on its deadline.
        progress.enter(RenameProgress.Phase.PREPARING);
        // A preview stopped before it got here starts nothing, so its place comes back at once.
        checkCanceled();

        // ONE point of judgment for BOTH branches, and it runs before anything is resolved: an
        // identifier is an identifier whether the target lives in the mdclass tree or on a form, so
        // the rule cannot sit inside one of the two paths.
        String badName = invalidNewNameError(newName);
        if (badName != null)
        {
            return ToolResult.error(badName).toJson();
        }

        String memberRefusal = ReferencedTopObjects.memberOperationRefusal(TOOL_NAME, objectFqn);
        if (memberRefusal != null)
        {
            return ToolResult.error(memberRefusal).toJson();
        }

        // An empty or padded segment is refused for EVERY branch, before any is chosen: the form-element
        // parser drops a trailing empty segment and its kind lookup trims, so the form branch would
        // otherwise rename the element a shorter or trimmed address names.
        String malformed = malformedAddressRefusal(MetadataTypeUtils.normalizeFqn(objectFqn));
        if (malformed != null)
        {
            return ToolResult.error(malformed).toJson();
        }

        // Resolve the project and its metadata ROOT: a configuration, or the own roots of an external-objects
        // project - which may be linked to no base configuration at all, and then has none (issue #994).
        ProjectContext.ConfigurationResult resolved = ProjectContext.resolveMetadataRoot(projectName);
        if (!resolved.ok())
        {
            return resolved.errorJson();
        }
        IProject project = resolved.project();
        Configuration config = resolved.configuration();
        MetadataScope rootScope = resolved.scope();

        objectFqn = MetadataTypeUtils.normalizeFqn(objectFqn);

        // Vendor support, before any refactoring exists: EDT's rename checks only the referencing
        // objects, never the renamed one itself (#642).
        String locked = vendorSupportRefusal(rootScope, objectFqn);
        if (locked != null)
        {
            return ToolResult.error(locked).toJson();
        }

        // A FQN addressing a FORM element (attribute / column / command / field / button / group /
        // decoration / table) is handled by a dedicated branch BEFORE the mdclass path, mirroring how
        // delete_metadata dispatches the same shapes: form elements live on the form's content model,
        // not the mdclass tree, so resolveTarget below can never see them. The dispatch precedes the
        // IMdRefactoringService lookup on purpose - a form rename must not fail because an unrelated
        // mdclass service is unavailable (issue #381).
        FormElementWriter.FormMemberRef formRef = FormElementWriter.parse(objectFqn);
        if (formRef != null)
        {
            return renameFormMember(project, rootScope, objectFqn, newName, confirm, disableRequest,
                expectedHash, maxResults, progress, formRef);
        }

        // Get refactoring service
        IMdRefactoringService refactoringService = Activator.getDefault().getMdRefactoringService();
        if (refactoringService == null)
        {
            return ToolResult.error("IMdRefactoringService not available").toJson(); //$NON-NLS-1$
        }

        PredefinedWriter.PredefinedRef predefinedRef = PredefinedWriter.parseRef(objectFqn);
        if (predefinedRef != null)
        {
            return renamePredefinedItem(project, config, objectFqn, newName, confirm, disableRequest,
                expectedHash, maxResults, progress, predefinedRef, refactoringService);
        }

        // Find the object
        final String normalizedFqn = objectFqn;
        return readBoundary(project, "Prepare metadata rename", () -> {
            Configuration currentConfig = com.ditrix.edt.mcp.server.HostKind.current()
                == com.ditrix.edt.mcp.server.HostKind.HEADLESS
                ? Activator.getDefault().getConfigurationProvider().getConfiguration(project) : config;
            MetadataScope scope = MetadataScope.of(project, currentConfig);
            MdObject targetObject = resolveTarget(scope, normalizedFqn);
            if (targetObject == null)
            {
                String notFound = notFoundMessage(scope, normalizedFqn);
                return (java.util.function.Supplier<String>)() -> ToolResult.error(notFound).toJson();
            }
            String clash = nameClashRefusal(scope, normalizedFqn, targetObject, newName);
            if (clash != null)
            {
                return (java.util.function.Supplier<String>)() -> ToolResult.error(clash).toJson();
            }

            // NB: an ADOPTED object in a configuration extension CAN be renamed - exactly as the EDT UI rename
            // allows. A copy adopted while its extension's root kept keepMappingToExtendedConfigurationObjectsByIDs
            // on a platform above 8.3.14 holds its link to the base object by UUID in a separate field
            // (extendedConfigurationObject), which the EDT rename refactoring below leaves intact. A copy adopted
            // without it has no such link (EDT never adds one later), and renaming it breaks its mapping, as in the
            // UI; adopt_metadata_object says which kind a copy is. (Do NOT refuse adopted objects.)

            BmModelResolver.Resolution modelResolution = BmModelResolver.resolveForRefactoring(project);
            return planMdClassRename(project, normalizedFqn, newName, targetObject, confirm,
                disableRequest, expectedHash, maxResults, progress, refactoringService, modelResolution);
        }).get();
    }

    /**
     * Creates the EDT mdclass rename refactoring only after the shared BM resolver has verified the
     * target and dependent project models. Package-visible so the null-model refusal is covered
     * without requiring a live workbench.
     */
    String prepareMdClassRename(IProject project, String objectFqn, String newName,
        MdObject targetObject, boolean confirm, DisableRequest disableRequest, String expectedHash,
        int maxResults, RenameProgress progress, IMdRefactoringService refactoringService,
        BmModelResolver.Resolution modelResolution)
    {
        return ReadToolExecution.readOnHost(project, "Prepare metadata rename", () ->
            planMdClassRename(project, objectFqn, newName, targetObject, confirm, disableRequest,
                expectedHash, maxResults, progress, refactoringService, modelResolution)).get();
    }

    private java.util.function.Supplier<String> planMdClassRename(IProject project, String objectFqn, String newName,
        MdObject targetObject, boolean confirm, DisableRequest disableRequest, String expectedHash,
        int maxResults, RenameProgress progress, IMdRefactoringService refactoringService,
        BmModelResolver.Resolution modelResolution)
    {
        if (!modelResolution.isAvailable())
        {
            return () -> ToolResult.error(modelResolution.actionableError(TOOL_NAME,
                "Nothing was renamed.") + " If verification still fails, check get_server_status.").toJson(); //$NON-NLS-1$
        }

        return () -> createMdClassRename(project, objectFqn, newName, targetObject, confirm,
            disableRequest, expectedHash, maxResults, progress, refactoringService);
    }

    /**
     * Builds EDT's mdclass refactoring, then the preview or the apply. Package-visible so the
     * cancellation and read-boundary checks of a preview can be exercised with a mocked service.
     */
    String createMdClassRename(IProject project, String objectFqn, String newName,
        MdObject targetObject, boolean confirm, DisableRequest disableRequest, String expectedHash,
        int maxResults, RenameProgress progress, IMdRefactoringService refactoringService)
    {
        // Native initialization builds the workspace, so it must run after the preparation read ends.
        // Create refactoring (returns collection because it may also rename in extension projects)
        Collection<IRefactoring> refactorings;
        // EDT's pass below takes no monitor: a preview already stopped must not start it.
        checkCanceled();
        var initialEditors = verifyEditors.apply(project, List.of());
        if (initialEditors.refusal() != null)
        {
            return ToolResult.error(initialEditors.refusal()).toJson();
        }
        var spreadsheetOwners = confirm ? SpreadsheetRenameOwners.capture(project, targetObject) : null;
        SpreadsheetRenameRepair.Scope spreadsheetRepair;
        try
        {
            spreadsheetRepair = SpreadsheetRenameRepair.prepare(project, targetObject, confirm);
        }
        catch (SpreadsheetRenameRepair.DependencyLookupException e)
        {
            return ToolResult.error(e.getMessage()).toJson();
        }
        final RenameEditorGuard.Verification planningEditors;
        try (spreadsheetRepair)
        {
            // Preparation can see a different set of dependents than the first editor check.
            // Before EDT's planner can implicitly save editors, check both that set and the
            // currently discoverable dependents, even when the repair is inactive.
            if (confirm)
            {
                var previouslySeen = new java.util.LinkedHashSet<>(initialEditors.projects());
                previouslySeen.addAll(spreadsheetRepair.planningDependents());
                planningEditors = verifyEditors.apply(project, previouslySeen);
                if (planningEditors.refusal() != null)
                {
                    return ToolResult.error(planningEditors.refusal()).toJson();
                }
            }
            else
            {
                planningEditors = initialEditors;
            }
            checkCanceled();
            refactorings = refactoringService.createMdObjectRenameRefactoring(targetObject, newName);
        }
        catch (RuntimeException e)
        {
            // A preview stopped mid-pass can leave EDT's refactoring half-initialized; that is a stop, not an error.
            rethrowIfCanceled();
            Activator.logError("Could not prepare rename refactoring for " + objectFqn, e); //$NON-NLS-1$
            return ToolResult.error("Could not prepare rename of '" + objectFqn + "' in project '" //$NON-NLS-1$ //$NON-NLS-2$
                + project.getName() + "'. Nothing was renamed; no cascade started. Use list_projects " //$NON-NLS-1$
                + "to check the project state and get_metadata_details to verify the target, then " //$NON-NLS-1$
                + "retry rename_metadata_object.").toJson(); //$NON-NLS-1$
        }
        if (refactorings == null || refactorings.isEmpty())
        {
            return ToolResult.error("Failed to create rename refactoring for: " + objectFqn
                + ". Nothing was renamed. Use get_metadata_details to verify the target, then retry.").toJson(); //$NON-NLS-1$
        }
        // EDT's pass above takes no monitor; a preview stopped while it ran goes no further.
        checkCanceled();

        return readBoundary(project, "Prepare metadata rename changes", () -> {
            String lockedReferrers = supportLockRefusal(objectFqn, refactorings);
            if (lockedReferrers != null)
            {
                return (java.util.function.Supplier<String>)() -> ToolResult.error(lockedReferrers).toJson();
            }
            if (!confirm)
            {
                // Preview mode - collect all items and problems. Built AFTER this read ends, like the
                // apply below: its Xtext passes may hand work to EDT's UI thread (an open editor's
                // document, save or reconcile), and a BM read held meanwhile keeps a UI-thread write
                // transaction waiting for its resource locks - each thread would wait for the other.
                return (java.util.function.Supplier<String>)() -> buildPreview(project, objectFqn, newName,
                    targetObject, refactorings, maxResults);
            }
            else
            {
                // Execute mode - perform the rename, applying any disabled indices
                return (java.util.function.Supplier<String>)() -> performRename(project, objectFqn, newName,
                    refactorings, disableRequest, expectedHash, progress,
                    "metadata object", planningEditors.projects(), () -> SpreadsheetRenameGuard.refusal(project, targetObject, objectFqn, //$NON-NLS-1$
                        spreadsheetOwners, refactorings.size(), spreadsheetRepair));
            }
        }).get();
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

    /**
     * Renames a FORM element (attribute / attribute column / command / field / button / group /
     * decoration / table) addressed by a form FQN, through EDT's OWN
     * {@link IFormRefactoringService} - the exact twin of the mdclass path's
     * {@code createMdObjectRenameRefactoring}. Because the result is the same {@link IRefactoring}
     * type, the preview rendering and the apply path (including the destructive-consent gate) are
     * shared verbatim with the mdclass branch; only the two mdclass-only BSL preview inputs are
     * skipped (see {@link #renderPreview}).
     * <p>
     * Using EDT's refactoring rather than a hand-written name write is what makes the cascade real:
     * it carries the form's internal references and the {@code Items.<Name>} / {@code Элементы.<Имя>}
     * occurrences in the form module, exactly as the designer's own rename does - and, as a side
     * effect that is EDT's and not ours, it refreshes the element's derived title. String literals
     * holding an element name are deliberately NOT rewritten - that was the issue author's explicit
     * scope call (issue #381).
     * <p>
     * The refactoring is BUILT inside a BM READ transaction (the form element only exists as a live
     * EObject there) but PERFORMED outside it: {@code IRefactoring.perform()} opens its own batch
     * session and write transaction, exactly as the mdclass path does, and nothing is force-exported
     * by hand. What THIS method carries out of the read is a plain {@code String} old name; the
     * refactoring itself is EDT's object and may hold model elements of its own - the mdclass branch
     * hands the identical kind of object to the identical preview and apply code, so nothing here is
     * a new exposure, but the claim is stated as it is rather than as "nothing escapes".
     *
     * @param project the EDT project
     * @param scope the project's metadata root (an external-objects project's forms live in its own roots)
     * @param normFqn the normalized form FQN
     * @param newName the new element name
     * @param confirm {@code false} previews, {@code true} applies
     * @param disableRequest what the caller asked to skip (see {@link #rename})
     * @param expectedHash the preview's optimistic-lock token
     * @param maxResults cap on the change points listed
     * @param progress the phase sink
     * @param ref the parsed form-member reference
     * @return the Markdown report, or a {@link ToolResult#error} JSON payload
     */
    private String renameFormMember(IProject project, MetadataScope scope, String normFqn,
        String newName, boolean confirm, DisableRequest disableRequest, String expectedHash,
        int maxResults, RenameProgress progress, FormElementWriter.FormMemberRef ref)
    {
        String ineligible = formRenameIneligibility(ref);
        if (ineligible != null)
        {
            return ToolResult.error(ineligible).toJson();
        }
        IFormRefactoringService formRefactoringService =
            Activator.getDefault().getFormRefactoringService();
        if (formRefactoringService == null)
        {
            return ToolResult.error("IFormRefactoringService not available").toJson(); //$NON-NLS-1$
        }
        try
        {
            FormElementWriter.FormEditContext fctx = FormElementWriter.resolveForEdit(project, scope,
                ref.formPath, "Form not found for '" + normFqn //$NON-NLS-1$
                    + "'. Address a form element as 'Type.Object.Form.FormName.<Kind>.Name' or " //$NON-NLS-1$
                    + "'CommonForm.FormName.<Kind>.Name' (Kind = Attribute / Command / Field / " //$NON-NLS-1$
                    + "Button / Group / Decoration / Table / Column ('...Attribute.A.Column.Name' or " //$NON-NLS-1$
                    + "'...Attribute.A.Column.TabularSection.Name'))."); //$NON-NLS-1$

            String[] oldName = new String[1];
            NamedElement target = FormElementWriter.readEditableForm(fctx,
                "Prepare form element rename", (formModel, tx) -> { //$NON-NLS-1$
                    EObject member = FormElementWriter.resolveFormMember(formModel, ref);
                    if (member == null)
                    {
                        String advice = FormElementWriter.kindMismatchAdvice(formModel, ref, normFqn);
                        throw new FormValidationException(ToolResult.error("Form element not found."
                            + (advice == null || advice.isEmpty()
                                ? " Use get_metadata_details to list the form's elements." : advice)).toJson());
                    }
                    String designerChild = designerChildRefusal(member, ref);
                    if (designerChild != null)
                    {
                        throw new FormValidationException(ToolResult.error(designerChild).toJson());
                    }
                    if (!(member instanceof NamedElement))
                    {
                        throw new FormValidationException(ToolResult.error("Form element '" + ref.name //$NON-NLS-1$
                            + "' cannot be renamed: its model type carries no renameable name.").toJson()); //$NON-NLS-1$
                    }
                    String duplicate = duplicateNameRefusal(formModel, member, ref, newName);
                    if (duplicate != null)
                    {
                        throw new FormValidationException(ToolResult.error(duplicate).toJson());
                    }
                    oldName[0] = ((NamedElement)member).getName();
                    return (NamedElement)member;
                });

            // BM rebinds the element on access; native initialization must run outside the read.
            IRefactoring refactoring;
            // EDT's form pass takes no monitor: a preview already stopped must not start it.
            checkCanceled();
            var planningEditors = verifyEditors.apply(project, List.of());
            if (planningEditors.refusal() != null)
            {
                return ToolResult.error(planningEditors.refusal()).toJson();
            }
            try
            {
                refactoring = formRefactoringService.createFormRenameRefactoring(target, newName);
            }
            catch (RuntimeException failure)
            {
                Activator.logError("Could not prepare form rename for " + normFqn, failure); //$NON-NLS-1$
                return ToolResult.error("Could not prepare rename of form element '" + normFqn //$NON-NLS-1$
                    + "'. Nothing was renamed; no cascade started. Use get_metadata_details to verify " //$NON-NLS-1$
                    + "the element, then retry rename_metadata_object.").toJson(); //$NON-NLS-1$
            }
            if (refactoring == null)
            {
                return ToolResult.error("EDT created no rename refactoring for '" + normFqn
                    + "'. Nothing was renamed. Use get_metadata_details to verify the element, then retry.").toJson();
            }
            checkCanceled();
            Collection<IRefactoring> refactorings = Collections.singletonList(refactoring);
            String lockedReferrers = ReadToolExecution.readOnHost(project, "Check form rename referrers",
                () -> supportLockRefusal(normFqn, refactorings));
            if (lockedReferrers != null)
            {
                return ToolResult.error(lockedReferrers).toJson();
            }
            if (!confirm)
            {
                return renderPreview(normFqn, newName, oldName[0], refactorings, maxResults,
                    Collections.emptyMap(), Collections.emptyList());
            }
            return performRename(project, normFqn, newName, refactorings, disableRequest, expectedHash, progress,
                "form element", planningEditors.projects()); //$NON-NLS-1$
        }
        catch (OperationCanceledException e)
        {
            throw e; // a stopped preview is not a failure of the form rename
        }
        catch (Exception e)
        {
            String ready = FormValidationException.jsonOf(e);
            if (ready != null)
            {
                return ready;
            }
            Activator.logError("Error renaming form element", e); //$NON-NLS-1$
            return ToolResult.error("Failed to rename form element: " //$NON-NLS-1$
                + causeMessage(e)).toJson();
        }
    }

    /**
     * Renames a PREDEFINED item ({@code Type.Owner.Predefined.Item}) through EDT's own
     * {@code createPredefinedItemRenameRefactoring}: the item object keeps its UUID, and the
     * refactoring rewrites the references EDT resolves. The owner and item are resolved and a
     * clashing name is refused inside a read; the refactoring is built, previewed and applied
     * outside it, exactly as the other branches.
     */
    private String renamePredefinedItem(IProject project, Configuration config, String normFqn,
        String newName, boolean confirm, DisableRequest disableRequest, String expectedHash,
        int maxResults, RenameProgress progress, PredefinedWriter.PredefinedRef ref,
        IMdRefactoringService refactoringService)
    {
        String ownerTypeErr = PredefinedWriter.unsupportedOwnerTypeError(ref.ownerType);
        if (ownerTypeErr != null)
        {
            return ToolResult.error(ownerTypeErr).toJson();
        }
        BmModelResolver.Resolution modelResolution = BmModelResolver.resolveForRefactoring(project);
        if (!modelResolution.isAvailable())
        {
            return ToolResult.error(modelResolution.actionableError(TOOL_NAME, "Nothing was renamed.") //$NON-NLS-1$
                + " If verification still fails, check get_server_status.").toJson(); //$NON-NLS-1$
        }
        String[] oldName = new String[1];
        String[] refusal = new String[1];
        PredefinedItem target = readBoundary(project, "Prepare predefined item rename", () -> { //$NON-NLS-1$
            Configuration currentConfig = com.ditrix.edt.mcp.server.HostKind.current()
                == com.ditrix.edt.mcp.server.HostKind.HEADLESS
                ? Activator.getDefault().getConfigurationProvider().getConfiguration(project) : config;
            MdObject owner = resolveTarget(MetadataScope.of(project, currentConfig), ref.ownerFqn());
            if (owner == null)
            {
                refusal[0] = ToolResult.error("Owner object not found: " + ref.ownerFqn() //$NON-NLS-1$
                    + ". Use get_metadata_objects to list the objects. Nothing was renamed.").toJson(); //$NON-NLS-1$
                return null;
            }
            String dropped = AdoptedPropertyRouter.refusalIfDropped(owner,
                owner.eClass().getEStructuralFeature("predefined"), ref.ownerFqn(), project, //$NON-NLS-1$
                ProjectContext.platformVersion(project));
            if (dropped != null)
            {
                refusal[0] = dropped;
                return null;
            }
            PredefinedTarget resolved = predefinedTarget(owner, ref.ownerFqn(), ref.itemName, newName);
            if (resolved.refusal() != null)
            {
                refusal[0] = ToolResult.error(resolved.refusal()).toJson();
                return null;
            }
            oldName[0] = resolved.item().getName();
            return resolved.item();
        });
        if (target == null)
        {
            return refusal[0];
        }
        checkCanceled();
        var planningEditors = verifyEditors.apply(project, List.of());
        if (planningEditors.refusal() != null)
        {
            return ToolResult.error(planningEditors.refusal()).toJson();
        }
        IRefactoring refactoring;
        try
        {
            refactoring = refactoringService.createPredefinedItemRenameRefactoring(target, newName);
        }
        catch (RuntimeException e)
        {
            Activator.logError("Could not prepare predefined item rename for " + normFqn, e); //$NON-NLS-1$
            return ToolResult.error("Could not prepare rename of predefined item '" + normFqn //$NON-NLS-1$
                + "'. Nothing was renamed; no cascade started. Use get_metadata_details to verify the " //$NON-NLS-1$
                + "item, then retry rename_metadata_object.").toJson(); //$NON-NLS-1$
        }
        if (refactoring == null)
        {
            return ToolResult.error("EDT created no rename refactoring for '" + normFqn //$NON-NLS-1$
                + "'. Nothing was renamed. Use get_metadata_details to verify the item, then retry.").toJson(); //$NON-NLS-1$
        }
        checkCanceled();
        Collection<IRefactoring> refactorings = Collections.singletonList(refactoring);
        String lockedReferrers = readBoundary(project, "Check predefined item rename referrers", //$NON-NLS-1$
            () -> supportLockRefusal(normFqn, refactorings));
        if (lockedReferrers != null)
        {
            return ToolResult.error(lockedReferrers).toJson();
        }
        if (!confirm)
        {
            return renderPreview(normFqn, newName, oldName[0], refactorings, maxResults,
                Collections.emptyMap(), Collections.emptyList());
        }
        return performRename(project, normFqn, newName, refactorings, disableRequest, expectedHash, progress,
            "predefined item", planningEditors.projects()); //$NON-NLS-1$
    }

    /** The predefined item a rename targets, or why it is refused. */
    record PredefinedTarget(PredefinedItem item, String refusal)
    {
    }

    /**
     * Resolves the renamed item on {@code owner} and refuses a missing item, an unchanged name and a
     * Name another item of the owner already has (unique across its whole tree, ignoring case).
     * Package-visible for tests.
     */
    static PredefinedTarget predefinedTarget(EObject owner, String ownerFqn, String itemName, String newName)
    {
        PredefinedItem item = PredefinedWriter.findByName(owner, itemName);
        if (item == null)
        {
            return new PredefinedTarget(null, "Predefined item not found: '" + itemName + "' on " + ownerFqn //$NON-NLS-1$ //$NON-NLS-2$
                + ". Use get_metadata_details on the owner to list its predefined items. Nothing was renamed."); //$NON-NLS-1$
        }
        if (newName.equals(item.getName()))
        {
            return new PredefinedTarget(null, "The predefined item is already named '" + newName //$NON-NLS-1$
                + "'. Nothing was renamed."); //$NON-NLS-1$
        }
        PredefinedItem clash = PredefinedWriter.findByNameExact(owner, newName);
        if (clash != null && clash != item)
        {
            return new PredefinedTarget(null, "A predefined item named '" + clash.getName() + "' already exists on " //$NON-NLS-1$ //$NON-NLS-2$
                + ownerFqn + " (Names are unique across the owner's whole tree, ignoring case). " //$NON-NLS-1$
                + "Choose another name. Nothing was renamed."); //$NON-NLS-1$
        }
        return new PredefinedTarget(item, null);
    }

    /**
     * The vendor-support refusal of renaming {@code objectFqn}, judged before any refactoring exists
     * (#642): the object the address names is asked like any changed object, with the shared guard's
     * {@link VendorSupportGuard.Intent#RENAME}. That intent leaves a configuration ROOT address unjudged:
     * this tool cannot address the root (it answers "not found" for it), so the root's lock is never the
     * reason a rename of it fails (issue #741). Package-visible for tests.
     *
     * @param scope the project's resolution root
     * @param objectFqn the normalized FQN of the rename target
     * @return the refusal message, or {@code null} when the rename may go on to its own checks
     */
    static String vendorSupportRefusal(MetadataScope scope, String objectFqn)
    {
        return ReadToolExecution.readOnHost(scope.project(), "Check rename support",
            () -> VendorSupportGuard.refusalForFqn(com.ditrix.edt.mcp.server.HostKind.current()
                == com.ditrix.edt.mcp.server.HostKind.HEADLESS && scope.project() != null
                ? ProjectContext.of(scope.project().getName()).resolveMetadataRootInTransaction().scope() : scope,
                objectFqn, VendorSupportGuard.Intent.RENAME));
    }

    /**
     * The refusal for a rename whose cascade would update references inside objects vendor support
     * locks: EDT's rename records those as {@link com._1c.g5.v8.dt.refactoring.core.EditingForbiddenProblem}
     * and still performs the edit, so the tool refuses before preview or perform (#642).
     *
     * @param objectFqn the renamed object's FQN
     * @param refactorings the prepared refactorings
     * @return the refusal message, or {@code null} when no problem is a support lock
     */
    static String supportLockRefusal(String objectFqn, Collection<IRefactoring> refactorings)
    {
        Set<String> locked = new java.util.LinkedHashSet<>();
        for (IRefactoring refactoring : refactorings)
        {
            RefactoringStatus status = refactoring.getStatus();
            Collection<IRefactoringProblem> problems = status == null ? null : status.getProblems();
            if (problems == null)
            {
                continue;
            }
            for (IRefactoringProblem problem : problems)
            {
                if (VendorSupportGuard.isSupportLockProblem(problem))
                {
                    locked.add(lockedObjectLabel(problem));
                }
            }
        }
        return locked.isEmpty() ? null
            : VendorSupportGuard.cascadeRefusal(objectFqn, "renamed", //$NON-NLS-1$
                "the rename would update references inside", new ArrayList<>(locked)); //$NON-NLS-1$
    }

    /** The owner and local child label for a support lock, or the generic label without an owner. */
    private static String lockedObjectLabel(IRefactoringProblem problem)
    {
        try
        {
            if (problem.getObject() instanceof IBmObject object && BmObjectAddress.topFqnOrNull(object) != null)
            {
                String label = BmObjectAddress.labelOrNull(object);
                if (label != null)
                {
                    return label;
                }
            }
        }
        catch (RuntimeException e) // NOSONAR a label only
        {
            // fall through to the generic label
        }
        return "an object EDT could not name"; //$NON-NLS-1$
    }

    /**
     * The most specific message in {@code e}'s cause chain - the deepest non-empty one - so a
     * generic wrapper does not hide what the platform actually said. Falls back to the exception's
     * simple type name when nothing in the chain carries a message.
     */
    private static String causeMessage(Throwable e)
    {
        String message = null;
        Throwable current = e;
        int depth = 0;
        while (current != null && depth < 10)
        {
            if (current.getMessage() != null && !current.getMessage().isEmpty())
            {
                message = current.getMessage();
            }
            current = current.getCause();
            depth++;
        }
        return message != null ? message : e.getClass().getSimpleName();
    }

    /**
     * The refusal for a form FQN shape this branch cannot rename, or {@code null} when the address is
     * eligible. Checked BEFORE anything is resolved, so a shape that could never work says so without
     * opening a transaction.
     */
    private static String formRenameIneligibility(FormElementWriter.FormMemberRef ref)
    {
        if (FormElementWriter.isHandlerToken(ref.kindToken)
            || FormElementWriter.isHandlerToken(ref.itemKindToken))
        {
            // A handler address names an EVENT BINDING, not a named element: its leaf is the event
            // name, which the platform owns. Renaming the BSL procedure behind it is a different
            // operation with its own path.
            return "This FQN addresses a form event handler, not a renameable form element. " //$NON-NLS-1$
                + "An event name is fixed by the platform; to point the handler at a different BSL " //$NON-NLS-1$
                + "procedure use modify_metadata with the 'procedure' property, or rename the " //$NON-NLS-1$
                + "procedure itself in the form module."; //$NON-NLS-1$
        }
        return FormElementWriter.columnAddressingError(ref);
    }

    /**
     * The refusal for a DESIGNER-OWNED child whose name the platform derives from its owner - an
     * auto command bar, a context menu, an extended tooltip. EDT's own naming service refuses to
     * rename a predefined item, so this says why (and what to rename instead) rather than letting the
     * refactoring fail with a platform message. Returns {@code null} for an ordinary element.
     */
    private static String designerChildRefusal(EObject member, FormElementWriter.FormMemberRef ref)
    {
        String eClassName = member.eClass().getName();
        if (!DESIGNER_OWNED_ECLASSES.contains(eClassName))
        {
            return null;
        }
        return "Form element '" + ref.name + "' is a designer-owned " + eClassName //$NON-NLS-1$ //$NON-NLS-2$
            + ": the platform derives its name from the element that owns it, and refuses a direct " //$NON-NLS-1$
            + "rename. Rename the OWNING element instead - its auto children follow."; //$NON-NLS-1$
    }

    /**
     * The refusal when {@code newName} is already taken IN THE SAME NAMESPACE, or {@code null}.
     * <p>
     * A form has FOUR independent name spaces, and each addressed kind must be checked against its
     * own: attributes, form commands, an attribute's columns, and the visual item tree. Checking a
     * command or a column against the ITEM tree got it wrong in both directions - it refused a
     * command whose new name merely matched some field (a false refusal on a healthy rename), and it
     * let a genuine duplicate command through.
     * <p>
     * The element BEING RENAMED is excluded by identity, so a case-only rename ({@code Price} to
     * {@code price}) is not refused as a clash with itself: every lookup here is case-INSENSITIVE, so
     * without that exclusion the target always finds itself. EDT's own naming service does the same.
     *
     * @param formModel the tx-bound form model
     * @param member the element being renamed - excluded from the clash search
     * @param ref the parsed form-member ref
     * @param newName the proposed name
     * @return the refusal, or {@code null} when the name is free
     */
    private static String duplicateNameRefusal(EObject formModel, EObject member,
        FormElementWriter.FormMemberRef ref, String newName)
    {
        FormElementWriter.Kind kind = FormElementWriter.kindForToken(ref.kindToken);
        EObject clash;
        if (kind == FormElementWriter.Kind.ATTRIBUTE)
        {
            clash = FormElementWriter.findFormAttribute(formModel, newName);
        }
        else if (kind == FormElementWriter.Kind.COLUMN)
        {
            clash = FormElementWriter.findColumn(formModel, ref, newName);
        }
        else if (kind == FormElementWriter.Kind.COMMAND)
        {
            clash = FormElementWriter.findFormCommand(formModel, newName);
        }
        else if (kind == FormElementWriter.Kind.PARAMETER)
        {
            // A parameter lives in the form's own parameters containment, so the item lookup
            // below never sees one: without this arm a rename onto an EXISTING parameter's name
            // is not refused and the form ends up with two parameters of the same name
            // (issue #396 - reproduced on the stand before this arm existed).
            clash = FormElementWriter.findFormParameter(formModel, newName);
        }
        else
        {
            clash = FormElementWriter.findFormItem(formModel, newName);
        }
        if (clash == null || clash == member)
        {
            return FormElementWriter.additionalColumnNameError(formModel, ref, newName);
        }
        return "Form element '" + newName + "' already exists on " + ref.formPath //$NON-NLS-1$ //$NON-NLS-2$
            + ". Pick a different name."; //$NON-NLS-1$
    }

    /**
     * Builds the preview response: markdown with YAML frontmatter, change points table with line
     * numbers, and code context snippets (±3 lines + containing method name).
     */
    private String buildPreview(IProject project, String objectFqn, String newName, MdObject targetObject,
        Collection<IRefactoring> refactorings, int maxResults)
    {
        // The two Xtext passes run with NO BM read of ours open (#975): they may hand work to EDT's
        // UI thread (DefaultRefactoringDocumentProvider asks it for an open editor's document), while
        // a read transaction holds resource read locks that a UI-thread write transaction must wait
        // for - each thread would then wait for the other. What they produce is only read afterwards,
        // in one short read, by code that never dispatches to the UI thread.
        ExactPass exact = xtextPasses.exactMatches(project, targetObject, newName);
        Change edtChange = xtextPasses.edtBslChange(project, targetObject, newName);
        checkCanceled();
        return readBoundary(project, "Render metadata rename preview", () -> {
            String oldName = targetObject.getName();
            Map<String, ExactMatchInfo> exactMatches = exactMatchesOf(exact);
            List<ChangePoint> edtBslPreviewChanges = edtBslPreviewChangesOf(edtChange, exactMatches, oldName);
            return renderPreview(objectFqn, newName, oldName, refactorings, maxResults,
                exactMatches, edtBslPreviewChanges) + crossReferenceNote();
        });
    }

    /**
     * The preview note of an mdclass rename: EDT rewrites the references OTHER objects hold to the target
     * (a section's command interface, role rights, an owner's default form) in its generic cross-reference
     * pass, and that pass produces no change point the table could list - measured on EDT 2026.2 for a
     * command (the {@code .cmi} and {@code Rights.rights} change, the preview has one row) and an owned form
     * (the owner's default-form property changes, one row). Without the note a "think twice" preview
     * understates what the confirm writes (issue #994).
     *
     * @return the note, ending with a line break
     */
    static String crossReferenceNote()
    {
        return "> EDT also rewrites the metadata references OTHER objects hold to the target (a section's " //$NON-NLS-1$
            + "command interface, role rights, an owner's default form, ...) when the rename is confirmed; " //$NON-NLS-1$
            + "those updates may not be listed as rows above.\n"; //$NON-NLS-1$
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
            return exactMatchPass(project, targetObject, newName);
        }

        @Override
        public Change edtBslChange(IProject project, MdObject targetObject, String newName)
        {
            return edtBslPass(project, targetObject, newName);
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
     * Assembles the preview markdown from data the caller already gathered. Split out of
     * {@link #buildPreview} so the FORM-element branch can reuse the identical rendering without the
     * two mdclass-only inputs it has no equivalent for: {@code exactMatchPass} and
     * {@code edtBslPass} both take an {@code MdObject} and describe the supplemental
     * BSL pipeline for a metadata object. A form element's BSL change points arrive inside EDT's own
     * form refactoring instead, so that branch passes an empty map and list (issue #381).
     *
     * @param objectFqn the FQN being renamed
     * @param newName the new programmatic Name
     * @param oldName the current Name of the rename target
     * @param refactorings the refactorings EDT created for the rename
     * @param maxResults cap on the change points listed (0 = no limit)
     * @param exactMatches the mdclass exact-match data, or an empty map
     * @param edtBslPreviewChanges the mdclass supplemental BSL change points, or an empty list
     * @return the Markdown preview report
     */
    private String renderPreview(String objectFqn, String newName, String oldName,
        Collection<IRefactoring> refactorings, int maxResults,
        Map<String, ExactMatchInfo> exactMatches, List<ChangePoint> edtBslPreviewChanges)
    {
        applyTextOccurrencePolicy(refactorings);
        // Phase 1: collect all changes and problems
        List<ChangePoint> allChanges = new ArrayList<>();
        List<String> allProblems = new ArrayList<>();
        collectChangesAndProblems(refactorings, exactMatches, oldName, allChanges, allProblems);

        applyEdtBslPreviewData(allChanges, edtBslPreviewChanges);

        long enabledCount = allChanges.stream().filter(c -> c.enabled).count();
        int shown = (maxResults > 0) ? Math.min(allChanges.size(), maxResults) : allChanges.size();

        // Phase 2: build markdown with YAML frontmatter
        StringBuilder sb = new StringBuilder();
        // A leaf without a stable identity now costs only THAT row its ability to be skipped. The
        // signature records an explicit no-identity marker for it, so the preview can always issue
        // the optimistic-lock token that keeps every independently verifiable index usable. Confirm
        // refuses only requested indices whose rows cannot be proven to denote the same leaf.
        String contentHash = changePointContentHash(refactorings);
        PreviewSummary summary = new PreviewSummary(objectFqn, newName, allChanges.size(), enabledCount,
            allProblems.size(), exactMatches.size(), shown, contentHash,
            allChanges.stream().filter(c -> "reference".equals(c.kind)).map(c -> c.index).distinct().count(), //$NON-NLS-1$
            allChanges.stream().filter(c -> "text".equals(c.kind)).map(c -> c.index).distinct().count()); //$NON-NLS-1$
        appendFrontmatter(sb, summary);
        appendChangePointsTable(sb, allChanges, shown);
        appendCodeContext(sb, allChanges, shown);
        appendProblemsSection(sb, allProblems);
        boolean hasUnverifiableRows = allChanges.subList(0, shown).stream()
            .anyMatch(changePoint -> !hasStableIdentity(changePoint));
        appendFooter(sb, hasUnverifiableRows);
        SortedSet<Integer> textIndices = new TreeSet<>();
        allChanges.stream().filter(c -> "text".equals(c.kind)).forEach(c -> textIndices.add(c.index)); //$NON-NLS-1$
        if (!textIndices.isEmpty())
        {
            sb.append("> Text occurrences (whole-word matches of the old name that EDT's text search kept, " //$NON-NLS-1$
                + "such as comments) are change points ") //$NON-NLS-1$
                .append(join(textIndices, index -> "#" + index)) //$NON-NLS-1$
                .append(excludeTextOccurrences
                    ? "; textOccurrences=exclude has already switched them off, and a confirm with " //$NON-NLS-1$
                        + "the same textOccurrences leaves them untouched.\n" //$NON-NLS-1$
                    : "; pass them in disableIndices with this preview's contentHash to leave them untouched.\n"); //$NON-NLS-1$
        }

        return sb.toString();
    }

    /**
     * Phase 1 of the preview: walks every refactoring, flattening its items into change points and
     * accumulating its status problems, preserving the original collection (and index) ordering.
     */
    private void collectChangesAndProblems(Collection<IRefactoring> refactorings,
        Map<String, ExactMatchInfo> exactMatches, String oldName, List<ChangePoint> allChanges,
        List<String> allProblems)
    {
        int[] indexCounter = {0};
        for (IRefactoring refactoring : refactorings)
        {
            String title = refactoring.getTitle();
            collectRefactoringItems(refactoring, title, exactMatches, oldName, allChanges, indexCounter);
            collectRefactoringProblems(refactoring, allProblems);
        }
    }

    /**
     * Computes the optimistic-lock token over the FULL canonical change-point list. Both preview and
     * confirm call this method, so the second refactoring tree is compared through the same
     * {@link #collectChangesAndProblems} / {@link #collectRefactoringItems} walk that assigned the
     * preview indices. Stable identities prove individual rows; an explicit no-identity marker keeps
     * an opaque row structurally distinct while that row remains unavailable to {@code disableIndices}.
     * <p>
     * The neutral inputs are deliberate. {@code exactMatches} is preview-only enrichment: it can fan
     * one leaf out into several context rows, suppress a fallback row, and replace project/FQN/line/
     * column. The supplemental EDT BSL list can replace those locations afterwards too. Neither is
     * available identically on confirm, while {@code oldName} is currently carried but not read by the
     * walk. Hashing this neutral collection on both calls therefore locks the ordered observable tree
     * and every stable row without making metadata previews disagree with form previews or their own
     * confirm call.
     *
     * @param refactorings the freshly built refactoring tree
     * @return the opaque {@link ContentHash} token
     */
    String changePointContentHash(Collection<IRefactoring> refactorings)
    {
        return ContentHash.of(changePointSignatureFor(refactorings));
    }

    /**
     * Serializes every field that can change what an index means, plus the signature-only leaf
     * identity evidence. Optionality controls whether confirm may disable the current leaf. For a
     * native point, enabled is the leaf's default apply state and nativeItemChecked is the owning
     * item's independent execution gate; for a plain point, enabled remains the item's checked state
     * and nativeItemChecked is absent. The explicit native/plain state kind keeps those two meanings
     * from collapsing into one ambiguous boolean. An explicit id/noid kind likewise keeps an absent
     * stable identity from sharing a field layout with a present one. A stable identity distinguishes
     * leaves whose rendered fields happen to be equal; a point without one remains signed but cannot
     * itself be named in {@code disableIndices}.
     */
    private String changePointSignature(List<ChangePoint> changePoints)
    {
        // Lock the per-call policy even when no text leaf exists or EDT already disabled it.
        StringBuilder signature = new StringBuilder("textOccurrences=") //$NON-NLS-1$
            .append(excludeTextOccurrences ? "exclude" : "include").append(HASH_POINT_SEPARATOR); //$NON-NLS-1$ //$NON-NLS-2$
        boolean first = true;
        for (ChangePoint changePoint : changePoints)
        {
            if (!first)
            {
                signature.append(HASH_POINT_SEPARATOR);
            }
            String stableIdentity = hasStableIdentity(changePoint)
                ? changePoint.signatureIdentity.stableValue : null;
            signature.append(changePoint.index).append(HASH_FIELD_SEPARATOR)
                .append(hashValue(changePoint.type)).append(HASH_FIELD_SEPARATOR)
                .append(hashValue(changePoint.kind)).append(HASH_FIELD_SEPARATOR)
                .append(hashValue(changePoint.description)).append(HASH_FIELD_SEPARATOR)
                .append(hashValue(changePoint.project)).append(HASH_FIELD_SEPARATOR)
                .append(hashValue(changePoint.fqn)).append(HASH_FIELD_SEPARATOR)
                .append(changePoint.lineNumber).append(HASH_FIELD_SEPARATOR)
                .append(changePoint.columnNumber).append(HASH_FIELD_SEPARATOR)
                .append(changePoint.optional).append(HASH_FIELD_SEPARATOR)
                .append(changePoint.nativeItemChecked == null ? "plain" : "native") //$NON-NLS-1$ //$NON-NLS-2$
                .append(HASH_FIELD_SEPARATOR)
                .append(changePoint.enabled).append(HASH_FIELD_SEPARATOR)
                .append(changePoint.nativeItemChecked == null ? "" : changePoint.nativeItemChecked) //$NON-NLS-1$
                .append(HASH_FIELD_SEPARATOR)
                .append(stableIdentity == null ? "noid" : "id") //$NON-NLS-1$ //$NON-NLS-2$
                .append(HASH_FIELD_SEPARATOR)
                .append(stableIdentity == null ? "" : stableIdentity); //$NON-NLS-1$
            first = false;
        }
        return signature.toString();
    }

    /** Whether a change point carries stable identity evidence that confirm can prove again. */
    private static boolean hasStableIdentity(ChangePoint changePoint)
    {
        return changePoint.signatureIdentity != null
            && changePoint.signatureIdentity.stableValue != null;
    }

    /** Canonical representation for an absent string field in the change-point signature. */
    private static String hashValue(String value)
    {
        return value == null ? "" : value; //$NON-NLS-1$
    }

    /**
     * Flattens one refactoring's items into change points: native items recurse through the LTK change
     * tree, while plain rename items each consume one global index. Preserves the original ordering.
     */
    private void collectRefactoringItems(IRefactoring refactoring, String title,
        Map<String, ExactMatchInfo> exactMatches, String oldName, List<ChangePoint> allChanges, int[] indexCounter)
    {
        Collection<IRefactoringItem> items = refactoring.getItems();
        if (items == null)
        {
            return;
        }
        for (IRefactoringItem item : items)
        {
            if (item instanceof INativeChangeRefactoringItem nativeItem)
            {
                Change nativeChange = nativeItem.getNativeChange();
                if (nativeChange != null)
                {
                    ScanContext ctx = new ScanContext(exactMatches, allChanges, indexCounter, title,
                        nativeItem.isOptional(), nativeItem.isChecked(), oldName);
                    collectFlatChanges(nativeChange, null, null, ctx);
                }
            }
            else
            {
                // Skippable is FALSE here whatever the platform says about the item, and that is the
                // column answering its own question: it means "can this be passed to disableIndices",
                // and a regular item owns no leaf Change to switch off, so the answer is no (#400).
                //
                // Not "the platform is wrong" - the platform's own optionality cannot be honoured
                // through it either. IRefactoringItem.setChecked(false) is only consulted for
                // operations executed as BM operations (AbstractBmObjectRefactoring.isEnabled, read
                // through the gated BmTopObjectRefactoringTask); the participant operations that a
                // regular item can stand for are also queued as plain eObject operations, and those
                // run unconditionally. Which of the two a given item stands for is not observable
                // from here, so promising a skip would be promising something we cannot deliver.
                allChanges.add(new ChangePoint(
                    indexCounter[0]++, "rename", "rename", //$NON-NLS-1$
                    item.getName(), false, item.isChecked(),
                    null, CodeLocation.of(null, null), ChangePointIdentity.forPlainItem(item)));
            }
        }
    }

    /** Appends one formatted problem line per problem in the refactoring's status (if any). */
    private void collectRefactoringProblems(IRefactoring refactoring, List<String> allProblems)
    {
        RefactoringStatus status = refactoring.getStatus();
        if (status == null)
        {
            return;
        }
        Collection<IRefactoringProblem> problems = status.getProblems();
        if (problems == null)
        {
            return;
        }
        for (IRefactoringProblem problem : problems)
        {
            allProblems.add(formatProblem(problem));
        }
    }

    /**
     * Formats a single refactoring problem as a one-line string: clean-reference source/feature
     * (when applicable) joined with the problem object's FQN, matching the original rendering.
     */
    private static String formatProblem(IRefactoringProblem problem)
    {
        StringBuilder pb = new StringBuilder();
        if (problem instanceof CleanReferenceProblem crp)
        {
            org.eclipse.emf.ecore.EObject refObj = crp.getReferencingObject();
            if (refObj instanceof IBmObject bmObj)
            {
                String label = BmObjectAddress.labelOrNull(bmObj);
                pb.append(label != null ? label : "an object EDT could not name"); //$NON-NLS-1$
            }
            org.eclipse.emf.ecore.EStructuralFeature feat = crp.getReference();
            if (feat != null)
            {
                pb.append(" \u2192 ").append(feat.getName()); //$NON-NLS-1$
            }
        }
        org.eclipse.emf.ecore.EObject obj = problem.getObject();
        if (obj instanceof IBmObject bmObj)
        {
            if (pb.length() > 0) pb.append(" | "); //$NON-NLS-1$
            String label = BmObjectAddress.labelOrNull(bmObj);
            pb.append(label != null ? label : "an object EDT could not name"); //$NON-NLS-1$
        }
        return pb.toString();
    }

    /**
     * Immutable bundle of the preview header totals: the rename identity ({@code objectFqn} /
     * {@code newName}) and the four counts rendered in the YAML frontmatter (total / enabled change
     * points, problems, debug exact matches) plus {@code shown}. Carried so {@link #appendFrontmatter}
     * reads exactly the same values in the same order while staying within the parameter limit.
     */
    private static final class PreviewSummary
    {
        final String objectFqn;
        final String newName;
        final int totalChanges;
        final long enabledCount;
        final int problemCount;
        final int exactMatchCount;
        final int shown;
        final String contentHash;
        final long referenceChanges;
        final long textChanges;

        PreviewSummary(String objectFqn, String newName, int totalChanges, long enabledCount,
            int problemCount, int exactMatchCount, int shown, String contentHash,
            long referenceChanges, long textChanges)
        {
            this.objectFqn = objectFqn;
            this.newName = newName;
            this.totalChanges = totalChanges;
            this.enabledCount = enabledCount;
            this.problemCount = problemCount;
            this.exactMatchCount = exactMatchCount;
            this.shown = shown;
            this.contentHash = contentHash;
            this.referenceChanges = referenceChanges;
            this.textChanges = textChanges;
        }
    }

    /** Appends the YAML frontmatter, title, totals and (when truncated) the "showing N of M" note. */
    private void appendFrontmatter(StringBuilder sb, PreviewSummary summary)
    {
        sb.append("---\n"); //$NON-NLS-1$
        sb.append("action: preview\n"); //$NON-NLS-1$
        sb.append("objectFqn: ").append(summary.objectFqn).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("newName: ").append(summary.newName).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("totalChanges: ").append(summary.totalChanges).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("enabledChanges: ").append(summary.enabledCount).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("referenceChanges: ").append(summary.referenceChanges).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("textChanges: ").append(summary.textChanges).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("problems: ").append(summary.problemCount).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("debugExactMatches: ").append(summary.exactMatchCount).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        // Always present: opaque rows carry a distinct no-identity signature marker and are marked
        // non-skippable, while the token keeps stable rows safe to address across preview and confirm.
        sb.append("contentHash: ").append(summary.contentHash).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("---\n\n"); //$NON-NLS-1$

        sb.append("# Refactoring Preview: Rename `").append(summary.objectFqn) //$NON-NLS-1$
          .append("` \u2192 `").append(summary.newName).append("`\n\n"); //$NON-NLS-1$ //$NON-NLS-2$

        sb.append("**Total change points:** ").append(summary.totalChanges) //$NON-NLS-1$
          .append(" | **Enabled by default:** ").append(summary.enabledCount).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$

        if (summary.totalChanges > summary.shown)
        {
            sb.append("_Showing ").append(summary.shown).append(" of ").append(summary.totalChanges) //$NON-NLS-1$ //$NON-NLS-2$
              .append(" changes. Pass `maxResults=").append(summary.totalChanges) //$NON-NLS-1$
              .append("` to see all._\n\n"); //$NON-NLS-1$
        }
    }

    /** Appends the change-points markdown table (header, the first {@code shown} rows, and the overflow row). */
    private void appendChangePointsTable(StringBuilder sb, List<ChangePoint> allChanges, int shown)
    {
        sb.append("## Change Points\n\n"); //$NON-NLS-1$
        sb.append("| # | Type | Description | Line | Col | Default | Skippable | Project | FQN | Kind |\n"); //$NON-NLS-1$
        sb.append("|---|------|-------------|------|-----|---------|-----------|---------|-----|------|\n"); //$NON-NLS-1$
        for (int i = 0; i < shown; i++)
        {
            appendChangePointRow(sb, allChanges.get(i));
        }
        if (allChanges.size() > shown)
        {
                        sb.append("| ... | | | | | | | | _").append(allChanges.size() - shown) //$NON-NLS-1$
              .append(" more_ | |\n"); //$NON-NLS-1$
        }
        sb.append("\n"); //$NON-NLS-1$
    }

    /** Appends one markdown table row for a single change point, rendering empty cells as an em dash. */
    private void appendChangePointRow(StringBuilder sb, ChangePoint cp)
    {
        String enabledMark = cp.enabled ? "\u2705" : "\u274c"; //$NON-NLS-1$ //$NON-NLS-2$
        String optionalMark = cp.optional && hasStableIdentity(cp) ? "yes" : "no"; //$NON-NLS-1$ //$NON-NLS-2$
        String fqnCell = cp.fqn != null ? escapeMarkdownCell(BmObjectAddress.metadataAddressOf(cp.fqn)) : DASH;
        String projectCell = cp.project != null ? escapeMarkdownCell(cp.project) : DASH;
        String line = cp.lineNumber > 0 ? String.valueOf(cp.lineNumber) : DASH;
                    String column = cp.columnNumber > 0 ? String.valueOf(cp.columnNumber) : DASH;
        String description = cp.description != null ? escapeMarkdownCell(cp.description) : DASH;
        sb.append("| ").append(cp.index) //$NON-NLS-1$
          .append(" | ").append(cp.type) //$NON-NLS-1$
          .append(" | ").append(description) //$NON-NLS-1$
          .append(" | ").append(line) //$NON-NLS-1$
                        .append(" | ").append(column) //$NON-NLS-1$
          .append(" | ").append(enabledMark) //$NON-NLS-1$
          .append(" | ").append(optionalMark) //$NON-NLS-1$
          .append(" | ").append(projectCell) //$NON-NLS-1$
          .append(" | ").append(fqnCell) //$NON-NLS-1$
          .append(" | ").append(escapeMarkdownCell(cp.kind)) //$NON-NLS-1$
          .append(" |\n"); //$NON-NLS-1$
    }

    /**
     * Appends the code-context section (one block per shown change point that carries a snippet),
     * but only when at least one of the shown change points actually has a code context.
     */
    private void appendCodeContext(StringBuilder sb, List<ChangePoint> allChanges, int shown)
    {
        boolean hasContext = false;
        for (int i = 0; i < shown; i++)
        {
            if (allChanges.get(i).codeContext != null)
            {
                hasContext = true;
                break;
            }
        }
        if (!hasContext)
        {
            return;
        }
        sb.append("## Code Context\n\n"); //$NON-NLS-1$
        for (int i = 0; i < shown; i++)
        {
            ChangePoint cp = allChanges.get(i);
            if (cp.codeContext == null)
                continue;
            sb.append("### #").append(cp.index); //$NON-NLS-1$
            if (cp.methodName != null)
                sb.append(" \u2014 `").append(escapeMarkdownCell(cp.methodName)).append("`"); //$NON-NLS-1$ //$NON-NLS-2$
            if (cp.fqn != null && cp.lineNumber > 0)
                sb.append(" \u00b7 ").append(escapeMarkdownCell(BmObjectAddress.metadataAddressOf(cp.fqn))) //$NON-NLS-1$
                  .append(":").append(cp.lineNumber); //$NON-NLS-1$
            sb.append("\n\nKind: ").append(escapeMarkdownCell(cp.kind)).append("\n\n```bsl\n").append(cp.codeContext).append("```\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /** Appends the problems section (one bullet per problem) when any problems were collected. */
    private void appendProblemsSection(StringBuilder sb, List<String> allProblems)
    {
        if (allProblems.isEmpty())
        {
            return;
        }
        sb.append("## Problems\n\n"); //$NON-NLS-1$
        for (String p : allProblems)
        {
            sb.append("- ").append(p).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        sb.append("\n"); //$NON-NLS-1$
    }

    /** Appends the trailing usage hint and, when needed, explains unverifiable table rows. */
    private void appendFooter(StringBuilder sb, boolean hasUnverifiableRows)
    {
        sb.append("> To execute, call with `confirm=true`.\n"); //$NON-NLS-1$
        sb.append("> Use `disableIndices='1,2,3'` to skip change points by their `#` index " //$NON-NLS-1$
            + "and pass this preview's `contentHash` as `expectedHash` " //$NON-NLS-1$
            + "(optional only; one index may span several context rows - skipping it skips them all).\n"); //$NON-NLS-1$
        if (hasUnverifiableRows)
        {
            sb.append("> Rows whose change point cannot be proven to be the same one at confirm " //$NON-NLS-1$
                + "time show `Skippable: no`; do not include their `#` indices in `disableIndices`.\n"); //$NON-NLS-1$
        }
    }

    /**
     * Immutable holder for the source-location coordinates of a preview row / exact match:
     * the owning object FQN and project plus the (1-based) line/column, the surrounding code
     * snippet and the containing method name. Bundled so the {@link ChangePoint} and
     * {@link ExactMatchInfo} constructors stay within the parameter limit while reading the
     * same values in the same order. A "no location" instance uses {@code -1}/{@code null}.
     */
    private static final class CodeLocation
    {
        final String fqn;
        final String project;
        final int lineNumber;
        final int columnNumber;
        final String codeContext;
        final String methodName;

        CodeLocation(String fqn, String project, int lineNumber, int columnNumber, String codeContext,
            String methodName)
        {
            this.fqn = fqn;
            this.project = project;
            this.lineNumber = lineNumber;
            this.columnNumber = columnNumber;
            this.codeContext = codeContext;
            this.methodName = methodName;
        }

        /** Location carrying only fqn/project (no line/column/context/method). */
        static CodeLocation of(String fqn, String project)
        {
            return new CodeLocation(fqn, project, -1, -1, null, null);
        }
    }

    /**
     * Signature-only identity evidence for the operation behind a row. The stable value is
     * deliberately not rendered: when present, it stops two equal-looking leaves from exchanging
     * preview indices. A {@code null} stable value means the native leaf exposes no stable target;
     * the signature records that absence explicitly, the row is non-skippable, and other rows retain
     * their usable preview token.
     */
    private static final class ChangePointIdentity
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

    /** Simple data holder for a single change point in preview. */
    private static class ChangePoint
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
        final ChangePointIdentity signatureIdentity;

        ChangePoint(int index, String type, String kind, String description,
            boolean optional, boolean enabled, Boolean nativeItemChecked, CodeLocation location,
            ChangePointIdentity signatureIdentity)
        {
            this.index = index;
            this.type = type;
            this.kind = kind;
            this.fqn = location.fqn;
            this.project = location.project;
            this.description = description;
            this.optional = optional;
            this.enabled = enabled;
            this.nativeItemChecked = nativeItemChecked;
            this.lineNumber = location.lineNumber;
            this.columnNumber = location.columnNumber;
            this.codeContext = location.codeContext;
            this.methodName = location.methodName;
            this.signatureIdentity = signatureIdentity;
        }
    }

    private static class ExactMatchInfo
    {
        final String filePath;
        final int matchOffset;
        final int lineNumber;
        final int columnNumber;
        final String codeContext;
        final String methodName;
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
            this.fqn = location.fqn;
            this.project = location.project;
        }
    }

    /** Escapes pipe characters in markdown table cells. */
    private static String escapeMarkdownCell(String s)
    {
        return MarkdownUtils.escapeForTable(s); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Mutable accumulator threaded through the per-leaf scan helpers so they can
     * report back the resolved {@code fqn}/{@code project} (refined from the change
     * itself) and whether they already added one or more change points for the leaf.
     */
    private static final class LeafScan
    {
        String fqn;
        String project;
        boolean addedFallbackChange;
        ChangePointIdentity signatureIdentity;

        LeafScan(String fqn, String project)
        {
            this.fqn = fqn;
            this.project = project;
        }
    }

    /**
     * Immutable per-scan context threaded through the change-tree walk and the per-leaf scan helpers.
     * Bundles the state that stays constant for one top-level refactoring item: the exact-match index,
     * the change-point accumulator, the shared leaf-index counter, the refactoring title, and the
     * owning native item's optional and checked flags, plus the old object name. Carried so the
     * recursive/scan helpers stay within the parameter limit while every native leaf receives the
     * same item-level execution state.
     */
    private static final class ScanContext
    {
        final Map<String, ExactMatchInfo> exactMatches;
        final List<ChangePoint> result;
        final int[] indexCounter;
        final String refactoringTitle;
        final boolean optional;
        final boolean nativeItemChecked;
        final String oldName;

        ScanContext(Map<String, ExactMatchInfo> exactMatches, List<ChangePoint> result, int[] indexCounter,
            String refactoringTitle, boolean optional, boolean nativeItemChecked, String oldName)
        {
            this.exactMatches = exactMatches;
            this.result = result;
            this.indexCounter = indexCounter;
            this.refactoringTitle = refactoringTitle;
            this.optional = optional;
            this.nativeItemChecked = nativeItemChecked;
            this.oldName = oldName;
        }
    }

    /**
     * Recursively collects leaf changes from LTK change tree into a flat list with global indices.
     * Extracts line number and code context (±3 lines + containing method) for TextChange leaves.
     */
    private void collectFlatChanges(Change change, String currentFqn, String currentProject, ScanContext ctx)
    {
        if (change instanceof BmObjectTextContentCompositeChange<?> bmComposite)
        {
            currentProject = bmComposite.getProjectName();
            Object modifiedElement = bmComposite.getModifiedElement();
            if (modifiedElement instanceof IBmObject bmObj)
            {
                currentFqn = BmObjectAddress.topFqnOrNull(bmObj);
            }
        }
        if (change instanceof CompositeChange composite)
        {
            recurseComposite(composite, currentFqn, currentProject, ctx);
        }
        else
        {
            collectLeafChange(change, currentFqn, currentProject, ctx);
        }
    }

    /** Recurses into the children of a composite change, preserving the inherited fqn/project context. */
    private void recurseComposite(CompositeChange composite, String currentFqn, String currentProject,
        ScanContext ctx)
    {
        Change[] children = composite.getChildren();
        if (children != null && children.length > 0)
        {
            for (Change child : children)
            {
                collectFlatChanges(child, currentFqn, currentProject, ctx);
            }
        }
    }

    /**
     * Handles a single leaf (non-composite) change: consumes exactly one global index, then renders
     * either the exact-match rows, the BSL/source extracted rows, or the bare fallback row. Mirrors
     * the leaf numbering of {@link #walkLeafChanges} so a preview {@code #index} stays a stable handle.
     */
    private void collectLeafChange(Change change, String currentFqn, String currentProject, ScanContext ctx)
    {
        // One index per leaf change - this MUST match the leaf numbering in
        // walkLeafChanges()/applyDisableToChange() so a preview index stays a
        // stable cross-call handle for disableIndices. A leaf may render as
        // several display rows (multiple exact matches / text edits) or none
        // (suppressed), but it always consumes exactly one index. (card A2)
        // A leaf can load and parse its module, so a stopped preview stops here, between leaves.
        checkCanceled();
        int leafIndex = ctx.indexCounter[0]++;
        boolean hasExactMatches = ctx.exactMatches != null && !ctx.exactMatches.isEmpty();
        boolean isBslReferenceChange = isBslReferenceChange(change, currentFqn);
        boolean isFullTextSearchChange = isFullTextSearchSourceFileChange(change);
        LeafScan scan = new LeafScan(currentFqn, currentProject);
        scan.signatureIdentity = changePointIdentity(change);
        List<ExactMatchInfo> exactMatchInfos = findExactMatchInfos(change, ctx.exactMatches);
        logPreviewMapping(change, scan.fqn, scan.project, exactMatchInfos.size());
        if (!exactMatchInfos.isEmpty())
        {
            addExactMatchChangePoints(change, leafIndex, scan, exactMatchInfos, ctx);
            return;
        }
        else if (change instanceof BmObjectTextContentChange<?> bmChange)
        {
            scanBmTextContentChange(change, bmChange, leafIndex, scan, ctx);
        }
        else
        {
            scanSourceFileChange(change, leafIndex, scan, ctx);
        }

        if (scan.addedFallbackChange)
        {
            return;
        }

        if (hasExactMatches && isBslReferenceChange && isFullTextSearchChange)
        {
            return;
        }

        // Reuse the index already taken at the top of this method - do NOT take a second one.
        // Whatever a leaf renders, it consumes exactly ONE index; taking a fresh one here made
        // the leaf consume two, shifting every later index away from walkLeafChanges() and
        // pointing disableIndices at a different change point than the caller saw. (issue #388)
        ctx.result.add(new ChangePoint(
            leafIndex, BSL_REF, changeKind(change),
            change.getName(), ctx.optional, change.isEnabled(),
            Boolean.valueOf(ctx.nativeItemChecked), CodeLocation.of(scan.fqn, scan.project),
            scan.signatureIdentity));
    }

    /** Emits one change point per resolved exact-match, defaulting fqn/project to the leaf context. */
    private void addExactMatchChangePoints(Change change, int leafIndex, LeafScan scan,
        List<ExactMatchInfo> exactMatchInfos, ScanContext ctx)
    {
        for (ExactMatchInfo exactMatch : exactMatchInfos)
        {
            String exactFqn = exactMatch.fqn != null ? exactMatch.fqn : scan.fqn;
            String exactProject = exactMatch.project != null ? exactMatch.project : scan.project;
            ctx.result.add(new ChangePoint(
                leafIndex, BSL_REF, changeKind(change),
                change.getName(), ctx.optional, change.isEnabled(),
                Boolean.valueOf(ctx.nativeItemChecked),
                new CodeLocation(exactFqn, exactProject, exactMatch.lineNumber, exactMatch.columnNumber,
                    exactMatch.codeContext, exactMatch.methodName), scan.signatureIdentity));
        }
    }

    /**
     * Extracts line/column/context for a BM model text-content change, refining scan.fqn/project and
     * adding one change point per leaf edit. Swallows extraction errors exactly as before (logs only).
     */
    private void scanBmTextContentChange(Change change, BmObjectTextContentChange<?> bmChange, int leafIndex,
        LeafScan scan, ScanContext ctx)
    {
        try
        {
            scan.project = bmChange.getProjectName();
            Object modifiedElement = bmChange.getModifiedElement();
            EObject bmObj = modifiedElement instanceof EObject ? (EObject) modifiedElement : null;
            if (modifiedElement instanceof IBmObject ibm)
            {
                // The owning top's BM FQN, as before #790: it enters the canonical signature, so the
                // metadata address is applied only where the row is rendered.
                scan.fqn = BmObjectAddress.topFqnOrNull(ibm);
            }
            String content = bmChange.getCurrentContent(new NullProgressMonitor());
            TextEdit edit = bmChange.getEdit();
            if (content != null && !content.isEmpty() && edit != null)
            {
                List<TextEdit> leafEdits = getLeafEdits(edit);
                if (!leafEdits.isEmpty())
                {
                    Module module = bmObj instanceof Module bslModule ? bslModule : null;
                    addLeafEditChangePoints(change, leafIndex, scan, leafEdits, content, module, ctx);
                    scan.addedFallbackChange = true;
                }
            }
        }
        catch (Exception e)
        {
            Activator.logError("Error extracting BSL change location", e); //$NON-NLS-1$
        }
    }

    /**
     * Extracts line/column/context for a source-file change, refining scan.fqn/project and adding one
     * change point per leaf edit. Swallows extraction errors exactly as before (logs only).
     */
    private void scanSourceFileChange(Change change, int leafIndex, LeafScan scan, ScanContext ctx)
    {
        try
        {
            IFile file = getIFile(change);
            if (file != null)
            {
                scan.project = file.getProject().getName();
                String resolvedFqn = getBslFqn(file);
                if (resolvedFqn != null && !resolvedFqn.isEmpty())
                {
                    scan.fqn = resolvedFqn;
                }
                String content = BslModuleUtils.readFileText(file);
                TextEdit edit = getChangeEdit(change);
                if (content != null && !content.isEmpty() && edit != null)
                {
                    List<TextEdit> leafEdits = getLeafEdits(edit);
                    if (!leafEdits.isEmpty())
                    {
                        Module module = BslModuleUtils.loadModule(file);
                        addLeafEditChangePoints(change, leafIndex, scan, leafEdits, content, module, ctx);
                        scan.addedFallbackChange = true;
                    }
                }
            }
        }
        catch (Exception e)
        {
            Activator.logError("Error extracting source file change location", e); //$NON-NLS-1$
        }
    }

    /**
     * Shared leaf-edit loop: for each edit computes line/column/context and the containing method, then
     * appends a change point carrying the leaf's shared global index and the refined fqn/project.
     */
    private void addLeafEditChangePoints(Change change, int leafIndex, LeafScan scan, List<TextEdit> leafEdits,
        String content, Module module, ScanContext ctx)
    {
        for (TextEdit leafEdit : leafEdits)
        {
            int matchedLineNumber = computeLineNumber(content, leafEdit.getOffset());
            int matchedColumnNumber = computeColumnNumber(content, leafEdit.getOffset());
            String matchedCodeContext = extractContext(content, matchedLineNumber);
            String matchedMethodName = resolveContainingMethod(module, content, matchedLineNumber);
            ctx.result.add(new ChangePoint(
                leafIndex, BSL_REF, changeKind(change),
                change.getName(), ctx.optional, change.isEnabled(),
                Boolean.valueOf(ctx.nativeItemChecked),
                new CodeLocation(scan.fqn, scan.project, matchedLineNumber, matchedColumnNumber,
                    matchedCodeContext, matchedMethodName), scan.signatureIdentity));
        }
    }

    /**
     * Resolves the containing method name for a line, preferring the BSL AST (when a module is
     * available) and falling back to the regex-based text search, matching the original order.
     */
    private static String resolveContainingMethod(Module module, String content, int lineNumber)
    {
        String methodName = null;
        if (module != null)
        {
            methodName = findContainingMethodAst(module, lineNumber);
        }
        if (methodName == null)
        {
            methodName = findContainingMethodText(content, lineNumber);
        }
        return methodName;
    }

    /**
     * The exact-match pass: the plain Xtext rename plus EDT's text search, run with no BM read of
     * ours open (see {@link #buildPreview}). Returns EDT's raw matches; they are turned into
     * locations later, inside the render read, by {@link #exactMatchesOf}.
     */
    private ExactPass exactMatchPass(IProject project, MdObject targetObject, String newName)
    {
        checkCanceled();
        try
        {
            Object bslInjector = getBslInjector();
            Object renameProvider = invokeMethod(bslInjector, GET_INSTANCE, new Class<?>[] {Class.class},
                getClassOrThrow("com._1c.g5.v8.dt.bsl.bm.ui.refactoring.BslBmRenameRefactoringProvider")); //$NON-NLS-1$
            Object renameContext = renameContextOf(project, targetObject);
            Object refactoring = invokeMethod(renameProvider, "getRenameRefactoring", new Class<?>[] { //$NON-NLS-1$
                getClassOrThrow(IRENAME_ELEMENT_CONTEXT_CLASS)}, renameContext);
            Object processor = refactoring != null ? invokeNoArg(refactoring, "getProcessor") : null; //$NON-NLS-1$
            if (processor == null)
            {
                processor = invokeMethod(renameProvider, "getRenameProcessor", new Class<?>[] { //$NON-NLS-1$
                getClassOrThrow(IRENAME_ELEMENT_CONTEXT_CLASS)}, renameContext);
            }
            if (processor == null)
            {
                Activator.logWarning("rename_metadata_object: exact match pipeline got null rename processor"); //$NON-NLS-1$
                return ExactPass.NONE;
            }

            Change normalChange = createRenameChange(refactoring, processor, newName);

            String oldName = (String) invokeMethod(processor, "getOriginalName", new Class<?>[0]); //$NON-NLS-1$
            EObject contextElement = (EObject) invokeMethod(processor, "getContextElement", new Class<?>[0]); //$NON-NLS-1$
            if (normalChange == null || oldName == null || contextElement == null)
            {
                Activator.logWarning("rename_metadata_object: exact match pipeline missing base state: " //$NON-NLS-1$
                    + "normalChange=" + (normalChange != null) + ", oldName=" + oldName //$NON-NLS-1$ //$NON-NLS-2$
                    + ", contextElement=" + (contextElement != null)); //$NON-NLS-1$
                return ExactPass.NONE;
            }

            Object supplier = invokeMethod(bslInjector, GET_INSTANCE, new Class<?>[] {Class.class},
                getClassOrThrow("com._1c.g5.v8.dt.bsl.bm.ui.refactoring.BslTextSearchRefactoringSupplier")); //$NON-NLS-1$

            Object searchInjector = getSearchCoreInjector();
            Object factory = invokeMethod(searchInjector, GET_INSTANCE, new Class<?>[] {Class.class},
                getClassOrThrow("com._1c.g5.v8.dt.search.core.refactoring.TextSearchRefactoringParticipantFactory")); //$NON-NLS-1$
            Object participant = invokeMethod(factory, "create", new Class<?>[] {String.class, EObject.class, //$NON-NLS-1$
                getClassOrThrow("com._1c.g5.v8.dt.search.core.refactoring.ITextSearchRefactoringSupplier")}, //$NON-NLS-1$
                oldName, contextElement, supplier);

            Object collector = getClassOrThrow("com._1c.g5.v8.dt.search.core.refactoring.TextSearchRefactoringResultCollector") //$NON-NLS-1$
                .getConstructor(String.class)
                .newInstance(oldName);
            Object searchScopeSettings = getClassOrThrow("com._1c.g5.v8.dt.search.core.TextSearchScopeSettings") //$NON-NLS-1$
                .getConstructor()
                .newInstance();
            Object modules = getEnumConstant(SEARCH_IN_CLASS, "MODULES"); //$NON-NLS-1$
            Object dcs = getEnumConstant(SEARCH_IN_CLASS, "DCS"); //$NON-NLS-1$
            Object dynamicListQuery = getEnumConstant(SEARCH_IN_CLASS, "DYNAMIC_LIST_QUERY"); //$NON-NLS-1$
            invokeMethod(searchScopeSettings, "addSearchIn", new Class<?>[] {modules.getClass().arrayType()}, //$NON-NLS-1$
                arrayOf(modules.getClass(), modules, dcs, dynamicListQuery));
            @SuppressWarnings("unchecked")
            Collection<IProject> projects = (Collection<IProject>) invokeMethod(participant, "getProjects", //$NON-NLS-1$
                new Class<?>[] {IProject.class}, project);
            invokeMethod(searchScopeSettings, "addProjects", new Class<?>[] {Collection.class}, projects); //$NON-NLS-1$

            @SuppressWarnings("unchecked")
            Collection<String> searchStrings = (Collection<String>) invokeMethod(supplier, "getSearchStrings", //$NON-NLS-1$
                new Class<?>[] {EObject.class, String.class}, contextElement, oldName);
            // TextSearcher's constructor is NOT stable across EDT builds: search.core 13.0.0 takes
            // seven parameters, 14.0.0 those same seven plus a trailing IDerivedDataManagerProvider,
            // and NEITHER matches the eight-parameter shape (a boolean second) this code used to pin -
            // that pin had been dead for at least two releases without anything noticing.
            // Pinning any one signature is therefore wrong in both directions - and typing it is
            // wrong too, because we COMPILE against the target platform but RUN on whatever EDT the
            // user has, so the compiler would certify a signature the runtime does not have.
            //
            // So bind by TYPE instead of by position: take the widest public constructor whose every
            // parameter can be satisfied from the participant's own collaborators, and let a genuinely
            // unsatisfiable signature fail loudly below rather than degrade to "no exact matches".
            List<Object> collaborators = new ArrayList<>(reflectiveFieldValues(participant));
            collaborators.add(Activator.getDefault().getBmModelManager());
            collaborators.add(searchScopeSettings);
            collaborators.add(collector);
            Class<?> textSearcherClass = getClassOrThrow("com._1c.g5.v8.dt.search.core.TextSearcher"); //$NON-NLS-1$
            searchAll(searchStrings,
                searchString -> newTextSearcher(textSearcherClass, searchString, collaborators));

            Collection<?> matches = (Collection<?>) invokeMethod(supplier, "getMatches", //$NON-NLS-1$
                new Class<?>[] {Change.class, getClassOrThrow("com._1c.g5.v8.dt.search.core.SimpleSearchResultCollector")}, //$NON-NLS-1$
                normalChange, collector);
            return new ExactPass(matches);
        }
        catch (Exception e)
        {
            rethrowIfCanceled();
            Activator.logError("Error collecting exact rename matches", e); //$NON-NLS-1$
            return ExactPass.NONE;
        }
    }

    /**
     * Turns the exact-match pass's raw matches into locations - reading BM objects, files and
     * modules, which is why the caller runs it inside the render read. A failure here degrades to
     * "no exact matches", as a failure of the whole pass always did.
     */
    private Map<String, ExactMatchInfo> exactMatchesOf(ExactPass exact)
    {
        if (exact.matches == null)
        {
            return Map.of();
        }
        try
        {
            return toExactMatchMap(exact.matches);
        }
        catch (Exception e)
        {
            rethrowIfCanceled();
            Activator.logError("Error collecting exact rename matches", e); //$NON-NLS-1$
            return Map.of();
        }
    }

    /**
     * The Xtext rename context of the target, built inside a short read of ours: it reads the
     * target's URI and EClass.
     */
    private Object renameContextOf(IProject project, MdObject targetObject) throws Exception // NOSONAR reflective boundary
    {
        Object[] context = new Object[1];
        Exception[] failure = new Exception[1];
        readBoundary(project, "Prepare metadata rename context", () -> {
            try
            {
                context[0] = createRenameElementContext(targetObject);
            }
            catch (Exception e)
            {
                failure[0] = e;
            }
            return null;
        });
        if (failure[0] != null)
        {
            throw failure[0];
        }
        return context[0];
    }

    /** Builds one {@code TextSearcher} for a search string; reflective because its constructor drifts. */
    @FunctionalInterface
    interface SearcherFactory
    {
        Object create(String searchString) throws Exception; // NOSONAR reflective construction
    }

    /**
     * Runs {@code TextSearcher.search(IProgressMonitor)} once per search string, handing each run a
     * monitor that follows this call's own, and stops between strings once that one is cancelled.
     *
     * @param searchStrings the strings EDT's supplier asks to search for
     * @param factory builds the searcher for one string
     * @throws Exception whatever the reflective call raises
     */
    void searchAll(Collection<String> searchStrings, SearcherFactory factory) throws Exception // NOSONAR reflective boundary
    {
        for (String searchString : searchStrings)
        {
            checkCanceled();
            Object searcher = factory.create(searchString);
            invokeMethod(searcher, "search", //$NON-NLS-1$
                new Class<?>[] {getClassOrThrow("org.eclipse.core.runtime.IProgressMonitor")}, passMonitor()); //$NON-NLS-1$
        }
    }

    /**
     * The EDT BSL rename pass, run with no BM read of ours open (see {@link #buildPreview}).
     *
     * @return EDT's BSL rename change, or {@code null} when there is none or the pass failed
     */
    private Change edtBslPass(IProject project, MdObject targetObject, String newName)
    {
        checkCanceled();
        try
        {
            Object bslInjector = getBslInjector();
            Object renameProvider = invokeMethod(bslInjector, GET_INSTANCE, new Class<?>[] {Class.class},
                getClassOrThrow("com._1c.g5.v8.dt.bsl.bm.ui.refactoring.BslBmRenameRefactoringProvider")); //$NON-NLS-1$
            Object renameContext = renameContextOf(project, targetObject);
            Object refactoring = invokeMethod(renameProvider, "getRenameRefactoring", new Class<?>[] { //$NON-NLS-1$
                getClassOrThrow(IRENAME_ELEMENT_CONTEXT_CLASS)}, renameContext);
            if (refactoring == null)
            {
                return null;
            }
            Object processor = invokeNoArg(refactoring, "getProcessor"); //$NON-NLS-1$
            if (processor == null)
            {
                return null;
            }
            return createRenameChange(refactoring, processor, newName);
        }
        catch (Exception e)
        {
            rethrowIfCanceled();
            Activator.logError("Error building EDT BSL preview changes", e); //$NON-NLS-1$
            return null;
        }
    }

    /**
     * Flattens EDT's BSL rename change into change points - reading BM objects, files and modules,
     * which is why the caller runs it inside the render read.
     */
    private List<ChangePoint> edtBslPreviewChangesOf(Change edtChange, Map<String, ExactMatchInfo> exactMatches,
        String oldName)
    {
        if (edtChange == null)
        {
            return List.of();
        }
        try
        {
            List<ChangePoint> edtChanges = new ArrayList<>();
            int[] indexCounter = {0};
            ScanContext ctx = new ScanContext(exactMatches, edtChanges, indexCounter, "edt-preview", false, //$NON-NLS-1$
                true, oldName);
            collectFlatChanges(edtChange, null, null, ctx);
            return edtChanges;
        }
        catch (Exception e)
        {
            rethrowIfCanceled();
            Activator.logError("Error building EDT BSL preview changes", e); //$NON-NLS-1$
            return List.of();
        }
    }

    /**
     * Runs the Xtext rename's condition checks and change creation, handing them a monitor that
     * follows this call's own, so the reference search inside them stops when the preview is
     * stopped. Package-visible for the cancellation tests.
     */
    Change createRenameChange(Object refactoring, Object processor, String newName) throws Exception // NOSONAR reflective boundary
    {
        checkCanceled();
        invokeMethod(processor, "setNewName", new Class<?>[] {String.class}, newName); //$NON-NLS-1$
        IProgressMonitor progressMonitor = passMonitor();
        Class<?> monitorClass = getClassOrThrow("org.eclipse.core.runtime.IProgressMonitor"); //$NON-NLS-1$

        if (refactoring != null)
        {
            invokeMethod(refactoring, "checkInitialConditions", new Class<?>[] {monitorClass}, progressMonitor); //$NON-NLS-1$
            invokeMethod(refactoring, "checkFinalConditions", new Class<?>[] {monitorClass}, progressMonitor); //$NON-NLS-1$
            return (Change) invokeMethod(refactoring, "createChange", new Class<?>[] {monitorClass}, progressMonitor); //$NON-NLS-1$
        }

        invokeMethod(processor, "checkInitialConditions", new Class<?>[] {monitorClass}, progressMonitor); //$NON-NLS-1$
        invokeMethod(processor, "checkFinalConditions", new Class<?>[] {monitorClass, CheckConditionsContext.class}, //$NON-NLS-1$
            progressMonitor, new CheckConditionsContext());
        return (Change) invokeMethod(processor, "createChange", new Class<?>[] {monitorClass}, progressMonitor); //$NON-NLS-1$
    }

    private void applyEdtBslPreviewData(List<ChangePoint> allChanges, List<ChangePoint> edtBslPreviewChanges)
    {
        if (allChanges == null || edtBslPreviewChanges == null || edtBslPreviewChanges.isEmpty())
        {
            return;
        }

        List<Integer> bslIndices = new ArrayList<>();
        for (int i = 0; i < allChanges.size(); i++)
        {
            if (BSL_REF.equals(allChanges.get(i).type))
            {
                bslIndices.add(Integer.valueOf(i));
            }
        }
        if (bslIndices.size() != edtBslPreviewChanges.size())
        {
            return;
        }

        for (int i = 0; i < bslIndices.size(); i++)
        {
            int changeIndex = bslIndices.get(i).intValue();
            ChangePoint original = allChanges.get(changeIndex);
            ChangePoint edt = edtBslPreviewChanges.get(i);
            allChanges.set(changeIndex, new ChangePoint(
                original.index, original.type, original.kind,
                original.description,
                original.optional,
                original.enabled,
                original.nativeItemChecked,
                new CodeLocation(
                    edt.fqn != null ? edt.fqn : original.fqn,
                    edt.project != null ? edt.project : original.project,
                    edt.lineNumber,
                    edt.columnNumber,
                    edt.codeContext,
                    edt.methodName),
                original.signatureIdentity));
        }
    }

    private Map<String, ExactMatchInfo> toExactMatchMap(Collection<?> matches)
    {
        int droppedBefore = droppedMatchCount;
        Map<String, ExactMatchInfo> result = new HashMap<>();
        for (Object match : matches)
        {
            if (isInstanceOf(match, "com._1c.g5.v8.dt.search.core.text.TextSearchFileMatch")) //$NON-NLS-1$
            {
                ExactMatchInfo info = createFileExactMatchInfo(match);
                if (info != null)
                {
                    IFile file = (IFile) invokeNoArg(match, GET_FILE);
                    int fileOffset = ((Number) invokeNoArg(match, "getFileOffset")).intValue(); //$NON-NLS-1$
                    int textLength = ((Number) invokeNoArg(match, "getTextLength")).intValue(); //$NON-NLS-1$
                    result.put(getFileMatchKey(file, fileOffset, textLength), info);
                }
            }
            else if (isInstanceOf(match, "com._1c.g5.v8.dt.search.core.text.TextSearchModelMatch")) //$NON-NLS-1$
            {
                ExactMatchInfo info = createModelExactMatchInfo(match);
                if (info != null)
                {
                    long objectId = ((Number) invokeNoArg(match, "getObjectId")).longValue(); //$NON-NLS-1$
                    EStructuralFeature feature = (EStructuralFeature) invokeNoArg(match, "getFeature"); //$NON-NLS-1$
                    int textOffset = ((Number) invokeNoArg(match, "getTextOffset")).intValue(); //$NON-NLS-1$
                    int textLength = ((Number) invokeNoArg(match, "getTextLength")).intValue(); //$NON-NLS-1$
                    result.put(getModelMatchKey(objectId, feature, textOffset, textLength), info);
                }
            }
        }
        if (droppedMatchCount > droppedBefore)
        {
            Activator.logWarning("Dropped " + (droppedMatchCount - droppedBefore)
                + " unreadable rename exact match(es): " + droppedMatchSites + "; " + firstDroppedMatchFailure);
        }
        return result;
    }

    private ExactMatchInfo createFileExactMatchInfo(Object match)
    {
        try
        {
            IFile file = (IFile) invokeNoArg(match, GET_FILE);
            if (file == null)
            {
                return droppedMatch("getFile/getLineNumber/getFileOffset", null);
            }
            int lineNumber = ((Number) invokeNoArg(match, "getLineNumber")).intValue(); //$NON-NLS-1$
            String fqn = getBslFqn(file);
            String project = file.getProject().getName();
            String content = BslModuleUtils.readFileText(file);
            int fileOffset = ((Number) invokeNoArg(match, "getFileOffset")).intValue(); //$NON-NLS-1$
            int columnNumber = computeColumnNumber(content, fileOffset);
            String codeContext = extractContext(content, lineNumber);
            String methodName = null;
            Module module = BslModuleUtils.loadModule(file);
            if (module != null)
            {
                methodName = findContainingMethodAst(module, lineNumber);
            }
            if (methodName == null)
            {
                methodName = findContainingMethodText(content, lineNumber);
            }
            return new ExactMatchInfo(file.getFullPath().toString(), fileOffset,
                new CodeLocation(fqn, project, lineNumber, columnNumber, codeContext, methodName));
        }
        catch (Exception e)
        {
            return droppedMatch("getFile/getLineNumber/getFileOffset", e);
        }
    }

    private ExactMatchInfo createModelExactMatchInfo(Object match)
    {
        try
        {
            Object optional = invokeNoArg(match, "resolveMatchObject"); //$NON-NLS-1$
            boolean present = Boolean.TRUE.equals(invokeNoArg(optional, "isPresent")); //$NON-NLS-1$
            if (!present)
            {
                return droppedMatch("resolveMatchObject/getFeature/getTextOffset", null);
            }
            Object resolved = invokeNoArg(optional, "get"); //$NON-NLS-1$
            if (!(resolved instanceof EObject object))
            {
                return droppedMatch("resolveMatchObject/getFeature/getTextOffset", null);
            }
            EStructuralFeature feature = (EStructuralFeature) invokeNoArg(match, "getFeature"); //$NON-NLS-1$
            String content = getFeatureText(object, feature);
            if (content == null)
            {
                return droppedMatch("resolveMatchObject/getFeature/getTextOffset", null);
            }
            int textOffset = ((Number) invokeNoArg(match, "getTextOffset")).intValue(); //$NON-NLS-1$
            int lineNumber = computeLineNumber(content, textOffset);
            int columnNumber = computeColumnNumber(content, textOffset);
            String project = object instanceof IBmObject bmObject ? bmObject.bmGetEngine().getId() : null;
            String fqn = object instanceof IBmObject bmObject ? BmObjectAddress.topFqnOrNull(bmObject) : null;
            return new ExactMatchInfo(null, textOffset,
                new CodeLocation(fqn, project, lineNumber, columnNumber, extractContext(content, lineNumber), null));
        }
        catch (Exception e)
        {
            return droppedMatch("resolveMatchObject/getFeature/getTextOffset", e);
        }
    }

    private List<ExactMatchInfo> findExactMatchInfos(Change change, Map<String, ExactMatchInfo> exactMatches)
    {
        if (exactMatches == null || exactMatches.isEmpty())
        {
            return List.of();
        }
        Map<String, ExactMatchInfo> matches = new LinkedHashMap<>();
        if (change instanceof BmObjectTextContentChange<?> bmChange)
        {
            Object modifiedElement = bmChange.getModifiedElement();
            if (modifiedElement instanceof IBmObject bmObject)
            {
                collectBmChangeMatches(bmChange, bmObject, exactMatches, matches);
            }
        }
        IFile file = getIFile(change);
        TextEdit edit = getChangeEdit(change);
        if (file != null && edit != null)
        {
            collectFileChangeMatches(file, edit, exactMatches, matches);
        }
        return new ArrayList<>(matches.values());
    }

    /**
     * Collects the exact matches that belong to a {@link BmObjectTextContentChange}: model matches
     * keyed by (object, feature, offset, length) and, for top targets only, file-backed matches whose
     * project / FQN equal the change's and whose offset falls inside a leaf edit. Pure lookup - adds the
     * hits into {@code matches} keyed by their identity (no model mutation).
     */
    private void collectBmChangeMatches(BmObjectTextContentChange<?> bmChange, IBmObject bmObject,
        Map<String, ExactMatchInfo> exactMatches, Map<String, ExactMatchInfo> matches)
    {
        EStructuralFeature feature = getBmChangeFeature(bmChange);
        if (feature != null)
        {
            collectBmModelKeyMatches(bmChange, bmObject, feature, exactMatches, matches);
        }
        collectBmFileOffsetMatches(bmChange, bmObject, exactMatches, matches);
    }

    /**
     * Adds the file-backed exact matches whose (object, feature, offset, length) key equals a leaf edit
     * of the BM change. Pure lookup - no model mutation.
     */
    private void collectBmModelKeyMatches(BmObjectTextContentChange<?> bmChange, IBmObject bmObject,
        EStructuralFeature feature, Map<String, ExactMatchInfo> exactMatches, Map<String, ExactMatchInfo> matches)
    {
        for (TextEdit leafEdit : getLeafEdits(bmChange.getEdit()))
        {
            ExactMatchInfo info = exactMatches.get(getModelMatchKey(bmObject.bmGetId(), feature,
                leafEdit.getOffset(), leafEdit.getLength()));
            if (info != null)
            {
                matches.put(getExactMatchIdentity(info), info);
            }
        }
    }

    /**
     * Adds the file-backed exact matches for a top BM target whose project / FQN equal the change's
     * and whose offset falls inside a leaf edit. Contained model text has no BSL file offsets. Pure lookup - no model mutation.
     */
    private void collectBmFileOffsetMatches(BmObjectTextContentChange<?> bmChange, IBmObject bmObject,
        Map<String, ExactMatchInfo> exactMatches, Map<String, ExactMatchInfo> matches)
    {
        // A BSL file offset cannot locate text in a contained model object's feature.
        if (!bmObject.bmIsTop())
        {
            return;
        }
        String projectName = bmChange.getProjectName();
        String objectFqn = BmObjectAddress.topFqnOrNull(bmObject);
        for (ExactMatchInfo info : exactMatches.values()) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
        {
            if (info == null || info.filePath == null)
            {
                continue;
            }
            if (!Objects.equals(info.project, projectName) || !Objects.equals(info.fqn, objectFqn))
            {
                continue;
            }
            for (TextEdit leafEdit : getLeafEdits(bmChange.getEdit()))
            {
                if (containsOffset(leafEdit, info.matchOffset))
                {
                    matches.put(getExactMatchIdentity(info), info);
                    break;
                }
            }
        }
    }

    /**
     * Collects the exact matches that belong to a plain source-file change: file-backed matches whose
     * path equals {@code file} and whose offset falls inside one of the change's leaf edits. Pure
     * lookup - adds the hits into {@code matches} keyed by their identity (no model mutation).
     */
    private void collectFileChangeMatches(IFile file, TextEdit edit,
        Map<String, ExactMatchInfo> exactMatches, Map<String, ExactMatchInfo> matches)
    {
        for (ExactMatchInfo info : exactMatches.values())
        {
            if (info == null || info.filePath == null || !info.filePath.equals(file.getFullPath().toString()))
            {
                continue;
            }
            for (TextEdit leafEdit : getLeafEdits(edit))
            {
                if (containsOffset(leafEdit, info.matchOffset))
                {
                    matches.put(getExactMatchIdentity(info), info);
                    break;
                }
            }
        }
    }

    private void logPreviewMapping(Change change, String fqn, String project, int exactMatchesCount)
    {
        if (change == null)
        {
            return;
        }
        try
        {
            if (!isCustomSourceFileChange(change) || exactMatchesCount != 0)
            {
                return;
            }
            int leafEditsCount = 0;
            StringBuilder offsets = new StringBuilder();
            TextEdit edit = getChangeEdit(change);
            if (edit != null)
            {
                List<TextEdit> leafEdits = getLeafEdits(edit);
                leafEditsCount = leafEdits.size();
                for (TextEdit leafEdit : leafEdits)
                {
                    if (offsets.length() > 0)
                    {
                        offsets.append(';');
                    }
                    offsets.append(leafEdit.getOffset()).append(',').append(leafEdit.getLength());
                }
            }
            IFile file = getIFile(change);
            String filePath = file != null ? file.getFullPath().toString() : null;
            Activator.logInfo("rename_metadata_object: preview mapping custom changeType=" + change.getClass().getSimpleName() //$NON-NLS-1$
                + ", exactMatches=" + exactMatchesCount //$NON-NLS-1$
                + ", leafEdits=" + leafEditsCount //$NON-NLS-1$
                + ", offsets=" + offsets //$NON-NLS-1$
                + ", project=" + project //$NON-NLS-1$
                + ", fqn=" + fqn //$NON-NLS-1$
                + ", file=" + filePath //$NON-NLS-1$
                + ", name=" + change.getName()); //$NON-NLS-1$
        }
        catch (Exception e)
        {
            Activator.logError("Error logging preview mapping diagnostics", e); //$NON-NLS-1$
        }
    }

    private static String getExactMatchIdentity(ExactMatchInfo info)
    {
        return info.project + "|" + info.fqn + "|" + info.matchOffset; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static boolean isCustomSourceFileChange(Change change)
    {
        return isInstanceOf(change, "com._1c.g5.v8.dt.lcore.refactoring.CustomSourceFileChange") //$NON-NLS-1$
            && !isFullTextSearchSourceFileChange(change);
    }

    private static boolean containsOffset(TextEdit edit, int offset)
    {
        if (edit == null || edit.getOffset() < 0)
        {
            return false;
        }
        int start = edit.getOffset();
        int end = edit.getLength() > 0 ? start + edit.getLength() : start + 1;
        return offset >= start && offset < end;
    }

    private static String getFileMatchKey(IFile file, int offset, int length)
    {
        return file.getFullPath().toString() + "[" + offset + "," + length + "]"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private static String getModelMatchKey(long objectId, EStructuralFeature feature, int offset, int length)
    {
        return "(" + objectId + "," + feature.getFeatureID() + ")[" + offset + "," + length + "]"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    private static List<TextEdit> getLeafEdits(TextEdit edit)
    {
        List<TextEdit> result = new ArrayList<>();
        collectLeafEdits(edit, result);
        return result;
    }

    private static void collectLeafEdits(TextEdit edit, List<TextEdit> result)
    {
        if (edit == null)
        {
            return;
        }
        TextEdit[] children = edit.getChildren();
        if (children == null || children.length == 0)
        {
            if (edit.getOffset() >= 0 && edit.getLength() >= 0)
            {
                result.add(edit);
            }
            return;
        }
        for (TextEdit child : children)
        {
            collectLeafEdits(child, result);
        }
    }

    private static EStructuralFeature getBmChangeFeature(BmObjectTextContentChange<?> change)
    {
        Object feature = getFieldValue(change, "feature"); //$NON-NLS-1$
        return feature instanceof EStructuralFeature structuralFeature ? structuralFeature : null;
    }

    private static String getFeatureText(EObject object, EStructuralFeature feature)
    {
        Object value = object.eGet(feature);
        return value instanceof String text ? text : null;
    }

    private static Object getFieldValue(Object target, String fieldName)
    {
        if (target == null)
        {
            return null;
        }
        Exception failure = null;
        Class<?> type = target.getClass();
        while (type != null)
        {
            try
            {
                java.lang.reflect.Field field = type.getDeclaredField(fieldName);
                field.setAccessible(true); // NOSONAR reflective access is required (EDT internals, no Require-Bundle)
                return field.get(target);
            }
            catch (Exception e)
            {
                failure = e;
                type = type.getSuperclass();
            }
        }
        String memberName = target.getClass().getName() + "." + fieldName;
        if (WARNED_REFLECTION_MEMBERS.add(memberName))
        {
            Activator.logWarning("Cannot read rename match member " + memberName + "; value is unknown: " + failure);
        }
        return null;
    }

    private static Object invokeMethod(Object target, String methodName, Class<?>[] parameterTypes, Object... args)
        throws Exception // NOSONAR propagates checked exceptions across the reflective boundary by design
    {
        java.lang.reflect.Method method = findMethod(target.getClass(), methodName, parameterTypes);
        if (!method.canAccess(target))
        {
            method.setAccessible(true); // NOSONAR reflective access is required (EDT internals, no Require-Bundle)
        }
        return method.invoke(target, args);
    }

    private static Class<?> getClassOrThrow(String className) throws ClassNotFoundException
    {
        try
        {
            return Class.forName(className);
        }
        catch (ClassNotFoundException e)
        {
            Bundle bundle = getOwningBundle(className);
            if (bundle != null)
            {
                return bundle.loadClass(className);
            }
            Activator.logWarning("rename_metadata_object: no owning bundle mapping for class " + className); //$NON-NLS-1$
            throw e;
        }
    }

    private static Bundle getOwningBundle(String className)
    {
        String bundleId = null;
        if (className.startsWith("com._1c.g5.v8.dt.bsl.ui.")) //$NON-NLS-1$
        {
            bundleId = "com._1c.g5.v8.dt.bsl.ui"; //$NON-NLS-1$
        }
        else if (className.startsWith("com._1c.g5.v8.dt.bsl.bm.ui.")) //$NON-NLS-1$
        {
            bundleId = "com._1c.g5.v8.dt.bsl.bm.ui"; //$NON-NLS-1$
        }
        else if (className.startsWith("com._1c.g5.v8.dt.search.core.")) //$NON-NLS-1$
        {
            bundleId = "com._1c.g5.v8.dt.search.core"; //$NON-NLS-1$
        }
        else if (className.startsWith("com._1c.g5.v8.dt.internal.search.core.")) //$NON-NLS-1$
        {
            bundleId = "com._1c.g5.v8.dt.search.core"; //$NON-NLS-1$
        }
        else if (className.startsWith("com._1c.g5.v8.dt.core.platform.management.")) //$NON-NLS-1$
        {
            bundleId = "com._1c.g5.v8.dt.core"; //$NON-NLS-1$
        }
        if (bundleId == null)
        {
            return null;
        }
        Bundle bundle = Platform.getBundle(bundleId);
        if (bundle == null)
        {
            Activator.logWarning("rename_metadata_object: Platform.getBundle returned null for " + bundleId); //$NON-NLS-1$
        }
        return bundle;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Object getEnumConstant(String className, String constantName) throws ClassNotFoundException
    {
        Class enumClass = getClassOrThrow(className);
        return Enum.valueOf(enumClass, constantName);
    }

    private static Object arrayOf(Class<?> componentType, Object... values)
    {
        Object array = java.lang.reflect.Array.newInstance(componentType, values.length);
        for (int i = 0; i < values.length; i++)
        {
            java.lang.reflect.Array.set(array, i, values[i]);
        }
        return array;
    }

    /**
     * Builds the signature-only identity for one native leaf. The concrete change class says which
     * operation implementation will run; the stable target says what it will edit. Text-edit shape
     * and the BM feature refine that target when one object owns several independent edits. No Java
     * object identity, {@code hashCode()} or arbitrary {@code toString()} value is accepted because a
     * confirm rebuild allocates a fresh change tree.
     */
    private static ChangePointIdentity changePointIdentity(Change change)
    {
        String changeClass = change.getClass().getName();
        String targetIdentity = stableTargetIdentity(invokeNoArg(change, "getModifiedElement")); //$NON-NLS-1$
        if (targetIdentity == null)
        {
            targetIdentity = stableAffectedObjectsIdentity(invokeNoArg(change, "getAffectedObjects")); //$NON-NLS-1$
        }
        if (targetIdentity == null)
        {
            return new ChangePointIdentity(null);
        }

        StringBuilder stableValue = new StringBuilder();
        stableValue.append(identityPart("changeClass", changeClass)) //$NON-NLS-1$
            .append(identityPart("target", targetIdentity)); //$NON-NLS-1$
        if (change instanceof BmObjectTextContentChange<?> bmChange)
        {
            EStructuralFeature feature = getBmChangeFeature(bmChange);
            if (feature != null)
            {
                String featureOwner = feature.getEContainingClass() != null
                    ? feature.getEContainingClass().getName() : ""; //$NON-NLS-1$
                stableValue.append(identityPart("feature", featureOwner + "." + feature.getName())); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        TextEdit edit = getChangeEdit(change);
        if (edit != null)
        {
            stableValue.append(identityPart("edit", stableTextEditIdentity(edit))); //$NON-NLS-1$
        }
        return new ChangePointIdentity(stableValue.toString());
    }

    /** Stable descriptions for the edit-target shapes EDT and Eclipse expose to LTK changes. */
    private static String stableTargetIdentity(Object target)
    {
        if (target == null)
        {
            return null;
        }
        if (target instanceof IResource resource)
        {
            return identityPart("resource", resource.getFullPath().toPortableString()); //$NON-NLS-1$
        }
        if (target instanceof IPath path)
        {
            return identityPart("path", path.toPortableString()); //$NON-NLS-1$
        }
        if (target instanceof IBmObject bmObject)
        {
            boolean top = bmObject.bmIsTop();
            String address = top ? BmObjectAddress.topFqnOrNull(bmObject) : BmObjectAddress.uriOrNull(bmObject);
            if (address != null && !address.isBlank())
            {
                String engine = bmObject.bmGetEngine() != null ? bmObject.bmGetEngine().getId() : ""; //$NON-NLS-1$
                return identityPart("bmEngine", engine) //$NON-NLS-1$
                    + identityPart(top ? "bmFqn" : "bmUri", address); //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (!top)
            {
                // A detached EMF object's relative URI (such as #//) cannot identify a BM child.
                return null;
            }
        }
        if (target instanceof EObject eObject)
        {
            org.eclipse.emf.common.util.URI uri = EcoreUtil.getURI(eObject);
            if (uri != null && !uri.toString().isBlank())
            {
                return identityPart("eObjectUri", uri.toString()); //$NON-NLS-1$
            }
        }
        if (target instanceof org.eclipse.emf.common.util.URI uri)
        {
            return identityPart("emfUri", uri.toString()); //$NON-NLS-1$
        }
        if (target instanceof java.net.URI uri)
        {
            return identityPart("uri", uri.toASCIIString()); //$NON-NLS-1$
        }
        if (target instanceof CharSequence || target instanceof Number || target instanceof Boolean
            || target instanceof Character || target instanceof Enum<?>)
        {
            return identityPart(target.getClass().getName(), String.valueOf(target));
        }

        // Several EDT wrappers expose the actual workspace file rather than implementing IResource.
        Object fileObject = invokeNoArg(target, GET_FILE);
        if (fileObject != target && fileObject instanceof IFile file)
        {
            return identityPart("file", file.getFullPath().toPortableString()); //$NON-NLS-1$
        }
        return null;
    }

    /** Uses affected objects only when every entry has a stable representation. */
    private static String stableAffectedObjectsIdentity(Object affected)
    {
        if (!(affected instanceof Object[] affectedObjects) || affectedObjects.length == 0)
        {
            return null;
        }
        StringBuilder identity = new StringBuilder();
        for (Object affectedObject : affectedObjects)
        {
            String part = stableTargetIdentity(affectedObject);
            if (part == null)
            {
                return null;
            }
            identity.append(identityPart("affected", part)); //$NON-NLS-1$
        }
        return identity.toString();
    }

    /** Stable structural form of an LTK text edit, including replacement text when exposed. */
    private static String stableTextEditIdentity(TextEdit edit)
    {
        StringBuilder identity = new StringBuilder();
        appendStableTextEditIdentity(edit, identity);
        return identity.toString();
    }

    private static void appendStableTextEditIdentity(TextEdit edit, StringBuilder identity)
    {
        identity.append(identityPart("editClass", edit.getClass().getName())) //$NON-NLS-1$
            .append(identityPart("offset", String.valueOf(edit.getOffset()))) //$NON-NLS-1$
            .append(identityPart("length", String.valueOf(edit.getLength()))); //$NON-NLS-1$
        Object text = invokeNoArg(edit, "getText"); //$NON-NLS-1$
        if (text instanceof String replacement)
        {
            identity.append(identityPart("text", replacement)); //$NON-NLS-1$
        }
        TextEdit[] children = edit.getChildren();
        if (children != null)
        {
            for (TextEdit child : children)
            {
                identity.append(identityPart("child", stableTextEditIdentity(child))); //$NON-NLS-1$
            }
        }
    }

    /** Length-prefixing keeps identity components unambiguous without trusting their character set. */
    private static String identityPart(String kind, String value)
    {
        String nonNullValue = value != null ? value : ""; //$NON-NLS-1$
        return kind.length() + ":" + kind + nonNullValue.length() + ":" + nonNullValue; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static boolean isInstanceOf(Object value, String className)
    {
        try
        {
            return getClassOrThrow(className).isInstance(value);
        }
        catch (ClassNotFoundException e)
        {
            return false;
        }
    }

    private static Object getBslInjector() throws Exception // NOSONAR propagates checked exceptions across the reflective boundary by design
    {
        Class<?> activatorClass = getClassOrThrow("com._1c.g5.v8.dt.bsl.ui.internal.BslActivator"); //$NON-NLS-1$
        Object activator = activatorClass.getMethod(GET_INSTANCE).invoke(null);
        return activatorClass.getMethod("getInjector", String.class).invoke(activator, //$NON-NLS-1$
            "com._1c.g5.v8.dt.bsl.Bsl"); //$NON-NLS-1$
    }

    private static Object getSearchCoreInjector() throws Exception // NOSONAR propagates checked exceptions across the reflective boundary by design
    {
        Class<?> pluginClass = getClassOrThrow("com._1c.g5.v8.dt.internal.search.core.SearchCorePlugin"); //$NON-NLS-1$
        Object plugin = pluginClass.getMethod("getDefault").invoke(null); //$NON-NLS-1$
        return pluginClass.getMethod("getInjector").invoke(plugin); //$NON-NLS-1$
    }

    private static Object createRenameElementContext(MdObject targetObject) throws Exception
    {
        Class<?> contextClass = getClassOrThrow(
            "com._1c.g5.v8.dt.bsl.bm.ui.refactoring.ConfigurationObjectRenameElementContext"); //$NON-NLS-1$
        java.lang.reflect.Constructor<?> constructor = contextClass.getDeclaredConstructor(
            getClassOrThrow("org.eclipse.emf.common.util.URI"), //$NON-NLS-1$
            getClassOrThrow("org.eclipse.emf.ecore.EClass"), //$NON-NLS-1$
            getClassOrThrow("com._1c.g5.v8.bm.core.IBmObject")); //$NON-NLS-1$
        constructor.setAccessible(true); // NOSONAR reflective access is required (EDT internals, no Require-Bundle)
        return constructor.newInstance(EcoreUtil.getURI(targetObject), targetObject.eClass(), targetObject);
    }

    private static IFile getIFile(Change change)
    {
        Object modifiedElement = invokeNoArg(change, "getModifiedElement"); //$NON-NLS-1$
        IFile file = getIFileFromModifiedElement(modifiedElement);
        if (file != null)
        {
            return file;
        }
        Object affected = invokeNoArg(change, "getAffectedObjects"); //$NON-NLS-1$
        Object[] affectedObjects = affected instanceof Object[] ? (Object[]) affected : null;
        if (affectedObjects != null && affectedObjects.length == 1 && affectedObjects[0] instanceof IFile affectedFile)
        {
            return affectedFile;
        }
        return null;
    }

    private static IFile getIFileFromModifiedElement(Object modifiedElement)
    {
        if (modifiedElement == null)
        {
            return null;
        }
        Object fileObject = invokeNoArg(modifiedElement, GET_FILE);
        return fileObject instanceof IFile file ? file : null;
    }

    private static TextEdit getChangeEdit(Change change)
    {
        Object edit = invokeNoArg(change, "getEdit"); //$NON-NLS-1$
        return edit instanceof TextEdit textEdit ? textEdit : null;
    }

    private static Object invokeNoArg(Object target, String methodName)
    {
        try
        {
            java.lang.reflect.Method method = findMethod(target.getClass(), methodName, new Class<?>[0]);
            if (!method.canAccess(target))
            {
                method.setAccessible(true); // NOSONAR reflective access is required (EDT internals, no Require-Bundle)
            }
            return method.invoke(target);
        }
        catch (Exception e)
        {
            String memberName = (target == null ? "null" : target.getClass().getName()) + "." + methodName;
            if (WARNED_REFLECTION_MEMBERS.add(memberName))
            {
                Activator.logWarning("Cannot read rename match member " + memberName + "; value is unknown: " + e);
            }
            return null;
        }
    }

    private static java.lang.reflect.Method findMethod(Class<?> type, String methodName, Class<?>[] parameterTypes)
        throws NoSuchMethodException
    {
        Objects.requireNonNull(type);
        Class<?> current = type;
        while (current != null)
        {
            try
            {
                return current.getDeclaredMethod(methodName, parameterTypes);
            }
            catch (NoSuchMethodException e)
            {
                current = current.getSuperclass();
            }
        }
        for (Class<?> iface : type.getInterfaces())
        {
            try
            {
                return iface.getMethod(methodName, parameterTypes);
            }
            catch (NoSuchMethodException e)
            {
                // try next interface
            }
        }
        return type.getMethod(methodName, parameterTypes);
    }

    private static String getBslFqn(IFile file)
    {
        return fallbackBslFqn(file);
    }

    private static boolean isBslReferenceChange(Change change, String currentFqn)
    {
        if (currentFqn != null && !currentFqn.isBlank())
        {
            return true;
        }
        if (change instanceof BmObjectTextContentChange<?>)
        {
            return true;
        }
        IFile file = getIFile(change);
        return file != null && getBslFqn(file) != null;
    }

    private static boolean isFullTextSearchSourceFileChange(Change change)
    {
        return isInstanceOf(change, "com._1c.g5.v8.dt.lcore.refactoring.FullTextSearchSourceFileChange"); //$NON-NLS-1$
    }

    private static String fallbackBslFqn(IFile file)
    {
        IPath path = file.getProjectRelativePath();
        if (path == null || path.segmentCount() < 4 || !"src".equals(path.segment(0))) //$NON-NLS-1$
        {
            return null;
        }
        String topLevelFolder = path.segment(1);
        String objectName = path.segment(2);
        String topLevelType = switch (topLevelFolder)
        {
        case "CommonModules" -> "CommonModule"; //$NON-NLS-1$ //$NON-NLS-2$
        case "Catalogs" -> "Catalog"; //$NON-NLS-1$ //$NON-NLS-2$
        case "Documents" -> "Document"; //$NON-NLS-1$ //$NON-NLS-2$
        case "Enums" -> "Enum"; //$NON-NLS-1$ //$NON-NLS-2$
        case "Reports" -> "Report"; //$NON-NLS-1$ //$NON-NLS-2$
        case "DataProcessors" -> "DataProcessor"; //$NON-NLS-1$ //$NON-NLS-2$
        case "CommonForms" -> "CommonForm"; //$NON-NLS-1$ //$NON-NLS-2$
        case "CommonCommands" -> "CommonCommand"; //$NON-NLS-1$ //$NON-NLS-2$
        case "HTTPServices" -> "HTTPService"; //$NON-NLS-1$ //$NON-NLS-2$
        case "WebServices" -> "WebService"; //$NON-NLS-1$ //$NON-NLS-2$
        case "WSReferences" -> "WSReference"; //$NON-NLS-1$ //$NON-NLS-2$
        case "InformationRegisters" -> "InformationRegister"; //$NON-NLS-1$ //$NON-NLS-2$
        case "AccumulationRegisters" -> "AccumulationRegister"; //$NON-NLS-1$ //$NON-NLS-2$
        case "AccountingRegisters" -> "AccountingRegister"; //$NON-NLS-1$ //$NON-NLS-2$
        case "CalculationRegisters" -> "CalculationRegister"; //$NON-NLS-1$ //$NON-NLS-2$
        case "BusinessProcesses" -> "BusinessProcess"; //$NON-NLS-1$ //$NON-NLS-2$
        case "Tasks" -> "Task"; //$NON-NLS-1$ //$NON-NLS-2$
        default -> null;
        };
        return topLevelType != null ? topLevelType + "." + objectName : null; //$NON-NLS-1$
    }

    private static int computeLineNumber(String content, int offset)
    {
        int line = 1;
        for (int i = 0; i < offset && i < content.length(); i++)
        {
            if (content.charAt(i) == '\n')
                line++;
        }
        return line;
    }

    private static int computeColumnNumber(String content, int offset)
    {
        int normalizedOffset = Math.max(0, Math.min(offset, content.length()));
        int lastLineBreak = Math.max(content.lastIndexOf('\n', normalizedOffset - 1),
            content.lastIndexOf('\r', normalizedOffset - 1));
        return normalizedOffset - lastLineBreak;
    }

    private static String extractContext(String content, int lineNumber)
    {
        String[] lines = content.split("\n", -1); //$NON-NLS-1$
        if (lineNumber < 1 || lineNumber > lines.length)
            return null;
        int lineIdx = lineNumber - 1;
        int startIdx = Math.max(0, lineIdx - 3);
        int endIdx = Math.min(lines.length - 1, lineIdx + 3);
        StringBuilder sb = new StringBuilder();
        for (int i = startIdx; i <= endIdx; i++)
        {
            String prefix = (i == lineIdx) ? ">>>" : "   "; //$NON-NLS-1$ //$NON-NLS-2$
            sb.append(String.format("%4d: %s %s", i + 1, prefix, //$NON-NLS-1$
                lines[i].replace("\r", ""))).append('\n'); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return sb.toString();
    }

    /** Uses BSL AST (via BslModuleUtils + Xtext NodeModel) to find the method containing the given line. */
    private static String findContainingMethodAst(Module module, int lineNumber)
    {
        for (Method method : module.allMethods())
        {
            int startLine = BslModuleUtils.getStartLine(method);
            int endLine = BslModuleUtils.getEndLine(method);
            if (startLine > 0 && lineNumber >= startLine && lineNumber <= endLine)
            {
                return BslModuleUtils.buildSignature(method);
            }
        }
        return null;
    }

    /** Fallback: regex-based method search using BslModuleUtils patterns. */
    private static String findContainingMethodText(String content, int lineNumber)
    {
        String[] lines = content.split("\n", -1); //$NON-NLS-1$
        if (lineNumber < 1 || lineNumber > lines.length)
            return null;
        int lineIdx = lineNumber - 1;
        for (int i = lineIdx - 1; i >= 0; i--)
        {
            String trimmed = lines[i].trim().replace("\r", ""); //$NON-NLS-1$ //$NON-NLS-2$
            if (BslModuleUtils.METHOD_START_PATTERN.matcher(trimmed).find())
            {
                StringBuilder method = new StringBuilder();
                int k = i - 1;
                while (k >= 0 && lines[k].trim().startsWith("&")) //$NON-NLS-1$
                {
                    method.insert(0, lines[k].trim() + " "); //$NON-NLS-1$
                    k--;
                }
                method.append(trimmed);
                return method.toString();
            }
            if (BslModuleUtils.METHOD_END_PATTERN.matcher(trimmed).find())
                break;
        }
        return null;
    }



    private String performRename(IProject project, String objectFqn, String newName,
        Collection<IRefactoring> refactorings, DisableRequest disableRequest, String expectedHash,
        RenameProgress progress, String subject, Collection<IProject> planningProjects)
    {
        return performRename(project, objectFqn, newName, refactorings, disableRequest, expectedHash,
            progress, subject, planningProjects, () -> null);
    }

    private String performRename(IProject project, String objectFqn, String newName,
        Collection<IRefactoring> refactorings, DisableRequest disableRequest, String expectedHash,
        RenameProgress progress, String subject, Collection<IProject> planningProjects,
        java.util.function.Supplier<String> beforeApply)
    {
        int textOccurrencesSkipped = ReadToolExecution.readOnHost(project, "Prepare rename text policy",
            () -> applyTextOccurrencePolicy(refactorings));
        String hashError = ReadToolExecution.readOnHost(project, "Check rename preview hash",
            () -> expectedHashError(refactorings, disableRequest, expectedHash));
        if (hashError != null)
        {
            return ToolResult.error(hashError).toJson();
        }

        // Destructive-operation consent gate: authorize the requested cascade rename before its
        // final safety check and before rewriting references. Built from the refactorings
        // the tool already resolved; on ALLOW the behaviour is byte-identical, on REJECT nothing is
        // mutated. This runs inside the tool's UI-thread syncExec scope, so the dialog (when armed)
        // opens directly. Headless / env-bypass / non-ASK never block.
        // The subject is passed in rather than hardcoded: this path now also renames FORM elements,
        // and a prompt saying "metadata object" about a form field would misdescribe what is being
        // authorized (issue #381).
        ConsentPreview preview = ReadToolExecution.readOnHost(project, "Read rename consent preview",
            () -> new ConsentPreview("Rename " + subject, //$NON-NLS-1$
            "This renames '" + objectFqn + "' to '" + newName //$NON-NLS-1$ //$NON-NLS-2$
                + "' and cascades the change across the references EDT resolves for it.", //$NON-NLS-1$
            countRefactoringItems(refactorings), collectRefactoringTitles(refactorings)));
        // The tool NAME literal is intentionally inlined here (matching the frozen value in
        // DestructiveConsentGate.GATED_TOOLS, asserted by DestructiveConsentGateTest) rather than
        // read from RenameMetadataObjectTool.NAME, so this domain service in tools.rename does not
        // take a reverse dependency on the tool adapter in tools.impl.
        // Entered immediately around the gate and nowhere wider: the gate can block for as long as
        // the consent policy allows (an ASK dialog, bounded by the confirmation wait, #277/#997), and a timed-out caller
        // told "it was waiting for consent" must not in fact have been counting items.
        progress.enter(RenameProgress.Phase.AWAITING_CONSENT);
        DestructiveConsentGate.ConsentDecision consentDecision =
            DestructiveConsentGate.getInstance().requireConsent("rename_metadata_object", preview); //$NON-NLS-1$
        if (consentDecision != DestructiveConsentGate.ConsentDecision.ALLOW)
        {
            return ToolResult.error(
                DestructiveConsentGate.consentDeniedMessage(consentDecision, "rename_metadata_object")) //$NON-NLS-1$
                .toJson();
        }

        // Check the current model and saved file after consent, on the same UI call before
        // any native rename operation has been performed.
        progress.enter(RenameProgress.Phase.CHECKING_SAFETY);
        // A project no longer listed as a dependent can still have a native group in this plan.
        var applyEditors = verifyEditors.apply(project, planningProjects);
        if (applyEditors.refusal() != null)
        {
            return ToolResult.error(applyEditors.refusal()).toJson();
        }
        String guardRefusal = beforeApply.get();
        if (guardRefusal != null)
        {
            return ToolResult.error(guardRefusal).toJson();
        }

        // Past the gate the rename is authorised to rewrite the model, and from here on a caller
        // that stops waiting must be told the configuration CAN be partially renamed - the one
        // outcome it must not mistake for "nothing happened". Entered before applyDisableIndices
        // (which only flips in-memory LTK flags) deliberately: erring towards the warning costs a
        // check, erring the other way costs a silent half-renamed configuration.
        // The mutation boundary (I6): admitted atomically with the operation deadline, so a caller already told
        // that the rename timed out before this point is never followed by a rename that starts afterwards.
        ToolWaitBudget.beginMutation();
        progress.enter(RenameProgress.Phase.APPLYING);

        // Apply disableIndices by traversing items and their native changes. Malformed entries cannot
        // reach this point: the tool refuses them before the cascade starts (#401).
        DisableOutcome disableOutcome = new DisableOutcome(disableRequest);
        disableOutcome.textOccurrencesSkipped = textOccurrencesSkipped;
        if (!disableRequest.indices().isEmpty())
        {
            ReadToolExecution.readOnHost(project, "Select rename changes", () -> {
                applyDisableIndices(refactorings, disableRequest.indices(), disableOutcome); return null;
            });
        }

        List<String> performed = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        for (IRefactoring refactoring : refactorings)
        {
            try
            {
                refactoring.perform();
                performed.add(refactoring.getTitle());
            }
            catch (Exception e)
            {
                Activator.logError("Error performing rename refactoring: " + refactoring.getTitle(), e); //$NON-NLS-1$
                errors.add(refactoring.getTitle() + ": " + e.getMessage()); //$NON-NLS-1$
            }
        }
        // The apply LOOP is over - which is not the same as "every change point succeeded":
        // errors above and disableIndices both survive into the report. The phase says only that
        // nothing is left to apply.
        progress.enter(RenameProgress.Phase.APPLIED);

        return renderExecutedReport(objectFqn, newName, disableOutcome, performed, errors);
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
     * Validates the preview token before consent or any mutation. A call without indices has no index
     * handle in play, so its token is deliberately optional and is not evaluated.
     *
     * @return an actionable refusal, or {@code null} when confirm may continue
     */
    String expectedHashError(Collection<IRefactoring> refactorings, DisableRequest disableRequest,
        String expectedHash)
    {
        if (disableRequest.isEmpty())
        {
            return null;
        }
        if (expectedHash == null || expectedHash.isBlank())
        {
            return missingExpectedHashError();
        }
        List<ChangePoint> changePoints = changePointsForSignature(refactorings);
        String currentSignature = changePointSignature(changePoints);
        if (!ContentHash.matches(currentSignature, expectedHash))
        {
            return "expectedHash does not match the current ordered change-point list, so the " //$NON-NLS-1$
                + "preview is stale. Nothing was renamed. Re-read the rename_metadata_object " //$NON-NLS-1$
                + "preview and pass its new contentHash as expectedHash, because the same indices " //$NON-NLS-1$
                + "may now mean different change points."; //$NON-NLS-1$
        }
        SortedSet<Integer> unverifiableIndices = new TreeSet<>();
        for (ChangePoint changePoint : changePoints)
        {
            if (disableRequest.indices().contains(changePoint.index)
                && !hasStableIdentity(changePoint))
            {
                unverifiableIndices.add(changePoint.index);
            }
        }
        if (!unverifiableIndices.isEmpty())
        {
            String indices = formatIndexList(unverifiableIndices);
            return "disableIndices names change point indices " + indices //$NON-NLS-1$
                + ", but the preview marked them `Skippable: no` because those change points " //$NON-NLS-1$
                + "cannot be proven to be the same ones at confirm time. Nothing was renamed. " //$NON-NLS-1$
                + "Retry without indices " + indices + "; the rest of disableIndices will be " //$NON-NLS-1$ //$NON-NLS-2$
                + "skipped as asked."; //$NON-NLS-1$
        }
        return null;
    }

    /** Collects and signs the current canonical list for preview-side token creation. */
    private String changePointSignatureFor(Collection<IRefactoring> refactorings)
    {
        return changePointSignature(changePointsForSignature(refactorings));
    }

    /** Collects the neutral canonical list once for confirm-side hashing and index verification. */
    private List<ChangePoint> changePointsForSignature(Collection<IRefactoring> refactorings)
    {
        List<ChangePoint> changePoints = new ArrayList<>();
        collectChangesAndProblems(refactorings, Collections.emptyMap(), null, changePoints,
            new ArrayList<>());
        return changePoints;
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
    private static final class DisableOutcome
    {
        int textOccurrencesSkipped = -1;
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
     * Totals the refactoring items across the collection for the consent preview's count (how many
     * change groups the rename will apply). Pure; tolerant of a null {@code getItems()}.
     */
    private static int countRefactoringItems(Collection<IRefactoring> refactorings)
    {
        int total = 0;
        for (IRefactoring refactoring : refactorings)
        {
            Collection<IRefactoringItem> items = refactoring.getItems();
            if (items != null)
            {
                total += items.size();
            }
        }
        return total;
    }

    /**
     * Collects the refactoring titles for the consent preview's top-names list (each refactoring is one
     * rename group, e.g. the base configuration plus any extension). Pure; skips null/blank titles.
     */
    private static List<String> collectRefactoringTitles(Collection<IRefactoring> refactorings)
    {
        List<String> titles = new ArrayList<>();
        for (IRefactoring refactoring : refactorings)
        {
            String title = refactoring.getTitle();
            if (title != null && !title.isEmpty())
            {
                titles.add(title);
            }
        }
        return titles;
    }

    /**
     * Toggles the LTK change-tree flags for the requested {@code disableIndices} BEFORE the rename is
     * performed: walks every refactoring item, disables the matching leaf changes of the SKIPPABLE ones
     * (via {@link #applyDisableToChange}) and unchecks an optional native item this request emptied.
     * Mutates the in-memory refactoring objects' enabled/checked state only - it does NOT perform the
     * rename. Runs at the same point as before, under the same "the caller asked for indices" guard.
     * <p>
     * Records into {@code outcome} what each requested index actually did - the report states THAT,
     * not the request (#394).
     */
    private void applyDisableIndices(Collection<IRefactoring> refactorings,
        java.util.Set<Integer> disableIndices, DisableOutcome outcome)
    {
        int[] indexCounter = {0};
        for (IRefactoring refactoring : refactorings)
        {
            Collection<IRefactoringItem> items = refactoring.getItems();
            if (items == null)
                continue;
            for (IRefactoringItem item : items)
            {
                applyDisableToItem(item, disableIndices, indexCounter, outcome);
            }
        }
    }

    /**
     * Applies {@code disableIndices} to a single refactoring item, advancing {@code indexCounter} by the
     * same amount as the preview-side walk: native items disable their matching leaf changes when the item
     * is optional (and uncheck the item when this request disabled every leaf under it), while plain rename
     * items consume one index without ever being disabled.
     * <p>
     * A NON-optional native item consumes its indices exactly as before but keeps its leaves enabled: the
     * preview footer and the guide both promise that only optional change points can be skipped and that
     * "required ones are always applied", and before #393 that promise was enforced for plain items only -
     * {@link #applyDisableToChange} was reached unconditionally, so a leaf under a REQUIRED native item was
     * switched off just the same. The index is still consumed either way, because dropping it here is how
     * preview and confirm numbering drift apart (#388).
     */
    private void applyDisableToItem(IRefactoringItem item, java.util.Set<Integer> disableIndices,
        int[] indexCounter, DisableOutcome outcome)
    {
        if (item instanceof INativeChangeRefactoringItem nativeItem)
        {
            Change nativeChange = nativeItem.getNativeChange();
            if (nativeChange == null)
            {
                return;
            }
            int disabledBefore = outcome.disabledCount();
            applyDisableToChange(nativeChange, disableIndices, indexCounter, nativeItem.isOptional(), outcome);
            // Uncheck the item only when THIS request NAMED at least one skippable leaf under it. The
            // walk visits EVERY item, so an optional item whose leaves were already all disabled - or
            // whose change tree is empty, which isCompletelyDisabled() also reports as completely
            // disabled - would otherwise be unchecked by a request that never mentioned any of its
            // indices. Naming is the criterion rather than a state TRANSITION: asking to skip a leaf
            // that was already off is still asking for this item, and the caller who named every leaf
            // of an item means the item, whatever its leaves happened to be set to beforehand.
            boolean requestedHere = outcome.disabledCount() > disabledBefore;
            if (requestedHere && isCompletelyDisabled(nativeChange))
            {
                nativeItem.setChecked(false);
            }
        }
        else
        {
            // Regular rename item: it owns no leaf Change to switch off, so this branch cannot honour
            // a request for it either way. WHY it cannot differs, though, and the report must not blur
            // the two: a non-optional item is one the refactoring itself requires, while an OPTIONAL one
            // is a point only this implementation cannot switch off. Since #400 the preview prints the
            // latter as Skippable=no too, but a caller can still guess its index; calling it "mandatory"
            // would still be the report asserting something untrue about the refactoring.
            int index = indexCounter[0]++;
            if (disableIndices.contains(index))
            {
                if (item.isOptional())
                {
                    outcome.recordUnsupported(index);
                }
                else
                {
                    outcome.recordNotSkippable(index);
                }
            }
        }
    }

    /**
     * Renders the markdown report for a performed rename: the YAML front matter (counts), the
     * "Rename Completed" header, the performed-titles and error lists, and the skipped-change-points
     * note. Pure string building with no side effects; extracted verbatim from {@link #performRename}.
     */
    private static String renderExecutedReport(String objectFqn, String newName,
        DisableOutcome disableOutcome, List<String> performed, List<String> errors)
    {
        SortedSet<Integer> notSkippable = disableOutcome.notSkippableIndices();
        SortedSet<Integer> unknown = disableOutcome.unknownIndices();
        SortedSet<Integer> unsupported = disableOutcome.unsupportedIndices();
        StringBuilder sb = new StringBuilder();
        sb.append("---\n"); //$NON-NLS-1$
        sb.append("action: executed\n"); //$NON-NLS-1$
        sb.append("objectFqn: ").append(objectFqn).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("newName: ").append(newName).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("disabledCount: ").append(disableOutcome.disabledCount()).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (disableOutcome.textOccurrencesSkipped >= 0)
        {
            sb.append("textOccurrencesSkipped: ").append(disableOutcome.textOccurrencesSkipped).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!notSkippable.isEmpty())
        {
            sb.append("notSkippableIndices: ").append(formatIndexList(notSkippable)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!unknown.isEmpty())
        {
            sb.append("unknownIndices: ").append(formatIndexList(unknown)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!unsupported.isEmpty())
        {
            sb.append("unsupportedIndices: ").append(formatIndexList(unsupported)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        sb.append("performedCount: ").append(performed.size()).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("errors: ").append(errors.size()).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("---\n\n"); //$NON-NLS-1$

        sb.append("# Rename Completed: `").append(objectFqn) //$NON-NLS-1$
          .append("` → `").append(newName).append("`\n\n"); //$NON-NLS-1$ //$NON-NLS-2$

        if (!performed.isEmpty())
        {
            sb.append("## Performed\n\n"); //$NON-NLS-1$
            for (String p : performed)
            {
                sb.append("- ").append(p).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            sb.append("\n"); //$NON-NLS-1$
        }

        if (!errors.isEmpty())
        {
            sb.append("## Errors\n\n"); //$NON-NLS-1$
            for (String e : errors)
            {
                sb.append("- ").append(e).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            sb.append("\n"); //$NON-NLS-1$
        }

        if (disableOutcome.disabledCount() > 0)
        {
            sb.append("_").append(disableOutcome.disabledCount()) //$NON-NLS-1$
              .append(" change point(s) were skipped as requested._\n"); //$NON-NLS-1$
        }
        if (!notSkippable.isEmpty())
        {
            // Deliberately NOT "were applied": this is written from what the disable pass decided,
            // which happens before perform() runs, so a refactoring that then fails would make an
            // "applied" claim false while `errors` said otherwise in the same report. "Left in the
            // rename" is true either way, and `performedCount`/`errors` remain the word on outcome.
            sb.append("_Change point(s) ").append(formatIndexList(notSkippable)) //$NON-NLS-1$
              .append(" could NOT be skipped and were left in the rename:") //$NON-NLS-1$
              .append(" the refactoring deems them mandatory._\n"); //$NON-NLS-1$
        }
        if (!unsupported.isEmpty())
        {
            sb.append("_Change point(s) ").append(formatIndexList(unsupported)) //$NON-NLS-1$
              .append(" were left in the rename because THIS TOOL cannot switch them off,") //$NON-NLS-1$
              .append(" not because the refactoring requires them") //$NON-NLS-1$
              .append(" - only native change points can be skipped._\n"); //$NON-NLS-1$
        }
        if (!unknown.isEmpty())
        {
            sb.append("_Index(es) ").append(formatIndexList(unknown)) //$NON-NLS-1$
              .append(" matched no change point and were ignored") //$NON-NLS-1$
              .append(" - re-run the preview to get the current indices._\n"); //$NON-NLS-1$
        }
        // No "unparsed entries" note here, by construction: an entry that is not a change-point index
        // is refused by the tool before the cascade starts (#401), so this report cannot be reached
        // with one. A branch for it would describe a state that can no longer happen.

        return sb.toString();
    }

    /** Renders a set of change-point indices as a YAML flow sequence, e.g. {@code [1, 99]}. */
    private static String formatIndexList(SortedSet<Integer> indices)
    {
        return "[" + join(indices, String::valueOf) + "]"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The one joiner behind every "you asked for this and it produced no skip" list, so the index
     * buckets cannot drift into two shapes.
     */
    private static String join(Collection<?> values, java.util.function.Function<Object, String> render)
    {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (Object value : values)
        {
            if (!first)
            {
                sb.append(", "); //$NON-NLS-1$
            }
            sb.append(render.apply(value));
            first = false;
        }
        return sb.toString();
    }

    /**
     * Recursively walks the LTK change tree and calls setEnabled(false) on leaves whose global index is
     * in the disableIndices set - but only when the owning item is {@code skippable}; a requested index
     * under a non-skippable item is recorded and left ENABLED (#393). In production, requested leaves
     * have already passed the per-row stable-identity guard in {@link #expectedHashError}; an opaque
     * leaf is refused before this mutation path rather than being silently left enabled.
     * <p>
     * The {@code skippable} argument carries the remaining item-level decision - whether EDT marks the
     * owning item optional - because this leaf walk cannot see its owner. The index is consumed by
     * {@link #walkLeafChanges} itself, ahead of and independently of that decision, so no branch here
     * can leave the counter behind the preview's (#388).
     */
    private void applyDisableToChange(Change change, java.util.Set<Integer> disableIndices,
        int[] indexCounter, boolean skippable, DisableOutcome outcome)
    {
        walkLeafChanges(change, indexCounter, (leaf, idx) -> {
            if (!disableIndices.contains(idx))
            {
                return;
            }
            if (skippable)
            {
                leaf.setEnabled(false);
                outcome.recordDisabled(idx);
            }
            else
            {
                outcome.recordNotSkippable(idx);
            }
        });
    }

    /**
     * Walks the LTK change tree in canonical order, invoking {@code leafConsumer}
     * for every leaf (non-{@link CompositeChange}) change with its global index.
     * Composites are recursed into but never assigned an index - this walk DEFINES
     * the change-point numbering. The preview side ({@link #collectFlatChanges}) does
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
     * Returns true if all leaf changes under the given change are disabled.
     */
    private boolean isCompletelyDisabled(Change change)
    {
        if (change instanceof CompositeChange composite)
        {
            Change[] children = composite.getChildren();
            if (children == null || children.length == 0)
                return true;
            for (Change child : children)
            {
                if (!isCompletelyDisabled(child))
                    return false;
            }
            return true;
        }
        return !change.isEnabled();
    }

    /**
     * Resolves the object a rename addresses through the ONE shared resolver every other metadata
     * tool uses ({@link MetadataNodeResolver#resolveAddress}), exactly - no yo retry, as before: a top
     * object ({@code Catalog.Products}), any member its grammar has a kind token for
     * ({@code ...Attribute.X}, {@code ...TabularSection.T.Attribute.X}, {@code ...Command.C},
     * {@code ...Template.T}, {@code Enum.E.EnumValue.V}, ...), an owned form OBJECT
     * ({@code Catalog.X.Form.F}) and a subsystem by its chain. EDT's
     * {@code createMdObjectRenameRefactoring} takes any {@link MdObject} - it is what EDT's own Name
     * editor calls for every metadata object - so the kinds a rename accepts are the kinds this
     * resolver addresses, with no second list to keep in step (issue #994). An address with an odd
     * number of segments ({@code Catalog.X.Attribute}) names nothing: it never falls back to its owner.
     *
     * @param scope the resolution root (may be {@code null})
     * @param fqn the normalized FQN (may be {@code null})
     * @return the object, or {@code null} when the address names nothing in this root
     */
    static MdObject resolveTarget(MetadataScope scope, String fqn)
    {
        // An empty segment ('Catalog.X.Form.F.', 'Catalog..X') is malformed: the shared parser's split
        // drops a trailing one, so without this a cascading write would run on the shorter address.
        // A padded segment ('Subsystem. Sales ') is malformed too: the subsystem lookup trims every
        // name, so it would rename 'Sales' for an address that does not spell it - the other subsystem
        // writes refuse the same shape (SubsystemUtils.malformedSegmentError).
        if (fqn == null || hasEmptySegment(fqn) || paddedSegment(fqn) != null)
        {
            return null;
        }
        return MetadataNodeResolver.resolveAddress(scope, fqn, false);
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
            return "Object not found: " + fqn + ". " + subsystemSegment; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (hasEmptySegment(fqn))
        {
            return "Object not found: " + fqn + ". The address has an empty segment (a doubled, leading or " //$NON-NLS-1$ //$NON-NLS-2$
                + "trailing '.'); write it as 'Type.Name' or 'Type.Name.Kind.Name'."; //$NON-NLS-1$
        }
        String padded = paddedSegment(fqn);
        if (padded != null)
        {
            return "Object not found: " + fqn + ". The address has a padded segment '" + padded //$NON-NLS-1$ //$NON-NLS-2$
                + "'. A Name is matched exactly as written, so remove the whitespace around it."; //$NON-NLS-1$
        }
        return null;
    }

    /** The first segment of {@code fqn} with whitespace at either end, or {@code null}. */
    private static String paddedSegment(String fqn)
    {
        for (String part : fqn.split("\\.", -1)) //$NON-NLS-1$
        {
            if (!part.equals(part.trim()))
            {
                return part;
            }
        }
        return null;
    }

    private static boolean hasEmptySegment(String fqn)
    {
        for (String part : fqn.split("\\.", -1)) //$NON-NLS-1$
        {
            if (part.isEmpty())
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The refusal when {@code newName} is already the Name of another object the address grammar puts
     * at the same place - the target's address with its last segment replaced resolves to a different
     * object (a sibling member of the same kind, a top object of the same type, a nested subsystem of the
     * same parent, a form of the same owner), letter case ignored as 1C does - or {@code null}. EDT's
     * rename operation sets the Name without such a check, so a confirm would leave two members of one
     * name and rewrite references to an ambiguous one. A rename that only changes the letter case of the
     * target's own name is not a clash. Reads the model: call it inside a read boundary.
     *
     * @param scope the resolution root
     * @param fqn the normalized address of the target (resolved by {@link #resolveTarget})
     * @param target the resolved target
     * @param newName the requested new Name
     * @return the refusal message, or {@code null}
     */
    static String nameClashRefusal(MetadataScope scope, String fqn, MdObject target, String newName)
    {
        int dot = fqn.lastIndexOf('.');
        if (dot < 0 || newName == null)
        {
            return null;
        }
        MdObject other = resolveTarget(scope, fqn.substring(0, dot + 1) + newName);
        if (other == null || other == target)
        {
            return null;
        }
        return "Cannot rename '" + fqn + "' to '" + newName + "': '" + fqn.substring(0, dot + 1) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + other.getName() + "' already exists (names are compared ignoring letter case). Choose another " //$NON-NLS-1$
            + "name. Nothing was renamed."; //$NON-NLS-1$
    }

    /**
     * The "Object not found" refusal for an address {@link #resolveTarget} resolved to nothing. It
     * states the accepted shapes; for an address with an odd number of segments it says so, and when
     * the OWNER of a member address exists it names the member kinds that owner really has, so a
     * caller can tell a misspelled kind from a missing member. Reads the model: call it inside the
     * read boundary the resolution ran in.
     *
     * @param scope the resolution root (may be {@code null})
     * @param fqn the normalized FQN that resolved to nothing (not {@code null})
     * @return the message, never {@code null}
     */
    static String notFoundMessage(MetadataScope scope, String fqn)
    {
        String malformed = malformedAddressRefusal(fqn);
        if (malformed != null)
        {
            return malformed;
        }
        if (SubsystemUtils.parseSubsystemPath(fqn) != null)
        {
            // A subsystem chain is no containment path: its "owner" has no member kinds to name.
            return "Object not found: " + fqn + ". " + SubsystemUtils.addressingHint() + "."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        StringBuilder sb = new StringBuilder("Object not found: ").append(fqn).append(". ") //$NON-NLS-1$ //$NON-NLS-2$
            .append("Check the FQN format: 'Type.Name' for a top object (e.g. 'Catalog.Products'), ") //$NON-NLS-1$
            .append("'Type.Name.Kind.Name' for a member (e.g. 'Document.Order.Attribute.Amount', ") //$NON-NLS-1$
            .append("'DataProcessor.Import.Command.Open', 'Catalog.Products.Form.ItemForm', ") //$NON-NLS-1$
            .append("'Catalog.Products.Template.Label', 'Enum.Status.EnumValue.Open'). ") //$NON-NLS-1$
            .append("A managed-form ELEMENT is addressed through its form instead: ") //$NON-NLS-1$
            .append("'Type.Object.Form.FormName.<Kind>.Name' or 'CommonForm.FormName.<Kind>.Name', ") //$NON-NLS-1$
            .append("Kind = Attribute / Command / Parameter / Field / Button / Group / Decoration / Table ") //$NON-NLS-1$
            .append("(an attribute column as '...Attribute.AttrName.Column.ColName' or ") //$NON-NLS-1$
            .append("'...Attribute.AttrName.Column.TabularSection.ColName')."); //$NON-NLS-1$
        String[] parts = fqn.split("\\."); //$NON-NLS-1$
        if (parts.length > 2 && !MetadataNodeResolver.isValidArity(parts.length))
        {
            sb.append(" The address has an odd number of segments: every kind token ('") //$NON-NLS-1$
                .append(parts[parts.length - 1])
                .append("') must be followed by a name."); //$NON-NLS-1$
            return sb.toString();
        }
        if (parts.length >= 4)
        {
            String ownerFqn = String.join(".", java.util.Arrays.copyOf(parts, parts.length - 2)); //$NON-NLS-1$
            MdObject owner = resolveTarget(scope, ownerFqn);
            if (owner != null)
            {
                List<String> kinds = new ArrayList<>(MetadataNodeResolver.childKindsFor(owner));
                if (parts.length == 4 && owner.eClass().getEStructuralFeature("forms") != null) //$NON-NLS-1$
                {
                    kinds.add("Form"); //$NON-NLS-1$
                }
                sb.append(" '").append(ownerFqn).append("' exists; its member kinds: ") //$NON-NLS-1$ //$NON-NLS-2$
                    .append(kinds.isEmpty() ? "none" : String.join(", ", kinds)) //$NON-NLS-1$ //$NON-NLS-2$
                    .append(". List its members with get_metadata_details on '").append(ownerFqn) //$NON-NLS-1$
                    .append("'."); //$NON-NLS-1$
            }
        }
        return sb.toString();
    }

    /**
     * Every non-null field value of an object, superclasses included. Used to gather a
     * platform collaborator POOL without naming the fields: EDT injects them, and which ones exist
     * varies by build.
     */
    private static List<Object> reflectiveFieldValues(Object target)
    {
        List<Object> values = new ArrayList<>();
        Class<?> type = target == null ? null : target.getClass();
        while (type != null && type != Object.class)
        {
            for (java.lang.reflect.Field field : type.getDeclaredFields())
            {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers()))
                {
                    continue;
                }
                try
                {
                    field.setAccessible(true); // NOSONAR reflective access is required (EDT internals)
                    Object value = field.get(target);
                    if (value != null)
                    {
                        values.add(value);
                    }
                }
                catch (Exception e) // NOSONAR an inaccessible field simply is not a collaborator
                {
                    // skip it and read the next field
                }
            }
            type = type.getSuperclass();
        }
        return values;
    }

    /**
     * Builds a {@code TextSearcher} by binding constructor parameters BY TYPE from a pool of
     * collaborators, rather than by pinning one positional signature.
     * <p>
     * The constructor is not stable across EDT builds - {@code search.core} 13.0.0 declares seven
     * parameters, 14.0.0 the same seven plus a trailing {@code IDerivedDataManagerProvider}, and the
     * eight-parameter shape this code once pinned (a {@code boolean} second) matches neither - and
     * we compile against the target platform while running on the user's EDT, so neither a typed
     * call nor a fixed reflective signature is safe. Widest satisfiable constructor wins; the search
     * string fills the sole {@link String} parameter and a {@code boolean} defaults to false.
     *
     * @param textSearcherClass the resolved {@code TextSearcher} class
     * @param searchString the text to search for
     * @param collaborators candidate argument values, tried by assignability
     * @return the constructed searcher
     * @throws ReflectiveOperationException when no constructor can be satisfied - a real failure
     *             that must surface, never a silent fallback to "no matches"
     */
    private static Object newTextSearcher(Class<?> textSearcherClass, String searchString,
        List<Object> collaborators) throws ReflectiveOperationException
    {
        java.lang.reflect.Constructor<?>[] candidates = textSearcherClass.getConstructors();
        java.util.Arrays.sort(candidates,
            (left, right) -> right.getParameterCount() - left.getParameterCount());
        StringBuilder rejected = new StringBuilder();
        for (java.lang.reflect.Constructor<?> candidate : candidates)
        {
            Object[] args = bindByType(candidate.getParameterTypes(), searchString, collaborators);
            if (args != null)
            {
                return candidate.newInstance(args);
            }
            rejected.append(rejected.length() == 0 ? "" : ", ").append(candidate.getParameterCount())
                .append(" params");
        }
        throw new NoSuchMethodException("No TextSearcher constructor could be satisfied from the "
            + collaborators.size() + " collaborators EDT exposed (tried: " + rejected
            + "). The platform signature changed again - re-read it from the running EDT's "
            + "com._1c.g5.v8.dt.search.core jar, not from decompiled sources of another build.");
    }

    /** Arguments for one constructor, or {@code null} when a parameter cannot be satisfied. */
    private static Object[] bindByType(Class<?>[] parameterTypes, String searchString,
        List<Object> collaborators)
    {
        Object[] args = new Object[parameterTypes.length];
        boolean stringUsed = false;
        for (int i = 0; i < parameterTypes.length; i++)
        {
            Class<?> parameterType = parameterTypes[i];
            if (!stringUsed && parameterType == String.class)
            {
                args[i] = searchString;
                stringUsed = true;
                continue;
            }
            if (parameterType == boolean.class || parameterType == Boolean.class)
            {
                args[i] = Boolean.FALSE;
                continue;
            }
            Object match = null;
            for (Object candidate : collaborators)
            {
                if (parameterType.isInstance(candidate))
                {
                    match = candidate;
                    break;
                }
            }
            if (match == null)
            {
                return null;
            }
            args[i] = match;
        }
        return stringUsed ? args : null;
    }
}
