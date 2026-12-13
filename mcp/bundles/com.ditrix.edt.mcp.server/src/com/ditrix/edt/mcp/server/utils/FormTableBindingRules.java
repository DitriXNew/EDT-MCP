/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.mcore.util.McoreUtil;

/** Classifies table row sources and validates nested collection paths. */
public final class FormTableBindingRules
{
    private FormTableBindingRules()
    {
    }

    /**
     * What a table's {@code dataPath} addresses. The cases are NAMED, exhaustive and mutually
     * exclusive, and every one of them is handled explicitly - so a path can never "fall through"
     * into the next case's behaviour. Three review findings in a row came from exactly that: a new
     * case bolted onto a chain of ifs, where an earlier arm silently won (issue #295 review).
     */
    enum TableBinding
    {
        /** A ValueTable / ValueTree form attribute: the table shows ITS columns. */
        COLLECTION_ATTRIBUTE,
        /** A dynamic-list attribute: EDT auto-fills the query fields, the model knows no columns. */
        DYNAMIC_LIST_ATTRIBUTE,
        /** A platform collection resolved by EDT, with explicitly authored field columns. */
        PLATFORM_COLLECTION,
        /** A form attribute that is neither - it has no rows, so no table can bind to it. */
        SCALAR_ATTRIBUTE,
        /** A bare name that is no form attribute at all. */
        UNKNOWN_ATTRIBUTE,
        /** A dotted path into the metadata: the tabular section the caller resolved columns for. */
        TABULAR_SECTION,
        /**
         * A dotted path INTO a form attribute that owns rows itself ({@code Rows.Price}) - a table
         * binds to the collection, never to one of its columns.
         */
        NESTED_IN_ATTRIBUTE
    }

    /**
     * What a dotted data path may address BELOW a form member. The outcomes are NAMED, exhaustive and
     * mutually exclusive, because the subject is three-valued while the guard that asked it used to be
     * two-valued: it split "terminal, refuse" from "not terminal, pass", and everything not terminal
     * fell into "pass" - including a value whose members exist in principle but have nowhere in this
     * model to be declared (issue #295 review). Each outcome is answered explicitly by
     * {@link #nestedAddressingError}, so no case can fall through into another's behaviour.
     */
    enum NestedAddressing
    {
        /**
         * Every declared type is memberless (String / Number / Boolean / Date / UUID / ValueStorage):
         * there is nothing for a tail to resolve against, whatever the model offers.
         */
        NO_MEMBERS,
        /**
         * The members the declared types imply are COLUMNS, and this member's EClass owns no
         * {@code columns} containment to hold them. A {@code FormAttributeColumn} is exactly that: the
         * form metamodel puts {@code columns} on {@code FormAttribute} only, so a column of collection
         * type holds a nested table whose columns can never be declared - and therefore never
         * addressed. The value is rich; the address space under it is empty.
         */
        MEMBERS_HAVE_NO_HOME,
        /**
         * At least one declared type could carry the tail - a reference (its members live in the
         * metadata this writer cannot read), a collection on a member that DOES own columns, or a type
         * not yet set at all. Unknown counts as addressable on purpose: refusing here would break the
         * legitimate {@code Rows.Product.Description}.
         */
        MEMBERS_OUTSIDE_THIS_MODEL
    }

    /**
     * Classifies a table's {@code dataPath} by the NATURE of what it names - not by a chain of
     * refusals. A dotted path addresses metadata or a platform row source; a bare name addresses
     * a form attribute, and then the attribute's own shape decides.
     *
     * @param formModel the tx-bound form model
     * @param dataPath the table's data path
     * @return the binding, never {@code null}
     */
    static TableBinding tableBindingOf(EObject formModel, String dataPath)
    {
        int dot = dataPath.indexOf('.');
        if (dot > 0)
        {
            // A collection/list head's sub-names are columns, not row sources. Other non-main
            // heads are decided by EDT's data tree in planDataPath: a metadata tabular section
            // keeps its original binding, while a platform collection has no generated columns.
            EObject head = FormItemLookup.findByName(FormModelAccess.referenceList(formModel, FEATURE_ATTRIBUTES),
                dataPath.substring(0, dot));
            if (head != null && (hasCollectionValueType(head) || FormDynamicListWriter.isDynamicListAttribute(head)
                || hasTerminalValueType(head)))
            {
                return TableBinding.NESTED_IN_ATTRIBUTE;
            }
            return head != null && !FormRootExtInfo.isMainAttribute(head) ? TableBinding.PLATFORM_COLLECTION
                : TableBinding.TABULAR_SECTION;
        }
        return attributeBinding(formModel, dataPath);
    }

    private static TableBinding attributeBinding(EObject formModel, String dataPath)
    {
        EObject attribute = FormItemLookup.findByName(FormModelAccess.referenceList(formModel, FEATURE_ATTRIBUTES), dataPath);
        if (attribute == null)
        {
            return TableBinding.UNKNOWN_ATTRIBUTE;
        }
        if (hasCollectionValueType(attribute))
        {
            return TableBinding.COLLECTION_ATTRIBUTE;
        }
        return FormDynamicListWriter.isDynamicListAttribute(attribute) ? TableBinding.DYNAMIC_LIST_ATTRIBUTE
            : TableBinding.SCALAR_ATTRIBUTE;
    }

    /**
     * The refusal for a {@code dataPath} no table can bind to, or {@code null} when the binding is
     * buildable. Answered BEFORE anything is created, so a refused table leaves no trace: the
     * scalar-attribute case used to fall into the tabular-section branch and report SUCCESS while
     * writing a table whose only column addressed a {@code <Attr>.LineNumber} that does not exist
     * (issue #295 review).
     *
     * @param binding the classified binding
     * @param dataPath the table's data path, for the message
     * @return an actionable refusal, or {@code null}
     */
    static String tableBindingError(TableBinding binding, String dataPath)
    {
        if (binding == TableBinding.SCALAR_ATTRIBUTE)
        {
            return "Form attribute '" + dataPath + "' is neither a collection nor a dynamic list, so " //$NON-NLS-1$ //$NON-NLS-2$
                + "a table has no rows to show for it. Set its type first with modify_metadata " //$NON-NLS-1$
                + "({name:'type', value:{types:[{kind:'ValueTable'}]}}, or ValueTree), or bind the " //$NON-NLS-1$
                + "table to a tabular section with a dotted dataPath (e.g. 'Object.Goods')."; //$NON-NLS-1$
        }
        if (binding == TableBinding.UNKNOWN_ATTRIBUTE)
        {
            return "Form attribute '" + dataPath + "' not found - create it and give it a collection " //$NON-NLS-1$ //$NON-NLS-2$
                + "type (ValueTable / ValueTree) first, or bind the table to a tabular section with a " //$NON-NLS-1$
                + "dotted dataPath (e.g. 'Object.Goods')."; //$NON-NLS-1$
        }
        if (binding == TableBinding.NESTED_IN_ATTRIBUTE)
        {
            String head = dataPath.substring(0, dataPath.indexOf('.'));
            return "'" + dataPath + "' addresses something INSIDE the form attribute '" + head //$NON-NLS-1$ //$NON-NLS-2$
                + "', but a table binds to the row source itself: use {name:'dataPath', value:'" //$NON-NLS-1$
                + head + "'}. Its columns are generated from the attribute (or, for a dynamic list, " //$NON-NLS-1$
                + "added as fields with a dotted dataPath)."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Whether the form attribute's value type is an IN-MEMORY collection - the only shape that owns
     * columns. Read reflectively off the {@code valueType -> types -> name} chain and classified by
     * {@link MetadataTypeAliases#isCollectionKind}, the same bilingual map the type builder resolves a
     * collection spec with, so an attribute whose type is unset (a fresh attribute) or terminal answers
     * {@code false}. Issue #295.
     *
     * @param attribute the form attribute to inspect
     * @return {@code true} when a ValueTable / ValueTree is among its types
     */
    static boolean hasCollectionValueType(EObject attribute)
    {
        for (String typeName : valueTypeNames(attribute))
        {
            if (MetadataTypeAliases.isCollectionKind(typeName))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the attribute's value type is TERMINAL - every declared type owns no addressable member,
     * so a dotted path through it names nothing. This is the half of "not an object-typed attribute"
     * that IS decidable in the form model: an object-typed attribute
     * ({@code DocumentObject.SalesOrder}) does have tabular sections, and a form may bind a table to
     * one of them through a NON-main attribute - so the test is "is it provably memberless", never
     * "is it the main attribute" (issue #295 review).
     *
     * <p>Terminality is asked of {@link MetadataTypeComparison#isMemberlessType}, the place that decides
     * which platform types this tool builds at all, so the two cannot disagree. Asking it here by name
     * instead left the check behind the builder: it knew the four primitives while the builder had
     * grown ValueStorage and UUID, and a path past a UUID column was accepted because the column
     * existed (issue #295 review).</p>
     *
     * @param attribute the form attribute (or column) to inspect
     * @return {@code true} only when it declares at least one type and every one of them is memberless
     */
    private static boolean hasTerminalValueType(EObject attribute)
    {
        return nestedAddressingOf(attribute) == NestedAddressing.NO_MEMBERS;
    }

    /**
     * Classifies what a dotted tail could address below {@code member}, by asking the MODEL two
     * separate questions per declared type - does the type carry members at all, and does this member
     * have somewhere to put them - instead of the single "is it terminal" the guard used to ask.
     *
     * <p>A member answers {@link NestedAddressing#MEMBERS_OUTSIDE_THIS_MODEL} as soon as ONE declared
     * type could carry the tail, so a composite {@code {CatalogRef.X, ValueTable}} stays addressable
     * through its reference half - the refusals below fire only when EVERY declared type is provably
     * dead, which is the same "refuse only what is provably impossible" bar the rest of this validation
     * keeps.</p>
     *
     * @param member the form attribute or column the path would continue past
     * @return the outcome, never {@code null}
     */
    static NestedAddressing nestedAddressingOf(EObject member)
    {
        List<String> typeNames = valueTypeNames(member);
        if (typeNames.isEmpty())
        {
            return NestedAddressing.MEMBERS_OUTSIDE_THIS_MODEL;
        }
        // Asked of the metamodel, not of the member's class NAME: whoever gains a `columns`
        // containment gains an address space under it, and this follows without an edit here.
        boolean ownsColumns =
            member.eClass().getEStructuralFeature(FEATURE_COLUMNS) instanceof EReference;
        boolean everyTypeMemberless = true;
        for (String typeName : typeNames)
        {
            if (MetadataTypeComparison.isMemberlessType(typeName))
            {
                continue;
            }
            everyTypeMemberless = false;
            if (carriesMembersOutsideThisModel(typeName) || ownsColumns)
            {
                return NestedAddressing.MEMBERS_OUTSIDE_THIS_MODEL;
            }
        }
        return everyTypeMemberless ? NestedAddressing.NO_MEMBERS : NestedAddressing.MEMBERS_HAVE_NO_HOME;
    }

    /**
     * Whether {@code typeName} carries members this writer cannot enumerate - a reference (its members
     * live in the metadata), or a type it cannot identify at all. Such a type can resolve a dotted
     * tail on its own, whatever the OTHER types in a composite can or cannot do.
     *
     * @param typeName a resolved platform type name or a spec {@code kind}, either language
     * @return {@code true} when a tail below it may still resolve
     */
    static boolean carriesMembersOutsideThisModel(String typeName)
    {
        return !MetadataTypeComparison.isMemberlessType(typeName)
            && !MetadataTypeAliases.isCollectionKind(typeName);
    }

    /**
     * Whether ANY of {@code typeNames} carries members outside this model - the composite question,
     * and the reason a guard must not decide on "a collection is mentioned".
     *
     * <p>A value typed {@code {ValueTable, CatalogRef.Products}} resolves {@code Rows.Product.
     * Description} through its REFERENCE half, which is why {@link FormFieldWriter#createField} accepts that path;
     * a retype guard that fired on the mere presence of a collection kind refused the very shape the
     * creator builds (issue #295 review). This is the same per-type rule
     * {@link FormTableBindingRules#nestedAddressingOf} applies, exported so both sides of "may a tail survive here" get
     * one answer.</p>
     *
     * @param typeNames the resolved type names, or the requested spec kinds, in any order
     * @return {@code true} when at least one of them could carry a nested member
     */
    public static boolean carriesMembersOutsideThisModel(List<String> typeNames)
    {
        for (String typeName : typeNames)
        {
            if (carriesMembersOutsideThisModel(typeName))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The refusal for a path that continues past a column it can never resolve through, or
     * {@code null} when the continuation is addressable. Every {@link NestedAddressing} constant is
     * answered here explicitly - an unhandled one raises rather than silently reading as "allowed",
     * which is what a two-valued rule did to the third case.
     *
     * @param addressing what the column's value can be addressed through
     * @param attrName the whole requested data path, for the message
     * @param headAttr the head form attribute's name
     * @param columnName the column the path continues past
     * @return an actionable refusal, or {@code null} to allow the path
     */
    static String nestedAddressingError(NestedAddressing addressing, String attrName, String headAttr,
        String columnName)
    {
        switch (addressing)
        {
            case NO_MEMBERS:
                return "'" + attrName + "' continues past the column '" + columnName //$NON-NLS-1$ //$NON-NLS-2$
                    + "', but that column's type has no nested members. " //$NON-NLS-1$
                    + "Bind the field to the column itself ({name:'dataPath', value:'" + headAttr //$NON-NLS-1$
                    + "." + columnName + "'})."; //$NON-NLS-1$ //$NON-NLS-2$
            case MEMBERS_HAVE_NO_HOME:
                return "'" + attrName + "' continues past the column '" + columnName //$NON-NLS-1$ //$NON-NLS-2$
                    + "', which holds an in-memory collection - but only a form ATTRIBUTE owns " //$NON-NLS-1$
                    + "columns, a column owns none, so nothing can be declared (or addressed) under " //$NON-NLS-1$
                    + "it. Bind the field to the column itself ({name:'dataPath', value:'" + headAttr //$NON-NLS-1$
                    + "." + columnName + "'}), or give the nested table its own form attribute " //$NON-NLS-1$ //$NON-NLS-2$
                    + "('...Attribute.<Name>' with a ValueTable type) and bind to ITS column."; //$NON-NLS-1$
            case MEMBERS_OUTSIDE_THIS_MODEL:
                return null;
            default:
                throw new IllegalStateException("unhandled nested addressing: " + addressing); //$NON-NLS-1$
        }
    }

    /**
     * The RESOLVED platform type names of the member's {@code valueType}, in whichever language the
     * platform answers, or an EMPTY list when it declares no value type at all. One reader for both
     * questions asked of a value type, so "is it a collection" and "is it terminal" can never be
     * answered off different chains.
     *
     * <p>A declared type that is not a {@code TypeItem} contributes an EMPTY name rather than being
     * skipped: it is a type the reader cannot identify, which must count as "not memberless" for the
     * caller that requires EVERY type to answer, and as "not a collection" for the one that requires
     * any.</p>
     *
     * @param member the form attribute or column to read
     * @return one entry per declared type, never {@code null} entries
     */
    static List<String> valueTypeNames(EObject member)
    {
        List<String> names = new ArrayList<>();
        EStructuralFeature feature = member.eClass().getEStructuralFeature(FEATURE_VALUE_TYPE);
        if (feature == null || !(member.eGet(feature) instanceof EObject))
        {
            return names;
        }
        for (EObject type : FormModelAccess.referenceList((EObject)member.eGet(feature), "types")) //$NON-NLS-1$
        {
            if (!(type instanceof TypeItem))
            {
                names.add(""); //$NON-NLS-1$
                continue;
            }
            // The types of an attribute just retyped through MCP are platform PROXIES created by
            // IEObjectProvider, whose raw EMF `name` feature can still be null - reading it directly
            // would call a perfectly good ValueTable attribute "not a collection". McoreUtil is the
            // proxy-aware accessor the rest of the code uses for exactly this.
            String typeName = McoreUtil.getTypeName((TypeItem)type);
            if (typeName == null || typeName.isEmpty())
            {
                typeName = McoreUtil.getTypeNameRu((TypeItem)type);
            }
            names.add(typeName == null ? "" : typeName); //$NON-NLS-1$
        }
        return names;
    }
}
