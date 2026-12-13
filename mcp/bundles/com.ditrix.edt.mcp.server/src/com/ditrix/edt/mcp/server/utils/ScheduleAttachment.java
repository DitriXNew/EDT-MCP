/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.ScheduledJobScheduleSupport.copyInto;
import static com.ditrix.edt.mcp.server.utils.ScheduledJobScheduleSupport.firstDifference;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.ScheduledJob;
import com._1c.g5.v8.dt.schedule.model.Schedule;
import com._1c.g5.v8.dt.schedule.model.ScheduleFactory;
import com.ditrix.edt.mcp.server.utils.ScheduledJobScheduleSupport.Plan;

import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

final class ScheduleAttachment
{
    private ScheduleAttachment() { }

    static String commit(IBmTransaction tx, ScheduledJob job, Plan plan, ITopObjectFqnGenerator generator)
    {
        if (tx == null || job == null || generator == null)
        {
            throw new IllegalStateException("The schedule owner or the external-property FQN generator is " //$NON-NLS-1$
                + "unavailable in the write transaction. The write was rolled back; re-open EDT and retry."); //$NON-NLS-1$
        }
        String fqn = externalFqn(job, generator);
        Object raw = job.eGet(MdClassPackage.Literals.SCHEDULED_JOB__SCHEDULE, false);
        validateProxy(raw, fqn);
        Schedule schedule = findOrAttach(tx, fqn);
        if (raw == null)
        {
            job.eSet(MdClassPackage.Literals.SCHEDULED_JOB__SCHEDULE, schedule);
        }
        if (firstDifference(plan, schedule) == null)
        {
            // Already exactly the plan (e.g. a designer-made schedule written back): leave the file as is.
            return fqn;
        }
        copyInto(plan, schedule);
        String difference = firstDifference(plan, schedule);
        if (difference != null)
        {
            throw new IllegalStateException("The schedule does not match the validated plan after the write. " //$NON-NLS-1$
                + "First differing key: " + difference + ". The write was rolled back."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return fqn;
    }

    private static String externalFqn(ScheduledJob job, ITopObjectFqnGenerator generator)
    {
        String fqn;
        try
        {
            fqn = generator.generateExternalPropertyFqn(job, MdClassPackage.Literals.SCHEDULED_JOB__SCHEDULE);
        }
        catch (RuntimeException e)
        {
            fqn = null;
        }
        if (fqn == null || fqn.isEmpty())
        {
            throw new IllegalStateException("Could not generate the schedule's external property FQN for '" //$NON-NLS-1$
                + job.getName() + "'. The write was rolled back; save the project and retry."); //$NON-NLS-1$
        }
        return fqn;
    }

    private static void validateProxy(Object raw, String fqn)
    {
        if (raw instanceof InternalEObject proxy && proxy.eIsProxy())
        {
            String proxied = BmUriUtil.extractTopObjectFqn(EcoreUtil.getURI(proxy));
            if (proxied != null && !proxied.equals(fqn))
            {
                throw new IllegalStateException("The job's schedule reference points at '" + proxied //$NON-NLS-1$
                    + "', not the expected '" + fqn + "'. The write was rolled back."); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
    }

    private static Schedule findOrAttach(IBmTransaction tx, String fqn)
    {
        IBmObject registered = tx.getTopObjectByFqn(fqn);
        if (registered == null)
        {
            Schedule fresh = ScheduleFactory.eINSTANCE.createSchedule();
            if (!(fresh instanceof IBmObject))
            {
                throw new IllegalStateException("A fresh schedule is not an attachable BM object. The write was " //$NON-NLS-1$
                    + "rolled back; re-open EDT and retry."); //$NON-NLS-1$
            }
            tx.attachTopObject((IBmObject)fresh, fqn);
            registered = tx.getTopObjectByFqn(fqn);
        }
        if (!(registered instanceof Schedule))
        {
            throw new IllegalStateException("The schedule was attached under '" + fqn + "', but BM re-fetch " //$NON-NLS-1$ //$NON-NLS-2$
                + "returned " + (registered == null ? "none" : registered.eClass().getName()) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + " instead of a Schedule. The write was rolled back."); //$NON-NLS-1$
        }
        return (Schedule)registered;
    }
}
