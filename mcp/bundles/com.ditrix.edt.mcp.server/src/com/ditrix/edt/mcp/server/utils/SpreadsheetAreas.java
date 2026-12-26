/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import com._1c.g5.v8.dt.moxel.Columns;
import com._1c.g5.v8.dt.moxel.ColumnsArea;
import com._1c.g5.v8.dt.moxel.MoxelFactory;
import com._1c.g5.v8.dt.moxel.NamedItem;
import com._1c.g5.v8.dt.moxel.NamedItemCells;
import com._1c.g5.v8.dt.moxel.RectArea;
import com._1c.g5.v8.dt.moxel.Row;
import com._1c.g5.v8.dt.moxel.RowsArea;
import com._1c.g5.v8.dt.moxel.SpreadsheetDocument;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.AreaPlan;
import com.ditrix.edt.mcp.server.utils.SpreadsheetTemplateWriter.Plan;

/**
 * Checks name conflicts before applying removals, renames and named areas.
 *
 * <ul>
 * <li>A named area is a {@link NamedItemCells} over a {@link RowsArea}, {@link ColumnsArea}, or
 * {@link RectArea} (same delta {@link com._1c.g5.v8.dt.moxel.Rect}), registered in {@link SpreadsheetDocument#getNamedItems()} keyed by its name.</li>
 * </ul>
 */
final class SpreadsheetAreas
{
    private SpreadsheetAreas()
    {
    }

    /** How many existing area names a refusal lists before it summarizes the rest. */
    private static final int MAX_LISTED_NAMES = 25;

    static void removeAndRename(SpreadsheetDocument document, Plan plan)
    {
        for (String name : plan.removeAreas)
        {
            document.getNamedItems().removeKey(name);
        }
        for (String[] rename : plan.renameAreas)
        {
            // Read the area BEFORE removing its key: the value removeKey hands back is not the
            // contained area object (measured on moxel 19.0.0), so re-keying it would put a stand-in.
            NamedItem item = document.getNamedItems().get(rename[0]);
            document.getNamedItems().removeKey(rename[0]);
            document.getNamedItems().put(rename[1], item);
        }
    }

    /** Registers a typed moxel cell area under its name, matching EDT's row/column selection model. */
    static void applyArea(SpreadsheetDocument document, AreaPlan plan)
    {
        NamedItemCells namedItem = MoxelFactory.eINSTANCE.createNamedItemCells();
        switch (plan.type)
        {
            case ROWS:
            {
                RowsArea area = MoxelFactory.eINSTANCE.createRowsArea();
                area.setBegin(plan.fromRow);
                area.setEnd(plan.toRow);
                // EDT's row selection uses the column band of its first (normalized) row.
                Row first = document.getRows().get(Integer.valueOf(plan.fromRow));
                Columns band = first == null ? null : first.getColumns();
                area.setColumns(band == null ? SpreadsheetGrid.ensureColumns(document) : band);
                namedItem.setArea(area);
                break;
            }
            case COLUMNS:
            {
                ColumnsArea area = MoxelFactory.eINSTANCE.createColumnsArea();
                area.setBegin(plan.fromCol);
                area.setEnd(plan.toCol);
                // No row is supplied, so use the default column band.
                area.setColumns(SpreadsheetGrid.ensureColumns(document));
                namedItem.setArea(area);
                break;
            }
            case RECTANGLE:
            {
                RectArea area = MoxelFactory.eINSTANCE.createRectArea();
                area.setPosition(SpreadsheetGrid.rect(plan.fromRow, plan.fromCol, plan.toRow, plan.toCol));
                namedItem.setArea(area);
                break;
            }
            default:
                throw new IllegalStateException("Unsupported named area type: " + plan.type); //$NON-NLS-1$
        }
        document.getNamedItems().put(plan.name, namedItem);
    }

    /**
     * Simulates removals, renames and additions in write order. Source names must match a cell
     * area exactly. New names share one case-insensitive namespace with all other named items.
     */
    static String areaNamesError(SpreadsheetDocument document, Plan plan)
    {
        if (plan.removeAreas.isEmpty() && plan.renameAreas.isEmpty() && plan.areas.isEmpty())
        {
            return null;
        }
        Map<String, NamedItem> existing = document.getNamedItems().map();
        TreeSet<String> names = new TreeSet<>(existing.keySet());
        for (int i = 0; i < plan.removeAreas.size(); i++)
        {
            String name = plan.removeAreas.get(i);
            String error = areaToChangeError(existing, names, name, SpreadsheetKeys.KEY_REMOVE_AREAS + "[" + i + "]"); //$NON-NLS-1$ //$NON-NLS-2$
            if (error != null)
            {
                return error;
            }
            names.remove(name);
        }
        Set<String> vacated = new HashSet<>(plan.removeAreas);
        for (int i = 0; i < plan.renameAreas.size(); i++)
        {
            String[] rename = plan.renameAreas.get(i);
            String where = SpreadsheetKeys.KEY_RENAME_AREAS + "[" + i + "]"; //$NON-NLS-1$ //$NON-NLS-2$
            String error = areaToChangeError(existing, names, rename[0], where);
            if (error != null)
            {
                return error;
            }
            names.remove(rename[0]);
            vacated.add(rename[0]);
            String clash = ignoringCase(names, rename[1]);
            if (clash != null)
            {
                return "A '" + where + "' entry renames '" + rename[0] + "' to '" + rename[1] //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "', but an item named '" + clash + "' already exists (area names ignore case). " //$NON-NLS-1$ //$NON-NLS-2$
                    + clashHint(existing, vacated, clash);
            }
            names.add(rename[1]);
        }
        return plan.areas.isEmpty() ? null : additionError(existing, names, vacated, plan.areas);
    }

    private static String additionError(Map<String, NamedItem> existing, TreeSet<String> names, Set<String> vacated,
        List<AreaPlan> areas)
    {
        // Fold only after all exact source lookups, including any rename chains.
        TreeSet<String> occupied = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        occupied.addAll(names);
        for (int i = 0; i < areas.size(); i++)
        {
            AreaPlan added = areas.get(i);
            if (!occupied.add(added.name))
            {
                String clash = occupied.ceiling(added.name);
                return SpreadsheetKeys.KEY_AREAS + "[" + i + "] adds the area '" + added.name //$NON-NLS-1$ //$NON-NLS-2$
                    + "', but the name '" + clash + "' is already in use (area names ignore case). " //$NON-NLS-1$ //$NON-NLS-2$
                    + clashHint(existing, vacated, clash);
            }
        }
        return null;
    }

    private static String clashHint(Map<String, NamedItem> existing, Set<String> vacated, String clash)
    {
        // removeAreas runs first, so it cannot free a name reused later in this call.
        boolean removable = !vacated.contains(clash) && existing.get(clash) instanceof NamedItemCells;
        return "Choose another name." + (removable //$NON-NLS-1$
            ? " To redefine an existing cell area, include its exact name in removeAreas." : ""); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The refusal for a removed / renamed name that is not (any longer) a cell area of the document. */
    private static String areaToChangeError(Map<String, NamedItem> existing, TreeSet<String> names, String name,
        String where)
    {
        if (names.contains(name))
        {
            NamedItem item = existing.get(name);
            if (item != null && !(item instanceof NamedItemCells))
            {
                return "A '" + where + "' entry names '" + name + "', which is a " + item.eClass().getName() //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + ", not a cell area; only cell areas can be removed or renamed here - edit it in " //$NON-NLS-1$
                    + "EDT's template editor."; //$NON-NLS-1$
            }
            return null;
        }
        String similar = ignoringCase(names, name);
        String hint = similar == null ? "" //$NON-NLS-1$
            : " Did you mean '" + similar + "'? Area names are matched exactly here."; //$NON-NLS-1$ //$NON-NLS-2$
        return "A '" + where + "' entry names the area '" + name + "', which the template does not have" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + (existing.containsKey(name) ? " any longer (an earlier entry removed or renamed it)" : "") //$NON-NLS-1$ //$NON-NLS-2$
            + "." + hint + " Existing areas: " + listNames(names) + "."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** The name in {@code names} equal to {@code name} ignoring case, or {@code null}. */
    private static String ignoringCase(TreeSet<String> names, String name)
    {
        for (String candidate : names)
        {
            if (candidate.equalsIgnoreCase(name))
            {
                return candidate;
            }
        }
        return null;
    }

    private static String listNames(TreeSet<String> names)
    {
        if (names.isEmpty())
        {
            return "none"; //$NON-NLS-1$
        }
        List<String> listed = new ArrayList<>(names);
        String shown = String.join(", ", listed.subList(0, Math.min(MAX_LISTED_NAMES, listed.size()))); //$NON-NLS-1$
        return listed.size() > MAX_LISTED_NAMES
            ? shown + ", ... (" + (listed.size() - MAX_LISTED_NAMES) + " more)" : shown; //$NON-NLS-1$ //$NON-NLS-2$
    }
}
