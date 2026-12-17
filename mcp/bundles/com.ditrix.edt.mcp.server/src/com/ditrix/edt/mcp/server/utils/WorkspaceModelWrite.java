// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.runtime.CoreException;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.derived.operations.OperationType;
import com._1c.g5.v8.derived.operations.WrappingOperation;
import com._1c.g5.v8.derived.pipeline.DerivedDataSegmentBucket;

/**
 * Root-rule isolation for native BM writes; callers must drain exports after leaving SWT. The wait for the root rule
 * is bounded (#1352): these writes run on the UI thread, so EDT freezes at most
 * {@link BoundedRule#UI_THREAD_RULE_WAIT_MS} instead of until a build ends.
 */
public final class WorkspaceModelWrite
{
    private WorkspaceModelWrite() { }

    public static <T> T run(IWorkspace workspace, IBmModel model, String name, Supplier<T> write)
        throws CoreException
    {
        return run(workspace, model, name, write, committed -> { });
    }

    /** Captures a committed, detached result before workspace release or native operation cleanup can fail. */
    public static <T> T run(IWorkspace workspace, IBmModel model, String name, Supplier<T> write,
        Consumer<T> onCommitted) throws CoreException
    {
        return run(workspace, model, name, write, onCommitted, EdtAccess::projects);
    }

    static <T> T run(IWorkspace workspace, IBmModel model, String name, Supplier<T> write,
        Consumer<T> onCommitted, Supplier<EdtAccess.Projects> projects) throws CoreException
    {
        IDerivedDataManager manager = managerFor(projects.get(), model);
        if (manager == null)
        {
            throw unavailable(name);
        }
        return run(workspace, manager, name, () -> {
            // Acquiring the root rule can block across a project reload. The closure still
            // targets the original BM model and the operation belongs to the original manager.
            if (managerFor(projects.get(), model) != manager)
            {
                throw unavailable(name);
            }
            return write.get();
        }, onCommitted);
    }

    private static IDerivedDataManager managerFor(EdtAccess.Projects projects, IBmModel model)
    {
        if (projects == null || model == null) return null;
        var provider = projects.getDerivedDataManagerProvider();
        var models = projects.getBmModelManager();
        if (provider == null || models == null) return null;
        var project = models.getDtProject(model);
        if (project == null) return null;
        IDerivedDataManager manager = provider.get(project);
        // The model and DD registries are independent. Check the reverse mapping after lookup.
        if (manager == null) return null;
        var current = BmModelResolver.resolveDtProject(project, models);
        return current.isAvailable() && current.getModel() == model ? manager : null;
    }

    private static IllegalStateException unavailable(String name)
    {
        return Refusals.state("Derived-data services are unavailable. Wait for the project to finish loading "
            + "and retry " + name + ". Nothing was changed.");
    }

    static <T> T run(IWorkspace workspace, IDerivedDataManager manager, String name, Supplier<T> write)
        throws CoreException
    {
        return run(workspace, manager, name, write, committed -> { });
    }

    static <T> T run(IWorkspace workspace, IDerivedDataManager manager, String name, Supplier<T> write,
        Consumer<T> onCommitted) throws CoreException
    {
        return run(workspace, manager, name, write, onCommitted,
            WriteStartGate.within(BoundedRule.waitMsForThisThread()));
    }

    /** {@link #run(IWorkspace, IDerivedDataManager, String, Supplier, Consumer)} with the gate of the root wait. */
    static <T> T run(IWorkspace workspace, IDerivedDataManager manager, String name, Supplier<T> write,
        Consumer<T> onCommitted, WriteStartGate gate) throws CoreException
    {
        return inOperation(manager, name, () -> {
            AtomicReference<T> result = new AtomicReference<>();
            BoundedRule.run(workspace, workspace.getRoot(), gate, monitor -> {
                if (!gate.enter())
                {
                    return;
                }
                T committed = write.get();
                result.set(committed);
                onCommitted.accept(committed);
            });
            if (!gate.entered())
            {
                // Given up before the write: it never runs, and the operation is still finished below.
                throw Refusals.state(refusal(gate, name, workspace));
            }
            return result.get();
        });
    }

    /**
     * Runs a BM write while the caller already holds a workspace rule (#1352): the commit binds to a derived-data
     * operation that never waits, so it cannot wait for an exporter that needs that rule. The export barrier drains
     * the exports after the rule is released. Finishing the operation only enqueues BM's async events.
     */
    public static <T> T withoutImplicitWait(IBmModel model, String name, Supplier<T> write)
    {
        IDerivedDataManager manager = managerFor(EdtAccess.projects(), model);
        if (manager == null)
        {
            throw unavailable(name);
        }
        return inOperation(manager, name, write::get);
    }

    /** A call of several writes (a form with its dependencies) may have committed before the one that gave up. */
    private static String refusal(WriteStartGate gate, String name, IWorkspace workspace)
    {
        String what = "the workspace"; //$NON-NLS-1$
        return WriteScope.currentProgress() != WriteScope.Progress.SOMETHING
            ? gate.refusalMessage(name, what, workspace.getRoot())
            : name + " stopped before its next write: " + gate.lockNotFree(what, workspace.getRoot()) //$NON-NLS-1$
                + ". An earlier write of this call had already committed, so the project may be partly changed: " //$NON-NLS-1$
                + "inspect it before repeating the call."; //$NON-NLS-1$
    }

    /** Work that may throw. */
    @FunctionalInterface
    private interface Work<T, E extends Exception>
    {
        T get() throws E;
    }

    private static <T, E extends Exception> T inOperation(IDerivedDataManager manager, String name, Work<T, E> work)
        throws E
    {
        // Own the commit's DD context without an implicit wait under a rule or on SWT. The metadata writer's export
        // barrier drains submitted exports after both have been released.
        WrappingOperation operation = new WrappingOperation(handle -> { }, OperationType.BACKGROUND,
            name, false, manager);
        try
        {
            operation.setHandle(manager.scheduleOperation(operation, OperationType.BACKGROUND, true,
                DerivedDataSegmentBucket.AFTER_SYNC));
            return work.get();
        }
        finally
        {
            operation.finish().run();
        }
    }
}
