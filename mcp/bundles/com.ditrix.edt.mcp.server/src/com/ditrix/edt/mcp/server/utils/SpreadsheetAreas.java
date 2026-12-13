/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
     * Refuses an area removal / rename the document cannot take, simulating the requested order: a
     * removed or renamed name must exist as a cell area, a new name must be a valid area name (EDT's own
     * {@link com._1c.g5.v8.dt.moxel.validation.NameValidationHelper#isCorrectName}) and must not clash with a name still in use - compared
     * ignoring case, as BSL looks an area up. The refusal lists the existing area names.
     */
    static String areaNamesError(SpreadsheetDocument document, Plan plan)
    {
        if (plan.removeAreas.isEmpty() && plan.renameAreas.isEmpty())
        {
            return null;
        }
        Map<String, NamedItem> existing = document.getNamedItems().map();
        TreeSet<String> names = new TreeSet<>(existing.keySet());
        java.util.Set<String> renamedTo = new java.util.LinkedHashSet<>();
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
            String clash = ignoringCase(names, rename[1]);
            if (clash != null)
            {
                return "A '" + where + "' entry renames '" + rename[0] + "' to '" + rename[1] //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "', but an area named '" + clash + "' already exists (area names ignore case). Remove " //$NON-NLS-1$ //$NON-NLS-2$
                    + "it first with removeAreas, or choose another name."; //$NON-NLS-1$
            }
            names.add(rename[1]);
            renamedTo.remove(rename[0]);
            renamedTo.add(rename[1]);
        }
        return renamedAreaClash(renamedTo, plan);
    }

    private static String renamedAreaClash(java.util.Set<String> renamedTo, Plan plan)
    {
        // Additions run after every rename, so only the names the renamed areas END UP with can clash.
        for (String target : renamedTo)
        {
            for (AreaPlan added : plan.areas)
            {
                if (added.name.equalsIgnoreCase(target))
                {
                    return "The renameAreas entries leave an area named '" + target + "', and the same call adds " //$NON-NLS-1$ //$NON-NLS-2$
                        + "the area '" + added.name + "' (area names ignore case), which would replace the renamed " //$NON-NLS-1$ //$NON-NLS-2$
                        + "one. Choose another name for one of them."; //$NON-NLS-1$
                }
            }
        }
        return null;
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
