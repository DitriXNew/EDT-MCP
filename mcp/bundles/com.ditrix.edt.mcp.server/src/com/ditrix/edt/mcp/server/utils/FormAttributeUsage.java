/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormElementWriter.FormMemberRef;
import static com.ditrix.edt.mcp.server.utils.FormElementWriter.Kind;
import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;

/** Finds item and table bindings affected by changes to an attribute or one of its columns. */
public final class FormAttributeUsage
{
    private FormAttributeUsage()
    {
    }

    /**
     * The addressing error for a Column FQN that names no owning attribute, or {@code null} when the
     * ref is well-formed. A bare {@code ...Form.F.Column.Name} resolves to nothing, and the generic
     * "member not found" wording would not tell the caller what the right shape is (issue #295).
     *
     * @param ref the parsed form-member ref
     * @return the actionable addressing error, or {@code null} when the ref is fine
     */
    public static String columnAddressingError(FormMemberRef ref)
    {
        if (ref == null || ref.isAttributeColumn())
        {
            return null;
        }
        if (FormKindTokens.kindForToken(ref.itemKindToken) == Kind.COLUMN)
        {
            // An ITEM-LEVEL handler whose owning item is addressed as a Column
            // ('...Form.F.Column.Price.Handler.OnChange'). The leaf kind is Handler, so the check
            // below would pass, and resolveHandlerContainer treats every non-Command item token as a
            // visual-item lookup BY NAME - the handler would be created, rebound or deleted on a
            // same-named visual item. Attribute columns are not form items and carry no events at
            // all, so this address is refused outright (issue #295 review).
            return "An attribute column has no event handlers: a column is form DATA, not a visual " //$NON-NLS-1$
                + "item. '" + ref.itemName + "' here would be looked up among the form's items, " //$NON-NLS-1$ //$NON-NLS-2$
                + "which is not what a column address means. Bind the handler to the ITEM that " //$NON-NLS-1$
                + "displays the column (a Field or a Table), e.g. " //$NON-NLS-1$
                + "'...Form.FormName.Field.<ItemName>.Handler." + ref.name + "'."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (FormKindTokens.kindForToken(ref.kindToken) != Kind.COLUMN)
        {
            return null;
        }
        return "A column belongs to a collection form attribute, so it is addressed on its owner: " //$NON-NLS-1$
            + "'...Form.FormName.Attribute.<AttributeName>.Column." + ref.name + "'. A bare 'Column." //$NON-NLS-1$ //$NON-NLS-2$
            + ref.name + "' names no attribute."; //$NON-NLS-1$
    }

    /**
     * The names of {@code member}'s attribute COLUMNS, or an empty list when it is not a form
     * attribute or owns none. Used to refuse a retype that would strand them (issue #295).
     *
     * @param member the form member to inspect
     * @return the column names in model order, never {@code null}
     */
    public static List<String> attributeColumnNames(EObject member)
    {
        List<String> names = new ArrayList<>();
        if (member == null || !(member.eClass().getEStructuralFeature(FEATURE_COLUMNS) instanceof EReference))
        {
            return names;
        }
        for (EObject column : FormModelAccess.referenceList(member, FEATURE_COLUMNS))
        {
            names.add(FormModelValues.stringFeature(column, FEATURE_NAME));
        }
        return names;
    }

    /**
     * The names of the form ITEMS that bind THROUGH {@code attribute} into a sub-name it does not own
     * as a column - the elements a retype to a collection would leave pointing at nothing.
     *
     * <p>The mirror of {@link #attributeColumnNames}: that one answers "what would this retype strand
     * BELOW the attribute", this one "what already points INTO it". Once the attribute holds rows, a
     * dotted path under it addresses a COLUMN - which is why {@code createField} refuses to build one
     * for a name that is not a column; an item that predates the retype must not be left in the exact
     * shape the creator forbids (issue #295 review).</p>
     *
     * <p>Scans the PERSISTED descendants only. What this guard exists to prevent is a dangling
     * binding in the SAVED form, and a path that only a computed containment leads to cannot become
     * one: in this metamodel those containments are {@code transient}, so the element is never
     * written to {@code Form.form} and is recomputed after any edit. Refusing on such a match would
     * be worse than useless - the caller is told to delete or re-point an element that
     * {@code findFormItem} no longer addresses at all, an error they cannot act on. (The exact rule,
     * and why {@code derived} alone would not have justified this, is on
     * {@link PersistedContents#of}.) Issue #350.</p>
     *
     * @param attribute the form attribute about to be retyped
     * @return the offending item names, empty when nothing binds below it
     */
    public static List<String> itemsBoundBelowAttribute(EObject attribute)
    {
        List<String> broken = new ArrayList<>();
        List<String> prefix = FormAttributePaths.ownDataPath(attribute);
        if (prefix.isEmpty())
        {
            return broken;
        }
        // The nearest ancestor that IS the content form - not eContainer() and not the EMF root.
        // eContainer() is the owning ATTRIBUTE for a column, so the scan found nothing and passed
        // every column retype; getRootContainer climbs PAST the content form (a Form is contained by
        // its BasicForm) into the owner, so the scan reached the owner's OTHER forms and a field named
        // 'Rows.Price' on a neighbouring form refused a retype here. Both were this guard, in
        // opposite directions (issue #295 review).
        EObject formModel = contentFormOf(attribute);
        if (formModel == null)
        {
            return broken;
        }
        List<String> columns = attributeColumnNames(attribute);
        // PersistedContents.descendants, not eAllContents and not a hand-rolled recursion: it keeps
        // everything the old walk gave here - EVERY descendant regardless of EClass (a dataPath can
        // sit on an unnamed property holder, so a form-item filter would lose real matches),
        // depth-first in metamodel order, no depth budget that could silently stop before the item
        // that would have blocked the retype, and no StackOverflowError on a pathological tree - and
        // drops only the computed branches, which cannot hold an authored binding.
        for (EObject item : PersistedContents.descendants(formModel))
        {
            String[] segments = FormAttributePaths.dataPathSegments(item);
            if (segments.length > prefix.size() && FormAttributePaths.startsWithIgnoreCase(segments, prefix)
                && !FormAttributePaths.containsIgnoreCase(columns, segments[prefix.size()]))
            {
                broken.add(FormModelValues.stringFeature(item, FEATURE_NAME));
            }
        }
        return broken;
    }

    /**
     * The names of the form items bound to {@code attribute} ITSELF (a one-segment data path) that
     * need it to hold ROWS - today the tables. Retyping the attribute to a scalar leaves such a table
     * bound to something that no longer has rows, which is exactly the shape
     * {@link FormTableWriter#createTable} refuses to build: without this the tool was stricter about CREATING a form
     * than about editing one into the same state (issue #295 review).
     *
     * <p>Scans the PERSISTED descendants only, for the reason spelled out on
     * {@link #itemsBoundBelowAttribute}: a computed table is not an authored binding, so skipping it
     * cannot leave a stranded one in the saved form (issue #350).</p>
     *
     * @param attribute the form attribute about to be retyped
     * @return the offending item names, empty when nothing needs its rows
     */
    public static List<String> rowConsumersBoundToAttribute(EObject attribute)
    {
        List<String> consumers = new ArrayList<>();
        // The member's OWN address, not its bare name: 'Rows' for a top-level attribute, but
        // 'Rows.Price' for a column. Matching the leaf name against a one-segment path made a COLUMN
        // named Price answer for a table bound to a same-named top-level attribute - a false refusal
        // of a legitimate retype (issue #295 review). The same address builder the below-scan uses.
        List<String> ownPath = FormAttributePaths.ownDataPath(attribute);
        EObject formModel = attribute == null ? null : contentFormOf(attribute);
        if (ownPath.isEmpty() || formModel == null)
        {
            return consumers;
        }
        // The EClass test below picks the MATCHES; the walk itself must still descend through
        // everything (a table lives inside groups), so it filters by persistence, never by type.
        for (EObject item : PersistedContents.descendants(formModel))
        {
            String[] segments = FormAttributePaths.dataPathSegments(item);
            // EQUAL to the address, not merely starting with it: a table bound BELOW the member does
            // not consume the member's own rows.
            if (segments.length == ownPath.size() && FormAttributePaths.startsWithIgnoreCase(segments, ownPath)
                && ECLASS_TABLE.equals(item.eClass().getName()))
            {
                consumers.add(FormModelValues.stringFeature(item, FEATURE_NAME));
            }
        }
        return consumers;
    }

    /**
     * The CONTENT form {@code member} lives in: the nearest ancestor that owns both the {@code items}
     * tree and the {@code attributes} list. A group owns {@code items} but no attributes, and the
     * form's own container (its {@code BasicForm}, the owner object, the configuration) owns neither -
     * so this stops at exactly one level, and a scan started here cannot reach a sibling form.
     *
     * @param member a form attribute or one of its columns
     * @return the content form, or {@code null} when the member is detached
     */
    static EObject contentFormOf(EObject member)
    {
        for (EObject candidate = member.eContainer(); candidate != null;
            candidate = candidate.eContainer())
        {
            if (candidate.eClass().getEStructuralFeature(FEATURE_ITEMS) instanceof EReference
                && candidate.eClass().getEStructuralFeature(FEATURE_ATTRIBUTES) instanceof EReference)
            {
                return candidate;
            }
        }
        return null;
    }
}
