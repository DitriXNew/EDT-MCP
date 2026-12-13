/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.SpreadsheetAreaReader.findArea;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetAreaReader.readAreas;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetCellReader.readCells;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetCellText.putString;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetDrawingReader.readDrawings;
import static com.ditrix.edt.mcp.server.utils.SpreadsheetDrawingReader.readMerges;

import java.util.function.Supplier;

import com._1c.g5.v8.dt.moxel.SpreadsheetDocument;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Reads only declarative data of one moxel model, while the caller holds a BM read boundary. */
public final class SpreadsheetTemplateReader
{
    public static final int DEFAULT_LIMIT = 100;
    public static final int MAX_LIMIT = 200;
    public static final int MAX_STRING_LENGTH = 2048;
    // Bound the additional parameter names separately. Even a rank containing maximally JSON-
    // escaped strings in every collection must still fit, so the offset can always advance.
    static final int MAX_ADDITIONAL_PARAMETER_LENGTH = 1024;
    // Reserve room for the page envelope, escaped area name and FQN. JSON-in-text
    // clients need the whole payload, including the next offset, under the shared cap.
    private static final int PAGE_ITEMS_BUDGET = OutputSizeGuard.MAX_CONTENT_CHARS - 16_000;

    private SpreadsheetTemplateReader()
    {
    }

    /**
     * Each collection has its own matching-entry count, but shares the same page offset and size.
     * A null document denotes an unmaterialized, empty template, not an external file to open.
     */
    public static JsonObject read(SpreadsheetDocument document, String areaName, int offset, int limit)
    {
        Selection selection = areaName == null ? null : findArea(document, areaName);
        Page areas = new Page(offset, limit);
        Page cells = new Page(offset, limit);
        Page merges = new Page(offset, limit);
        Page drawings = new Page(offset, limit);
        if (document != null)
        {
            readAreas(document, selection, areas);
            readCells(document, selection, cells);
            readMerges(document, selection, merges);
            readDrawings(document, selection, drawings);
        }
        // One rank is a slice at the same offset in every collection. Trim all
        // collections at the same rank, so the returned cursor can never skip an item.
        Page[] pages = {areas, cells, merges, drawings};
        int advance = fitPage(limit, pages);
        JsonObject result = new JsonObject();
        result.add("areas", areas.items);
        result.add("cells", cells.items);
        result.add("merges", merges.items);
        result.add("drawings", drawings.items);
        result.addProperty("offset", offset);
        result.addProperty("limit", limit);
        if (selection != null)
        {
            putString(result, "areaName", selection.name);
        }
        if (advance < limit || areas.more || cells.more || merges.more || drawings.more)
        {
            result.addProperty("nextOffset", (long)offset + advance);
        }
        return result;
    }

    static int fitPage(int limit, Page[] pages)
    {
        int budget = PAGE_ITEMS_BUDGET;
        for (int rank = 0; rank < limit; rank++)
        {
            for (Page page : pages)
            {
                if (rank < page.items.size())
                {
                    // Gson's escaped JSON length, plus the item's separating comma.
                    budget -= GsonProvider.toJson(page.items.get(rank)).length() + 1;
                }
            }
            if (budget < 0)
            {
                trimToRank(pages, rank);
                return rank;
            }
        }
        return limit;
    }

    private static void trimToRank(Page[] pages, int rank)
    {
        for (Page page : pages)
        {
            while (page.items.size() > rank)
            {
                page.items.remove(page.items.size() - 1);
            }
        }
    }

    record Text(String language, String value) { }

    record Selection(String name, Range range) { }

    record Range(String type, long fromRow, long fromCol, long toRow, long toCol)
    {
        boolean containsRow(int row) { return fromRow < 0 || fromRow <= row && row <= toRow; }

        boolean containsCol(int col) { return fromCol < 0 || fromCol <= col && col <= toCol; }

        boolean intersects(Range other)
        {
            return (fromRow < 0 || other.fromRow < 0 || fromRow <= other.toRow && other.fromRow <= toRow)
                && (fromCol < 0 || other.fromCol < 0 || fromCol <= other.toCol && other.fromCol <= toCol);
        }

        JsonObject toJson()
        {
            JsonObject data = new JsonObject();
            data.addProperty("type", type);
            if (fromRow >= 0)
            {
                data.addProperty("fromRow", fromRow);
                data.addProperty("toRow", toRow);
            }
            if (fromCol >= 0)
            {
                data.addProperty("fromCol", fromCol);
                data.addProperty("toCol", toCol);
            }
            return data;
        }
    }

    static final class Page
    {
        final JsonArray items = new JsonArray();
        final int limit;
        int skip;
        boolean more;

        Page(int offset, int limit)
        {
            this.skip = offset;
            this.limit = limit;
        }

        void add(Supplier<JsonObject> item)
        {
            if (skip > 0)
            {
                skip--;
            }
            else if (items.size() == limit)
            {
                more = true;
            }
            else
            {
                items.add(item.get());
            }
        }
    }
}
