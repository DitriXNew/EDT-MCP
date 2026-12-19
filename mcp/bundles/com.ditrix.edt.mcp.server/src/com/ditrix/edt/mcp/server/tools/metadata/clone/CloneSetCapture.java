/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Captured;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Item;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Preview;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Request;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Setup;
import com.ditrix.edt.mcp.server.utils.MetadataCloneDestination;
import com.ditrix.edt.mcp.server.utils.MetadataCloneNames;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.PrefixRename;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;
import com.google.gson.JsonObject;

import org.eclipse.core.resources.IProject;

public final class CloneSetCapture
{
    private CloneSetCapture() { }

    public static Preview preview(com._1c.g5.v8.bm.core.IBmTransaction tx, Setup setup, String projectName,
        String targetName, Request request)
    {
        return capture(tx, setup, projectName, targetName, request).detach(projectName, targetName, request.rename());
    }

    /**
     * Reads the members, the destination and the base in {@code tx}, refuses what cannot be cloned and plans the
     * rewrite. The fingerprint covers every member, the destination state, the prefixes and the rewritten bytes.
     */
    static Captured capture(com._1c.g5.v8.bm.core.IBmTransaction tx, Setup s, String projectName,
        String targetName, Request request)
    {
        PrefixRename rename = request.rename();
        IProject destinationHandle = s.target();
        Captured captured = new Captured();
        captured.sourceConfig = MetadataCloneDestination.source(tx, s.sourceNamespace(), projectName);
        captured.destination = MetadataCloneDestination.read(tx,
            new MetadataCloneDestination.Projects(targetName, s.targetNamespace(), s.extension(), s.baseName(),
                s.baseNamespace(), s.sourceNamespace(), s.sourceBaseNamespace()),
            folder -> destinationHandle.getFolder(new org.eclipse.core.runtime.Path(folder)).exists());
        collect(captured, request, rename);
        Set<String> setTops = uniqueTops(captured);
        Set<String> knownNames = planMembers(captured, s, setTops, rename);
        for (Item item : captured.items)
        {
            captured.fingerprint.append(item.sourceFqn).append("->").append(item.newName).append('\n')
                .append(item.plan.fingerprint).append('\n');
            captured.warnings.addAll(item.plan.kindWarnings);
            CloneSetRewrites.planRewrites(captured, item, s, knownNames, rename);
            JsonObject entry = new JsonObject();
            entry.addProperty("sourceFqn", item.sourceFqn);
            entry.addProperty("fqn", item.newFqn);
            entry.addProperty("renamed", !item.newName.equals(item.source.getName()));
            captured.objects.add(entry);
        }
        return captured;
    }

    private static void collect(Captured captured, Request request, PrefixRename rename)
    {
        for (String fqn : request.fqns())
        {
            try
            {
                captured.items.add(new Item(MetadataClonePlan.source(captured.sourceConfig, fqn), rename));
            }
            catch (RuntimeException e)
            {
                throw CloneSetProblems.memberFailure(fqn, e);
            }
        }
        captured.items.sort(Comparator.comparing((Item item) -> item.source.eClass().getName())
            .thenComparing(item -> item.source.getName(), String.CASE_INSENSITIVE_ORDER));
    }

    private static Set<String> uniqueTops(Captured captured)
    {
        Set<String> setTops = new LinkedHashSet<>();
        Map<String, String> newNames = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Item item : captured.items)
        {
            if (!setTops.add(item.sourceFqn))
            {
                throw new MetadataClonePlan.Refusal("fqns names " + item.sourceFqn + " more than once.");
            }
            String previous = newNames.put(item.newFqn, item.sourceFqn);
            if (previous != null)
            {
                throw new MetadataClonePlan.Refusal(previous + " and " + item.sourceFqn + " would both be named "
                    + item.newFqn + ".");
            }
        }
        return setTops;
    }

    private static Set<String> planMembers(Captured captured, Setup s, Set<String> setTops, PrefixRename rename)
    {
        Set<String> knownNames = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        Set<String> missing = new TreeSet<>();
        String missingMessage = null;
        captured.fingerprint.append("set\nfrom=").append(rename.from()).append("\nto=").append(rename.to()).append('\n');
        for (Item item : captured.items)
        {
            knownNames.addAll(MetadataCloneNames.renamedNames(item.source, rename));
            try
            {
                vendorCheck(captured.destination.configuration, item.source, item.newName);
                item.plan = MetadataClonePlan.captureInto(captured.destination, new MetadataClonePlan.Origin(
                    s.source(), s.sourceModel(), captured.sourceConfig, item.source, s.sourceFs()), item.newName, false,
                    setTops, rename);
            }
            catch (MetadataCloneDestination.MissingReferences e)
            {
                missing.addAll(e.references);
                missingMessage = e.getMessage();
            }
            catch (RuntimeException e)
            {
                throw CloneSetProblems.memberFailure(item.sourceFqn, e);
            }
            String prefixWarning = MetadataClonePlan.prefixWarning(captured.destination.configuration, item.source,
                item.newName);
            if (prefixWarning != null)
            {
                captured.warnings.add(prefixWarning);
            }
        }
        if (!missing.isEmpty())
        {
            throw CloneSetProblems.missingRefusal(captured, new ArrayList<>(missing), rename, missingMessage);
        }
        return knownNames;
    }

    private static void vendorCheck(Configuration destination, MdObject source, String name)
    {
        String refusal = VendorSupportGuard.refusalFor(destination, MetadataScope.ofConfiguration(destination),
            "Configuration", source.eClass().getName() + "." + name, "modified to create a clone");
        if (refusal != null)
        {
            throw new IllegalArgumentException(refusal);
        }
    }
}
