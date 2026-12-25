/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Captured;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Item;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Setup;
import com.ditrix.edt.mcp.server.utils.MetadataAutoSort;
import com.ditrix.edt.mcp.server.utils.MetadataCloneIdentities;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.MetadataOrdering;
import com.ditrix.edt.mcp.server.utils.MetadataSetReferences;
import com.ditrix.edt.mcp.server.utils.NativeMetadataClone;
import com.ditrix.edt.mcp.server.utils.PrefixRename;

record CloneSetCopy(Setup s, Captured current, PrefixRename rename, String targetName,
    List<String> created, List<NativeMetadataClone> copiers, CloneRollback rollback)
{
    String copy(IBmTransaction tx, String projectName, String warning, AtomicReference<List<String>> dirty)
    {
        Configuration config = current.destination.configuration;
        List<MetadataSetReferences.Member> members = new ArrayList<>();
        List<MdObject> clones = new ArrayList<>();
        for (Item item : current.items)
        {
            MdObject clone = copyMember(tx, config, item);
            members.add(new MetadataSetReferences.Member(item.source, clone));
            clones.add(clone);
        }
        MetadataSetReferences.retarget(members, s.sourceNamespace(), s.targetNamespace(), rename,
            tx::getObjectByUri);
        MetadataCloneIdentities.validate(members);
        MetadataSetReferences.validateSet(members, s.sourceNamespace(), s.targetNamespace(), rename,
            tx::getObjectByUri);
        MetadataAutoSort.Settings autosort = MetadataAutoSort.forAdditions(s.target());
        current.items.stream().map(item -> MetadataClonePlan.collection(config, item.source)).distinct()
            .forEach(list -> MetadataOrdering.keepAutosorted(config, list, autosort));
        return new CloneSetInventory().collect(tx, this, clones, dirty, projectName, warning);
    }

    private MdObject copyMember(IBmTransaction tx, Configuration config, Item item)
    {
        NativeMetadataClone copier = NativeMetadataClone.create(tx, s.model(), config, item.source,
            item.newName, attached -> created.add(attached.eClass().getName() + "." + attached.getName()),
            rename).withFilePlans(item.filePlans);
        copiers.add(copier);
        rollback.copiers.add(copier);
        MdObject clone = (MdObject)copier.copy(item.source, config,
            MetadataClonePlan.collection(config, item.source));
        if (!(clone instanceof IBmObject) || s.model().getEngine().getCurrentTransaction() != tx)
        {
            throw new IllegalStateException("EDT native copy did not join this transaction. Inspect "
                + "project '" + targetName + "' with get_metadata_objects before retrying.");
        }
        NativeMetadataClone.restoreSynonyms(item.source, clone);
        String top = clone.eClass().getName() + "." + clone.getName();
        if (!created.contains(top))
        {
            created.add(top);
        }
        if (!top.equals(item.newFqn))
        {
            throw new IllegalStateException("EDT named the clone of " + item.sourceFqn + " '" + top
                + "' instead of '" + item.newFqn + "'. Inspect the destination before retrying.");
        }
        if (s.targetFs().getFile(clone).exists())
        {
            throw new IllegalStateException("Clone metadata file already exists for '" + top + "' in '"
                + targetName + "'. Inspect the destination and choose another prefix.");
        }
        return clone;
    }
}
