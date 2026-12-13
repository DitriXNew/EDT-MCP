/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.resync;

import java.io.File;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Compares per-object timestamps and lengths before and after export. */
public final class ResaveEvidence
{
    private ResaveEvidence()
    {
    }

    /**
     * Re-reads the re-saved files after the export barrier, replaces each row's transit fields with
     * its {@code state} and returns the summary sentence.
     *
     * @param rows the {@link ResyncFields#KEY_RESAVED} rows, updated in place
     * @param projectRoot the project directory, or {@code null} when unknown
     * @return the result message
     */
    public static String settleResaved(JsonArray rows, File projectRoot, boolean drainEstablished)
    {
        int written = 0;
        int unchanged = 0;
        int missing = 0;
        int unknown = 0;
        for (JsonElement element : rows)
        {
            JsonObject row = element.getAsJsonObject();
            JsonElement file = row.get("file"); //$NON-NLS-1$
            JsonElement modified = row.remove(ResyncFields.PREVIOUS_MODIFIED);
            JsonElement size = row.remove(ResyncFields.PREVIOUS_SIZE);
            String state;
            if (file == null || projectRoot == null || modified == null || size == null)
            {
                state = "unknown"; //$NON-NLS-1$
                unknown++;
            }
            else
            {
                state = fileState(new File(projectRoot, file.getAsString()), modified.getAsLong(), size.getAsLong());
                switch (state)
                {
                    case "written" -> written++; //$NON-NLS-1$
                    case "unchanged" -> unchanged++; //$NON-NLS-1$
                    default -> missing++;
                }
            }
            row.addProperty("state", state); //$NON-NLS-1$
        }
        return summary(rows.size(), written, unchanged, missing, unknown, drainEstablished);
    }

    private static String summary(int count, int written, int unchanged, int missing, int unknown,
        boolean drainEstablished)
    {
        StringBuilder sb = new StringBuilder();
        if (!drainEstablished)
        {
            sb.append("EDT did not confirm that the export finished, so these states are interim disk " //$NON-NLS-1$
                + "observations and a queued export may still write: "); //$NON-NLS-1$
        }
        sb.append("Re-saved ").append(count) //$NON-NLS-1$
            .append(" object(s) from the model: ").append(written).append(" file(s) rewritten"); //$NON-NLS-1$ //$NON-NLS-2$
        if (unchanged > 0)
        {
            sb.append(", ").append(unchanged) //$NON-NLS-1$
                .append(" not proven rewritten (same time stamp and size)"); //$NON-NLS-1$
        }
        if (missing > 0)
        {
            sb.append(", ").append(missing).append(drainEstablished ? " missing after the export" //$NON-NLS-1$
                : " not on disk yet"); //$NON-NLS-1$
        }
        if (unknown > 0)
        {
            sb.append(", ").append(unknown).append(" with no known file"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return sb.append('.').toString();
    }

    /**
     * The on-disk outcome of a re-save for one file.
     *
     * @param file the file
     * @param previousModified its modification time before the export, {@code -1} when it did not exist
     * @param previousSize its size before the export, {@code -1} when it did not exist
     * @return {@code written}, {@code unchanged} or {@code missing}
     */
    public static String fileState(File file, long previousModified, long previousSize)
    {
        if (!file.isFile())
        {
            return "missing"; //$NON-NLS-1$
        }
        return previousModified < 0 || file.lastModified() != previousModified || file.length() != previousSize
            ? "written" : "unchanged"; //$NON-NLS-1$ //$NON-NLS-2$
    }
}
