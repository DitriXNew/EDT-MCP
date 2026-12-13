/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.details;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com.ditrix.edt.mcp.server.utils.FormStructureReader;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector;
import com.ditrix.edt.mcp.server.utils.ScheduledJobScheduleSupport;

/** Checks visibility and explicit state for assignable features. */
public final class PropertyState
{
    private PropertyState()
    {
    }

    /**
     * Whether {@code p} is the {@code visible} flag of an {@code AutoCommandBar}. The platform never uses it:
     * the owner's {@code commandBarLocation}/{@code showCommandBar} decide (issue #1136).
     */
    public static boolean isAutoCommandBarVisibleProperty(EObject holder, MetadataPropertyIntrospector.PropertyInfo p)
    {
        return !p.onExtInfo && p.feature != null && FormStructureReader.isAutoCommandBar(holder)
            && "visible".equals(p.feature.getName()); //$NON-NLS-1$
    }

    /**
     * Whether {@code holder} holds a value of its own for a single-valued {@code feature}; a list, an
     * unknown holder or a check that throws counts as set, so nothing is called a default by guess.
     */
    public static boolean isSet(EObject holder, EStructuralFeature feature)
    {
        if (holder == null || feature == null || feature.isMany())
        {
            return true;
        }
        if (ScheduledJobScheduleSupport.isFeature(feature))
        {
            // The schedule is a separate top object and the job's reference may be an unresolved proxy
            // (also one the write path attaches), so "set" means a resolved Schedule exists (issue #1145).
            return ScheduledJobScheduleSupport.hasSchedule(holder);
        }
        try
        {
            if (holder.eIsSet(feature))
            {
                return true;
            }
            // From 8.5.1 EDT reads some form elements into a twin feature and writes it back
            // under the old element name, so the old feature stays unset although the file has it.
            EStructuralFeature twin = holder.eClass().getEStructuralFeature(
                "windowOpeningMode".equals(feature.getName()) ? "onFormWindowOpenLockMode" //$NON-NLS-1$ //$NON-NLS-2$
                    : feature.getName() + "851"); //$NON-NLS-1$
            return twin != null && holder.eIsSet(twin);
        }
        catch (RuntimeException e)
        {
            return true;
        }
    }
}
