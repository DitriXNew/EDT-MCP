// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.metadata.mdclass.ExchangePlan;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;

/** Identity postconditions shared by single-object and set cloning. Requires the active write transaction. */
public final class MetadataCloneIdentities
{
    private MetadataCloneIdentities()
    {
    }

    /** Every copied metadata UUID and ExchangePlan.thisNode is fresh across the whole set. */
    public static void validate(List<MetadataSetReferences.Member> members)
    {
        Set<UUID> sourceIds = new HashSet<>();
        for (var member : members)
        {
            addSourceIds(member, sourceIds);
        }
        Set<UUID> cloneIds = new HashSet<>();
        for (var member : members)
        {
            Map<String, EObject> copies = MetadataClonePlan.graph(member.copy());
            requireComplete(member, copies);
            requireFresh(member, copies, sourceIds, cloneIds);
        }
    }

    /** Adds the metadata UUIDs and ExchangePlan.thisNode ids of the member's source graph. */
    private static void addSourceIds(MetadataSetReferences.Member member, Set<UUID> sourceIds)
    {
        for (EObject node : MetadataClonePlan.graph(member.source()).values())
        {
            if (node instanceof MdObject md)
            {
                sourceIds.add(md.getUuid());
            }
            if (node instanceof ExchangePlan plan)
            {
                sourceIds.add(plan.getThisNode());
            }
        }
    }

    /** Every source node of the member has its own distinct copy. */
    private static void requireComplete(MetadataSetReferences.Member member, Map<String, EObject> copies)
    {
        for (var entry : MetadataClonePlan.graph(member.source()).entrySet())
        {
            String address = member.sourceTop() + " at '" + entry.getKey() + "'";
            EObject copy = copies.get(entry.getKey());
            if (copy == null || copy == entry.getValue())
            {
                throw new IllegalStateException("Incomplete native copy of " + address
                    + ". Inspect the clone before retrying.");
            }
        }
    }

    /** Every copied identity of the member is fresh against the sources and the clones seen so far. */
    private static void requireFresh(MetadataSetReferences.Member member, Map<String, EObject> copies,
        Set<UUID> sourceIds, Set<UUID> cloneIds)
    {
        for (var entry : copies.entrySet())
        {
            String address = member.cloneTop() + " (source " + member.sourceTop() + ") at '"
                + entry.getKey() + "'";
            EObject copy = entry.getValue();
            if (copy instanceof MdObject md)
            {
                fresh(md.getUuid(), sourceIds, cloneIds, address, "metadata UUID");
            }
            if (copy instanceof ExchangePlan plan)
            {
                fresh(plan.getThisNode(), sourceIds, cloneIds, address, "thisNode UUID");
            }
        }
    }

    private static void fresh(UUID id, Set<UUID> sourceIds, Set<UUID> cloneIds, String address, String kind)
    {
        if (id == null || sourceIds.contains(id) || !cloneIds.add(id))
        {
            throw new IllegalStateException("The clone of " + address + " has no fresh " + kind
                + ". Inspect the clones and do not repeat confirm.");
        }
    }
}
