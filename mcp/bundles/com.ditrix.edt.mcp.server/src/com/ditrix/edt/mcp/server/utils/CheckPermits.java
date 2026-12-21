// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.common.util.URI;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com.ditrix.edt.mcp.server.host.Log;
import com.e1c.g5.dt.core.api.dependencies.IDependenciesManager;
import com.e1c.g5.v8.dt.check.ICheckScheduler;

/**
 * Checks named objects of a project that skips massive checks. EDT lets one skipped check of one object or module
 * through per permit; its module editor asks for the same permit on save. The user's setting is not touched.
 */
public final class CheckPermits
{
    /** The derived-data segment of the object checks the project setting skips. */
    private static final List<String> OBJECT_CHECKS = List.of("M_CHECKS_SEGMENT"); //$NON-NLS-1$

    private static final String COMMON_MODULES = "CommonModules"; //$NON-NLS-1$

    private CheckPermits()
    {
    }

    /**
     * The object, what it owns (forms, commands, attributes, nested subsystems) and their modules, under the ids EDT
     * checks them by. What it only refers to stays out: a subsystem's content or the whole configuration is a
     * massive check.
     *
     * @param object the named object, inside its read transaction
     * @return BM ids ({@link Long}) and module paths ({@link String})
     */
    public static Set<Object> ownedBy(IBmObject object, IDependenciesManager dependencies, IBmTransaction tx)
    {
        String root = object.bmGetFqn();
        Set<Object> ids = new LinkedHashSet<>();
        Deque<IBmObject> queue = new ArrayDeque<>();
        queue.add(object);
        while (!queue.isEmpty())
        {
            IBmObject next = queue.remove();
            if (!ids.add(Long.valueOf(next.bmGetId())))
            {
                continue;
            }
            boolean commonModule = next.eClass() == MdClassPackage.Literals.COMMON_MODULE;
            for (URI module : dependencies.getDependentModules(next, tx))
            {
                if (module.isPlatformResource() && (commonModule || !isCommonModule(module)))
                {
                    ids.add(module.toPlatformString(false));
                }
            }
            for (IBmObject nested : dependencies.getDependentObjects(next, tx))
            {
                if (isOwned(nested, root))
                {
                    queue.add(nested);
                }
            }
        }
        return ids;
    }

    /** {@code platform:/resource/<project>/src/CommonModules/...}: another object's module. */
    private static boolean isCommonModule(URI module)
    {
        return module.segmentCount() > 3 && COMMON_MODULES.equals(module.segment(3));
    }

    private static boolean isOwned(IBmObject nested, String root)
    {
        if (nested.eIsProxy() || nested.bmIsTransient())
        {
            return false;
        }
        IBmObject top = nested.bmIsTop() ? nested : nested.bmGetTopObject();
        String fqn = top == null ? null : top.bmGetFqn();
        return fqn != null && (fqn.equals(root) || fqn.startsWith(root + '.'));
    }

    /**
     * Schedules the validation of {@code objectIds} and lets the checks of {@code permits} through. EDT uses the
     * permits up before the call returns; the rest is taken back, so none lets a later massive check through.
     */
    public static void schedule(ICheckScheduler scheduler, IProject project, Collection<Object> objectIds,
        Collection<Object> permits, IProgressMonitor monitor)
    {
        try
        {
            permits.forEach(id -> scheduler.permitDeactivatedCheckRequest(id, project));
            scheduler.scheduleValidation(project, Collections.emptySet(), objectIds, monitor);
        }
        finally
        {
            permits.forEach(id -> scheduler.isDeactivatedCheckPermitted(id, project));
        }
    }

    /**
     * Whether EDT ran the object checks of {@code permits}: a skipped one stays recorded as not computed. EDT does not
     * tell this of a module, so only the BM ids are asked.
     *
     * @return {@code false} also when EDT could not be asked
     */
    public static boolean ran(IDerivedDataManager derivedData, Collection<Object> permits)
    {
        if (derivedData == null)
        {
            return false;
        }
        try
        {
            return permits.stream().filter(Long.class::isInstance).map(Long.class::cast)
                .allMatch(id -> derivedData.isComputed(id.longValue(), OBJECT_CHECKS));
        }
        catch (RuntimeException e)
        {
            Log.warning("Could not read whether EDT checked the named objects: " + e); //$NON-NLS-1$
            return false;
        }
    }
}
