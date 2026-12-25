/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.adopt;

import static com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionLookup.sourceForWrite;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.core.event.BmAssociationEvent;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.md.extension.adopt.IModelObjectAdopter;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.AutosortedAdditions;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.MetadataAutoSort;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;
import com.ditrix.edt.mcp.server.utils.WorkspaceModelWrite;
import com.ditrix.edt.mcp.server.utils.WriteScope;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.ecore.EObject;

public final class AdoptionTransaction
{
    private AdoptionTransaction() { }

    public static AdoptionWrite adoptUnderWorkspaceRule(IWorkspace workspace, IBmModel model,
        IModelObjectAdopter adopter, EObject original, MetadataScope sourceScope, String sourceFqn,
        IExtensionProject target) throws CoreException
    {
        return WorkspaceModelWrite.run(workspace, model, "adopt_metadata_object", () -> adoptWithChanges(model, adopter,
            () -> sourceForWrite(original, sourceScope, sourceFqn), target));
    }

    /** Adopt in one global write and attribute only the objects attached by that task's commit event. */
    public static AdoptionWrite adoptWithChanges(IBmModel model, IModelObjectAdopter adopter, EObject source,
        IExtensionProject target)
    {
        return adoptWithChanges(model, adopter, () -> source, target);
    }

    private static AdoptionWrite adoptWithChanges(IBmModel model, IModelObjectAdopter adopter,
        java.util.function.Supplier<EObject> sourceResolver, IExtensionProject target)
    {
        AtomicReference<Set<Long>> associatedIds = new AtomicReference<>();
        List<String> requested = new ArrayList<>();
        Long adoptedId = BmTransactions.writeInGlobalContext(model, "adopt_metadata_object", (tx, monitor) -> { //$NON-NLS-1$
            return attach(tx, adopter, sourceResolver, target, requested);
        }, event -> associatedIds.set(associated(event.getAssociationEvent())));
        if (adoptedId == null)
        {
            return new AdoptionWrite(null, new AdoptionChanges(Collections.emptyList(), Collections.emptyList()));
        }
        WriteScope.recordWrite(target.getProject());
        Set<Long> ids = associatedIds.get();
        if (ids == null)
        {
            return new AdoptionWrite(adoptedId, AdoptionChanges.unavailable(requested,
                "EDT did not report its transaction additions")); //$NON-NLS-1$
        }
        AdoptionChanges changes;
        try
        {
            changes = BmTransactions.read(model, "adopt_metadata_object: read committed additions", //$NON-NLS-1$
                (tx, monitor) -> additions(tx, ids, requested));
        }
        catch (RuntimeException e)
        {
            Log.info("adopt_metadata_object: could not read committed additions: " + e); //$NON-NLS-1$
            changes = AdoptionChanges.unavailable(requested, "the committed additions could not be read"); //$NON-NLS-1$
        }
        return new AdoptionWrite(adoptedId, changes);
    }

    private static Long attach(IBmTransaction tx, IModelObjectAdopter adopter,
        java.util.function.Supplier<EObject> sourceResolver, IExtensionProject target, List<String> requested)
    {
        requested.clear(); // A deadlock retry executes the task again.
        EObject source = sourceResolver.get();
        if (source == null) throw com.ditrix.edt.mcp.server.utils.Refusals.state("Adoption source disappeared. Re-read get_metadata_details and retry.");
        EObject inTx = adoptInTransaction(tx, adopter, source, target, requested);
        return inTx == null ? null : Long.valueOf(((IBmObject)inTx).bmGetId());
    }

    /**
     * Adopts {@code source} into {@code target} inside the caller's global-context write {@code tx}, which EDT's
     * adopter joins. Adds the dirty top FQNs ({@link #dirtyFqns}) to {@code requested}.
     *
     * @return the adopted copy as an object of {@code tx}, or {@code null} when another writer adopted it first
     */
    public static EObject adoptInTransaction(IBmTransaction tx, IModelObjectAdopter adopter, EObject source,
        IExtensionProject target, List<String> requested)
    {
        Configuration root = configuration(tx, target);
        AutosortedAdditions additions =
            AutosortedAdditions.before(root, MetadataAutoSort.forAdditions(target.getProject()));
        List<EObject> copies;
        WriteScope.recordUndeterminable("model-object adopter may mutate before throwing", //$NON-NLS-1$
            Collections.singletonList(target.getProject().getName()));
        try
        {
            copies = adopter.adoptAndAttach(Collections.singletonList(source), target, new NullProgressMonitor());
        }
        catch (CoreException e)
        {
            throw new IllegalStateException("Adoption failed; inspect the extension with get_metadata_objects " //$NON-NLS-1$
                + "before retrying: " + e.getMessage(), e); //$NON-NLS-1$
        }
        if (copies.isEmpty())
        {
            return null; // Another writer adopted the source before this transaction started.
        }
        EObject copy = copies.get(0);
        EObject inTx = AdoptionCopies.resolve(tx, adopter, target, source, copy);
        additions.settle(inTx);
        requested.addAll(dirtyFqns(inTx, root));
        return inTx;
    }

    /** The ids of the metadata objects a committed task attached, from its association event. */
    public static Set<Long> associated(BmAssociationEvent association)
    {
        Set<Long> ids = new LinkedHashSet<>();
        if (association != null)
        {
            for (IBmObject object : association.getAssociated())
            {
                if (object instanceof MdObject)
                {
                    ids.add(object.bmGetId());
                }
            }
        }
        return ids;
    }

    /**
     * The export order of a committed adoption: {@code requested} (Configuration last) plus every top object the
     * commit attached; the additions beyond {@code requested} are the cascade.
     */
    public static AdoptionChanges additions(IBmTransaction tx, Set<Long> ids, List<String> requested)
    {
        Set<String> added = new LinkedHashSet<>();
        for (long id : ids)
        {
            IBmObject object = tx.getObjectById(id);
            if (object == null)
            {
                return AdoptionChanges.unavailable(requested,
                    "an adopted object disappeared after commit"); //$NON-NLS-1$
            }
            if (object instanceof MdObject && object.bmIsTop())
            {
                added.add(object.bmGetFqn());
            }
        }
        List<String> cascaded = added.stream().filter(fqn -> !requested.contains(fqn))
            .sorted().collect(Collectors.toList());
        Set<String> dirty = new LinkedHashSet<>(requested);
        String configurationFqn = requested.get(requested.size() - 1);
        dirty.remove(configurationFqn);
        dirty.addAll(added);
        dirty.add(configurationFqn);
        return new AdoptionChanges(new ArrayList<>(dirty), cascaded);
    }

    /** Detached identity and FQNs of the committed adoption; no transaction-local object escapes. */
    public static final class AdoptionWrite
    {
        public final Long copyId;
        public final AdoptionChanges changes;

        AdoptionWrite(Long copyId, AdoptionChanges changes)
        {
            this.copyId = copyId;
            this.changes = changes;
        }
    }

    /** Detached FQNs only: response caps never limit the export/history scope. */
    public static final class AdoptionChanges
    {
        public final List<String> dirty;
        public final List<String> cascaded;
        public final String warning;

        public AdoptionChanges(List<String> dirty, List<String> cascaded)
        {
            this(dirty, cascaded, null);
        }

        AdoptionChanges(List<String> dirty, List<String> cascaded, String warning)
        {
            this.dirty = dirty;
            this.cascaded = cascaded;
            this.warning = warning;
        }

        static AdoptionChanges unavailable(List<String> requested, String reason)
        {
            return new AdoptionChanges(new ArrayList<>(requested), Collections.emptyList(),
                "Adoption committed; " + reason //$NON-NLS-1$
                    + ". Inspect the extension with get_metadata_objects; do not retry adoption."); //$NON-NLS-1$
        }

        public boolean persistToDisk(IProject project)
        {
            return !dirty.isEmpty() && BmTransactions.forceExportToDisk(project, dirty);
        }
    }

    /**
     * The FQNs of the top objects an adoption changed, in export order: the adopted object's TOP
     * object (when it is a {@link IBmObject}); for an adopted NESTED subsystem, every parent subsystem
     * above it - each parent's {@code .mdo} lists the child in {@code <subsystems>}, and after the
     * platform's cascade the parent is itself new (the same rule {@code create_metadata} applies to a
     * nested create); then the extension {@code Configuration} (whose child collection changed).
     * The parents are read off the adopted copy by {@link SubsystemUtils#lineage}, the walk that also
     * names a subsystem source.
     *
     * @param adopted the object returned by the adopter
     * @param extConfig the extension's configuration, or {@code null} when it is not available
     * @return the (possibly empty) list of dirty FQNs
     */
    public static List<String> dirtyFqns(EObject adopted, Configuration extConfig)
    {
        List<String> dirty = new ArrayList<>();
        if (adopted instanceof IBmObject)
        {
            IBmObject topObject = ((IBmObject)adopted).bmGetTopObject();
            if (topObject != null)
            {
                dirty.add(topObject.bmGetFqn());
            }
        }
        if (adopted instanceof Subsystem)
        {
            for (Subsystem ancestor : SubsystemUtils.lineage((Subsystem)adopted).ancestors())
            {
                if (ancestor instanceof IBmObject)
                {
                    dirty.add(((IBmObject)ancestor).bmGetFqn());
                }
            }
        }
        if (extConfig instanceof IBmObject)
        {
            dirty.add(((IBmObject)extConfig).bmGetFqn());
        }
        return dirty;
    }

    private static Configuration configuration(IBmTransaction tx, IExtensionProject target)
    {
        IBmModel adoptingModel = target.getAdapter(IBmModel.class);
        if (adoptingModel == null || adoptingModel.getEngine().getCurrentTransaction() != tx)
        {
            throw new IllegalStateException("EDT's adopter cannot join the extension write transaction. " //$NON-NLS-1$
                + "Wait for the project to finish loading and retry adoption."); //$NON-NLS-1$
        }
        IBmObject root = tx.getTopObjectByFqn("Configuration"); //$NON-NLS-1$
        if (!(root instanceof Configuration))
        {
            throw new IllegalStateException("Extension configuration is unavailable; inspect the extension " //$NON-NLS-1$
                + "with get_metadata_objects before retrying adoption."); //$NON-NLS-1$
        }
        return (Configuration)root;
    }
}
