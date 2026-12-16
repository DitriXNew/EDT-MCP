/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeLabels.asEObject;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.NOT_ON_THIS_SIDE;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.SIDES;
import static com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.UNREADABLE;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.compare.model.ComparisonNode;
import com._1c.g5.v8.dt.compare.model.IComparedObjects;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.CollectionItem;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.PropertyInfo;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonNodeRenderer.NodeAccess;

/** Reads the matched properties once and classifies each row across the present sides. */
final class ComparisonProperties
{
    private ComparisonProperties()
    {
    }

    /**
     * This document's own reading of the matched objects: the three-column rows and how they
     * sorted into differing, unreadable and equal.
     * <p>
     * It is computed ONCE per document and handed to both the summary and the property section,
     * because the {@code State} cell has to be able to name the count the table prints. Two
     * independent readings would let one number contradict the other inside one answer, which is
     * exactly the defect the {@code State} qualification exists to report.
     */
    static final class PropertyDigest
    {
        /** No compared objects were read at all - the caller passed no read port. */
        private static final PropertyDigest NOT_READ = new PropertyDigest(false, 0,
            Collections.emptyMap(), Collections.emptyList(), Collections.emptyList(),
            Collections.emptyList());

        /** The objects were read, and this node carries none on any side. */
        private static final PropertyDigest NO_OBJECTS = new PropertyDigest(true, 0,
            Collections.emptyMap(), Collections.emptyList(), Collections.emptyList(),
            Collections.emptyList());

        final boolean read;
        final int presentSides;
        final Map<String, PropertyRow> rows;
        final List<String> differing;
        final List<String> undetermined;
        final List<String> ordered;

        private PropertyDigest(boolean read, int presentSides, Map<String, PropertyRow> rows,
            List<String> differing, List<String> undetermined, List<String> equal)
        {
            this.read = read;
            this.presentSides = presentSides;
            this.rows = rows;
            this.differing = differing;
            this.undetermined = undetermined;
            // Differing rows first: with a limit in play, the rows that carry the answer must
            // survive truncation. Undetermined rows come next, ahead of the equal ones, because a
            // row nobody could read is the second thing a reader needs and the one thing a silent
            // truncation would turn into agreement. Within each group the model's own feature
            // order is preserved.
            List<String> all = new ArrayList<>(differing);
            all.addAll(undetermined);
            all.addAll(equal);
            this.ordered = all;
        }
    }

    /**
     * One property across the three sides: what each cell RENDERS, and - separately - whether the
     * read behind it failed.
     * <p>
     * The two are separate fields because they answer different questions and only one of them is
     * derivable from the other's absence. The rendered cell is text chosen for a human reader, and
     * any text a cell can carry is text a metadata property can legitimately hold, {@link ComparisonNodeRenderer#UNREADABLE}
     * included. Recovering "this side was not read" by comparing the cell against that string
     * therefore misclassifies a property whose real value is that text: the row is called
     * unreadable, a difference it carries is downgraded to {@link RowState#UNDETERMINED}, the
     * differing count loses it, and the summary tells the caller the property could not be read
     * when it was read perfectly well. The flag is set by the ONE place that knows - the
     * introspector's own {@code readFailed} - and nothing downstream has to guess.
     * <p>
     * {@link #present} is that SAME shape asked of a different question, out of band for the same
     * reason. A side that does not carry the property at all rendered as an empty cell, which is
     * also how a side that carries it empty renders, so the two compared equal - see
     * {@link ComparisonNodeRenderer#NOT_ON_THIS_SIDE}. Presence is therefore recorded where it is
     * known, at the moment the introspector lists a side's features, and never recovered from the
     * cell.
     */
    static final class PropertyRow
    {
        /** What each side's cell renders; empty string where the side carries no value. */
        final String[] values = new String[SIDES.length];

        /**
         * What each side's value IS, which for a metadata reference is not what its cell renders.
         * <p>
         * The cell shows a reference target by its bare {@code Name}, because that is what reads
         * well in a table. Two sides of a broad reference - a subsystem's {@code content} holds
         * objects of ANY type - can then hold {@code Catalog.Foo} and {@code Document.Foo} and
         * render the same word, so comparing the cells answered SAME for two different objects and
         * the document went on to state there were no property differences. The introspector
         * supplies the qualified form beside the rendered one for exactly this; see
         * {@code PropertyInfo.valueIdentity}.
         * <p>
         * A 1C type is the other kind that renders shorter than it is: the cell names the types
         * and drops the qualifiers, so a {@code String} bounded at 10 characters and an
         * unbounded one are the same six letters. Its identity carries the qualifiers.
         * <p>
         * An EMPTY identity here means one thing only: the side HAS the property and set nothing in
         * it. It is not a fallback for "there is a value but it prints as nothing" - a reference
         * pointing at an unnamed object renders a blank CELL and still arrives with the target's
         * type as its identity, so it is not compared equal to a reference pointing at nothing.
         */
        final String[] identities = new String[SIDES.length];

        final Map<Integer, List<CollectionItem>> collections = new HashMap<>();

        /** Whether the read of that side's value FAILED, independent of what the cell renders. */
        final boolean[] readFailed = new boolean[SIDES.length];

        /**
         * Whether that side's object carries this property AT ALL - independent of its value, and
         * independent of whether the value could be read. Stays false for a side whose object is
         * absent, which is why {@link ComparisonNodeRenderer#compare} asks it only of the sides
         * that have one.
         */
        final boolean[] present = new boolean[SIDES.length];

        PropertyRow()
        {
            Arrays.fill(values, ""); //$NON-NLS-1$
            Arrays.fill(identities, ""); //$NON-NLS-1$
        }
    }

    /**
     * Reads the matched objects and sorts their properties, without writing a word.
     *
     * @param node the node to read
     * @param access the read port; {@code null} means the objects were not read for this call
     * @return the digest, never {@code null}
     */
    static PropertyDigest digestProperties(ComparisonNode node, NodeAccess access)
    {
        if (access == null)
        {
            return PropertyDigest.NOT_READ;
        }
        IComparedObjects<?> objects = access.comparedObjects(node);
        EObject[] sides = new EObject[SIDES.length];
        int presentSides = 0;
        for (int i = 0; i < SIDES.length; i++)
        {
            sides[i] = asEObject(objects, SIDES[i]);
            presentSides += sides[i] == null ? 0 : 1;
        }
        if (presentSides == 0)
        {
            return PropertyDigest.NO_OBJECTS;
        }

        Map<String, PropertyRow> rows = new LinkedHashMap<>();
        for (int i = 0; i < sides.length; i++)
        {
            collectProperties(rows, sides[i], i);
        }
        markAbsentProperties(rows, sides);

        List<String> differing = new ArrayList<>();
        List<String> undetermined = new ArrayList<>();
        List<String> equal = new ArrayList<>();
        for (Map.Entry<String, PropertyRow> entry : rows.entrySet())
        {
            switch (compare(entry.getValue(), sides))
            {
                case DIFFERENT:
                    differing.add(entry.getKey());
                    break;
                case UNDETERMINED:
                    undetermined.add(entry.getKey());
                    break;
                default:
                    equal.add(entry.getKey());
                    break;
            }
        }
        return new PropertyDigest(true, presentSides, rows, differing, undetermined, equal);
    }

    /**
     * Adds {@code source}'s assignable properties into {@code rows} under column {@code index}, and
     * records that this side HAS each of them.
     * <p>
     * A feature the side does not carry is left to {@link #markAbsentProperties}, which is the only
     * place that can tell it apart from a side with no object at all. It used to be left to the
     * initial empty string, so it rendered - and compared - exactly like a property the side has
     * and leaves empty.
     * <p>
     * A property the introspector could not READ is the one case that does NOT render as an empty
     * cell: it gets {@link ComparisonNodeRenderer#UNREADABLE}. Both arrive from the introspector as a {@code null}
     * current value - the read is guarded so that one dangling proxy cannot abort the whole object
     * - and folding them together published a failure as an absence, which on a three-column
     * comparison also made two unreadable sides look like agreement.
     * <p>
     * The failure is recorded in {@link PropertyRow#readFailed} as well as rendered, and it is that
     * flag - never the rendered text - that {@link #compare} reads back. See {@link PropertyRow}.
     */
    private static void collectProperties(Map<String, PropertyRow> rows, EObject source, int index)
    {
        if (source == null)
        {
            return;
        }
        for (PropertyInfo info : MetadataPropertyIntrospector.introspect(source))
        {
            PropertyRow row = rows.computeIfAbsent(info.name, ignored -> new PropertyRow());
            recordProperty(row, info, index);
        }
    }

    private static void recordProperty(PropertyRow row, PropertyInfo info, int index)
    {
        row.present[index] = true;
        if (info.readFailed)
        {
            row.readFailed[index] = true;
            row.values[index] = UNREADABLE;
        }
        else
        {
            row.values[index] = info.currentValue == null ? "" : info.currentValue; //$NON-NLS-1$
            row.identities[index] = info.valueIdentity == null ? "" : info.valueIdentity; //$NON-NLS-1$
            if (info.collectionItems != null)
            {
                row.collections.put(index, info.collectionItems);
                if (info.collectionItems.size() > MarkdownUtils.TABLE_CELL_ITEM_LIMIT)
                {
                    row.values[index] = MarkdownUtils.cappedList(info.collectionItems.stream()
                        .map(CollectionItem::text).toList());
                }
            }
        }
    }

    /**
     * Marks every cell where the side HAS an object but that object has no such property.
     * <p>
     * Done here, in the one place that holds both the rows and the three objects, rather than in
     * {@link #collectProperties} - which is called per side and cannot tell "this side lacks the
     * property" from "this side was never collected because it carries no object". The two must
     * not render alike: the second is an absent object, which the summary above the table already
     * states, and the first is a property mismatch between two objects that are both there.
     *
     * @param rows the collected rows, modified in place
     * @param sides the three compared objects, {@code null} where the side has none
     */
    private static void markAbsentProperties(Map<String, PropertyRow> rows, EObject[] sides)
    {
        for (PropertyRow row : rows.values())
        {
            for (int i = 0; i < sides.length; i++)
            {
                if (sides[i] != null && !row.present[i])
                {
                    row.values[i] = NOT_ON_THIS_SIDE;
                }
            }
        }
    }

    /** What one property row establishes about the sides that carry an object. */
    private enum RowState
    {
        /**
         * The sides disagree: either two of them that were both READ carry different values, or
         * one of them carries the property and another does not have it at all.
         */
        DIFFERENT,
        /** Nothing disagrees, but at least one side could not be read, so nothing is established. */
        UNDETERMINED,
        /** Every side that carries an object was read and they all agree. */
        SAME
    }

    /**
     * What a row establishes, as THREE answers rather than two.
     * <p>
     * A difference between two sides that were both read is established whatever happened on the
     * third, so an unreadable side never hides a real difference. What it does prevent is the
     * OPPOSITE claim: with a side unreadable, "these agree" is not something anybody observed, and
     * the two-answer version reported exactly that - it compared the placeholder for a failed read
     * with the placeholder for an absent value and found them equal.
     * <p>
     * <b>PRESENCE is asked before any value.</b> Two matched sides need not be instances of the
     * same concrete class, so one of them can simply not have the property. That is a difference,
     * and it is established without reading anything - which is why it is answered first. Read as
     * values, the commonest shape of it came back SAME: the side that has the property left it
     * empty, the side that lacks it rendered empty too, so a node whose two sides do not even
     * agree on which properties exist could be reported with zero differing properties. Presence
     * is taken from {@link PropertyRow#present}, never from the cell, for the reason the paragraph
     * below states about {@link PropertyRow#readFailed}.
     * <p>
     * Which sides were unreadable is taken from {@link PropertyRow#readFailed} and NOT from the
     * rendered cells. Reading it back out of the text made the answer depend on what the
     * configuration happens to contain: a property whose value really is {@link ComparisonNodeRenderer#UNREADABLE} was
     * classified as unread, so a genuine difference it carried came back
     * {@link RowState#UNDETERMINED} instead of {@link RowState#DIFFERENT}, vanished from the
     * differing count, and was announced to the caller as a property this server cannot read.
     * <p>
     * <b>The values themselves are compared as {@link PropertyRow#identities}, not as the rendered
     * cells</b>, for a reason of the same shape one step further out: a cell is written to be READ,
     * so it is allowed to be shorter than the value. A metadata reference renders as the target's
     * bare {@code Name}, which makes {@code Catalog.Foo} and {@code Document.Foo} the same cell -
     * two genuinely different targets answering SAME, a row missing from the differing list, and a
     * document telling the caller that nothing differs. The table still prints the short name; only
     * the comparison uses the qualified one. The same holds for a 1C type, whose cell names the
     * types and omits the qualifiers that bound them.
     *
     * @param row the three rendered cells and, beside them, what each stands for and which
     *            reads failed
     * @param sides the three compared objects, {@code null} where the side has none
     * @return what the row establishes
     */
    private static RowState compare(PropertyRow row, EObject[] sides)
    {
        Set<String> readable = new LinkedHashSet<>();
        boolean anyUnreadable = false;
        boolean anyPresent = false;
        boolean anyAbsent = false;
        for (int i = 0; i < sides.length; i++)
        {
            if (sides[i] == null)
            {
                continue;
            }
            if (!row.present[i])
            {
                anyAbsent = true;
            }
            else
            {
                anyPresent = true;
                if (row.readFailed[i])
                {
                    anyUnreadable = true;
                }
                else
                {
                    readable.add(java.util.Objects.toString(row.identities[i], "")); //$NON-NLS-1$
                }
            }
        }
        return classify(anyPresent, anyAbsent, anyUnreadable, readable.size());
    }

    private static RowState classify(boolean anyPresent, boolean anyAbsent, boolean anyUnreadable, int identities)
    {
        if (anyPresent && anyAbsent)
        {
            // Established without reading a single value, and therefore ahead of everything below:
            // one object has this property and another does not, which is a difference between the
            // sides whatever the values are and whatever failed. Asking the values first sent the
            // commonest shape of it - the side that HAS the property leaves it empty - through the
            // equal branch, because the absent side's cell was the same empty string.
            return RowState.DIFFERENT;
        }
        if (identities > 1)
        {
            return RowState.DIFFERENT;
        }
        return anyUnreadable ? RowState.UNDETERMINED : RowState.SAME;
    }
}
