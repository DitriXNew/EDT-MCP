/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.core.model.EditingMode;
import com._1c.g5.v8.dt.core.model.IModelEditingSupport;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.LifecycleWaiter.QuietClock;

/**
 * Waits until autosort has reordered the lists that a rename puts out of order and their files are written. EDT's
 * refactoring renames in place; the plugin moves the object in a job of its own, half a second later. The wait only
 * reads the model. Create it before the rename: afterwards the list may be in order while its file is not written.
 */
public final class AutosortWait
{
    /** The time the reordering and its export may take together. */
    public static final long BUDGET_MS = 5_000L;
    private static final long POLL_MS = 100L;
    private static final String CONFIGURATION = "Configuration"; //$NON-NLS-1$

    /** A list autosort will reorder, by its owner's top-object FQN. */
    public record SortedList(String projectName, String ownerFqn, EReference list)
    {
        String address()
        {
            return ownerFqn + '.' + list.getName();
        }

        String fileName()
        {
            return ownerFqn.substring(ownerFqn.lastIndexOf('.') + 1) + ".mdo"; //$NON-NLS-1$
        }
    }

    /** The model and export calls of the wait. */
    public interface Environment
    {
        /** The lists that the rename of {@code fqn} to {@code newName} puts out of autosort's order. */
        List<SortedList> disturbed(String projectName, String fqn, String newName);

        boolean inOrder(SortedList list);

        /** Queues the owner's file for export in the current {@link WriteScope}. */
        boolean export(SortedList list);

        WriteExportBarrier.Environment exports();
    }

    public static final Environment PLATFORM = new PlatformEnvironment();

    private final Environment environment;
    private final QuietClock clock;
    private final List<SortedList> lists;
    private volatile boolean settled;

    private AutosortWait(Environment environment, QuietClock clock, List<SortedList> lists)
    {
        this.environment = environment;
        this.clock = clock;
        this.lists = lists;
        this.settled = lists.isEmpty();
    }

    /** Call before the rename, off the UI thread and outside a BM transaction. Never fails the rename. */
    public static AutosortWait beforeRename(Environment environment, String projectName, String fqn, String newName)
    {
        return beforeRename(environment, projectName, fqn, newName, QuietClock.SYSTEM);
    }

    static AutosortWait beforeRename(Environment environment, String projectName, String fqn, String newName,
        QuietClock clock)
    {
        List<SortedList> lists = List.of();
        try
        {
            lists = environment.disturbed(projectName, fqn, newName);
        }
        catch (RuntimeException e)
        {
            Log.warning("Could not tell whether autosort will reorder the renamed object: " + e); //$NON-NLS-1$
        }
        return new AutosortWait(environment, clock, lists);
    }

    /** No list to wait for. */
    public static AutosortWait none()
    {
        return new AutosortWait(PLATFORM, QuietClock.SYSTEM, List.of());
    }

    /** Waits after the rename, off the UI thread and under no scheduling rule; at once when nothing is out of order. */
    public void await(long budgetMs, BooleanSupplier abort)
    {
        if (settled)
        {
            return;
        }
        // One deadline for the order, the queuing of the exports and their drain.
        BoundedJob.Deadline deadline = new BoundedJob.Deadline(budgetMs, clock::nanoTime);
        try
        {
            settled = LifecycleWaiter.awaitQuiescence(() -> !lists.stream().allMatch(environment::inOrder),
                deadline.remainingMs(), 0L, POLL_MS, abort, clock) && exported(deadline);
        }
        catch (RuntimeException e)
        {
            Log.warning("Could not wait for autosort after the rename: " + e); //$NON-NLS-1$
        }
    }

    /** The plugin's commit queues its own export a moment later, so the owners are queued here before the drain. */
    private boolean exported(BoundedJob.Deadline deadline)
    {
        WriteScope scope = new WriteScope();
        AtomicBoolean queued = new AtomicBoolean(true);
        WriteScope.runWithScope(scope, () -> lists.forEach(list -> {
            if (deadline.remainingMs() == 0L || !environment.export(list))
            {
                queued.set(false);
            }
        }));
        return queued.get()
            && WriteExportBarrier.await(scope, deadline.remainingMs(), environment.exports()).drained();
    }

    /** One sentence while autosort's order is not confirmed on disk, else {@code null}. */
    public String note()
    {
        if (settled)
        {
            return null;
        }
        return "Autosort's order of " + joined(lists.stream().map(SortedList::address).toList()) //$NON-NLS-1$
            + " is not confirmed on disk yet: " + joined(lists.stream().map(SortedList::fileName).toList()) //$NON-NLS-1$
            + " may still change."; //$NON-NLS-1$
    }

    private static String joined(Collection<String> names)
    {
        return names.stream().distinct().map(name -> '`' + name + '`').collect(Collectors.joining(", ")); //$NON-NLS-1$
    }

    /**
     * The list of {@code config} that the rename puts out of order, or {@code null}: autosort does not govern it, does
     * not sort it, or keeps the object where it is. The plugin sorts the direct lists of top objects only; a nested
     * subsystem is a top object too, for which it sorts the configuration's own list.
     */
    static SortedList disturbedList(String projectName, Configuration config, String fqn, String newName,
        MetadataAutoSort.Settings autosort, Predicate<EObject> editable)
    {
        MdObject renamed = MetadataNodeResolver.resolveAddress(MetadataScope.ofConfiguration(config),
            MetadataTypeUtils.normalizeFqn(fqn), true);
        if (renamed == null)
        {
            return null;
        }
        MdObject owner = config;
        EReference list;
        if (renamed.eContainer() == null)
        {
            list = configurationList(config, renamed);
        }
        else
        {
            owner = renamed.eContainer() instanceof MdObject direct && direct.eContainer() == null ? direct : null;
            list = renamed.eContainmentFeature();
        }
        if (owner == null || list == null)
        {
            return null;
        }
        MetadataAutoSort.Policy policy = autosort.forCollection(list);
        if (!policy.active() || !editable.test(owner))
        {
            return null;
        }
        MdObject after = (MdObject)EcoreUtil.create(renamed.eClass());
        after.setName(newName);
        List<MdObject> members = new ArrayList<>(MetadataOrdering.members(owner, list));
        members.replaceAll(member -> member == renamed ? after : member);
        String ownerFqn = owner == config ? CONFIGURATION : owner.eClass().getName() + '.' + owner.getName();
        return MetadataOrdering.inOrder(members, policy) ? null : new SortedList(projectName, ownerFqn, list);
    }

    /** The configuration's list of the top objects of this kind, or {@code null} when it has none. */
    private static EReference configurationList(Configuration config, MdObject object)
    {
        String name = MetadataTypeUtils.getConfigReferenceName(object.eClass().getName());
        return name == null ? null : (EReference)config.eClass().getEStructuralFeature(name);
    }

    private static final class PlatformEnvironment implements Environment
    {
        @Override
        public List<SortedList> disturbed(String projectName, String fqn, String newName)
        {
            if (!MetadataAutoSort.isRunning())
            {
                return List.of();
            }
            IProject project = ProjectContext.of(projectName).project();
            Set<IProject> projects = new LinkedHashSet<>(List.of(project));
            // An adopted copy is renamed with its base object, in its own configuration.
            Collection<IProject> dependents = RenameEditorGuard.dependents(project);
            if (dependents != null)
            {
                projects.addAll(dependents);
            }
            List<SortedList> lists = new ArrayList<>();
            for (IProject candidate : projects)
            {
                SortedList list = read(candidate.getName(), config -> disturbedList(candidate.getName(), config, fqn,
                    newName, MetadataAutoSort.forProject(candidate), PlatformEnvironment::editable));
                if (list != null)
                {
                    lists.add(list);
                }
            }
            return lists;
        }

        /** The plugin asks the same and leaves a locked owner alone. */
        private static boolean editable(EObject owner)
        {
            IModelEditingSupport support = VendorSupportGuard.service();
            return support == null || support.canEdit(owner, EditingMode.DIRECT);
        }

        @Override
        public boolean inOrder(SortedList list)
        {
            Boolean result = read(list.projectName(), config -> {
                EObject owner = CONFIGURATION.equals(list.ownerFqn()) ? config
                    : (EObject)((IBmObject)config).bmGetTransaction().getTopObjectByFqn(list.ownerFqn());
                return owner == null || MetadataOrdering.inOrder(MetadataOrdering.members(owner, list.list()),
                    MetadataAutoSort.forProject(ProjectContext.of(list.projectName()).project())
                        .forCollection(list.list()));
            });
            return result == null || result;
        }

        /** Reads the project's configuration in one BM read; {@code null} when the project has none. */
        private static <T> T read(String projectName, Function<Configuration, T> work)
        {
            BmModelResolver.Resolution bm = BmModelResolver.resolve(ProjectContext.of(projectName).project());
            if (!bm.isAvailable())
            {
                return null;
            }
            return BmTransactions.read(bm.getModel(), "Autosort order", (tx, monitor) -> //$NON-NLS-1$
                tx.getTopObjectByFqn(CONFIGURATION) instanceof Configuration config ? work.apply(config) : null);
        }

        @Override
        public boolean export(SortedList list)
        {
            return BmTransactions.forceExportToDisk(ProjectContext.of(list.projectName()).project(), list.ownerFqn());
        }

        @Override
        public WriteExportBarrier.Environment exports()
        {
            return WriteExportBarrier.PLATFORM;
        }
    }
}
