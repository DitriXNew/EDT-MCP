// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.metadata.adopt;

import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionResults.KEY_CASCADED_COUNT;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionResults.KEY_CASCADED_OBJECTS;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionResults.KEY_EXTENSION_PROJECT;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionResults.KEY_PERSISTED;
import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionResults.KEY_WARNING;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.md.extension.adopt.IModelObjectAdopter;
import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.FormType;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.PredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.XDTOPackage;
import com._1c.g5.v8.dt.moxel.SpreadsheetDocument;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.adopt.SnapshotDiff.Difference;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTopObjects;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.PredefinedLookup;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.UnsavedModelContexts;
import com.ditrix.edt.mcp.server.utils.WriteScope;

/**
 * The {@code status} and {@code update} actions of {@code adopt_metadata_object}: whether an adopted copy is behind
 * its source in the base configuration, and EDT's own update of the copy from that source
 * ({@link IModelObjectAdopter#updateAdopted}, the operation behind EDT's "Update adopted form").
 */
public final class AdoptedUpdate
{
    public static final String STATUS = "status"; //$NON-NLS-1$
    public static final String UPDATE = "update"; //$NON-NLS-1$

    public static final String KEY_UPDATABLE = "updatable"; //$NON-NLS-1$
    public static final String KEY_STALENESS = "staleness"; //$NON-NLS-1$
    public static final String KEY_DIFFERENCES = "differences"; //$NON-NLS-1$
    public static final String KEY_DIFFERENCE_COUNT = "differenceCount"; //$NON-NLS-1$
    public static final String KEY_KIND = "kind"; //$NON-NLS-1$
    public static final String KEY_APPLIED = "appliedDifferences"; //$NON-NLS-1$
    public static final String KEY_APPLIED_COUNT = "appliedDifferenceCount"; //$NON-NLS-1$

    public static final String UP_TO_DATE = "upToDate"; //$NON-NLS-1$
    public static final String BEHIND = "behind"; //$NON-NLS-1$
    public static final String NOT_TRACKED = "notTracked"; //$NON-NLS-1$

    /** The most differences an answer lists; {@code differenceCount} gives the total. */
    static final int MAX_LISTED = 50;

    /** What EDT can update, for a refusal. */
    static final String UPDATABLE_KINDS = "managed forms (with their adopted attributes, commands and parameters), " //$NON-NLS-1$
        + "templates, styles, predefined items and XDTO packages"; //$NON-NLS-1$

    private static final String TASK = "adopt_metadata_object: inspect adopted copy"; //$NON-NLS-1$

    private AdoptedUpdate()
    {
    }

    /**
     * What an address names for an update: the object EDT checks for adoption, and the object EDT's updater takes
     * (a managed form's content, an XDTO package's content, otherwise the object itself).
     *
     * @param kind a word for the answer
     * @param adoptable what {@code isAdopted} is asked about
     * @param updatable what {@code updateAdopted} is given, or {@code null} when EDT cannot update this kind
     */
    record Subject(String kind, EObject adoptable, EObject updatable)
    {
    }

    /** The staleness of a copy: its state, the differences, and why it is not tracked. */
    record Staleness(String state, List<Difference> differences, String note)
    {
        static Staleness notTracked(String note)
        {
            return new Staleness(NOT_TRACKED, List.of(), note);
        }

        static Staleness of(List<Difference> differences)
        {
            return new Staleness(differences.isEmpty() ? UP_TO_DATE : BEHIND, differences, null);
        }
    }

    /** One inspection, detached from its reads; {@code updateSource} is EDT's object, handed to its updater. */
    record Inspection(String error, Subject subject, boolean updatable, Staleness staleness, EObject updateSource,
        List<String> copyTopFqns)
    {
    }

    /**
     * Resolves what {@code normFqn} names, inside a read of the base project.
     *
     * @return the subject, or {@code null} when the address names nothing
     */
    static Subject subject(MetadataScope scope, String normFqn)
    {
        PredefinedWriter.PredefinedRef predefined = PredefinedWriter.parseRef(normFqn);
        if (predefined != null)
        {
            MdObject owner = MetadataNodeResolver.resolveAddress(scope, predefined.ownerFqn(), false);
            PredefinedItem item = owner == null ? null : PredefinedLookup.findByName(owner, predefined.itemName);
            return item == null ? null : new Subject("predefined item", item, item); //$NON-NLS-1$
        }
        MdObject object = MetadataNodeResolver.resolveAddress(scope, normFqn, AdoptionSource.YO_FALLBACK);
        if (object == null)
        {
            return null;
        }
        if (object instanceof BasicForm form)
        {
            boolean managed = form.getFormType() == FormType.MANAGED && form.getForm() instanceof Form;
            return new Subject(managed ? "form" : "ordinary form", form, managed ? form.getForm() : null); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (object instanceof XDTOPackage xdto)
        {
            return new Subject("XDTO package", xdto, xdto.getPackage()); //$NON-NLS-1$
        }
        if (object instanceof BasicTemplate)
        {
            return new Subject("template", object, object); //$NON-NLS-1$
        }
        return new Subject(object.eClass().getName(), object, object);
    }

    /** The answer of {@code action='status'}. */
    public static String statusAnswer(IProject base, Supplier<MetadataScope> scope, String normFqn, IExtensionProject target,
        IModelObjectAdopter adopter)
    {
        Inspection inspection = inspect(base, scope, normFqn, target, adopter);
        WriteScope.recordNothingQueued();
        if (inspection.error() != null)
        {
            return inspection.error();
        }
        ToolResult result = header(STATUS, normFqn, target, inspection);
        String advice;
        if (!inspection.updatable())
        {
            advice = notUpdatableText(normFqn, inspection.subject());
        }
        else if (BEHIND.equals(inspection.staleness().state()))
        {
            advice = "The adopted copy is behind its source. Call adopt_metadata_object with action='update' to " //$NON-NLS-1$
                + "bring the source's changes into the extension."; //$NON-NLS-1$
        }
        else if (UP_TO_DATE.equals(inspection.staleness().state()))
        {
            advice = "The adopted copy matches its source; there is nothing to update."; //$NON-NLS-1$
        }
        else
        {
            advice = inspection.staleness().note() + " action='update' re-copies it from the source."; //$NON-NLS-1$
        }
        return result.put(McpKeys.MESSAGE, advice).toJson();
    }

    /**
     * The answer of {@code action='update'}: EDT's update on its own thread (never inside a read of ours), the export
     * of every top object it touched, and the staleness read again afterwards.
     */
    public static String updateAnswer(IProject base, Supplier<MetadataScope> scope, String normFqn, IExtensionProject target,
        IModelObjectAdopter adopter)
    {
        String extName = target.getProject().getName();
        // Claimed before any read: a second update dispatched while the first pumps the UI loop must not wait
        // there for the model the first one is writing.
        try (AdoptedUpdateRun.Lease lease = AdoptedUpdateRun.tryBegin(extName))
        {
            if (lease == null)
            {
                return ToolResult.error(busyText(extName)).put("fqn", canonical(normFqn)) //$NON-NLS-1$
                    .put(KEY_EXTENSION_PROJECT, extName).toJson();
            }
            return updateClaimed(base, scope, normFqn, target, adopter);
        }
    }

    private static String updateClaimed(IProject base, Supplier<MetadataScope> scope, String normFqn,
        IExtensionProject target, IModelObjectAdopter adopter)
    {
        Inspection before = inspect(base, scope, normFqn, target, adopter);
        if (before.error() != null)
        {
            return before.error();
        }
        String fqn = canonical(normFqn);
        String extName = target.getProject().getName();
        if (!before.updatable())
        {
            return ToolResult.error(notUpdatableText(normFqn, before.subject())).put("fqn", fqn) //$NON-NLS-1$
                .put(KEY_EXTENSION_PROJECT, extName).toJson();
        }
        String unsaved = unsavedRefusal(base, target.getProject());
        if (unsaved != null)
        {
            return ToolResult.error(unsaved).toJson();
        }
        IBmModel extensionModel = AdoptionProjects.extensionModel(target);
        if (extensionModel == null)
        {
            return ToolResult.error(notBegun("extension '" + extName + "' cannot be read yet; it is still loading") //$NON-NLS-1$ //$NON-NLS-2$
                + " " + McpConstants.RETRY_SAME_CALL_LATER).toJson(); //$NON-NLS-1$
        }
        List<String> topsBefore = MetadataTopObjects.snapshot(extensionModel);

        WriteScope.recordUndeterminable("EDT's adopted-object updater may change the extension before it fails", //$NON-NLS-1$
            Collections.singletonList(extName));
        // EDT's own handler passes the object it holds; every access of a BM object outside the read it came from
        // rebinds it to the accessing transaction, or to the global object when there is none.
        EObject source = before.updateSource();
        Throwable failure = AdoptedUpdateRun.runToEnd(
            () -> adopter.updateAdopted(source, target, new NullProgressMonitor()));
        if (failure != null)
        {
            return ToolResult.error("EDT's update of '" + fqn + "' in extension '" + extName + "' failed: " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + PlatformFailures.describe(failure) + ". It may have changed the extension before it failed: " //$NON-NLS-1$
                + "check it with get_project_errors and adopt_metadata_object action='status' before updating again.") //$NON-NLS-1$
                .put("fqn", fqn).put(KEY_EXTENSION_PROJECT, extName).toJson(); //$NON-NLS-1$
        }
        WriteScope.recordWrite(target.getProject());

        List<String> cascaded = new ArrayList<>(MetadataTopObjects.snapshot(extensionModel));
        cascaded.removeAll(new java.util.HashSet<>(topsBefore));
        Collections.sort(cascaded);
        Set<String> dirty = new LinkedHashSet<>(before.copyTopFqns());
        dirty.addAll(cascaded);
        if (!cascaded.isEmpty())
        {
            dirty.add("Configuration"); //$NON-NLS-1$
        }
        boolean persisted = BmTransactions.forceExportToDisk(target.getProject(), new ArrayList<>(dirty));

        Inspection after = inspect(base, scope, normFqn, target, adopter);
        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, "updated") //$NON-NLS-1$
            .put("fqn", fqn) //$NON-NLS-1$
            .put(KEY_EXTENSION_PROJECT, extName)
            .put(KEY_KIND, before.subject().kind())
            .put(KEY_PERSISTED, persisted);
        putDifferences(result, KEY_APPLIED, KEY_APPLIED_COUNT, before.staleness());
        if (after.error() == null)
        {
            result.put(KEY_STALENESS, after.staleness().state());
        }
        if (!cascaded.isEmpty())
        {
            result.put(KEY_CASCADED_OBJECTS, cascaded.subList(0, Math.min(cascaded.size(), 100)))
                .put(KEY_CASCADED_COUNT, cascaded.size());
        }
        String message = "EDT updated the adopted copy from its source. Run get_project_errors on the extension " //$NON-NLS-1$
            + "to confirm the result."; //$NON-NLS-1$
        if (before.updateSource() instanceof Form)
        {
            message += " EDT merged the source's changes into the extension's form and kept the extension's own " //$NON-NLS-1$
                + "changes; the form module is not merged."; //$NON-NLS-1$
        }
        if (after.error() == null && BEHIND.equals(after.staleness().state()))
        {
            result.put(KEY_WARNING, "After EDT's update the stored base copy still differs from the source in " //$NON-NLS-1$
                + after.staleness().differences().size() + " place(s); EDT reports merge problems only in its own " //$NON-NLS-1$
                + "log. Inspect the form, then call action='status' for the remaining differences."); //$NON-NLS-1$
        }
        return result.put(McpKeys.MESSAGE, message).toJson();
    }

    /** Reads both projects: the subject in the base, its copy in the extension, and the staleness of the copy. */
    static Inspection inspect(IProject base, Supplier<MetadataScope> scope, String normFqn, IExtensionProject target,
        IModelObjectAdopter adopter)
    {
        String extName = target.getProject().getName();
        return ReadToolExecution.readOnHost(base, TASK, () -> ReadToolExecution.readOnHost(target.getProject(), TASK,
            () -> inspectInRead(scope.get(), normFqn, target, adopter, extName)));
    }

    private static Inspection inspectInRead(MetadataScope scope, String normFqn, IExtensionProject target,
        IModelObjectAdopter adopter, String extName)
    {
        String fqn = canonical(normFqn);
        Subject subject = scope == null ? null : subject(scope, normFqn);
        if (subject == null)
        {
            return failed(ToolResult.error(AdoptionProjects.sourceNotFound(normFqn)
                + " Predefined items are addressed as 'Type.Name.Predefined.Item'.").toJson()); //$NON-NLS-1$
        }
        EObject copy;
        try
        {
            copy = adopter.isAdoptable(subject.adoptable()) && adopter.isAdopted(subject.adoptable(), target)
                ? adopter.getAdopted(subject.adoptable(), target) : null;
        }
        catch (RuntimeException e)
        {
            copy = null; // EDT refuses the question for an object it cannot adopt
        }
        if (copy == null)
        {
            return failed(ToolResult.error("'" + fqn + "' is not adopted in extension '" + extName //$NON-NLS-1$ //$NON-NLS-2$
                + "', so it has no adopted copy to check or update. Adopt it first with adopt_metadata_object " //$NON-NLS-1$
                + "(action='adopt'), or pass the extension that adopted it as extensionProjectName.") //$NON-NLS-1$
                .put("fqn", fqn).put(KEY_EXTENSION_PROJECT, extName).toJson()); //$NON-NLS-1$
        }
        boolean updatable = isUpdatable(adopter, subject, target);
        Staleness staleness = staleness(subject, copy);
        return new Inspection(null, subject, updatable, staleness, subject.updatable(),
            copyTopFqns(adopter, subject, copy, target));
    }

    private static boolean isUpdatable(IModelObjectAdopter adopter, Subject subject, IExtensionProject target)
    {
        try
        {
            return subject.updatable() != null && adopter.isAdoptable(subject.updatable())
                && adopter.isUpdatable(subject.updatable(), target);
        }
        catch (RuntimeException e)
        {
            return false;
        }
    }

    /** The staleness of the copy, for the kinds whose copy keeps the source as it was adopted. */
    static Staleness staleness(Subject subject, EObject copy)
    {
        if (subject.updatable() instanceof Form source && copy instanceof BasicForm adoptedMd
            && adoptedMd.getForm() instanceof Form extensionForm)
        {
            Form stored = extensionForm.getBaseForm();
            if (stored == null)
            {
                return Staleness.notTracked("The adopted form keeps no base copy of its source, so whether it is " //$NON-NLS-1$
                    + "behind cannot be told."); //$NON-NLS-1$
            }
            FormSnapshotFilter filter = FormSnapshotFilter.forExtensionForm(extensionForm);
            return Staleness.of(SnapshotDiff.compare(ModelSnapshot.of(source, filter), ModelSnapshot.of(stored, filter)));
        }
        if (subject.adoptable() instanceof BasicTemplate template && template.getTemplate() instanceof SpreadsheetDocument sheet
            && copy instanceof BasicTemplate adopted && adopted.getTemplate() instanceof SpreadsheetDocument adoptedSheet)
        {
            SpreadsheetDocument stored = adoptedSheet.getBaseSheet();
            if (stored == null)
            {
                return Staleness.notTracked("The adopted template keeps no base copy of its source, so whether it " //$NON-NLS-1$
                    + "is behind cannot be told."); //$NON-NLS-1$
            }
            return Staleness.of(SnapshotDiff.compare(ModelSnapshot.of(sheet, SHEET_FILTER), ModelSnapshot.of(stored, SHEET_FILTER)));
        }
        return Staleness.notTracked("EDT keeps no copy of the source for an adopted " + subject.kind() //$NON-NLS-1$
            + ", so whether it is behind cannot be told."); //$NON-NLS-1$
    }

    /** A spreadsheet's base copy is the source copied whole and marked read-only. */
    static final ModelSnapshot.Filter SHEET_FILTER = new ModelSnapshot.Filter()
    {
        @Override
        public boolean includes(EObject owner, org.eclipse.emf.ecore.EStructuralFeature feature)
        {
            return !"baseSheet".equals(feature.getName()) && !"trueReadOnly".equals(feature.getName()); //$NON-NLS-1$ //$NON-NLS-2$
        }
    };

    /** The top objects of the copy an update rewrites: its own, its content's, and a form's base copy. */
    private static List<String> copyTopFqns(IModelObjectAdopter adopter, Subject subject, EObject copy,
        IExtensionProject target)
    {
        Set<String> fqns = new LinkedHashSet<>();
        addTop(fqns, copy);
        if (subject.updatable() != null && subject.updatable() != subject.adoptable())
        {
            try
            {
                EObject content = adopter.getAdopted(subject.updatable(), target);
                addTop(fqns, content);
                if (content instanceof Form form)
                {
                    addTop(fqns, form.getBaseForm());
                }
            }
            catch (RuntimeException e)
            {
                // The content's copy is found again by the export of the owner.
            }
        }
        if (copy instanceof BasicTemplate template)
        {
            addTop(fqns, template.getTemplate());
        }
        return new ArrayList<>(fqns);
    }

    private static void addTop(Set<String> fqns, EObject object)
    {
        if (object instanceof IBmObject bm)
        {
            IBmObject top = bm.bmIsTop() ? bm : bm.bmGetTopObject();
            String fqn = top == null ? null : top.bmGetFqn();
            if (fqn != null && !fqn.isEmpty())
            {
                fqns.add(fqn);
            }
        }
    }

    private static String unsavedRefusal(IProject base, IProject extension)
    {
        try
        {
            UnsavedModelContexts.Result inspected = UnsavedModelContexts.inspect(List.of(base, extension), project -> {
                BmModelResolver.Resolution resolution = BmModelResolver.resolve(project);
                return resolution.isAvailable() ? resolution.getModel() : null;
            });
            if (!inspected.isVerified())
            {
                return notBegun("'" + inspected.unverifiedProject() //$NON-NLS-1$
                    + "' could not be checked for unsaved editor changes; it is still loading") //$NON-NLS-1$
                    + " " + McpConstants.RETRY_SAME_CALL_LATER; //$NON-NLS-1$
            }
            if (!inspected.dirtyProjects().isEmpty())
            {
                return notBegun("open EDT editors hold unsaved changes in " //$NON-NLS-1$
                    + String.join(", ", inspected.dirtyProjects()) + ", and EDT's update merges what is saved") //$NON-NLS-1$ //$NON-NLS-2$
                    + " " + String.format(Locale.ROOT, McpConstants.ASK_USER_THEN_RETRY, "save or discard them"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return null;
        }
        catch (RuntimeException e)
        {
            return notBegun("checking for unsaved editor changes failed: " + PlatformFailures.describe(e)) //$NON-NLS-1$
                + " " + McpConstants.RETRY_SAME_CALL_LATER; //$NON-NLS-1$
        }
    }

    /** An update refused before EDT was asked to run it: why, and that nothing ran. */
    public static String notBegun(String why)
    {
        return String.format(Locale.ROOT, McpConstants.EDT_DID_NOT_START, "the update of the adopted object", why) //$NON-NLS-1$
            + " " + McpConstants.NOTHING_RAN; //$NON-NLS-1$
    }

    private static ToolResult header(String action, String normFqn, IExtensionProject target, Inspection inspection)
    {
        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, action)
            .put("fqn", canonical(normFqn)) //$NON-NLS-1$
            .put(KEY_EXTENSION_PROJECT, target.getProject().getName())
            .put(KEY_KIND, inspection.subject().kind())
            .put(KEY_UPDATABLE, inspection.updatable())
            .put(KEY_STALENESS, inspection.staleness().state());
        putDifferences(result, KEY_DIFFERENCES, KEY_DIFFERENCE_COUNT, inspection.staleness());
        return result;
    }

    private static void putDifferences(ToolResult result, String listKey, String countKey, Staleness staleness)
    {
        if (NOT_TRACKED.equals(staleness.state()))
        {
            return;
        }
        List<Difference> differences = staleness.differences();
        result.put(countKey, differences.size()).put(listKey, differences.stream().limit(MAX_LISTED)
            .map(Difference::toMap).collect(Collectors.toList()));
    }

    /** The refusal while an earlier update of the same extension is still running. */
    static String busyText(String extension)
    {
        return notBegun("an update of an adopted object in extension '" + extension //$NON-NLS-1$
            + "' is still running, as an earlier call stopped waiting for it") + " Wait, then call " //$NON-NLS-1$ //$NON-NLS-2$
            + "adopt_metadata_object with action='status' to see where the copy stands before updating again."; //$NON-NLS-1$
    }

    /** The answer when the caller stopped waiting for an update that may still be running. */
    public static String timeoutText(long seconds)
    {
        return String.format(Locale.ROOT, McpConstants.OPERATION_DID_NOT_FINISH, "adopt_metadata_object update", seconds) //$NON-NLS-1$
            + McpConstants.ENDS_THE_WAIT + " EDT's update keeps running and may change the extension. Another update of that extension " //$NON-NLS-1$
            + "is refused until this one ends; call adopt_metadata_object with action='status' to see whether the " //$NON-NLS-1$
            + "copy is up to date."; //$NON-NLS-1$
    }

    static String notUpdatableText(String normFqn, Subject subject)
    {
        String fqn = canonical(normFqn);
        String why = "ordinary form".equals(subject.kind()) ? "it is an ordinary form" //$NON-NLS-1$ //$NON-NLS-2$
            : "EDT has no updater for an adopted " + subject.kind(); //$NON-NLS-1$
        return "EDT cannot update the adopted copy of '" + fqn + "': " + why + ". EDT updates " + UPDATABLE_KINDS //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + ". Change the adopted copy in the extension with modify_metadata instead."; //$NON-NLS-1$
    }

    private static Inspection failed(String error)
    {
        return new Inspection(error, null, false, null, null, List.of());
    }

    static String canonical(String normFqn)
    {
        String canonical = MetadataTypeUtils.toCanonicalEnglishFqn(normFqn);
        return canonical == null ? normFqn : canonical;
    }

    /** The action named by {@code value}, or {@code null} when it names none. */
    public static String action(String value)
    {
        if (value == null || value.isBlank())
        {
            return "adopt"; //$NON-NLS-1$
        }
        String action = value.trim().toLowerCase(Locale.ROOT);
        return List.of("adopt", STATUS, UPDATE).contains(action) ? action : null; //$NON-NLS-1$
    }
}
