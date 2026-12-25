/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.LinkedHashMap;
import java.util.Map;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;

/**
 * {@link MetadataOrdering#keepAutosorted} for a write where EDT chooses what else it adds, such as an adoption and
 * its cascade. Use inside the transaction that makes the additions.
 */
public final class AutosortedAdditions
{
    private final Configuration root;
    private final MetadataAutoSort.Settings autosort;
    /** The size of every governed list of the configuration before the additions. */
    private final Map<EReference, Integer> sizes = new LinkedHashMap<>();

    private AutosortedAdditions(Configuration root, MetadataAutoSort.Settings autosort)
    {
        this.root = root;
        this.autosort = autosort;
    }

    public static AutosortedAdditions before(Configuration root, MetadataAutoSort.Settings autosort)
    {
        AutosortedAdditions result = new AutosortedAdditions(root, autosort);
        for (EReference ref : MdClassPackage.Literals.CONFIGURATION.getEAllReferences())
        {
            if (autosort.forCollection(ref).active())
            {
                result.sizes.put(ref, MetadataOrdering.members(root, ref).size());
            }
        }
        return result;
    }

    /** Orders the configuration's lists that grew, and every list on the way from {@code added} up to its root. */
    public void settle(EObject added)
    {
        sizes.forEach((ref, size) -> {
            if (MetadataOrdering.members(root, ref).size() != size)
            {
                MetadataOrdering.keepAutosorted(root, ref, autosort);
            }
        });
        EObject child = added;
        while (child != null)
        {
            // A nested subsystem is a top object: its parent refers to it instead of containing it.
            boolean subsystem = child instanceof Subsystem;
            EObject owner = subsystem ? ((Subsystem)child).getParentSubsystem() : child.eContainer();
            EReference list = subsystem ? MdClassPackage.Literals.SUBSYSTEM__SUBSYSTEMS : child.eContainmentFeature();
            if (owner != null && list != null)
            {
                MetadataOrdering.keepAutosorted(owner, list, autosort);
            }
            child = owner;
        }
    }
}
