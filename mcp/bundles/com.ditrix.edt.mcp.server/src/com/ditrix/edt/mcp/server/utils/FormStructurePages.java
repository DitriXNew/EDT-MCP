/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.Utf16Boundaries;
import com.ditrix.edt.mcp.server.utils.FormStructureReader.PendingItem;
import com.ditrix.edt.mcp.server.utils.FormStructureReader.Table;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * The structure of a managed form, or of one member of it, in answers of a bounded size.
 *
 * <p>A document that fits is the whole one. Otherwise the element tree is paged: the first page holds
 * every table section and as many elements as there is room for, and each next page goes on with the
 * elements. A table that alone is too large for the first page goes on after the last element, so one
 * chain of offsets reaches everything. An answer without room for the tables of that first page is an
 * excerpt, which starts no chain. The model objects must be read inside their transaction.</p>
 */
public final class FormStructurePages
{
    /** How many elements the walks look at: a bound for a broken model, far above any real form. */
    static final int MAX_WALK = 100_000;

    /** What the tables may take of the first page; the elements get the rest. */
    private static final int TABLES_PERCENT = 60;

    /** The indentation stops growing here, so that a line of a very deep form still fits a page. */
    private static final int DEEPEST_INDENT = 40;

    /** Room for the note under a table that is not shown whole. */
    private static final int TABLE_NOTE_CHARS = 200;

    /** A first page has at least this much room for elements beside its tables. */
    private static final int LEAST_ELEMENTS_CHARS = 1_000;

    private static final int LONGEST_NAME = 300;

    private FormStructurePages()
    {
        // Utility class - no instantiation
    }

    /**
     * What one answer shows.
     *
     * @param limit the elements per page, or 0 for as many as fit
     * @param offset how many elements to skip
     * @param pageChars the characters a document has when it is alone in its answer; the split between
     *            the pages is computed from it, so it does not depend on what else a call asks for
     * @param room the characters it has in this answer
     */
    public record Page(int limit, int offset, int pageChars, int room)
    {
    }

    /** A document to page; {@code roots} is {@code null} when it has no element tree. */
    private record Document(String heading, String address, List<EObject> roots, List<Table> tables)
    {
    }

    /**
     * Renders a form's structure.
     *
     * @param formPath the normalized form path
     * @param formModel the form content model
     * @param language the title/event language CODE (may be {@code null})
     * @param page what to show
     * @return the Markdown document, no longer than {@code page.room()}
     */
    public static String form(String formPath, EObject formModel, String language, Page page)
    {
        String address = MetadataTypeUtils.toCanonicalEnglishFqn(formPath);
        List<EObject> roots = new ArrayList<>();
        EObject bar = FormStructureReader.getSingleReference(formModel, "autoCommandBar"); //$NON-NLS-1$
        if (bar != null)
        {
            roots.add(bar);
        }
        roots.addAll(FormStructureReader.getReferenceList(formModel, "items")); //$NON-NLS-1$
        return render(new Document("# Form Structure: " + address + "\n\n", address, roots, //$NON-NLS-1$ //$NON-NLS-2$
            FormStructureReader.tables(formModel, language, Integer.MAX_VALUE, MAX_WALK)), language, page);
    }

    /**
     * Renders one form member: a visual item with everything inside it and the handlers bound there, or the
     * row an attribute, a command or a parameter has in the form's own table.
     *
     * @param normFqn the member's normalized FQN
     * @param member the resolved member
     * @param properties the member's property table
     * @param language the title/event language CODE (may be {@code null})
     * @param page what to show
     * @return the Markdown document, no longer than {@code page.room()}
     */
    public static String member(String normFqn, EObject member, Table properties, String language, Page page)
    {
        String address = MetadataTypeUtils.toCanonicalEnglishFqn(normFqn);
        boolean item = FormMemberKinds.isOrInherits(member.eClass(), FormModelNames.ECLASS_FORM_ITEM);
        List<Table> tables = new ArrayList<>();
        tables.add(properties);
        tables.addAll(FormStructureReader.memberTables(member, language, MAX_WALK));
        String heading = "# Form Element: " + address + "\n\n" //$NON-NLS-1$ //$NON-NLS-2$
            + (item ? "**Inside:** " + clip(parentPath(member), 2000) + "\n\n" : ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return render(new Document(heading, address, item ? List.of(member) : null, tables), language, page);
    }

    /**
     * Renders what is bound to one event of the form, of an item or of a command.
     *
     * @param normFqn the handler's normalized FQN
     * @param container the form root, the item or the command
     * @param root whether {@code container} is the form root
     * @param eventName the event, in either spelling
     * @param language the event-name language CODE (may be {@code null})
     * @return the Markdown document, or {@code null} when nothing is bound to the event
     */
    public static String handler(String normFqn, EObject container, boolean root, String eventName, String language)
    {
        Table table = FormStructureReader.eventTable(container, root, eventName, language);
        return table == null ? null
            : "# Form Event Handler: " + MetadataTypeUtils.toCanonicalEnglishFqn(normFqn) + "\n\n" + table.text(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The names of the elements a member stands in, outermost first; {@code (form)} at the top level. */
    private static String parentPath(EObject member)
    {
        List<String> names = new ArrayList<>();
        EObject parent = member.eContainer();
        while (parent != null && FormMemberKinds.isOrInherits(parent.eClass(), FormModelNames.ECLASS_FORM_ITEM))
        {
            names.add(FormStructureReader.nameOf(parent));
            parent = parent.eContainer();
        }
        Collections.reverse(names);
        return names.isEmpty() ? "(form)" : String.join(" / ", names); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String render(Document doc, String language, Page page)
    {
        List<PendingItem> nodes = new ArrayList<>();
        boolean[] cutShort = {false};
        int[] budget = {MAX_WALK};
        for (EObject root : doc.roots() == null ? List.<EObject> of() : doc.roots())
        {
            if (root != null)
            {
                FormStructureReader.walkItems(root, 0, language, budget, cutShort, new ArrayDeque<>(), nodes::add);
            }
        }
        // A document without a tree has nothing to skip, so an offset meant for a form beside it is ignored.
        boolean first = page.offset() <= 0 || doc.roots() == null && whole(doc, nodes, language, page.pageChars()) != null;
        if (first && !cutShort[0] && (page.limit() <= 0 || nodes.size() <= page.limit()))
        {
            String whole = whole(doc, nodes, language, page.room());
            if (whole != null)
            {
                return whole;
            }
        }
        return new Pager(doc, nodes, cutShort[0], language, page, first ? 0 : page.offset()).render();
    }

    /** The whole document, or {@code null} once it outgrows {@code room}. */
    private static String whole(Document doc, List<PendingItem> nodes, String language, int room)
    {
        StringBuilder sb = new StringBuilder(doc.heading());
        if (doc.roots() != null)
        {
            sb.append("## Items\n\n"); //$NON-NLS-1$
            for (PendingItem node : nodes)
            {
                sb.append(FormStructureReader.itemLine(node.item, "  ".repeat(node.depth), language)); //$NON-NLS-1$
                if (sb.length() > room)
                {
                    return null;
                }
            }
            sb.append(nodes.isEmpty() ? "_(no items)_\n\n" : "\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        for (Table table : doc.tables())
        {
            sb.append(table.text());
            if (sb.length() > room)
            {
                return null;
            }
        }
        return sb.length() > room ? null : sb.toString();
    }

    /** Cuts a line that alone would fill the page, saying so; {@code end} closes the line. */
    private static String clip(String line, int max)
    {
        if (line.length() <= max)
        {
            return line;
        }
        String note = "... (cut, " + line.length() + " characters)"; //$NON-NLS-1$ //$NON-NLS-2$
        int keep = Math.max(1, max - note.length() - 3);
        String end = line.endsWith("|\n") ? " |\n" : line.endsWith("\n") ? "\n" : ""; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ // NOSONAR two line ends
        return line.substring(0, Utf16Boundaries.safeEndAtOrBefore(line, 0, keep)) + note + end;
    }

    /** One page of a document that does not fit whole. */
    private static final class Pager
    {
        private final Document doc;

        private final List<PendingItem> nodes;

        private final boolean cutShort;

        private final String language;

        private final Page page;

        private final int offset;

        /** How many rows of each table the first page of the document shows. */
        private final int[] shown;

        /** Elements plus the table rows that go on after them. */
        private final int total;

        Pager(Document doc, List<PendingItem> nodes, boolean cutShort, String language, Page page, int offset) // NOSONAR one page's own inputs
        {
            this.doc = doc;
            this.nodes = nodes;
            this.cutShort = cutShort;
            this.language = language;
            this.page = page;
            this.offset = offset;
            this.shown = rowsWithin(page.pageChars());
            int rest = 0;
            for (int i = 0; i < shown.length; i++)
            {
                rest += doc.tables().get(i).rows().size() - shown[i];
            }
            this.total = nodes.size() + rest;
        }

        String render()
        {
            if (offset > 0 && offset >= total)
            {
                return doc.heading() + totals() + " (no " + (total == nodes.size() ? "elements" : "rows") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + " at offset " + offset + ")\n\nFirst page: `" + arguments(0) + "`.\n\n"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
            String tables = offset == 0 ? tables(shown, false) : ""; //$NON-NLS-1$
            String lead = lead(total - offset - 1);
            // The later pages count on the tables of a whole first page, so only one that has them starts the chain.
            boolean excerpt = offset == 0 && page.room() < page.pageChars()
                && roomBeside(tables, lead) < LEAST_ELEMENTS_CHARS;
            if (excerpt)
            {
                tables = tables(rowsWithin(page.room()), true);
                lead = excerptLead(nodes.size());
            }
            StringBuilder items = new StringBuilder();
            StringBuilder more = new StringBuilder();
            int count = fill(items, more, roomBeside(tables, lead), excerpt ? nodes.size() : total);
            StringBuilder sb = new StringBuilder(doc.heading()).append(excerpt ? excerptLead(count) : lead(count));
            if (items.length() > 0)
            {
                sb.append("## Items\n\n").append(items).append('\n'); //$NON-NLS-1$
            }
            return sb.append(tables).append(more).toString();
        }

        private int roomBeside(String tables, String lead)
        {
            return page.room() - doc.heading().length() - tables.length() - lead.length()
                - "## Items\n\n\n".length(); //$NON-NLS-1$
        }

        /** Fills the page from {@link #offset} up to {@code end}: elements, then the rows of the tables that go on. */
        private int fill(StringBuilder items, StringBuilder more, int room, int end)
        {
            int part = Math.max(200, room / 3);
            if (offset > 0 && offset < nodes.size())
            {
                items.append(ancestors(part));
            }
            int count = 0;
            int table = -1;
            while (offset + count < end && (page.limit() <= 0 || count < page.limit()))
            {
                int row = offset + count;
                boolean element = row < nodes.size();
                int[] cell = element ? null : tableCell(row - nodes.size());
                String piece = element ? line(nodes.get(row), part)
                    : (cell[0] == table ? "" : (table < 0 ? "" : "\n") + continued(cell[0])) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        + clip(doc.tables().get(cell[0]).rows().get(cell[1]), part);
                if (count > 0 && items.length() + more.length() + piece.length() + 1 > room)
                {
                    break;
                }
                (element ? items : more).append(piece);
                table = element ? table : cell[0];
                count++;
            }
            if (more.length() > 0)
            {
                more.append('\n');
            }
            return count;
        }

        private String continued(int table)
        {
            Table of = doc.tables().get(table);
            return "## " + of.title() + " (continued)\n\n" + of.header(); //$NON-NLS-1$ //$NON-NLS-2$
        }

        /** The table and the row of the {@code index}-th row that the first page has no room for. */
        private int[] tableCell(int index)
        {
            int left = index;
            int table = 0;
            while (left >= doc.tables().get(table).rows().size() - shown[table])
            {
                left -= doc.tables().get(table).rows().size() - shown[table];
                table++;
            }
            return new int[] {table, shown[table] + left};
        }

        /** The offset the rows of {@code table} go on from. */
        private int offsetOf(int table)
        {
            int at = nodes.size();
            for (int i = 0; i < table; i++)
            {
                at += doc.tables().get(i).rows().size() - shown[i];
            }
            return at;
        }

        /** How many rows of each table a first page of {@code chars} characters shows. */
        private int[] rowsWithin(int chars)
        {
            List<Table> tables = doc.tables();
            int[] shares = AnswerBudget.shares(tables.stream().mapToInt(table -> table.text().length()).toArray(),
                (int)((long)chars * TABLES_PERCENT / 100));
            int[] rows = new int[shares.length];
            for (int i = 0; i < shares.length; i++)
            {
                Table table = tables.get(i);
                rows[i] = table.rows().size();
                if (table.text().length() <= shares[i])
                {
                    continue;
                }
                int used = table.title().length() + table.header().length() + table.tail().length() + TABLE_NOTE_CHARS
                    + doc.address().length();
                rows[i] = 0;
                while (rows[i] < table.rows().size() && used + table.rows().get(rows[i]).length() <= shares[i])
                {
                    used += table.rows().get(rows[i]).length();
                    rows[i]++;
                }
            }
            return rows;
        }

        /** The table sections with the first {@code here} rows of each. */
        private String tables(int[] here, boolean excerpt)
        {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < here.length; i++)
            {
                Table table = doc.tables().get(i);
                int all = table.rows().size();
                if (here[i] == all)
                {
                    sb.append(table.text());
                    continue;
                }
                sb.append("## ").append(table.title()).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
                if (here[i] > 0)
                {
                    sb.append(table.header()).append(String.join("", table.rows().subList(0, here[i]))).append('\n'); //$NON-NLS-1$
                }
                sb.append("_(").append(here[i]).append(" of ").append(all).append(" rows shown; ") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    .append(excerpt ? "read this address alone for the rest: `" + arguments(0) + '`' //$NON-NLS-1$
                        : "the rest: offset=" + offsetOf(i)) //$NON-NLS-1$
                    .append(")_\n").append(table.tail()); //$NON-NLS-1$
            }
            return sb.toString();
        }

        private String totals()
        {
            int rest = total - nodes.size();
            String elements = (cutShort ? "more than " : "") + nodes.size(); //$NON-NLS-1$ //$NON-NLS-2$
            return rest == 0 ? "**Elements:** " + elements //$NON-NLS-1$
                : "**Rows:** " + total + " (" + elements + " elements, then " + rest //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + " table rows the first page has no room for)"; //$NON-NLS-1$
        }

        /** Says that this is not a page of the chain, and the call that starts it. */
        private String excerptLead(int count)
        {
            String elements = nodes.isEmpty() ? "" //$NON-NLS-1$
                : "**Elements:** " + (cutShort ? "more than " : "") + nodes.size() + " (" + count + " shown)\n\n"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            return elements + "An excerpt: the other objects of this call leave no room for the first page. " //$NON-NLS-1$
                + "Read it alone: `" + arguments(0) + "`.\n\n"; //$NON-NLS-1$ //$NON-NLS-2$
        }

        /** What this page shows, and the call for the rest. */
        private String lead(int count)
        {
            StringBuilder sb = new StringBuilder(totals()).append(Pagination.pageNotice(offset, count, total))
                .append("\n\n"); //$NON-NLS-1$
            if (offset + count < total)
            {
                sb.append("Next page: `").append(arguments(offset + count)) //$NON-NLS-1$
                    .append("` with the other arguments unchanged."); //$NON-NLS-1$
                if (doc.roots() != null)
                {
                    sb.append(" One element with everything inside it: its own FQN, e.g. `") //$NON-NLS-1$
                        .append(formOf(doc.address())).append(".Group.<Name>`."); //$NON-NLS-1$
                }
                sb.append("\n\n"); //$NON-NLS-1$
            }
            if (cutShort)
            {
                sb.append("_(only the first ").append(MAX_WALK).append(" elements were read)_\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            String titles = offset == 0 ? "" : doc.tables().stream().filter(table -> !table.rows().isEmpty()) //$NON-NLS-1$
                .map(Table::title).collect(Collectors.joining(", ")); //$NON-NLS-1$
            if (!titles.isEmpty())
            {
                sb.append(titles).append(": on the first page, `").append(arguments(0)).append("`.\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return sb.toString();
        }

        private static String formOf(String address)
        {
            FormElementWriter.FormMemberRef ref = FormMemberAddress.parse(address);
            return ref == null ? address : MetadataTypeUtils.toCanonicalEnglishFqn(ref.formPath);
        }

        private String arguments(int from)
        {
            JsonArray addresses = new JsonArray();
            addresses.add(doc.address());
            JsonObject arguments = new JsonObject();
            arguments.add("objectFqns", addresses); //$NON-NLS-1$
            if (page.limit() > 0)
            {
                arguments.addProperty(McpKeys.LIMIT, page.limit());
            }
            if (from > 0)
            {
                arguments.addProperty("offset", from); //$NON-NLS-1$
            }
            return arguments.toString();
        }

        /** The elements the first one of this page stands in, which earlier pages have listed. */
        private String ancestors(int max)
        {
            List<String> lines = new ArrayList<>();
            int length = 0;
            int depth = nodes.get(offset).depth;
            for (int i = offset - 1; i >= 0 && depth > 0; i--)
            {
                PendingItem node = nodes.get(i);
                if (node.depth != depth - 1)
                {
                    continue;
                }
                String name = clip(FormStructureReader.escapeOutline(FormStructureReader.nameOf(node.item)), LONGEST_NAME);
                String line = indent(node.depth) + "- " + name + " (continued)\n"; //$NON-NLS-1$ //$NON-NLS-2$
                if (length + line.length() > max)
                {
                    break;
                }
                lines.add(line);
                length += line.length();
                depth--;
            }
            if (depth > 0)
            {
                lines.add("- _(" + depth + " outer levels left out)_\n"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            Collections.reverse(lines);
            return String.join("", lines); //$NON-NLS-1$
        }

        private String line(PendingItem node, int max)
        {
            return clip(FormStructureReader.itemLine(node.item, indent(node.depth), language), max);
        }

        private static String indent(int depth)
        {
            return depth <= DEEPEST_INDENT ? "  ".repeat(depth) //$NON-NLS-1$
                : "  ".repeat(DEEPEST_INDENT) + "(level " + depth + ") "; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
    }
}
