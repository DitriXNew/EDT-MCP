/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.resource.IReferenceDescription;
import org.eclipse.xtext.resource.IResourceServiceProvider;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.bm.core.IBmCrossReference;
import com._1c.g5.v8.bm.core.IBmEngine;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.AbstractBmTask;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.bm.xtext.IResourceDescriptionRepository;
import com._1c.g5.v8.dt.common.StringUtils;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.mcore.Field;
import com._1c.g5.v8.dt.mcore.FieldSource;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.NamedElement;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.md.PredefinedItemUtil;
import com._1c.g5.v8.dt.md.extension.adopt.IModelObjectAdopter;
import com._1c.g5.v8.dt.metadata.mdclass.BasicRegister;
import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.EventSubscription;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.PredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.ScheduledJob;
import com._1c.g5.v8.dt.metadata.mdclass.util.MdClassUtil;
import com._1c.g5.v8.dt.metadata.mdtype.MdTypes;
import com._1c.g5.v8.dt.rights.model.ObjectRight;
import com._1c.g5.v8.dt.rights.model.ObjectRights;
import com._1c.g5.v8.dt.rights.model.RightValue;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.ProjectState;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.SearchDependenciesResult;

/**
 * Domain service that finds all references to a metadata object.
 * Returns all places where the object is used: in other metadata objects and BSL code.
 */
public class MetadataReferenceService
{
    private static final String SRC = "/src/"; //$NON-NLS-1$
    private static final String LINE_NOT_RESOLVED = "line not resolved"; //$NON-NLS-1$
    private static final String UNKNOWN = "<unknown>"; //$NON-NLS-1$
    private static final String BSL_MODULES = "BSL modules"; //$NON-NLS-1$
    /** The most source types a subscription row names before it counts the rest. */
    private static final int MAX_SOURCE_TYPES = 5;

    /** Which part of the references a {@code find_references} search looks for. */
    public enum Scope
    {
        ALL("all"), //$NON-NLS-1$
        /** The metadata steps only: the code index is not searched. */
        METADATA("metadata"), //$NON-NLS-1$
        /** The code index only. */
        CODE("code"); //$NON-NLS-1$

        private final String value;

        Scope(String value)
        {
            this.value = value;
        }

        public String value()
        {
            return value;
        }

        /** @return the scope of that value, {@link #ALL} for an absent one, {@code null} for an unknown one */
        public static Scope of(String value)
        {
            if (value == null || value.isBlank())
            {
                return ALL;
            }
            for (Scope scope : values())
            {
                if (scope.value.equals(value))
                {
                    return scope;
                }
            }
            return null;
        }
    }

    /** What one search has found so far; the search writes it, any thread may read it. */
    public static final class Progress
    {
        private Consumer<String> stages = stage -> { };
        /** Set once the target is resolved. */
        volatile ReferenceCollector collector;

        /** The search calls {@code listener} with each stage as it begins; set before the search starts. */
        public void onStage(Consumer<String> listener)
        {
            stages = listener;
        }

        /**
         * @param objectFqn the object as the call names it
         * @param runningNote says that the search still runs and how to get its answer
         * @return the report of the references found so far; it never claims a total
         */
        public String report(String objectFqn, String runningNote)
        {
            ReferenceCollector current = collector;
            List<ReferenceInfo> found = current == null ? List.of() : current.foundSoFar();
            return renderReport(MetadataTypeUtils.normalizeFqn(objectFqn), found,
                "**References found so far:** " + found.size(), runningNote, //$NON-NLS-1$
                "No references found yet.\n", false); //$NON-NLS-1$
        }
    }

    /**
     * Finds the references to the metadata object identified by {@code objectFqn}, within {@code
     * bound}: the search stops one reference past {@link ReferenceSearchBound#limit()}, when the time
     * budget runs out or when it is cancelled, and the report then says so instead of claiming a total
     * (issue #931). The metadata steps run in one read of the model; the index walk holds none, so a long
     * search does not keep the model's writers waiting.
     *
     * @param indexPending whether modules written lately may be missing from the BSL index; the report says so
     * @param progress takes the stages and the references found so far
     */
    public String findReferences(String projectName, String objectFqn, ReferenceSearchBound bound, Scope scope,
        boolean indexPending, Progress progress)
    {
        // Normalize Russian metadata type names: "Справочник.Номенклатура" -> "Catalog.Номенклатура"
        objectFqn = MetadataTypeUtils.normalizeFqn(objectFqn);

        // Resolve the project and its configuration
        ProjectContext.ConfigurationResult resolved = ProjectContext.resolveConfiguration(projectName);
        if (!resolved.ok())
        {
            return resolved.errorJson();
        }
        IProject project = resolved.project();
        Configuration config = resolved.configuration();

        // Get BM model manager
        IBmModelManager bmModelManager = EdtAccess.projects().getBmModelManager();
        if (bmModelManager == null)
        {
            return ToolResult.error("BM model manager not available").toJson(); //$NON-NLS-1$
        }

        IBmModel bmModel = BmModelResolver.resolve(project, bmModelManager).getModel();
        if (bmModel == null)
        {
            return ToolResult.error("BM model not available for project: " + projectName).toJson(); //$NON-NLS-1$
        }

        ResolvedTarget resolvedTarget;
        try
        {
            resolvedTarget = resolveTarget(bmModel, project, config, objectFqn, bound);
        }
        catch (Exception e)
        {
            Log.error("Error resolving the reference target " + objectFqn, e); //$NON-NLS-1$
            return ToolResult.error("Error executing search: " + e.getMessage()).toJson(); //$NON-NLS-1$
        }
        if (resolvedTarget == null)
        {
            return ToolResult.error(notFoundMessage(objectFqn)).toJson();
        }
        MdObject targetObject = resolvedTarget.object();
        ReferenceCollector collector = resolvedTarget.collector();
        collector.scope = scope;
        collector.indexPending = indexPending;
        collector.codeAfterRead = true;
        collector.stages = progress.stages;
        if (resolvedTarget.baseMissing())
        {
            collector.bslTargetFailure = "EDT names no open base project for extension '" + projectName //$NON-NLS-1$
                + "', so callers in the base configuration were not searched"; //$NON-NLS-1$
        }
        progress.collector = collector;
        try
        {
            IProject baseProject = scope == Scope.METADATA ? null : resolvedTarget.base();
            IBmModel baseModel = baseProject == null ? null
                : BmModelResolver.resolve(baseProject, bmModelManager).getModel();
            collector.bslFromBase = baseModel != null;
            // Execute as BM task
            bmModel.executeReadonlyTask(collector, true);
            if (baseModel != null)
            {
                // After the extension's collection: the base object's callers live in the base scope.
                searchBaseOfAdoptedCopy(bmModel, baseProject, baseModel, ExtensionServices.modelObjectAdopter(),
                    targetObject, collector::collectBslReferencesFromBase);
            }
            collector.searchCode();
        }
        catch (Exception e)
        {
            collector.recordFailure("Error executing BM task", e); //$NON-NLS-1$
            if (!bound.isCancelled())
            {
                return ToolResult.error("Error executing search: " + e.getMessage()).toJson(); //$NON-NLS-1$
            }
        }

        // Format output
        return formatOutput(objectFqn, collector);
    }

    /**
     * Runs the SAME reference-collection engine {@link #findReferences} uses (the {@code
     * find_references} backbone), generalized to any {@link IBmObject} - not just a top {@link
     * MdObject} - so a caller can reuse the exact metadata+BSL scan for a NON-top object (e.g. a
     * {@code PredefinedItem}, a plain EMF containment on its owner Catalog/ChartOfCharacteristicTypes,
     * not a top object itself - issue #293). When {@code target} is an {@link MdObject} the same
     * indexed collection steps run as for a top object;
     * for anything else only the two collectors that make sense for a non-MdObject target run: back
     * references ({@link IBmEngine#getBackReferences}) and BSL code references (the Xtext {@link
     * BslReferenceSearch.Finder} scan) - the produced-types / predefined-items / field collectors all key off
     * MdObject-specific accessors ({@link MdClassUtil#getProducedTypes}, {@link FieldSource}, {@link
     * PredefinedItemUtil#getItems}) that simply do not apply to a non-MdObject target.
     * <p>
     * Unlike {@link #findReferences}, this method does NOT open its own BM transaction: the collector
     * never actually reads from the {@code IBmTransaction} it would be handed (only from {@link
     * IBmModel#getEngine()}), so it is safe - and, for delete_metadata's predefined-item check,
     * necessary - to call this from WITHIN an already-open transaction on {@code bmModel} (the caller
     * re-fetches its own objects by BM id inside that transaction first, then scans from there).
     *
     * @param bmModel the BM model (already open in the caller's own transaction)
     * @param target the object to find references TO (a top {@link MdObject}, or any other {@link
     *     IBmObject} such as a {@code PredefinedItem})
     * @param limit result-size hint, same semantics as {@link #findReferences}'s {@code limit}
     * @return the collected references (never {@code null}, may be empty); see {@link ReferenceInfo}
     *     for the shape (including the raw {@code sourceObject} a caller may need to inspect further)
     */
    public List<ReferenceInfo> collectReferencesForObject(IBmModel bmModel, IBmObject target, int limit)
    {
        // Without an owning project the BSL helper deliberately falls back to the complete workspace
        // index. Keep this compatibility entry point complete.
        ReferenceCollector collector = new ReferenceCollector(null, bmModel, target, limit);
        collector.collect();
        return collector.getAllReferences();
    }

    /**
     * Same collection engine as {@link #collectReferencesForObject}, but ALSO reports whether the BSL
     * code-reference scan (the 5th collection step, {@code collectBslReferences}) ran to completion -
     * see {@link ReferenceScanResult}. {@code find_references} itself stays best-effort: an unavailable
     * Xtext resource-service-provider / {@link BslReferenceSearch.Finder}, or a scoped/fallback finder-call
     * exception, is caught and logged, and the (possibly incomplete) result is still returned - correct
     * for a diagnostic tool. A DESTRUCTIVE caller cannot accept that silently: delete_metadata's
     * predefined-item incoming-reference check must fail CLOSED (block unless {@code force=true}) when
     * the BSL scan could not be consulted, since a missed BSL-only reference would otherwise be treated
     * as "genuinely zero references" and the delete would proceed unverified. This compatibility
     * overload has no owning project, so its source scan uses the complete workspace fallback. For an
     * {@link MdObject} or {@link PredefinedItem}, however, it cannot discover adopted-extension
     * counterparts without that project and therefore reports the strict scan incomplete; the
     * project-aware overload below is required when that completeness signal protects a mutation.
     *
     * @param bmModel the BM model (already open in the caller's own transaction)
     * @param target the object to find references TO
     * @param limit result-size hint, same semantics as {@link #collectReferencesForObject}
     * @return the collected references plus whether the BSL step completed (never {@code null})
     */
    public ReferenceScanResult collectReferencesForObjectStrict(IBmModel bmModel, IBmObject target, int limit)
    {
        // No target project means the source-scope optimization cannot be proven safe. The collector
        // runs the complete workspace fallback; MdObject/PredefinedItem adopted-target augmentation
        // remains undeterminable and is reflected in ReferenceScanResult.complete.
        return collectReferencesForObjectStrict(null, bmModel, target, limit);
    }

    /**
     * Project-aware strict scan. An undeterminable scoped source set NEVER becomes a partial scan: the
     * BSL step falls back to {@link BslReferenceSearch.Finder#findAllReferences}, so a successful fallback still
     * yields {@link ReferenceScanResult#complete}={@code true}. This preserves {@code delete_metadata}'s
     * fail-closed predefined-item guard: omitting an extension reference, if one exists, could otherwise
     * be reported as "no references" and allow a delete that leaves a dangling use. An unavailable
     * finder, a scoped/fallback finder call that throws, or an adopted-target lookup that could not be
     * completed makes the BSL scan incomplete.
     *
     * @param project the project that owns {@code target}
     * @param bmModel the BM model (already open in the caller's own transaction)
     * @param target the object to find references TO
     * @param limit result-size hint, same semantics as {@link #collectReferencesForObject}
     * @return the collected references plus whether the BSL step completed (never {@code null})
     */
    public ReferenceScanResult collectReferencesForObjectStrict(IProject project, IBmModel bmModel,
        IBmObject target, int limit)
    {
        ReferenceCollector collector = new ReferenceCollector(project, bmModel, target, limit);
        collector.collect();
        return strictResult(collector);
    }

    /** A strict scan that filled its retention cap may have dropped BSL rows: it is not complete. */
    static ReferenceScanResult strictResult(ReferenceCollector collector)
    {
        return new ReferenceScanResult(collector.getAllReferences(),
            collector.isBslScanComplete() && !collector.isTruncated(), collector.skippedChecks);
    }

    /**
     * The target, its collector and the base project of an adopted copy, all read in one model read.
     *
     * @param baseMissing whether the target is an adopted copy whose extension has no usable base project
     */
    record ResolvedTarget(MdObject object, ReferenceCollector collector, IProject base, boolean baseMissing)
    {
    }

    /**
     * Finds the target and reads what the search needs of it inside one read of the target's model: the
     * windowed path holds none. {@code null} when no object has that FQN.
     */
    static ResolvedTarget resolveTarget(IBmModel model, IProject project, Configuration config, String fqn,
        ReferenceSearchBound bound)
    {
        return BmTransactions.read(model, "Resolve the reference target " + fqn, (tx, monitor) -> { //$NON-NLS-1$
            MdObject target = findMdObjectByFqn(config, fqn);
            if (target == null)
            {
                return null;
            }
            IProject base = adoptedCopyBase(project, target);
            return new ResolvedTarget(target,
                new ReferenceCollector(project, model, (IBmObject)target, bound.limit(), bound, config), base,
                base == null && isAdoptedCopy(project, target));
        });
    }

    /**
     * {@link #searchBaseOfAdoptedCopy(IProject, IBmModel, IModelObjectAdopter, MdObject, BiConsumer)} inside a read
     * of the copy's own model: EDT's adopter reads the copy. The base read nests inside it, the order the adopted
     * property router's base recheck uses.
     */
    static void searchBaseOfAdoptedCopy(IBmModel copyModel, IProject baseProject, IBmModel baseModel,
        IModelObjectAdopter adopter, MdObject adopted, BiConsumer<IProject, IBmObject> pass)
    {
        BmTransactions.read(copyModel, "Read the base of an adopted copy", (tx, monitor) -> { //$NON-NLS-1$
            searchBaseOfAdoptedCopy(baseProject, baseModel, adopter, adopted, pass);
            return null;
        });
    }

    /**
     * Runs {@code pass} on the base object EDT links the adopted copy to (its UUID link, not its name, which
     * the copy may have changed), inside a read of the base model; a {@code null} object when EDT finds none.
     */
    static void searchBaseOfAdoptedCopy(IProject baseProject, IBmModel baseModel, IModelObjectAdopter adopter,
        MdObject adopted, BiConsumer<IProject, IBmObject> pass)
    {
        if (adopter == null)
        {
            pass.accept(baseProject, null);
            return;
        }
        AdoptedPropertyRouter.BaseValue<Boolean> found = AdoptedBaseReads.readBaseValue(baseModel, adopter, adopted,
            base -> {
                pass.accept(baseProject, base instanceof IBmObject bm ? bm : null);
                return Boolean.TRUE;
            });
        if (found.status() != AdoptedPropertyRouter.BaseRead.Status.FOUND)
        {
            pass.accept(baseProject, null);
        }
    }

    /**
     * The base project of an extension's ADOPTED object, whose BSL callers are searched from there;
     * {@code null} for any other object or when the base is not wired.
     * Call inside a read of the target's model ({@link #resolveTarget}).
     */
    static IProject adoptedCopyBase(IProject project, MdObject target)
    {
        if (!isAdoptedCopy(project, target))
        {
            return null;
        }
        IProject base = ExtensionOriginUtils.resolveBaseProject(project);
        return base == null || base.equals(project) ? null : base;
    }

    private static boolean isAdoptedCopy(IProject project, MdObject target)
    {
        return target.getObjectBelonging() == ObjectBelonging.ADOPTED
            && ExtensionOriginUtils.isExtensionProject(project);
    }

    /**
     * Finds MdObject by FQN in configuration.
     * Delegates to {@link MetadataTypeUtils} which supports English, Russian,
     * singular and plural forms.
     */
    /** Why {@code objectFqn} resolved to no top-level object: its type token, a sub-object address, or a missing object. */
    static String notFoundMessage(String objectFqn)
    {
        String unknownType = MetadataTypeUtils.unknownTypeTokenReason(objectFqn);
        if (unknownType != null)
        {
            return "Cannot resolve objectFqn '" + objectFqn + "'. " + unknownType + "."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        if (objectFqn.split("\\.").length > 2) //$NON-NLS-1$ // NOSONAR objectFqn is never null (a required argument)
        {
            return "Object not found: " + objectFqn + ". " //$NON-NLS-1$ //$NON-NLS-2$
                + "find_references only supports top-level metadata objects " //$NON-NLS-1$
                + "(e.g. 'Catalog.DataAreas', 'Document.SalesOrder', 'CommonModule.Saas'). " //$NON-NLS-1$
                + "Sub-objects such as attributes, forms, commands and tabular sections " //$NON-NLS-1$
                + "are not supported (e.g. 'Catalog.DataAreas.Attribute.DataAreaStatus' is invalid)."; //$NON-NLS-1$
        }
        return "Object not found: " + objectFqn; //$NON-NLS-1$
    }

    private static MdObject findMdObjectByFqn(Configuration config, String fqn)
    {
        if (fqn == null || fqn.isEmpty())
        {
            return null;
        }

        String[] parts = fqn.split("\\.", 2); //$NON-NLS-1$
        if (parts.length < 2)
        {
            return null;
        }

        return MetadataTypeUtils.findObject(config, parts[0], parts[1]);
    }

    /**
     * Formats output as markdown - sorted list similar to EDT. The scan-gap note follows the BSL step's
     * actual outcome: the specific text when the step captured a not-ready or undetermined search
     * scope, otherwise the generic text whenever the step ended incomplete for any other reason.
     * Package-visible so a headless test can drive the production rendering from a collector.
     */
    static String formatOutput(String objectFqn, ReferenceCollector collector)
    {
        if (collector.bound.isCancelled())
        {
            // The interrupt of a cancellation can end the walk before the next poll of the bound.
            collector.bound.shouldStop(collector.collected());
        }
        String note = incompleteScanNote(objectFqn, collector.bslScanGap);
        if (collector.bslTargetFailure != null)
        {
            String targetNote = "**Scan incomplete:** BSL targets for " + objectFqn //$NON-NLS-1$
                + " could not be fully resolved (" + collector.bslTargetFailure //$NON-NLS-1$
                + "). Known references are retained; retry after the project is ready " //$NON-NLS-1$
                + "and inspect the EDT log."; //$NON-NLS-1$
            note = note == null ? targetNote : note + "\n\n" + targetNote; //$NON-NLS-1$
        }
        String checksNote = skippedChecksScanNote(objectFqn, collector.skippedChecks);
        if (checksNote != null)
        {
            note = note == null ? checksNote : note + "\n\n" + checksNote; //$NON-NLS-1$
        }
        if (collector.indexPending)
        {
            String buildNote = pendingBuildScanNote(objectFqn);
            note = note == null ? buildNote : note + "\n\n" + buildNote; //$NON-NLS-1$
        }
        if (note == null && collector.bslScanIncompleteForReport)
        {
            note = genericIncompleteScanNote(objectFqn);
        }
        String adoption = adoptionNote(objectFqn, collector.sourceProject == null ? null
            : collector.sourceProject.getName(), collector.adoptedFromBase, collector.adopters);
        if (adoption != null)
        {
            note = note == null ? adoption : note + "\n\n" + adoption; //$NON-NLS-1$
        }
        return formatReferences(objectFqn, collector, note) + typeSetSubscriptionsSection(
            collector.typeSetSubscriptions, collector.sourceProject == null ? null : collector.sourceProject.getName());
    }

    private static String formatReferences(String objectFqn, ReferenceCollector collector, String note)
    {
        ReferenceSearchBound bound = collector.bound;
        List<ReferenceInfo> refs = collector.getAllReferences();
        boolean cancelled = bound.stopReason() == ReferenceSearchBound.StopReason.CANCELLED;
        String notes = joinNotes(
            collector.linesMissing && !cancelled ? unresolvedLinesNote(bound.budgetMillis(), collector.linesUnreadable)
                : null,
            joinNotes(scopeNote(collector.scope), note));
        boolean codeSearched = collector.scope != Scope.METADATA;
        if (bound.stopReason() == ReferenceSearchBound.StopReason.LIMIT)
        {
            // The reference past the limit was collected only to prove that more exist.
            return renderStoppedReport(objectFqn, refs.subList(0, Math.min(refs.size(), bound.limit())),
                limitCountNotice(bound.limit()), limitStopNote(bound.limit()), notes, codeSearched);
        }
        if (cancelled)
        {
            return renderStoppedReport(objectFqn, refs, "", cancelStopNote(collector.linesMissing), notes, //$NON-NLS-1$
                codeSearched);
        }
        if (bound.stopReason() == ReferenceSearchBound.StopReason.TIME_BUDGET)
        {
            return renderStoppedReport(objectFqn, refs, "", //$NON-NLS-1$
                timeBudgetStopNote(bound.budgetMillis(), refs.size()), notes, codeSearched);
        }
        if (collector.linesMissing)
        {
            // A module without lines is one row however many references it holds, so the rows are no total.
            return renderStoppedReport(objectFqn, refs, "", null, notes, codeSearched); //$NON-NLS-1$
        }
        return switch (collector.scope)
        {
            case ALL -> renderReport(objectFqn, refs, notes);
            case METADATA -> renderReport(objectFqn, refs, "**Metadata references found:** " + refs.size(), notes, //$NON-NLS-1$
                "No metadata references found; BSL code was not searched.\n", false); //$NON-NLS-1$
            case CODE -> renderReport(objectFqn, refs, "**Code references found:** " + refs.size(), notes, //$NON-NLS-1$
                "No code references found; metadata was not searched.\n", true); //$NON-NLS-1$
        };
    }

    private static String joinNotes(String first, String second)
    {
        if (first == null || second == null)
        {
            return first == null ? second : first;
        }
        return first + "\n\n" + second; //$NON-NLS-1$
    }

    /** Says what a narrowed search left out; {@code null} for a full one. */
    static String scopeNote(Scope scope)
    {
        if (scope == Scope.ALL)
        {
            return null;
        }
        return "**Partial search:** scope=" + scope.value() + ", so " //$NON-NLS-1$ //$NON-NLS-2$
            + (scope == Scope.METADATA ? "BSL code was" : "metadata objects and event subscriptions were") //$NON-NLS-1$ //$NON-NLS-2$
            + " not searched and other references may exist. Use scope=all before renaming or deleting the object."; //$NON-NLS-1$
    }

    /** The code search found these modules, but not all their lines; {@code unreadable} when time was not the reason. */
    static String unresolvedLinesNote(long budgetMillis, boolean unreadable)
    {
        return "**Lines not resolved:** " + (unreadable //$NON-NLS-1$
            ? "not every line could be read (a read that failed is in the EDT log)" //$NON-NLS-1$
            : "the " + budgetText(budgetMillis) + " time budget ran out before every line was read") //$NON-NLS-1$ //$NON-NLS-2$
            + ". A module marked '" + LINE_NOT_RESOLVED + "' refers to the object, possibly more than once, " //$NON-NLS-1$ //$NON-NLS-2$
            + "so the number of references is unknown."; //$NON-NLS-1$
    }

    /** The paragraph of a cancelled search; {@code linesMissing} when it left modules without their lines. */
    static String cancelStopNote(boolean linesMissing)
    {
        return "**Search stopped early:** it was cancelled, so more references may exist and the total is unknown." //$NON-NLS-1$
            + (linesMissing ? " A module marked '" + LINE_NOT_RESOLVED + "' refers to the object, possibly more " //$NON-NLS-1$ //$NON-NLS-2$
                + "than once." : ""); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String budgetText(long budgetMillis)
    {
        return budgetMillis >= 1000 ? (budgetMillis / 1000) + " s" : budgetMillis + " ms"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The section on event subscriptions that fire for the object without naming it, kept apart from the
     * references; empty when there is nothing to say.
     */
    static String typeSetSubscriptionsSection(TypeSetSubscriptions.Result result, String projectName)
    {
        if (result.subscriptions().isEmpty() && result.complete())
        {
            return ""; //$NON-NLS-1$
        }
        StringBuilder sb = new StringBuilder("\n### Event subscriptions that cover this object by a type set\n\n") //$NON-NLS-1$
            .append("Not references and not counted above: the source holds a type set that includes this object, ") //$NON-NLS-1$
            .append("not the object itself. The subscription fires for this object, and renaming or deleting ") //$NON-NLS-1$
            .append("the object does not break it. Only subscriptions of project ").append(projectName) //$NON-NLS-1$
            .append(" are checked.\n"); //$NON-NLS-1$
        if (!result.complete())
        {
            sb.append("\n**List incomplete:** the search stopped early or a source could not be read, so more ") //$NON-NLS-1$
                .append("subscriptions may cover this object.\n"); //$NON-NLS-1$
        }
        if (!result.subscriptions().isEmpty())
        {
            sb.append('\n');
        }
        for (TypeSetSubscriptions.Covering subscription : result.subscriptions())
        {
            sb.append("- EventSubscription.").append(subscription.name()) //$NON-NLS-1$
                .append(" - source ").append(String.join(", ", subscription.typeSets())) //$NON-NLS-1$ //$NON-NLS-2$
                .append(eventAndHandler(" - ", subscription.event(), subscription.handler())).append('\n');
        }
        return sb.toString();
    }

    private static String eventAndHandler(String separator, String event, String handler)
    {
        return separator + "event " + orNotSet(event) + separator + "handler " + orNotSet(handler);
    }

    private static String orNotSet(String value)
    {
        return value == null || value.isBlank() ? "(not set)" : value; //$NON-NLS-1$
    }

    /**
     * What a subscription bound to the searched module does: the handler method, the event and the source
     * types, at most {@link #MAX_SOURCE_TYPES} of them. Appended after the row's {@code Handler} feature.
     */
    static String handlerDetail(String method, EventSubscription subscription)
    {
        return ": " + method + "; event " + orNotSet(subscription.getEvent()) //$NON-NLS-1$ //$NON-NLS-2$
            + "; source " + sourceText(subscription); //$NON-NLS-1$
    }

    /**
     * The two string-valued metadata bindings to a common module, invisible to BM back references.
     * Call inside the owning configuration's read transaction. Check the caller's limit or readiness
     * before reading each owner, even when its value would not match. The owner must stay in the transaction.
     */
    public static void visitMethodBindings(Configuration configuration, String moduleName,
        Predicate<MdObject> stopBefore, BiConsumer<MdObject, String> visit)
    {
        for (EventSubscription subscription : configuration.getEventSubscriptions())
        {
            if (stopBefore.test(subscription))
            {
                return;
            }
            visitMethodBinding(moduleName, subscription, subscription.getHandler(), visit);
        }
        for (ScheduledJob job : configuration.getScheduledJobs())
        {
            if (stopBefore.test(job))
            {
                return;
            }
            visitMethodBinding(moduleName, job, job.getMethodName(), visit);
        }
    }

    private static void visitMethodBinding(String moduleName, MdObject owner, String value,
        BiConsumer<MdObject, String> visit)
    {
        if (value == null || value.isBlank())
        {
            return;
        }
        var parsed = MethodReferenceValidator.parse(value, "method", //$NON-NLS-1$
            "'CommonModule.Module.Method'", "CommonModule.Calc.Handle"); //$NON-NLS-1$ //$NON-NLS-2$
        if (parsed.error == null && !parsed.methodName.isBlank() && parsed.moduleName.equalsIgnoreCase(moduleName))
        {
            visit.accept(owner, parsed.methodName);
        }
    }

    private static String sourceText(EventSubscription subscription)
    {
        List<String> names;
        try
        {
            names = TypeSetSubscriptions.sourceTypeNames(subscription);
        }
        catch (RuntimeException e)
        {
            Log.warning("Cannot read the source of event subscription " + subscription.getName(), e); //$NON-NLS-1$
            return "(not read)"; //$NON-NLS-1$
        }
        if (names.isEmpty())
        {
            return orNotSet(null);
        }
        int shown = Math.min(names.size(), MAX_SOURCE_TYPES);
        String text = String.join(", ", names.subList(0, shown)); //$NON-NLS-1$
        return names.size() > shown ? text + ", and " + (names.size() - shown) + " more" : text; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The rights a role's row sets on the object: {@code rights:} the allowed ones, {@code denied:} the
     * explicitly denied ones, {@code (RLS)} after a right restricted by a condition. A right left at its default
     * is not named. Empty when the row allows and denies nothing.
     */
    static String rightsDetail(ObjectRights objectRights)
    {
        List<String> allowed = new ArrayList<>();
        List<String> denied = new ArrayList<>();
        for (ObjectRight right : objectRights.getRights())
        {
            String name = RoleRightsReader.rightNameOf(right.getRight(), null)
                + (right.getRestrictionsByCondition().isEmpty() ? "" : " (RLS)"); //$NON-NLS-1$ //$NON-NLS-2$
            if (right.getValue() == RightValue.SET)
            {
                allowed.add(name);
            }
            else if (right.getValue() == RightValue.UNSET)
            {
                denied.add(name);
            }
        }
        List<String> parts = new ArrayList<>();
        if (!allowed.isEmpty())
        {
            parts.add("rights: " + String.join(", ", allowed)); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!denied.isEmpty())
        {
            parts.add("denied: " + String.join(", ", denied)); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return parts.isEmpty() ? "" : " - " + String.join("; ", parts); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * The paragraph of a search that the limit stopped: it collected one reference past the limit, so
     * more exist and the total is unknown. Package-visible so a test can pin the production wording.
     */
    static String limitStopNote(int limit)
    {
        String advice = limit < ReferenceSearchBound.MAX_LIMIT
            ? " limit accepts up to " + ReferenceSearchBound.MAX_LIMIT + "." //$NON-NLS-1$ //$NON-NLS-2$
            : " " + ReferenceSearchBound.MAX_LIMIT //$NON-NLS-1$
                + " is the maximum limit, so treat the rows as a sample, not the full set."; //$NON-NLS-1$
        return "**Search stopped early:** more than " + limit + " reference(s) exist; the search stopped at " //$NON-NLS-1$ //$NON-NLS-2$
            + "limit=" + limit + ", so the total is unknown and the rows below are the first ones found " //$NON-NLS-1$ //$NON-NLS-2$
            + "(metadata references first, then BSL)." + advice; //$NON-NLS-1$
    }

    /**
     * The count-line notice of a search the limit stopped. Below the maximum it is the shared
     * {@link Pagination#limitReachedNotice}; at the maximum a higher limit would clamp back to the same
     * value, so it must not suggest one.
     */
    static String limitCountNotice(int limit)
    {
        if (limit < ReferenceSearchBound.MAX_LIMIT)
        {
            return Pagination.limitReachedNotice(limit);
        }
        return " (showing first " + limit + ", limit reached; " + limit + " is the maximum limit)"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * The paragraph of a search that the time budget stopped. Package-visible so a test can pin the
     * production wording.
     */
    static String timeBudgetStopNote(long budgetMillis, int shown)
    {
        return "**Search stopped early:** the " + budgetText(budgetMillis) + " time budget ran out after " + shown //$NON-NLS-1$ //$NON-NLS-2$
            + " reference(s), so more may exist and the total is unknown. search_in_code finds the object's name " //$NON-NLS-1$
            + "as text, and scope=metadata needs no code search; if list_projects shows a project that is " //$NON-NLS-1$
            + "not 'ready', the search covered the whole workspace - retry once every project is ready."; //$NON-NLS-1$
    }

    /** Pure report assembly, including the caveat even when no references were collected. */
    static String renderReport(String objectFqn, List<ReferenceInfo> refs, String note)
    {
        return renderReport(objectFqn, refs, "**Total references found:** " + refs.size(), note, //$NON-NLS-1$
            "No references found.\n", true); //$NON-NLS-1$
    }

    /**
     * Report of a search the bound cut short: the count line names what is SHOWN, never a total, and the
     * stop paragraph, if the walk itself stopped, comes before any other note.
     */
    private static String renderStoppedReport(String objectFqn, List<ReferenceInfo> refs, String countNotice,
        String stopNote, String otherNotes, boolean codeSearched)
    {
        return renderReport(objectFqn, refs, "**References shown:** " + refs.size() + countNotice, //$NON-NLS-1$
            joinNotes(stopNote, otherNotes), "No references found before the search stopped.\n", codeSearched); //$NON-NLS-1$
    }

    private static String renderReport(String objectFqn, List<ReferenceInfo> refs, String countLine,
        String note, String emptyLine, boolean codeSearched)
    {
        StringBuilder sb = new StringBuilder();

        int totalCount = refs.size();

        sb.append("# References to ").append(objectFqn).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append(countLine).append("\n\n"); //$NON-NLS-1$

        if (note != null)
        {
            sb.append(note).append("\n\n"); //$NON-NLS-1$
        }

        if (codeSearched)
        {
            sb.append(indexCoverageNote()).append("\n\n"); //$NON-NLS-1$
        }

        if (totalCount == 0)
        {
            sb.append(emptyLine);
            return sb.toString();
        }

        // Get all references and merge BSL by module
        List<ReferenceInfo> allRefs = refs;

        // Separate BSL and metadata references
        java.util.Map<String, List<Integer>> bslModuleLines = new java.util.TreeMap<>();
        List<ReferenceInfo> metadataRefs = new ArrayList<>();
        partitionReferences(allRefs, bslModuleLines, metadataRefs);

        // Sort metadata references by sourcePath
        metadataRefs.sort((a, b) -> {
            String pathA = a.sourcePath != null ? a.sourcePath : ""; //$NON-NLS-1$
            String pathB = b.sourcePath != null ? b.sourcePath : ""; //$NON-NLS-1$
            return pathA.compareToIgnoreCase(pathB);
        });

        appendMetadataRefs(sb, metadataRefs);
        appendBslModules(sb, bslModuleLines);

        return sb.toString();
    }

    /** A stable project snapshot and a successful void finder do not certify semantic coverage. */
    static String indexCoverageNote()
    {
        return "**Index coverage:** BSL results reflect the available semantic index; a completed scan " //$NON-NLS-1$
            + "does not prove that every usage was indexed. The count is of references found, " //$NON-NLS-1$
            + "not a guarantee " //$NON-NLS-1$
            + "of completeness. Verify known call sites before relying on absence."; //$NON-NLS-1$
    }

    /**
     * EDT indexes a dynamic member access only while it checks the module (deep analysis), so a module
     * that is built but not yet checked has no such reference in the index.
     */
    private static final String INDEXED_AFTER_CHECKS = "Manager and Metadata references (such as " //$NON-NLS-1$
        + "Catalogs.<Name>) reach the BSL code index only after EDT checks a module"; //$NON-NLS-1$

    /**
     * Names the adopted side of the scan: the base project an adopted copy was searched from, or the
     * extensions whose adopted copies a base object's scan included; {@code null} when neither applies.
     */
    static String adoptionNote(String objectFqn, String projectName, String baseProject,
        Collection<String> adopters)
    {
        if (baseProject != null)
        {
            return "**Adopted object:** " + objectFqn + " in " + projectName //$NON-NLS-1$ //$NON-NLS-2$
                + " is an adopted copy of the object in base project " + baseProject //$NON-NLS-1$
                + ". BSL references were searched from the base project: rows marked (project " + baseProject //$NON-NLS-1$
                + ") are callers in the base, rows of another extension carry its project, and the metadata " //$NON-NLS-1$
                + "references are this project's."; //$NON-NLS-1$
        }
        if (adopters.isEmpty())
        {
            return null;
        }
        return "**Adopted copies:** " + objectFqn + " is adopted by " + String.join(", ", adopters) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "; BSL references to the copies are marked with their project."; //$NON-NLS-1$
    }

    /**
     * The note for a scope where EDT skips its checks: deep analysis never indexes those references.
     * {@code null} when the checks run in the whole scope.
     */
    static String skippedChecksScanNote(String objectFqn, SkippedChecks skipped)
    {
        if (!skipped.any())
        {
            return null;
        }
        String literalSearch = " may be missing and the count above may be low. " //$NON-NLS-1$
            + "Use search_in_code for a literal search of the object name"; //$NON-NLS-1$
        if (skipped.everywhere())
        {
            return "**Scan incomplete:** " + skipped.cause() + ". " //$NON-NLS-1$ //$NON-NLS-2$
                + INDEXED_AFTER_CHECKS + ", so BSL references to " + objectFqn + literalSearch + '.'; //$NON-NLS-1$
        }
        return "**Scan incomplete:** " + skipped.cause() //$NON-NLS-1$
            + ", so EDT does not check modules changed outside its module editor there. " + INDEXED_AFTER_CHECKS //$NON-NLS-1$
            + ", so BSL references to " + objectFqn + " in these projects" + literalSearch //$NON-NLS-1$ //$NON-NLS-2$
            + ", or ask the user to turn the setting off in " + SkippedChecks.PROJECT_SETTING_PAGE //$NON-NLS-1$
            + " and retry once list_projects reports every project ready."; //$NON-NLS-1$
    }

    /** Why the diagnostic scan's index or target set may be incomplete. */
    static final class ScanGap
    {
        enum Kind { NOT_READY, UNDETERMINED }

        final Kind kind;
        final Map<String, ProjectState> notReady;
        final List<String> extensionNames;
        final String projectName;
        /** Why the scope is undetermined, else {@code null}. */
        final String reason;

        private ScanGap(Kind kind, Map<String, ProjectState> notReady,
            List<String> extensionNames, String projectName, String reason)
        {
            this.reason = reason;
            this.kind = kind;
            this.notReady = Collections.unmodifiableMap(new LinkedHashMap<>(notReady));
            this.extensionNames = Collections.unmodifiableList(new ArrayList<>(extensionNames));
            this.projectName = projectName;
        }

        static ScanGap of(String projectName, SearchDependenciesResult snapshot)
        {
            if (!snapshot.isDetermined())
            {
                return new ScanGap(Kind.UNDETERMINED, Collections.emptyMap(),
                    Collections.emptyList(), projectName, snapshot.undeterminedReason());
            }
            if (snapshot.isAllReady())
            {
                return null;
            }
            Map<String, ProjectState> notReady = new LinkedHashMap<>();
            for (String name : snapshot.getNotReadyProjectNames())
            {
                notReady.put(name, snapshot.getReadiness().get(name));
            }
            List<String> extensions = new ArrayList<>();
            for (IProject extension : snapshot.getExtensionProjects())
            {
                extensions.add(extension.getName());
            }
            return new ScanGap(Kind.NOT_READY, notReady, extensions, projectName, null);
        }
    }

    /**
     * The note for an incomplete BSL step with no captured scope gap: the code index or finder was
     * unavailable, an extension's adopted copy could not be inspected, the search scope changed
     * during the search, or the step failed.
     */
    static String genericIncompleteScanNote(String objectFqn)
    {
        return "**Scan incomplete:** the BSL code scan for " + objectFqn //$NON-NLS-1$
            + " could not inspect every module (the code index or adopted copies in extensions were " //$NON-NLS-1$
            + "unavailable), so the count above may be low. " //$NON-NLS-1$
            + "Retry once list_projects reports every project ready."; //$NON-NLS-1$
    }

    /** The note for a search that ran before the build that indexes written modules had ended. */
    static String pendingBuildScanNote(String objectFqn)
    {
        return "**Scan incomplete:** the workspace build that indexes changed BSL modules has not finished, so " //$NON-NLS-1$
            + "references to " + objectFqn + " written since the last build may be missing and the count above " //$NON-NLS-1$ //$NON-NLS-2$
            + "may be low. Retry in a few seconds."; //$NON-NLS-1$
    }

    /** Exact diagnostic wording, separate from the reference count and grouping. */
    static String incompleteScanNote(String objectFqn, ScanGap gap)
    {
        if (gap == null)
        {
            return null;
        }
        if (gap.kind == ScanGap.Kind.UNDETERMINED)
        {
            return "**Scan incomplete:** the search scope of project '" + gap.projectName //$NON-NLS-1$
                + "' could not be determined (" + gap.reason + "), so adopted copies of " //$NON-NLS-1$ //$NON-NLS-2$
                + objectFqn + " in its extensions were not searched and the count above may be low. " //$NON-NLS-1$
                + "Wait for list_projects to report every project 'ready' and retry; if every project is " //$NON-NLS-1$
                + "ready already, the reason in brackets is what to fix."; //$NON-NLS-1$
        }
        List<String> states = new ArrayList<>();
        for (Map.Entry<String, ProjectState> entry : gap.notReady.entrySet())
        {
            states.add(entry.getKey() + " (" + entry.getValue().getValue() + ")"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        String adopted = gap.extensionNames.isEmpty() ? "" //$NON-NLS-1$
            : "Adopted copies of " + objectFqn + " in " + String.join(", ", gap.extensionNames) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + " were not searched. "; //$NON-NLS-1$
        return "**Scan incomplete:** search-scope project(s) still not ready: " //$NON-NLS-1$
            + String.join(", ", states) + ". " + adopted + INDEXED_AFTER_CHECKS //$NON-NLS-1$ //$NON-NLS-2$
            + ", so the count above may be low. " //$NON-NLS-1$
            + "Wait for list_projects to report them 'ready' and retry."; //$NON-NLS-1$
    }

    /**
     * Splits the flat reference list into BSL lines grouped by module path (into
     * {@code bslModuleLines}) and metadata references (into {@code metadataRefs}), preserving the
     * original iteration order. Pure helper extracted from {@link #formatOutput}.
     */
    private static void partitionReferences(List<ReferenceInfo> allRefs,
        java.util.Map<String, List<Integer>> bslModuleLines, List<ReferenceInfo> metadataRefs)
    {
        for (ReferenceInfo ref : allRefs)
        {
            if (ref.isBslReference)
            {
                // Group BSL by module path
                String modulePath = ref.sourcePath;
                bslModuleLines.computeIfAbsent(modulePath, k -> new ArrayList<>()).add(ref.line);
            }
            else
            {
                metadataRefs.add(ref);
            }
        }
    }

    /**
     * Appends the (already sorted) metadata references to {@code sb} as a markdown bullet list,
     * stripping a leading slash from the display path and adding the feature when present. Pure
     * helper extracted from {@link #formatOutput}.
     */
    private static void appendMetadataRefs(StringBuilder sb, List<ReferenceInfo> metadataRefs)
    {
        for (ReferenceInfo ref : metadataRefs)
        {
            String displayPath = ref.sourcePath;
            if (displayPath != null && displayPath.startsWith("/")) //$NON-NLS-1$
            {
                displayPath = displayPath.substring(1);
            }

            sb.append("- ").append(displayPath); //$NON-NLS-1$
            if (ref.feature != null && !ref.feature.isEmpty())
            {
                sb.append(" - ").append(ref.feature); //$NON-NLS-1$
            }
            if (ref.detail != null)
            {
                sb.append(ref.detail);
            }
            sb.append("\n"); //$NON-NLS-1$
        }
    }

    /**
     * Appends the BSL references grouped by module (the "### BSL Modules" section) to {@code sb}:
     * for each module path it sorts the line numbers, strips a leading slash, and renders them as
     * {@code [Line X; Line Y; ...]}. Does nothing when there are no BSL references. Pure helper
     * extracted from {@link #formatOutput}.
     */
    private static void appendBslModules(StringBuilder sb,
        java.util.Map<String, List<Integer>> bslModuleLines)
    {
        if (bslModuleLines.isEmpty())
        {
            return;
        }
        sb.append("\n### BSL Modules\n\n"); //$NON-NLS-1$

        for (java.util.Map.Entry<String, List<Integer>> entry : bslModuleLines.entrySet())
        {
            String modulePath = entry.getKey();
            List<Integer> lines = entry.getValue();

            // Sort lines
            lines.sort(Integer::compareTo);

            // Remove leading slash if present
            if (modulePath != null && modulePath.startsWith("/")) //$NON-NLS-1$
            {
                modulePath = modulePath.substring(1);
            }

            sb.append("- ").append(bslModuleLabel(modulePath)); //$NON-NLS-1$

            // Format lines as [Line X; Line Y; ...]
            appendBslLines(sb, lines);
            sb.append("\n"); //$NON-NLS-1$
        }
    }

    /**
     * How a BSL reference row names its module: the {@code fqn} + {@code moduleType} pair, with
     * {@code (project P)} for a module of another project than the one searched (its row key carries that
     * project as a {@code P/} prefix, see {@link #qualifyWithProject}).
     *
     * @param modulePath the row key: a {@code src}-relative module path, optionally project-prefixed
     * @return the label, e.g. {@code CommonModule.Calc Module (project Base)}
     */
    static String bslModuleLabel(String modulePath)
    {
        if (modulePath.indexOf('/') < 0)
        {
            return modulePath;
        }
        if (BslModuleAddress.ofPath(modulePath) == null)
        {
            int slash = modulePath.indexOf('/');
            String rest = slash > 0 ? modulePath.substring(slash + 1) : null;
            if (rest != null && BslModuleAddress.ofPath(rest) != null)
            {
                return srcLabel(rest) + " (project " + modulePath.substring(0, slash) + ')'; //$NON-NLS-1$
            }
        }
        return srcLabel(modulePath);
    }

    private static String srcLabel(String sourcePath)
    {
        return ModuleAddressAnswer.ofPath(BslModuleUtils.SOURCE_FOLDER + '/' + sourcePath).label();
    }

    /**
     * Appends a module's line numbers as {@code [Line X; Line Y; ...]} to {@code sb}, or nothing
     * when the list is empty; an unknown line (0) is named as such. Pure helper extracted from {@link #formatOutput}.
     */
    private static void appendBslLines(StringBuilder sb, List<Integer> lines)
    {
        if (lines.isEmpty())
        {
            return;
        }
        sb.append(" ["); //$NON-NLS-1$
        for (int i = 0; i < lines.size(); i++)
        {
            if (i > 0)
            {
                sb.append("; "); //$NON-NLS-1$
            }
            int line = lines.get(i);
            sb.append(line == 0 ? LINE_NOT_RESOLVED : "Line " + line); //$NON-NLS-1$
        }
        sb.append("]"); //$NON-NLS-1$
    }

    /**
     * One collected reference to the object under scan. Public (with public fields, in the same
     * simple-data-holder style as {@code PredefinedTree.ItemRow}) since {@link
     * #collectReferencesForObject} is reused by delete_metadata's predefined-item incoming-reference
     * check (issue #293): that caller (a different package) needs these fields to build its own wire
     * rows - see {@code DeleteMetadataTool#describePredefinedReferenceInfo}.
     */
    public static class ReferenceInfo
    {
        public String category;
        public String sourcePath;
        public String feature;
        public int line;
        public boolean isBslReference;
        /**
         * The resolved BM source object for a METADATA reference (always {@code null} for a BSL
         * reference - the Xtext {@link BslReferenceSearch.Finder} hands back a URI, not a live BM object).
         * Used only by a caller that needs to inspect the actual object - e.g. delete_metadata's
         * owner-self exclusion, which walks this object's container chain up to its top object -
         * never read by this class's own rendering ({@link #formatOutput}).
         */
        public IBmObject sourceObject;

        /**
         * What makes this reference UNIQUE, which is not always what is displayed. A BSL row shows a
         * friendly module path with everything up to {@code /src/} removed, and two different resources
         * can reduce to the same friendly path - an adopted copy keeps the base module's relative path,
         * and a source URI that carries no {@code /src/} segment at all is shortened to its last three
         * segments. Deduplicating on the displayed path therefore drops real references. Defaults to
         * {@link #sourcePath} so a caller that has nothing better keeps the previous behaviour.
         */
        public String identityPath;

        /**
         * Text the report appends after {@link #feature} on a metadata row (what a subscription binds, which
         * rights a role sets), or {@code null}. Not part of the reference's identity.
         */
        public String detail;

        /** Constructor for metadata references. */
        public ReferenceInfo(String category, String sourcePath, String feature, IBmObject sourceObject)
        {
            this.category = category;
            this.sourcePath = sourcePath;
            this.feature = feature;
            this.isBslReference = false;
            this.identityPath = sourcePath;
            this.sourceObject = sourceObject;
        }

        /** Constructor for BSL code references (no live source object - see {@link #sourceObject}). */
        public ReferenceInfo(String category, String sourcePath, int line)
        {
            this(category, sourcePath, line, sourcePath);
        }

        /** Constructor for BSL code references whose identity differs from what is displayed. */
        public ReferenceInfo(String category, String sourcePath, int line, String identityPath)
        {
            this.category = category;
            this.sourcePath = sourcePath;
            this.line = line;
            this.isBslReference = true;
            this.identityPath = identityPath == null ? sourcePath : identityPath;
        }
    }

    /**
     * Result of {@link #collectReferencesForObjectStrict}: the collected references AND whether the
     * BSL code-reference scan ran to completion. {@code complete=false} means the Xtext reference index
     * was unavailable (no resource-service-provider / {@link BslReferenceSearch.Finder}), adopted-extension
     * target augmentation was incomplete, the scoped/fallback finder call threw, or the strict scan filled its
     * retention cap ({@code limit * 10} rows) - a BSL-only
     * incoming reference could have been MISSED, so a caller that must fail CLOSED
     * (delete_metadata's predefined-item check) should treat the reference state as UNVERIFIED, never
     * as "genuinely zero references". Public, simple-data-holder style, matching {@link ReferenceInfo}.
     */
    public static final class ReferenceScanResult
    {
        public final List<ReferenceInfo> refs;
        public final boolean complete;
        /** Where EDT skips the checks that fill the BSL index: a completed scan may still lack references there. */
        public final SkippedChecks skippedChecks;

        ReferenceScanResult(List<ReferenceInfo> refs, boolean complete, SkippedChecks skippedChecks)
        {
            this.refs = refs;
            this.complete = complete;
            this.skippedChecks = skippedChecks;
        }
    }

    /**
     * BM Task to collect all references. Generalized (issue #293) to hold any {@link IBmObject}
     * {@code target} - not just a top {@link MdObject} - so {@link
     * MetadataReferenceService#collectReferencesForObject} can reuse this SAME engine for a non-top
     * object (e.g. a {@code PredefinedItem}). {@code targetAsMdObject} is the MdObject VIEW of {@code
     * target} (non-null exactly when {@code target instanceof MdObject}), used to gate the three
     * MdObject-only collection steps (produced types / predefined items / fields) that {@link
     * #findReferences} relies on for a top object and that simply do not apply to anything else.
     */
    /**
     * The workspace project segment of a platform-resource path ({@code /Project/src/...}), or
     * {@code null} when the path carries none.
     */
    static String extractProjectName(String path)
    {
        if (path == null)
        {
            return null;
        }
        int srcIdx = path.indexOf(SRC);
        if (srcIdx <= 0)
        {
            return null;
        }
        String head = path.substring(0, srcIdx);
        int lastSlash = head.lastIndexOf('/');
        String name = lastSlash >= 0 ? head.substring(lastSlash + 1) : head;
        return name.isEmpty() ? null : name;
    }

    /**
     * Prefixes {@code modulePath} with {@code projectName} when the reference comes from a project
     * other than the one being searched, so a base module and its adopted copy stay distinct in both
     * the deduplication key and the rendered row.
     */
    static String qualifyWithProject(String modulePath, String projectName,
        String searchedProjectName)
    {
        if (projectName == null || searchedProjectName == null
            || projectName.equals(searchedProjectName))
        {
            return modulePath;
        }
        return projectName + "/" + modulePath; //$NON-NLS-1$
    }

    static class ReferenceCollector extends AbstractBmTask<Void>
    {

        private final IProject sourceProject;
        /** The project whose search scope the BSL step uses: the base project for an adopted copy. */
        private IProject bslScope;
        /** The base project an adopted copy's BSL references were searched from, or {@code null}. */
        private String adoptedFromBase;
        /** Extensions holding an adopted copy whose BSL references the scan included. */
        private final java.util.Set<String> adopters = new java.util.LinkedHashSet<>();
        /** The part of the references to look for; only a find_references search narrows it. */
        Scope scope = Scope.ALL;
        /** Whether {@link #collect} leaves the BSL step to {@link #collectBslReferencesFromBase}. */
        boolean bslFromBase;
        /** Whether the BSL step only prepares its walk inside the model read; {@link #searchCode} then runs it. */
        boolean codeAfterRead;
        /** The walk prepared for {@link #searchCode}, or {@code null}. */
        private CodeWalk preparedWalk;
        /** Takes each stage of the search as it begins. */
        Consumer<String> stages = stage -> { };
        /** Guards {@link #references} and {@link #pendingModules}: a running search is read by {@link #foundSoFar}. */
        private final Object rowsLock = new Object();
        private final IBmModel bmModel;
        private final IBmObject target;
        /** Non-null exactly when {@code target instanceof MdObject} - see the class comment. */
        private final MdObject targetAsMdObject;
        /** The selected project's configuration, used for string-valued metadata references. */
        private final Configuration sourceConfiguration;
        /** Subscriptions that cover the target by a type set; only a find_references search fills it. */
        private TypeSetSubscriptions.Result typeSetSubscriptions = TypeSetSubscriptions.Result.NONE;
        private final int limit;
        /** Bounds the walk of a {@code find_references} search; unbounded for a strict scan. */
        final ReferenceSearchBound bound;
        private final List<ReferenceInfo> references = new ArrayList<>();
        /** Set to track unique references (category:path:feature) to avoid duplicates */
        private final java.util.Set<String> seenReferences = new java.util.HashSet<>();
        /** Referring modules a bounded search found in the index and has no lines for yet, in the order found. */
        private final Map<String, ReferringModule> pendingModules = new LinkedHashMap<>();
        /** The places a bounded walk has handed over, so its second pass adds none of them again. */
        private final java.util.Set<URI> walkedSources = new java.util.HashSet<>();
        /** Whether a found module has a row without its line, so the rows are no total. */
        private boolean linesMissing;
        /** Whether a line is missing although there was time to read it. */
        private boolean linesUnreadable;
        /** Whether a parse was left running; it may still use {@link #lineResolveResourceSet}. */
        private boolean parseAbandoned;
        /** Reused across references so each .bsl is parsed at most once for line resolution. */
        private org.eclipse.emf.ecore.resource.ResourceSet lineResolveResourceSet;
        /**
         * Whether {@link #collectBslReferences} ran to completion - {@code false} when the Xtext
         * resource-service-provider / {@link BslReferenceSearch.Finder} was unavailable, adopted-target
         * augmentation was incomplete, or the scoped/fallback finder call threw. {@code find_references}
         * itself never reads this (best-effort by design); {@link
         * MetadataReferenceService#collectReferencesForObjectStrict} surfaces it to a caller that must
         * fail CLOSED on an incomplete scan. Default {@code true}: most scans complete.
         */
        private boolean bslScanComplete = true;
        /** Search-scope evidence used only for the best-effort Markdown report. */
        private ScanGap bslScanGap;
        private String bslTargetFailure;
        /**
         * Whether the Markdown report must say the BSL step was incomplete. It follows {@link
         * #bslScanComplete} except where the incompleteness provably cost nothing: a determined scope
         * with no extension project holds no adopted copy (see {@link #recordAdoptedTargetsOutcome}).
         */
        private boolean bslScanIncompleteForReport;
        /** Whether modules written lately may be missing from the index; set by {@code find_references}. */
        boolean indexPending;
        /** Where EDT skips its checks, so its deep analysis never indexes manager references. */
        private SkippedChecks skippedChecks = SkippedChecks.NONE;

        /** See {@link #bslScanComplete}. */
        boolean isBslScanComplete()
        {
            return bslScanComplete;
        }

        /** Marks the BSL step incomplete for the strict caller and for the Markdown report alike. */
        private void markBslScanIncomplete()
        {
            bslScanComplete = false;
            bslScanIncompleteForReport = true;
        }

        /**
         * Logs what ended a step and marks the scan incomplete. The interrupt of the search's own cancellation is
         * no failure: the report says that the search was cancelled.
         */
        private void recordFailure(String context, Exception e)
        {
            if (bound.isCancelled() && PlatformFailures.isCancellation(e))
            {
                Log.info("The reference search was cancelled: " + e.getClass().getSimpleName()); //$NON-NLS-1$
                return;
            }
            Log.error(context, e);
            markBslScanIncomplete();
        }

        /** Original targets have the same completeness requirements as adopted targets. */
        void recordBaseTargetsOutcome(BslReferenceTargets.Resolution result)
        {
            if (!result.complete())
            {
                markBslScanIncomplete();
                bslTargetFailure = result.failureReason();
            }
        }

        /**
         * Records whether the adopted-target augmentation completed. An incomplete one always makes
         * the strict result incomplete; the report says so too unless {@code searchDependencies} is a
         * determined scope with no extension project - then no adopted copy can exist, and the
         * augmentation refused only because a non-extension project (e.g. external objects) was not
         * ready yet. Package-visible so a headless test can drive it.
         */
        void recordAdoptedTargetsOutcome(boolean complete, SearchDependenciesResult searchDependencies)
        {
            if (complete)
            {
                return;
            }
            bslScanComplete = false;
            boolean noAdoptedCopyCanExist = searchDependencies != null
                && searchDependencies.isDetermined()
                && searchDependencies.getExtensionProjects().isEmpty();
            if (!noAdoptedCopyCanExist)
            {
                bslScanIncompleteForReport = true;
            }
        }

        /**
         * An unbounded (strict) collection: the legacy {@code limit * 10} cap on what is KEPT, while the
         * walk itself runs to its end - see {@link ReferenceSearchBound#unbounded()}.
         */
        ReferenceCollector(IProject sourceProject, IBmModel bmModel, IBmObject target, int limit)
        {
            this(sourceProject, bmModel, target, limit, ReferenceSearchBound.unbounded());
        }

        ReferenceCollector(IProject sourceProject, IBmModel bmModel, IBmObject target, int limit,
            ReferenceSearchBound bound)
        {
            this(sourceProject, bmModel, target, limit, bound, null);
        }

        ReferenceCollector(IProject sourceProject, IBmModel bmModel, IBmObject target, int limit,
            ReferenceSearchBound bound, Configuration sourceConfiguration)
        {
            super("Find references to " + safeTargetName(target)); //$NON-NLS-1$
            this.sourceProject = sourceProject;
            this.bslScope = sourceProject;
            this.bmModel = bmModel;
            this.target = target;
            this.targetAsMdObject = (target instanceof MdObject) ? (MdObject)target : null;
            this.limit = limit;
            this.bound = bound;
            this.sourceConfiguration = sourceConfiguration;
        }

        /**
         * Whether no further reference may be KEPT. A bounded search keeps one past its limit (the proof
         * that more exist) and stops at its time budget; an unbounded one keeps {@code limit * 10}.
         */
        private boolean capReached()
        {
            return bound.isBounded() ? bound.shouldStop(collected()) : references.size() >= limit * 10;
        }

        /** Whether an unbounded collection kept as many rows as its cap allows, so later rows may be missing. */
        boolean isTruncated()
        {
            return !bound.isBounded() && references.size() >= limit * 10;
        }

        /** Whether a bounded search must not do any more work at all; never true when unbounded. */
        private boolean stopped()
        {
            return bound.isBounded() && bound.shouldStop(collected());
        }

        /** The rows the search holds at least: every module still without lines yields one row or more. */
        private int collected()
        {
            return references.size() + pendingModules.size();
        }

        /** The rows of a search that still runs, at most its limit; safe on any thread. */
        List<ReferenceInfo> foundSoFar()
        {
            synchronized (rowsLock)
            {
                List<ReferenceInfo> found = new ArrayList<>(references);
                for (ReferringModule module : pendingModules.values())
                {
                    found.add(new ReferenceInfo(BSL_MODULES, module.modulePath(), 0, module.path()));
                }
                return found.size() > limit ? found.subList(0, limit) : found;
            }
        }

        /**
         * A display name for the BM task title that never NPEs regardless of {@code target}'s concrete
         * type: {@link MdObject} and {@code PredefinedItem} each declare their OWN {@code getName()}
         * (there is no common named-element interface between them in this platform's metamodel), so
         * both are checked explicitly; anything else falls back to its EClass name.
         */
        private static String safeTargetName(IBmObject target)
        {
            if (target instanceof MdObject)
            {
                return ((MdObject)target).getName();
            }
            if (target instanceof PredefinedItem)
            {
                return ((PredefinedItem)target).getName();
            }
            return target.eClass().getName();
        }

        @Override
        public Void execute(com._1c.g5.v8.bm.core.IBmTransaction transaction,
                           org.eclipse.core.runtime.IProgressMonitor progressMonitor)
        {
            collect();
            return null;
        }

        /**
         * The actual collection logic - extracted from {@link #execute} so {@link
         * MetadataReferenceService#collectReferencesForObject} can invoke it directly without going
         * through the BM task-execution machinery: this collector never reads from the {@code
         * IBmTransaction} it is handed, only from {@link IBmModel#getEngine()}, so no transaction
         * boundary is opened or required here - the CALLER (either {@link #findReferences}'s own
         * {@code executeReadonlyTask}, or delete_metadata's own read transaction) is responsible for
         * running inside one.
         */
        void collect()
        {
            collect(() -> BslReferenceSearch.from(IResourceServiceProvider.Registry.INSTANCE
                    .getResourceServiceProvider(BslModuleUtils.BSL_LOOKUP_URI)),
                ProjectStateChecker::determineSearchDependencies);
        }

        /**
         * Package-visible seam of {@link #collect()}: the BSL index lookup and the search-scope snapshot
         * are injected so a headless test can run every step. A bounded search skips each remaining step
         * once it has stopped; an unbounded one runs them all, exactly as before.
         */
        void collect(Supplier<BslReferenceSearch> searchLookup,
            Function<IProject, SearchDependenciesResult> searchScopeLookup)
        {
            if (scope != Scope.CODE)
            {
                stages.accept("Reading metadata references."); //$NON-NLS-1$
                collectOutsideCode();
            }

            // 6. Collect BSL code references - applies to ANY IBmObject. MdObject targets add their
            // produced types; MdObject and PredefinedItem targets can add adopted-extension copies.
            if (scope != Scope.METADATA && !stopped() && !bslFromBase)
            {
                collectBslReferences(target, searchLookup, searchScopeLookup);
            }
        }

        /** Steps 1-5 and the subscriptions that cover the object: everything but the code index. */
        private void collectOutsideCode()
        {
            IBmEngine engine = bmModel.getEngine();

            // 1. Collect direct back references - applies to ANY IBmObject. Checked like every later
            // step: the readiness wait and the object lookup may already have spent the time budget,
            // and loading the back references of a busy object is itself work.
            if (!stopped())
            {
                collectBackReferences(engine, target, false);
            }

            if (targetAsMdObject != null)
            {
                collectMetadataReferences(engine);
            }

            // 5. EventSubscription.handler and ScheduledJob.methodName are strings, not indexed BM
            // cross-references.
            if (!stopped() && sourceConfiguration != null && targetAsMdObject instanceof CommonModule module)
            {
                collectStringMethodBindings(module);
            }

            // Not a reference step: a limit that already stopped the references does not skip it.
            if (sourceConfiguration != null && targetAsMdObject != null)
            {
                typeSetSubscriptions = TypeSetSubscriptions.covering(targetAsMdObject,
                    sourceConfiguration.getEventSubscriptions(), bound::timeLeft);
            }
        }

        private void collectMetadataReferences(IBmEngine engine)
        {
            // 2. Collect references to produced types
            if (!stopped())
            {
                collectProducedTypesReferences(engine, targetAsMdObject);
            }

            // 3. Collect references to predefined items
            if (!stopped())
            {
                collectPredefinedItemsReferences(engine, targetAsMdObject);
            }

            // 4. Collect references to fields (attributes, tabular sections, etc.)
            if (!stopped())
            {
                collectFieldReferences(engine, targetAsMdObject);
            }
        }

        /**
         * Adds reference if not duplicate.
         * @return true if added, false if duplicate or internal path
         */
        private boolean addReference(ReferenceInfo ref)
        {
            // Create unique key
            String key = ref.category + ":" + ref.identityPath + ":" + //$NON-NLS-1$ //$NON-NLS-2$
                (ref.isBslReference ? ref.line : ref.feature);

            // Skip duplicates
            if (seenReferences.contains(key))
            {
                return false;
            }

            // Note: EDT shows self-references (references within the same object)
            // so we don't filter them

            // Skip technical/internal objects
            if (ref.sourcePath != null && isInternalPath(ref.sourcePath))
            {
                return false;
            }

            seenReferences.add(key);
            synchronized (rowsLock)
            {
                references.add(ref);
            }
            bound.recordCollected(references.size());
            return true;
        }

        private void collectStringMethodBindings(CommonModule module)
        {
            // Do not infer same-named modules in a different project from a string.
            String moduleName = module.getName();
            visitMethodBindings(sourceConfiguration, moduleName, ignored -> capReached(),
                (owner, method) -> addStringMethodBinding(moduleName, owner, method));
        }

        private void addStringMethodBinding(String moduleName, MdObject owner, String method)
        {
            if (owner instanceof IBmObject source)
            {
                String feature = owner instanceof EventSubscription ? "Handler" : "Method name"; //$NON-NLS-1$ //$NON-NLS-2$
                ReferenceInfo info = new ReferenceInfo(getCategoryFromObject(source),
                    owner.eClass().getName() + "." + owner.getName(), feature, source); //$NON-NLS-1$
                if (addReference(info) && owner instanceof EventSubscription subscription)
                {
                    info.detail = handlerDetail(moduleName + "." + method, subscription); //$NON-NLS-1$
                }
            }
        }

        private void collectBackReferences(IBmEngine engine, IBmObject target, boolean producedType)
        {
            Collection<IBmCrossReference> refs = engine.getBackReferences(target);

            for (IBmCrossReference ref : refs) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
            {
                if (capReached()) // overall cap (all categories) before grouping
                {
                    break;
                }

                IBmObject sourceObject = ref.getObject();
                if (sourceObject == null)
                {
                    continue;
                }

                // Skip internal/obvious references
                if (isInternalReference(ref))
                {
                    continue;
                }

                String category = getCategoryFromObject(sourceObject);
                // Build full path including the feature path inside the object
                String sourcePath = getFullReferencePath(sourceObject, ref);
                // Skip if path is internal (returns null)
                if (sourcePath == null)
                {
                    continue;
                }
                addReference(backReference(ref, sourceObject, category, sourcePath, producedType));
            }
        }

        private ReferenceInfo backReference(IBmCrossReference ref, IBmObject sourceObject, String category,
            String sourcePath, boolean producedType)
        {
            EStructuralFeature feature = ref.getFeature();
            String label = feature == null ? null : feature.getName();
            if (producedType)
            {
                label = "Type: " + (label == null ? "" : label);
            }
            ReferenceInfo info = new ReferenceInfo(category, sourcePath, label, sourceObject);
            EventSubscription subscription = sourceSubscription(sourceObject, feature);
            if (subscription != null)
            {
                info.detail = eventAndHandler("; ", subscription.getEvent(), subscription.getHandler());
            }
            else if (!producedType && sourceObject instanceof ObjectRights rights)
            {
                info.detail = rightsDetail(rights);
            }
            return info;
        }

        private void collectProducedTypesReferences(IBmEngine engine, MdObject target)
        {
            MdTypes producedTypes = MdClassUtil.getProducedTypes(target);
            if (producedTypes == null)
            {
                return;
            }

            for (EObject type : producedTypes.eContents())
            {
                if (stopped())
                {
                    return;
                }
                TypeItem typeItem = TypeSetSubscriptions.typeItem(type);
                if (typeItem instanceof IBmObject)
                {
                    collectBackReferences(engine, (IBmObject) typeItem, true);
                }
            }
        }

        private static EventSubscription sourceSubscription(IBmObject object, EStructuralFeature feature)
        {
            if (object instanceof EventSubscription subscription
                && feature == MdClassPackage.Literals.EVENT_SUBSCRIPTION__SOURCE)
            {
                return subscription;
            }
            // References to produced types originate on the subscription's contained source.
            if (object instanceof TypeDescription source && feature == McorePackage.Literals.TYPE_DESCRIPTION__TYPES
                && source.eContainingFeature() == MdClassPackage.Literals.EVENT_SUBSCRIPTION__SOURCE
                && source.eContainer() instanceof EventSubscription subscription)
            {
                return subscription;
            }
            return null;
        }

        private void collectPredefinedItemsReferences(IBmEngine engine, MdObject target)
        {
            for (PredefinedItem item : PredefinedItemUtil.getItems((EObject) target))
            {
                if (stopped())
                {
                    return;
                }
                Collection<IBmCrossReference> refs = engine.getBackReferences((IBmObject) item);
                for (IBmCrossReference ref : refs) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
                {
                    if (capReached())
                    {
                        break;
                    }

                    IBmObject sourceObject = ref.getObject();
                    if (sourceObject == null)
                    {
                        continue;
                    }

                    String category = "Predefined items"; //$NON-NLS-1$
                    String sourcePath = getFullReferencePath(sourceObject, ref);
                    if (sourcePath == null)
                    {
                        continue;
                    }
                    String feature = item.getName();

                    addReference(new ReferenceInfo(category, sourcePath, feature, sourceObject));
                }
            }
        }

        private void collectFieldReferences(IBmEngine engine, MdObject target)
        {
            if (!(target instanceof FieldSource))
            {
                return;
            }

            FieldSource fieldSource = (FieldSource) target;
            for (var field : fieldSource.getFields())
            {
                if (stopped())
                {
                    return;
                }
                if (!(field instanceof IBmObject))
                {
                    continue;
                }

                Collection<IBmCrossReference> refs = engine.getBackReferences((IBmObject) field);
                collectFieldBackReferences(refs, field, target);
            }
        }

        /**
         * Collects the back-references of a single field, skipping null source objects,
         * self-references and references with no resolvable path.
         */
        private void collectFieldBackReferences(Collection<IBmCrossReference> refs, Field field, MdObject target)
        {
            for (IBmCrossReference ref : refs) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
            {
                if (capReached())
                {
                    break;
                }

                IBmObject sourceObject = ref.getObject();
                if (sourceObject == null)
                {
                    continue;
                }

                // Skip self-references
                if (sourceObject == target)
                {
                    continue;
                }

                String category = "Field references"; //$NON-NLS-1$
                String sourcePath = getFullReferencePath(sourceObject, ref);
                if (sourcePath == null)
                {
                    continue;
                }
                String feature = field.getName();

                addReference(new ReferenceInfo(category, sourcePath, feature, sourceObject));
            }
        }

        /**
         * Records the report's scan gap from {@code searchDependencies} - the same snapshot the BSL
         * step derives its adopted targets and source scope from - and returns it.
         *
         * @param searchDependencies the snapshot the scan uses; its extension list names the copies
         *     a gap leaves unsearched
         * @return the captured gap, or {@code null} when nothing adopted was left out
         */
        ScanGap captureScanGap(SearchDependenciesResult searchDependencies)
        {
            bslScanGap = ScanGap.of(safeProjectName(bslScope), searchDependencies);
            return bslScanGap;
        }

        /**
         * The search and dependency snapshot are resolved only when the scan reaches the BSL step.
         */
        void collectBslReferences(IBmObject target,
            Supplier<BslReferenceSearch> searchLookup,
            Function<IProject, SearchDependenciesResult> searchScopeLookup)
        {
            collectBslReferences(target, searchLookup, searchScopeLookup, SkippedChecks::in);
        }

        /** The projects a search over the whole index reads. Package-visible seam. */
        Collection<IProject> indexedProjects()
        {
            return SkippedChecks.startedProjects();
        }

        /** Package-visible seam: {@code skippedChecksLookup} names where in the scope EDT skips its checks. */
        void collectBslReferences(IBmObject target,
            Supplier<BslReferenceSearch> searchLookup,
            Function<IProject, SearchDependenciesResult> searchScopeLookup,
            Function<Collection<IProject>, SkippedChecks> skippedChecksLookup)
        {
            CodeWalk walk = prepareCodeWalk(target, searchLookup, searchScopeLookup, skippedChecksLookup);
            if (codeAfterRead)
            {
                preparedWalk = walk;
            }
            else
            {
                runCodeWalk(walk);
            }
        }

        /** Runs the walk that the model read prepared ({@link #codeAfterRead}), outside that read. */
        void searchCode()
        {
            runCodeWalk(preparedWalk);
        }

        /** What the index walk needs from the model; {@code null} when there is nothing to walk. */
        private CodeWalk prepareCodeWalk(IBmObject target, Supplier<BslReferenceSearch> searchLookup,
            Function<IProject, SearchDependenciesResult> searchScopeLookup,
            Function<Collection<IProject>, SkippedChecks> skippedChecksLookup)
        {
            try
            {
                BslReferenceSearch search = searchLookup.get();

                if (search == null)
                {
                    // The Xtext reference index is unavailable. find_references stays best-effort - the
                    // (possibly-incomplete) collection is still returned unchanged - but a destructive
                    // caller consulting isBslScanComplete() must know a BSL-only reference could have
                    // been MISSED here (see collectReferencesForObjectStrict).
                    markBslScanIncomplete();
                    return null;
                }

                SearchDependenciesResult searchDependencies = searchScopeLookup.apply(bslScope);
                captureScanGap(searchDependencies);
                // Report-only: the strict result keeps its meaning (a finder that ran over the index).
                // Without a determined scope the search runs over the whole index, so every project counts.
                skippedChecks = skippedChecksLookup.apply(searchDependencies.isDetermined()
                    ? searchDependencies.getProjects() : indexedProjects());

                BslReferenceTargets.Resolution baseTargets = BslReferenceTargets.resolve(target);
                List<URI> targetURIs = new ArrayList<>(baseTargets.targetURIs());
                recordBaseTargetsOutcome(baseTargets);

                AdoptedReferenceTargets.Resolution adoptedTargets =
                    AdoptedReferenceTargets.resolve(target, searchDependencies);
                targetURIs.addAll(adoptedTargets.getTargetURIs());
                adopters.addAll(adoptedTargets.getAdopters());
                recordAdoptedTargetsOutcome(adoptedTargets.isComplete(), searchDependencies);
                if (!adoptedTargets.isComplete())
                {
                    // find_references remains best-effort and still searches every target found.
                    // Strict destructive callers must not interpret a failed augmentation as proof
                    // that the missing extension contains no adopted counterpart or BSL reference.
                    Log.info("BSL adopted-target augmentation incomplete for project '" //$NON-NLS-1$
                        + safeProjectName(bslScope) + "' (" //$NON-NLS-1$
                        + adoptedTargets.getFailureReason() + "); continuing with resolved targets."); //$NON-NLS-1$
                }
                return new CodeWalk(codeAfterRead ? search.withWorkspaceRead(this::inModelRead) : search,
                    targetURIs, searchDependencies, searchScopeLookup,
                    adoptedTargets.isComplete() && (target instanceof MdObject || target instanceof PredefinedItem),
                    target instanceof BasicRegister,
                    target instanceof CommonModule module ? module.getName() : null);
            }
            catch (Exception e)
            {
                recordFailure("Error finding BSL references", e); //$NON-NLS-1$
                return null;
            }
        }

        private void inModelRead(Runnable work)
        {
            RuntimeException failure =
                BmTransactions.read(bmModel, "Search the BSL index of the workspace", (tx, monitor) -> { //$NON-NLS-1$
                    try
                    {
                        work.run();
                        return null;
                    }
                    catch (RuntimeException e)
                    {
                        return e; // the stop of the bound among them: it must reach the caller unwrapped
                    }
                });
            if (failure != null)
            {
                throw failure;
            }
        }

        /**
         * One prepared walk over the BSL index. It carries no model object: the walk runs after the read ended.
         *
         * @param stableTargetsNeeded whether the adopted targets hold only while the dependency snapshot does
         * @param register whether the target is a register, whose records are searched too
         * @param commonModule the name of the target when it is a common module, else {@code null}
         */
        private record CodeWalk(BslReferenceSearch search, List<URI> targetURIs,
            SearchDependenciesResult dependencies, Function<IProject, SearchDependenciesResult> scopeLookup,
            boolean stableTargetsNeeded, boolean register, String commonModule)
        {
        }

        private void runCodeWalk(CodeWalk walk)
        {
            if (walk == null)
            {
                return;
            }
            try
            {
                try
                {
                    searchAndCheckStability(walk);
                }
                finally
                {
                    addPendingModules(walk.search().provider());
                }
            }
            catch (Exception e)
            {
                recordFailure("Error finding BSL references", e); //$NON-NLS-1$
            }
        }

        /**
         * The BSL step of an adopted copy, run for its base object from the base project: that scope
         * holds the base callers and every extension's adopted copy. Rows keep this project's prefixes.
         */
        void collectBslReferencesFromBase(IProject baseProject, IBmObject baseTarget,
            Supplier<BslReferenceSearch> searchLookup, Function<IProject, SearchDependenciesResult> searchScopeLookup,
            Function<Collection<IProject>, SkippedChecks> skippedChecksLookup)
        {
            if (stopped())
            {
                return;
            }
            bslScope = baseProject;
            adoptedFromBase = safeProjectName(baseProject);
            if (baseTarget == null)
            {
                markBslScanIncomplete();
                bslTargetFailure = "EDT finds no base object of the adopted copy in base project " + adoptedFromBase; //$NON-NLS-1$
                return;
            }
            collectBslReferences(baseTarget, searchLookup, searchScopeLookup, skippedChecksLookup);
        }

        /** Production lookups for {@link #collectBslReferencesFromBase}. */
        void collectBslReferencesFromBase(IProject baseProject, IBmObject baseTarget)
        {
            collectBslReferencesFromBase(baseProject, baseTarget,
                () -> BslReferenceSearch.from(IResourceServiceProvider.Registry.INSTANCE
                    .getResourceServiceProvider(BslModuleUtils.BSL_LOOKUP_URI)),
                ProjectStateChecker::determineSearchDependencies, SkippedChecks::in);
        }

        /** Searches the index; a result built on a dependency snapshot that changed is marked incomplete. */
        private void searchAndCheckStability(CodeWalk walk)
        {
            boolean dependencySnapshotStable;
            try
            {
                searchLikelyModules(walk);
                stages.accept("Searching every module of the scope; " + foundText()); //$NON-NLS-1$
                dependencySnapshotStable = searchIndex(walk);
            }
            catch (OperationCanceledException e)
            {
                if (!bound.isStopped())
                {
                    // Not our stop: a cancellation from elsewhere is a failed scan, as before.
                    throw e;
                }
                Log.info("BSL reference scan for project '" + safeProjectName(bslScope) //$NON-NLS-1$
                    + "' stopped early (" + bound.stopReason() + ") after " + collected() //$NON-NLS-1$ //$NON-NLS-2$
                    + " reference(s)."); //$NON-NLS-1$
                return;
            }

            if (!dependencySnapshotStable && walk.stableTargetsNeeded())
            {
                // The source search fell back and is complete, but its complete source set cannot
                // repair adopted target URIs derived from a dependency snapshot that changed.
                markBslScanIncomplete();
                Log.info("BSL dependency membership, extension kind, or readiness changed " //$NON-NLS-1$
                    + "during adopted-target " //$NON-NLS-1$
                    + "and source resolution for project '" + safeProjectName(bslScope) //$NON-NLS-1$
                    + "'; the reference result is best-effort only."); //$NON-NLS-1$
            }
        }

        private String foundText()
        {
            return "found so far: " + collected() + "."; //$NON-NLS-1$ //$NON-NLS-2$
        }

        /**
         * The first pass of a bounded search for a common module: only the modules EDT's index of used names lists.
         * It puts the references at the front of the walk; {@link #searchIndex} still visits every module.
         */
        private void searchLikelyModules(CodeWalk walk)
        {
            if (!bound.isBounded() || walk.commonModule() == null)
            {
                return;
            }
            Collection<URI> likely;
            try
            {
                likely = LikelyReferrers.of(walk.search().provider().get(IResourceDescriptionRepository.class),
                    walk.commonModule(), walk.dependencies().isDetermined() ? walk.dependencies().getProjects()
                        : List.of(bslScope), bound.monitor(this::collected));
            }
            catch (OperationCanceledException e)
            {
                throw e;
            }
            catch (RuntimeException e)
            {
                Log.warning("Cannot read which modules use " + walk.commonModule() + "; searching every module", e); //$NON-NLS-1$ //$NON-NLS-2$
                return;
            }
            if (likely.isEmpty())
            {
                return;
            }
            stages.accept("Searching the " + likely.size() + " module(s) that use the common module by name."); //$NON-NLS-1$ //$NON-NLS-2$
            walk.search().findReferencesIn(likely, walk.targetURIs(), this::collectBslReferenceDescription,
                bound.monitor(this::collected));
            addPendingModules(walk.search().provider());
        }

        private boolean searchIndex(CodeWalk walk)
        {
            BslReferenceSearch search = walk.search();
            List<URI> targetURIs = walk.targetURIs();
            SearchDependenciesResult searchDependencies = walk.dependencies();
            // A bounded search hands the finder a monitor that reads "cancelled" once the bound
            // says stop: Xtext polls it per candidate resource, so the INDEX WALK ends there,
            // not just the collection. An unbounded scan gets a monitor that never cancels.
            boolean dependencySnapshotStable = search.findReferences(bslScope, targetURIs,
                this::collectBslReferenceDescription, bound.monitor(this::collected),
                searchDependencies);
            if (walk.register())
            {
                boolean recordsComplete = BslRegisterRecordReferences.findReferences(
                    search.provider(), searchDependencies, targetURIs,
                    this::collectBslReferenceDescription, bound.monitor(this::collected));
                if (!recordsComplete || !searchDependencies.hasSameSnapshot(
                    walk.scopeLookup().apply(bslScope)))
                {
                    markBslScanIncomplete();
                }
            }
            return dependencySnapshotStable;
        }

        private static String safeProjectName(IProject project)
        {
            if (project == null)
            {
                return UNKNOWN;
            }
            try
            {
                String name = project.getName();
                return name != null ? name : UNKNOWN;
            }
            catch (RuntimeException e)
            {
                return UNKNOWN;
            }
        }

        private void collectBslReferenceDescription(IReferenceDescription refDesc)
        {
            // A bounded search keeps what the index gave it even when the budget has just run out.
            if (bound.isBounded() ? bound.stopReason() == ReferenceSearchBound.StopReason.LIMIT : capReached())
            {
                return;
            }

            // Use sourceEObjectUri which contains the exact location in the AST
            URI sourceUri = refDesc.getSourceEObjectUri();
            if (sourceUri == null)
            {
                return;
            }

            // Get the resource path (without fragment)
            String path = sourceUri.path();
            if (path == null)
            {
                path = sourceUri.toString();
            }

            // Extract module path from URI, keeping the OWNING PROJECT whenever it is not the project
            // being searched. An adopted copy in an extension keeps the base module's relative path,
            // so two genuinely different usages would otherwise collapse: identical relative path plus
            // identical line IS the whole deduplication key, and even with different lines the rows
            // would read as one module. Only cross-project rows are qualified, so a search that stays
            // inside its own project renders exactly as before.
            String modulePath = qualifyWithProject(extractModulePath(path), extractProjectName(path),
                sourceProject == null ? null : sourceProject.getName());

            if (bound.isBounded())
            {
                if (!walkedSources.add(sourceUri))
                {
                    return; // the pass over the likely modules found it
                }
                // The lines are read after the index walk, so the time they cost hides no module.
                synchronized (rowsLock)
                {
                    pendingModules.computeIfAbsent(path,
                        key -> new ReferringModule(modulePath, key, new java.util.LinkedHashSet<>())).sources()
                        .add(sourceUri);
                }
                bound.recordCollected(collected());
                return;
            }

            // Use addReference for deduplication
            addBslReference(modulePath, resolveLine(sourceUri), path);
        }

        private void addBslReference(String modulePath, int line, String path)
        {
            addReference(new ReferenceInfo(BSL_MODULES, modulePath, line, path));
        }

        /** A module the index names, with the places in it that refer to the target. */
        private record ReferringModule(String modulePath, String path, java.util.Set<URI> sources)
        {
        }

        /**
         * Adds the rows of the modules the index walk found, with their lines while the time budget lasts and
         * as one row without a line after that.
         */
        private void addPendingModules(IResourceServiceProvider provider)
        {
            for (ReferringModule module : new ArrayList<>(pendingModules.values()))
            {
                Map<URI, Integer> lines =
                    bound.timeLeft() && !parseAbandoned ? linesOf(provider, module) : Map.of();
                synchronized (rowsLock)
                {
                    boolean room = addModuleRows(module, lines);
                    pendingModules.remove(module.path());
                    if (!room)
                    {
                        pendingModules.clear();
                        return;
                    }
                }
            }
        }

        /** The lines of one module; a place whose line is not known, for any reason, is left out. */
        private Map<URI, Integer> linesOf(IResourceServiceProvider provider, ReferringModule module)
        {
            if (!codeAfterRead)
            {
                return resolveLines(provider, module);
            }
            try
            {
                // A read and a parse slot per module: neither the model's writers nor other parses wait for the rest.
                Map<URI, Integer> lines = ReadToolExecution.parseOnHostBy(sourceProject, "Read reference lines", //$NON-NLS-1$
                    bound.deadline(), () -> resolveLines(provider, module));
                parseAbandoned = lines == null;
                return lines == null ? Map.of() : lines;
            }
            catch (RuntimeException e)
            {
                Log.warning("Cannot read the reference lines of " + module.path(), e); //$NON-NLS-1$
                return Map.of();
            }
        }

        private Map<URI, Integer> resolveLines(IResourceServiceProvider provider, ReferringModule module)
        {
            Map<URI, Integer> lines = new HashMap<>(readLines(provider, module.sources()));
            // One row past the limit is kept, as the proof of "more"; no line is read for the rest. A row is a line,
            // so places that share one do not use up the limit.
            java.util.Set<Integer> rows = new java.util.HashSet<>();
            for (URI source : module.sources())
            {
                if (rows.size() > bound.limit() || !bound.timeLeft())
                {
                    break;
                }
                rows.add(lines.computeIfAbsent(source, this::knownLine));
            }
            return lines;
        }

        /** The line of {@code source}, or {@code null} when it has none. */
        private Integer knownLine(URI source)
        {
            int line = resolveLine(source);
            return line > 0 ? line : null;
        }

        /**
         * Adds one row per place in the module, with the line {@code lines} gives. The places without a line share
         * one row, and the report then claims no total.
         *
         * @return {@code false} once the rows are past the limit, so no later module is added
         */
        private boolean addModuleRows(ReferringModule module, Map<URI, Integer> lines)
        {
            for (URI source : module.sources())
            {
                if (references.size() > bound.limit())
                {
                    return false;
                }
                Integer line = lines.get(source);
                // The row past the limit is not shown, so its line is not missed.
                if (line == null && references.size() < bound.limit())
                {
                    linesMissing = true;
                    linesUnreadable |= bound.timeLeft();
                }
                addBslReference(module.modulePath(), line == null ? 0 : line, module.path());
            }
            return true;
        }

        /** The lines the module's text gives without loading the module; the rest need {@link #resolveLine}. */
        Map<URI, Integer> readLines(IResourceServiceProvider provider, java.util.Set<URI> sources)
        {
            URI source = sources.iterator().next();
            org.eclipse.xtext.parser.IParser parser = provider == null ? null
                : provider.get(org.eclipse.xtext.parser.IParser.class);
            if (parser == null || !source.isPlatformResource())
            {
                return Map.of();
            }
            try
            {
                var file = ProjectContext.workspaceFile(
                    new org.eclipse.core.runtime.Path(source.trimFragment().toPlatformString(true)));
                return BslReferenceLines.find(parser, BslModuleText.readFileText(file), sources);
            }
            catch (Exception e)
            {
                Log.warning("Cannot read reference lines from the text of " + source.trimFragment(), e); //$NON-NLS-1$
                return Map.of();
            }
        }

        private String extractModulePath(String path)
        {
            if (path == null)
            {
                return "Unknown module"; //$NON-NLS-1$
            }

            // Try to extract meaningful path from URI
            // Example: /project/src/CommonModules/MyModule/Module.bsl
            int srcIdx = path.indexOf(SRC);
            if (srcIdx >= 0)
            {
                return path.substring(srcIdx + 5);
            }

            // Return last segments
            String[] parts = path.split("/"); //$NON-NLS-1$
            if (parts.length >= 3)
            {
                return parts[parts.length - 3] + "/" + parts[parts.length - 2] + "/" + parts[parts.length - 1]; //$NON-NLS-1$ //$NON-NLS-2$
            }

            return path;
        }

        /**
         * The line of one BSL reference, from the referring module loaded as a resource (once per module per
         * search); 0 when it has none. Package-visible so a headless test can count these calls.
         */
        int resolveLine(URI sourceUri)
        {
            return extractLineNumberFromSourceUri(sourceUri);
        }

        /**
         * Extracts line number from sourceEObjectUri by loading the EObject
         * and using NodeModelUtils to get its position.
         */
        private int extractLineNumberFromSourceUri(URI sourceUri)
        {
            if (sourceUri == null)
            {
                return 0;
            }

            try
            {
                // Reuse a single ResourceSet across all references so each .bsl is
                // loaded/parsed at most once. Previously a new detached
                // ResourceSetImpl was created per reference, which re-parsed files
                // and resolved flakily, producing a false "Line 0".
                org.eclipse.emf.ecore.resource.ResourceSet resourceSet = getLineResolveResourceSet(sourceUri);

                // Get just the resource URI (without fragment)
                URI resourceUri = sourceUri.trimFragment();
                org.eclipse.emf.ecore.resource.Resource resource = resourceSet.getResource(resourceUri, true);

                if (resource != null)
                {
                    // Get the EObject by fragment
                    EObject eObject = resource.getEObject(sourceUri.fragment());
                    if (eObject != null)
                    {
                        org.eclipse.xtext.nodemodel.INode node =
                            org.eclipse.xtext.nodemodel.util.NodeModelUtils.findActualNodeFor(eObject);
                        if (node != null)
                        {
                            return node.getStartLine();
                        }
                    }
                }
            }
            catch (Exception e)
            {
                // Fall back to fragment parsing
                Log.error("Error extracting line number from URI: " + sourceUri, e); //$NON-NLS-1$
            }

            // The URI fragment carries a method index, not a line number, so the line
            // cannot be derived here; 0 signals "unknown line".
            return 0;
        }

        /**
         * Lazily creates and caches a single ResourceSet (configured with the BSL
         * Xtext resource factory) reused for every line-resolution load in this
         * find, instead of a detached ResourceSet per reference.
         */
        private org.eclipse.emf.ecore.resource.ResourceSet getLineResolveResourceSet(URI sourceUri)
        {
            if (lineResolveResourceSet == null)
            {
                org.eclipse.emf.ecore.resource.ResourceSet rs =
                    new org.eclipse.emf.ecore.resource.impl.ResourceSetImpl();
                IResourceServiceProvider rsp =
                    IResourceServiceProvider.Registry.INSTANCE.getResourceServiceProvider(sourceUri);
                if (rsp != null)
                {
                    org.eclipse.xtext.resource.XtextResourceFactory factory =
                        rsp.get(org.eclipse.xtext.resource.XtextResourceFactory.class);
                    if (factory != null)
                    {
                        rs.getResourceFactoryRegistry().getExtensionToFactoryMap()
                            .put("bsl", factory); //$NON-NLS-1$
                    }
                }
                lineResolveResourceSet = rs;
            }
            return lineResolveResourceSet;
        }

        private boolean isInternalReference(IBmCrossReference ref)
        {
            IBmObject object = ref.getObject();
            if (object == null)
            {
                return true;
            }

            // Skip transient references
            EStructuralFeature feature = ref.getFeature();
            if (feature != null && feature.isTransient())
            {
                return true;
            }

            // Check package URI - following EDT's isInternal logic
            String packageUri = object.eClass().getEPackage().getNsURI();
            if (packageUri == null)
            {
                return true;
            }

            // Skip dbview package references (EDT's DB_VIEW_PACKAGE_URI)
            if (packageUri.contains("dbview")) //$NON-NLS-1$
            {
                return true;
            }

            // Skip derived command interface (cmi/deriveddata package)
            return packageUri.contains("cmi") && packageUri.contains("deriveddata"); //$NON-NLS-1$ //$NON-NLS-2$
        }

        private String getCategoryFromObject(IBmObject object)
        {
            if (object == null)
            {
                return "Other"; //$NON-NLS-1$
            }

            String className = object.eClass().getName();

            // Map class names to readable categories
            String category = mapClassNameToCategory(className);
            if (category != null)
            {
                return category;
            }

            // Check if it's an MdObject
            if (object instanceof MdObject)
            {
                MdObject mdObject = (MdObject) object;
                return mdObject.eClass().getName();
            }

            return className;
        }

        /**
         * Maps an EClass name to a readable reference category by the same ordered
         * {@code contains} checks as the original inline chain (first match wins),
         * or {@code null} when none matches. Pure helper extracted from
         * {@link #getCategoryFromObject}; the {@code null} result lets the caller
         * apply the unchanged MdObject / raw-class-name fallback.
         */
        private static String mapClassNameToCategory(String className) // NOSONAR reflective/form or transport god-method; further extraction deferred (reflective code)
        {
            if (className.contains("Subsystem")) return "Subsystems"; //$NON-NLS-1$ //$NON-NLS-2$
            if (className.contains("Role")) return "Roles"; //$NON-NLS-1$ //$NON-NLS-2$
            if (className.contains("CommonModule")) return "Common modules"; //$NON-NLS-1$ //$NON-NLS-2$
            if (className.contains("CommonAttribute")) return "Common attributes"; //$NON-NLS-1$ //$NON-NLS-2$
            if (className.contains("EventSubscription")) return "Event subscriptions"; //$NON-NLS-1$ //$NON-NLS-2$
            if (className.contains("ScheduledJob")) return "Scheduled jobs"; //$NON-NLS-1$ //$NON-NLS-2$
            if (className.contains("Form")) return "Forms"; //$NON-NLS-1$ //$NON-NLS-2$
            if (className.contains("Document")) return "Documents"; //$NON-NLS-1$ //$NON-NLS-2$
            if (className.contains("Catalog")) return "Catalogs"; //$NON-NLS-1$ //$NON-NLS-2$
            if (className.contains("Register")) return "Registers"; //$NON-NLS-1$ //$NON-NLS-2$
            if (className.contains("Report")) return "Reports"; //$NON-NLS-1$ //$NON-NLS-2$
            if (className.contains("DataProcessor")) return "Data processors"; //$NON-NLS-1$ //$NON-NLS-2$
            if (className.contains("Command")) return "Commands"; //$NON-NLS-1$ //$NON-NLS-2$
            if (className.contains("TypeDescription")) return "Type descriptions"; //$NON-NLS-1$ //$NON-NLS-2$
            if (className.contains("FunctionalOption")) return "Functional options"; //$NON-NLS-1$ //$NON-NLS-2$
            if (className.contains("Template")) return "Templates"; //$NON-NLS-1$ //$NON-NLS-2$
            return null;
        }

        /**
         * Gets full reference path including the path inside the object to the referring feature.
         * Format: TopObject - FeatureLabel.ObjectName.FeatureLabel...
         * Example: Catalog.Items.Form.ItemForm.Form - Items.List.Items.Owner.Data path
         *
         * Follows EDT's TableItemsFactory algorithm:
         * - Build path from sourceObject up to topObject using eContainer()
         * - For each level: FeatureLabel (localized) + ObjectName (if available)
         */
        private String getFullReferencePath(IBmObject sourceObject, IBmCrossReference ref)
        {
            // Get the top-level container (form, catalog, etc.)
            IBmObject topObject = findTopContainer(sourceObject);
            if (topObject == null)
            {
                return getObjectPath(sourceObject);
            }

            String topPath = topObject.bmGetFqn();
            if (topPath == null || topPath.isEmpty())
            {
                return getObjectPath(sourceObject);
            }

            // Build the inner path EDT-style: FeatureLabel.ObjectName.FeatureLabel...
            String innerPath = buildInnerPathEdtStyle(sourceObject, ref.getFeature());

            // Filter out internal/technical paths that EDT doesn't show
            if (innerPath != null && isInternalPath(innerPath))
            {
                return null; // Signal to skip this reference
            }

            StringBuilder result = new StringBuilder(topPath);
            if (innerPath != null && !innerPath.isEmpty())
            {
                result.append(" - ").append(innerPath); //$NON-NLS-1$
            }

            return result.toString();
        }

        /**
         * Checks if path is internal/technical and should be filtered out.
         * EDT doesn't show references from produced types, form context, db view defs, etc.
         *
         * <p>The prefixes are the language-neutral {@link StringUtils#nameToText} renderings of
         * the derived container features ({@code producedTypes}/{@code formContext}/{@code dbViewDefs}/
         * {@code standardCommands}) — matched via {@link #getFeatureLabel}, which is also neutral.
         * They must NOT be the IDE-locale-dependent labels, or the filter silently misses derived
         * references on a non-English EDT (over-reporting the derived type-system / db-view usages).
         */
        private boolean isInternalPath(String path)
        {
            if (path == null || path.isEmpty())
            {
                return false;
            }

            // Skip paths starting with technical/derived features
            return path.startsWith("Produced types") || path.startsWith("Form context") //$NON-NLS-1$ //$NON-NLS-2$
                || path.startsWith("Db view defs") || path.startsWith("Standard commands"); //$NON-NLS-1$ //$NON-NLS-2$
        }

        /**
         * Finds the top-level container of an object.
         *
         * <p>Guarded against a self-containing / cyclic {@code eContainer()} graph (issue #293 P2): this
         * runs inside the caller's own read transaction (e.g. delete_metadata's predefined-item
         * reference scan), so an unbounded walk would hold that transaction open forever on a malformed
         * model. The guard is an IDENTITY visited-set (not a depth
         * cap): a genuine {@code eContainer()} CYCLE terminates and returns {@code null}, while EVERY
         * finite chain - however deep - still reaches its real top exactly as HEAD did. Returns
         * {@code null} on a top-less or cyclic chain - NOT the last reached non-top object: callers
         * ({@link #getFullReferencePath}) treat a non-null result as a TOP object and call the top-only
         * {@code bmGetFqn()} on it, so returning a non-top would throw. {@code null} is the "no top
         * found" signal every caller already degrades on (a bmIsTop object is the ONLY non-null return).
         */
        private IBmObject findTopContainer(IBmObject object)
        {
            if (object == null)
            {
                return null;
            }

            if (object.bmIsTop())
            {
                return object;
            }

            java.util.Set<EObject> visited =
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            EObject current = (EObject) object;
            while (current != null && visited.add(current))
            {
                if (current instanceof IBmObject && ((IBmObject) current).bmIsTop())
                {
                    return (IBmObject) current;
                }
                current = current.eContainer();
            }

            return null;
        }

        /**
         * Builds the inner path EDT-style: FeatureLabel.ObjectName.FeatureLabel.ObjectName...
         * Following EDT's TableItemsFactory algorithm.
         *
         * @param sourceObject the source object where reference is located
         * @param referenceFeature the feature that contains the reference
         * @return path string like "Items.List.Items.Owner.Data path"
         */
        private String buildInnerPathEdtStyle(IBmObject sourceObject, EStructuralFeature referenceFeature)
        {
            // Build path exactly like EDT's TableItemsFactory.getTopObjectPathToReference
            // Path is built from source up to topObject: Deque<Pair<EObject, EStructuralFeature>>
            Deque<PathSegment> path = new ArrayDeque<>();

            IBmObject parent = sourceObject;
            EStructuralFeature ref = referenceFeature;
            java.util.Set<EObject> visited =
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

            do
            {
                path.addFirst(new PathSegment((EObject) parent, ref));
                // The path ends at the top object. Below it, guard against a self-containing / cyclic
                // eContainer graph (issue #293 P2) with an IDENTITY visited-set: stop on a true cycle rather
                // than loop forever holding the caller's read transaction open (render whatever path was
                // gathered, never throw), while every FINITE chain renders in full exactly as HEAD did.
                if (parent.bmIsTop() || !visited.add((EObject) parent))
                {
                    break;
                }
                ref = ((EObject) parent).eContainingFeature();
                EObject container = ((EObject) parent).eContainer();
                parent = container instanceof IBmObject ? (IBmObject) container : null;
            }
            while (parent != null);

            if (path.isEmpty())
            {
                return referenceFeature != null ? getFeatureLabel(referenceFeature) : null;
            }

            return buildPathString(path);
        }

        /**
         * Renders the EDT-style path string from the segment deque built by
         * {@link #buildInnerPathEdtStyle}. Consumes the (already non-empty) deque
         * head-first, exactly as the inline tail it was extracted from: same
         * feature-label seeding, same null-segment skipping, same redundant
         * "Items" collapsing, same empty-to-{@code null} mapping.
         *
         * @param path the non-empty segment deque, top object first
         * @return the rendered path, or {@code null} when nothing renders
         */
        private String buildPathString(Deque<PathSegment> path)
        {
            // Build path string exactly like EDT:
            // referenceName = featureLabel(topObjectPair.second)
            // for each segment: referenceName + "." + objectName + "." + featureLabel
            PathSegment topObjectPair = path.pollFirst();

            // Start with feature label of the first segment
            StringBuilder referenceName = new StringBuilder();
            if (topObjectPair.feature != null)
            {
                String label = getFeatureLabel(topObjectPair.feature);
                if (label != null)
                {
                    referenceName.append(label);
                }
            }

            // For remaining segments, add objectName.featureLabel
            // Optimization: skip redundant "Items" in path (e.g., Items.X.Items.Y -> Items.X.Y)
            String prevFeatureLabel = referenceName.length() > 0 ? referenceName.toString() : null;
            for (PathSegment segment : path)
            {
                String nextSegmentName = getSegmentObjectName(segment.object);
                // EDT skips segments where getSegmentName returns null!
                if (nextSegmentName == null)
                {
                    continue;
                }

                String currentFeatureLabel = getFeatureLabel(segment.feature);

                if (referenceName.length() > 0)
                {
                    referenceName.append("."); //$NON-NLS-1$
                }
                referenceName.append(nextSegmentName);

                // Skip adding featureLabel if it's "Items" and the previous featureLabel was also "Items"
                // This removes redundant ".Items" in paths like "Items.X.Items.Y" -> "Items.X.Y"
                boolean isItemsFeature = "Items".equals(currentFeatureLabel); //$NON-NLS-1$
                boolean prevWasItems = "Items".equals(prevFeatureLabel); //$NON-NLS-1$

                if (!isItemsFeature || !prevWasItems)
                {
                    referenceName.append("."); //$NON-NLS-1$
                    referenceName.append(currentFeatureLabel);
                }

                prevFeatureLabel = currentFeatureLabel;
            }

            return referenceName.length() > 0 ? referenceName.toString() : null;
        }

        /**
         * Gets a language-neutral label for a feature from its programmatic name.
         *
         * <p>Deliberately NOT {@code Functions.featureToLabel()}: that resolves through the IDE
         * locale ({@code IFeatureNameLocalizationProvider}) and yields Russian labels on a Russian
         * EDT, which (a) breaks the English-only tool surface and (b) makes {@link #isInternalPath}
         * miss the derived containers (they stop matching the English prefixes), silently
         * over-reporting derived type-system / db-view references. {@link StringUtils#nameToText}
         * is the same neutral fallback EDT itself uses, so the rendering stays deterministic across
         * locales (e.g. {@code producedTypes} -> "Produced types", {@code dataPath} -> "Data path").
         */
        private String getFeatureLabel(EStructuralFeature feature)
        {
            if (feature == null)
            {
                return null;
            }
            try
            {
                String label = StringUtils.nameToText(feature.getName());
                if (label != null && !label.isEmpty())
                {
                    return label;
                }
            }
            catch (Exception e)
            {
                // Ignore and fall back
            }
            // Fallback: capitalize feature name
            return capitalizeFirst(feature.getName());
        }

        /**
         * Gets the name of an object for path segment (following EDT's getSegmentName pattern).
         */
        private String getSegmentObjectName(EObject object)
        {
            // NamedElement has getName() - covers form items, commands, etc.
            if (object instanceof NamedElement)
            {
                return ((NamedElement) object).getName();
            }
            // MdObject also has getName()
            if (object instanceof MdObject)
            {
                return ((MdObject) object).getName();
            }
            // PredefinedItem (Catalog / CCT / ChartOfAccounts / ChartOfCalculationTypes predefined
            // items) exposes getName() but is neither a NamedElement nor an MdObject, so without this
            // branch its path segment is dropped as null (skipped above) and an incoming reference -
            // e.g. a calc type sibling's base / displaced / leading list (issue #296) - would render
            // only the containing "Predefined" set, never the citing item's own Name.
            if (object instanceof PredefinedItem)
            {
                return ((PredefinedItem) object).getName();
            }
            // For ExtInfo (form extension info), return EClass name
            // Check by class name to avoid dependency on form bundle
            String className = object.eClass().getName();
            if (className.endsWith("ExtInfo")) //$NON-NLS-1$
            {
                return className;
            }
            return null;
        }

        /**
         * Helper class to hold path segment information (like EDT's Pair<EObject, EStructuralFeature>).
         */
        private static class PathSegment
        {
            final EObject object;
            final EStructuralFeature feature;

            PathSegment(EObject object, EStructuralFeature feature)
            {
                this.object = object;
                this.feature = feature;
            }
        }

        private String getObjectPath(IBmObject object)
        {
            if (object == null)
            {
                return "Unknown"; //$NON-NLS-1$
            }

            // Try to get FQN (for top-level objects)
            try
            {
                if (object.bmIsTop())
                {
                    String fqn = object.bmGetFqn();
                    if (fqn != null && !fqn.isEmpty())
                    {
                        // Make FQN more readable: "Catalog.Items.Form.ItemForm.Form" -> "Catalog.Items / Form.ItemForm"
                        return formatFqn(fqn);
                    }
                }
                else
                {
                    // For nested objects, build path from container to this object
                    return buildNestedObjectPath(object);
                }
            }
            catch (Exception e)
            {
                // Ignore
            }

            return getObjectPathFromUriOrClass(object);
        }

        /**
         * Derives an object path from its URI (preferring the part after "/src/"),
         * falling back to the EClass name when no URI path is available.
         */
        private String getObjectPathFromUriOrClass(IBmObject object)
        {
            // Try to get URI path
            if (object instanceof EObject)
            {
                org.eclipse.emf.common.util.URI uri = EcoreUtil.getURI((EObject) object);
                if (uri != null)
                {
                    String path = uri.path();
                    if (path != null)
                    {
                        // Extract meaningful part
                        int srcIdx = path.indexOf(SRC);
                        if (srcIdx >= 0)
                        {
                            return path.substring(srcIdx + 5);
                        }
                        return path;
                    }
                }
            }

            // Fallback to class name
            return object.eClass().getName();
        }

        /**
         * Builds path for nested objects like attributes, dimensions, etc.
         * Example: Catalog.ItemKeys.Attribute.Item or InformationRegister.Barcodes.Dimension.Barcode
         */
        private String buildNestedObjectPath(IBmObject object)
        {
            StringBuilder path = new StringBuilder();
            EObject current = (EObject) object;
            List<String> parts = new ArrayList<>();
            java.util.Set<EObject> visited =
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

            // Walk up the containment hierarchy
            while (current != null && visited.add(current))
            {
                String part = getObjectPart(current);
                if (part != null && !part.isEmpty())
                {
                    parts.add(0, part);
                }

                if (current instanceof IBmObject && ((IBmObject) current).bmIsTop())
                {
                    break;
                }

                current = current.eContainer();
            }

            // Join parts
            for (int i = 0; i < parts.size(); i++)
            {
                if (i > 0)
                {
                    path.append("."); //$NON-NLS-1$
                }
                path.append(parts.get(i));
            }

            return formatFqn(path.toString());
        }

        /**
         * Gets a meaningful part name for an object in the path.
         */
        private String getObjectPart(EObject object)
        {
            if (object instanceof IBmObject && ((IBmObject) object).bmIsTop())
            {
                // Top-level object - use FQN
                String fqn = ((IBmObject) object).bmGetFqn();
                return fqn != null ? fqn : object.eClass().getName();
            }

            // Get containing feature name (like "attributes", "dimensions")
            EReference containingFeature = object.eContainmentFeature();
            String featureName = containingFeature != null ?
                capitalizeFirst(containingFeature.getName()) : null;

            // Get object name if available
            String objectName = null;
            if (object instanceof com._1c.g5.v8.dt.metadata.mdclass.MdObject)
            {
                objectName = ((com._1c.g5.v8.dt.metadata.mdclass.MdObject) object).getName();
            }
            else if (object instanceof com._1c.g5.v8.dt.metadata.mdclass.BasicFeature)
            {
                objectName = ((com._1c.g5.v8.dt.metadata.mdclass.BasicFeature) object).getName();
            }

            if (objectName != null && !objectName.isEmpty())
            {
                // Format: FeatureType.ObjectName (e.g., "Attribute.Item")
                if (featureName != null && isCollectionFeature(featureName))
                {
                    // Convert plural to singular: "attributes" -> "Attribute"
                    return singularize(featureName) + "." + objectName; //$NON-NLS-1$
                }
                return objectName;
            }

            return null;
        }

        private String capitalizeFirst(String str)
        {
            if (str == null || str.isEmpty())
            {
                return str;
            }
            return Character.toUpperCase(str.charAt(0)) + str.substring(1);
        }

        private boolean isCollectionFeature(String name)
        {
            return name.endsWith("s") || name.equals("Content"); //$NON-NLS-1$ //$NON-NLS-2$
        }

        private String singularize(String name)
        {
            if (name == null || name.isEmpty())
            {
                return name;
            }
            // Convert common plurals: attributes -> Attribute, dimensions -> Dimension
            if (name.endsWith("ies")) //$NON-NLS-1$
            {
                return name.substring(0, name.length() - 3) + "y"; //$NON-NLS-1$
            }
            if (name.endsWith("ses")) //$NON-NLS-1$
            {
                return name.substring(0, name.length() - 2);
            }
            if (name.endsWith("s") && !name.endsWith("ss")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                return name.substring(0, name.length() - 1);
            }
            return name;
        }

        /**
         * Formats FQN to be more readable.
         * Examples:
         * - "Catalog.Items.Form.ItemForm.Form" -> "Catalog.Items / Form.ItemForm"
         * - "Catalog.Items.Attribute.Code" -> "Catalog.Items / Attribute.Code"
         * - "CommonModule.GetItemInfo" -> "CommonModule.GetItemInfo"
         */
        private String formatFqn(String fqn)
        {
            if (fqn == null || fqn.isEmpty())
            {
                return fqn;
            }

            // Remove leading slash if present
            if (fqn.startsWith("/")) //$NON-NLS-1$
            {
                fqn = fqn.substring(1);
            }

            // Split by dots
            String[] parts = fqn.split("\\."); //$NON-NLS-1$
            if (parts.length <= 2)
            {
                return fqn; // Already short enough
            }

            // Check for known patterns: Type.Name.SubType.SubName.SubSubType
            // Keep first 2 parts (main object), then summarize the rest
            StringBuilder sb = new StringBuilder();
            sb.append(parts[0]).append(".").append(parts[1]); //$NON-NLS-1$

            if (parts.length > 2)
            {
                sb.append(" / "); //$NON-NLS-1$
                // Skip duplicate type at the end (like "Form.ItemForm.Form" -> "Form.ItemForm")
                int endIdx = parts.length;
                if (parts.length >= 4 && parts[parts.length - 1].equals("Form")) //$NON-NLS-1$
                {
                    endIdx = parts.length - 1;
                }
                for (int i = 2; i < endIdx; i++)
                {
                    if (i > 2)
                    {
                        sb.append("."); //$NON-NLS-1$
                    }
                    sb.append(parts[i]);
                }
            }

            return sb.toString();
        }

        public int getTotalCount()
        {
            return references.size();
        }

        public List<ReferenceInfo> getAllReferences()
        {
            return new ArrayList<>(references);
        }
    }
}
