/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.BaseRead;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.BaseValue;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyStates.BaseReader;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyStates.Snap;
import com.ditrix.edt.mcp.server.utils.ControlledMetadataProperties.Row;
import com.ditrix.edt.mcp.server.utils.ControlledMetadataProperties.Status;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EStructuralFeature;

final class AdoptedStateRows
{
    private AdoptedStateRows() { }

    static List<Row> stateRows(IProject project, MdObject owner, BaseReader reader)
    {
        Map<String, EAttribute> states = AdoptedStateFeatures.stateFeatures(owner);
        Map<EStructuralFeature, MdPropertyState> held = new LinkedHashMap<>();
        List<EStructuralFeature> ofBase = new ArrayList<>();
        states.forEach((name, stateFeature) ->
        {
            MdPropertyState state = AdoptedStateFeatures.currentState(owner, stateFeature);
            if (state != MdPropertyState.NONE)
            {
                EStructuralFeature feature = owner.eClass().getEStructuralFeature(name);
                held.put(feature, state);
                if (needsBase(feature))
                {
                    ofBase.add(feature);
                }
            }
        });
        // The base is read for the rows that need it and only they depend on the outcome; without such a row
        // it is not read at all.
        BaseValue<Map<String, Snap>> read = ofBase.isEmpty() ? null : reader.read(project, owner, ofBase);
        List<Row> rows = new ArrayList<>();
        held.forEach((feature, state) -> rows.add(row(owner, read, feature, state)));
        return rows;
    }

    private static Row row(MdObject owner, BaseValue<Map<String, Snap>> read, EStructuralFeature feature,
        MdPropertyState state)
    {
        String name = feature.getName();
        Snap own = AdoptedStateSnapshots.snapshot(owner, feature);
        String controlled = state.getName() + ": " + own.text(); //$NON-NLS-1$
        Snap baseSnap;
        if (!needsBase(feature))
        {
            // content: the same fixed marker on both sides, whatever the base project is doing (it does
            // not compare, so a Checked one - a state EDT does not offer for content - is UNAVAILABLE)
            baseSnap = own;
        }
        else if (read.status() != BaseRead.Status.FOUND)
        {
            return new Row(name, controlled, read.statusText(), Status.UNAVAILABLE, false);
        }
        else
        {
            baseSnap = read.value().get(name);
        }
        String baseText = baseSnap == null ? "-" : baseSnap.text(); //$NON-NLS-1$
        Status status = Status.UNCHECKED;
        if (state == MdPropertyState.CHECKED)
        {
            if (baseSnap == null || !baseSnap.comparable() || !own.comparable())
            {
                status = Status.UNAVAILABLE;
            }
            else
            {
                status = AdoptedStateSnapshots.sameAsBase(feature, own, baseSnap) ? Status.MATCH : Status.MISMATCH;
            }
        }
        return new Row(name, controlled, baseText, status, false);
    }

    /**
     * Whether the row of a property needs the base configuration: the row of a VALUE shows the base's value
     * beside the extension's, whatever its state, and compares the two when it is Checked. The row of content
     * the extension keeps in a file of its own ({@link AdoptedStateFeatures#isContent}) shows {@link AdoptedStateSnapshots#CONTENT_TEXT} on both sides
     * and reads neither, so nothing of it comes from the base and a base that cannot be read does not touch it.
     */
    static boolean needsBase(EStructuralFeature feature)
    {
        return !AdoptedStateFeatures.isContent(feature);
    }
}
