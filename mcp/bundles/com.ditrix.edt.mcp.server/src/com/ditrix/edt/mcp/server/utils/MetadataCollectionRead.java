/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.EMap;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.CollectionItem;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyRead.Rendered;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Renders localized strings and multi-valued properties with stable per-item identities. */
final class MetadataCollectionRead
{
    private MetadataCollectionRead()
    {
    }

    /**
     * A localized string, as the two things it has to be: the per-language text a reader sees, and
     * a canonical identity a comparison can trust.
     *
     * <h2>Why the displayed text cannot be the identity</h2>
     * The display joins FREE TEXT with separators that free text may itself contain, so it is not
     * injective: {@code {en: "Hi, de=Hallo"}} and {@code {en: "Hi", de: "Hallo"}} render the
     * identical string, and a comparison reading that string calls a one-language synonym and a
     * two-language one the same value. This is the only kind here that joins free text - a single
     * value carries one value, {@code MANY_ENUM}, {@code MCORE_VALUE_LIST} and {@code FIELD_LIST} are JSON arrays,
     * references use {@code Type.Name} with {@code ", "} outside the 1C identifier alphabet, a
     * type description separates names from qualifiers with {@code " | "} which is outside the
     * type-name alphabet, and a {@code QName} is {@code {nsUri}name} where {@code "}"} occurs in
     * neither a URI nor an NCName.
     *
     * <h2>What the identity is</h2>
     * A JSON object with its keys sorted, via {@code JsonObject.toString()} - the same convention
     * {@link #renderEnumList} and {@link MetadataXdtoRead#renderMcoreValueList} already use for their kinds. Gson
     * escapes quotes, backslashes and control characters, so no separator has to be invented and
     * no value can spell the structure around it; sorting makes the identity independent of the
     * {@code EMap}'s order, which is the model's insertion order and differs between two sides
     * that carry the same translations.
     * <p>
     * <b>The display is deliberately unchanged</b>, {@code EMap} order and all: two sides showing
     * the SAME text can therefore now be reported as DIFFERENT. That is the precedent
     * {@link PropertyInfo#valueIdentity} already set for references, where {@code Foo} on both
     * sides can be {@code Catalog.Foo} and {@code Document.Foo}.
     *
     * @param value the feature value, expected to be an {@code EMap}
     * @return the rendering, or {@link Rendered#ABSENT} when there is nothing to show
     */
    @SuppressWarnings("unchecked")
    static Rendered renderLocalizedString(Object value)
    {
        if (!(value instanceof EMap<?, ?>))
        {
            return Rendered.ABSENT;
        }
        EMap<String, String> map = (EMap<String, String>)value;
        if (map.isEmpty())
        {
            return Rendered.ABSENT;
        }
        StringBuilder sb = new StringBuilder();
        // Sorted for the identity only, and collected in the SAME pass as the display, so the two
        // can never disagree about which entries the value holds.
        TreeMap<String, String> canonical = new TreeMap<>();
        for (java.util.Map.Entry<String, String> entry : map.entrySet())
        {
            if (sb.length() > 0)
            {
                sb.append(", "); //$NON-NLS-1$
            }
            sb.append(entry.getKey()).append('=').append(entry.getValue());
            canonical.put(entry.getKey(), entry.getValue());
        }
        JsonObject identity = new JsonObject();
        for (java.util.Map.Entry<String, String> entry : canonical.entrySet())
        {
            identity.addProperty(entry.getKey(), entry.getValue());
        }
        return Rendered.of(sb.toString(), identity.toString());
    }

    /**
     * The many-valued sibling of {@link MetadataReferenceLabels#referenceTarget}, and deliberately narrower: it names
     * {@link MdObject} elements only.
     *
     * <p>That is not the omission it looks like next to {@link MetadataReferenceLabels#referenceTarget}. The MANY kind is
     * reached only for a many-valued reference that {@link MetadataReferenceKinds#classifyReference} admitted, and a
     * census of the platform's own models - {@code model/MdClass.xcore} and {@code model/Form.xcore}
     * inside the EDT bundles - finds every one of those declared against an {@code MdObject}
     * subtype. The one non-{@code MdObject} family the classifier admits, the mcore
     * {@code CommandGroup}, is referenced exactly three times and all three are SINGLE-valued
     * ({@code StandardCommand.group}, {@code BasicCommand.group},
     * {@code FormCommandInterfaceItem.group}). There is no many-valued shape to render, so widening
     * this method would add a branch no model can enter and no test can redden.</p>
     *
     * @param value the feature value, expected to be an {@code EList}
     * @return the rendering, or {@link Rendered#ABSENT} when the list holds nothing nameable
     */
    static Rendered renderReferenceList(Object value)
    {
        if (!(value instanceof EList<?>))
        {
            return Rendered.ABSENT;
        }
        EList<?> list = (EList<?>)value;
        if (list.isEmpty())
        {
            return new Rendered(null, null, false, List.of());
        }
        // Two strings out of one walk: the reader gets the bare names, a comparison gets the same
        // targets qualified by type. Built together so they can never disagree about which
        // elements the property holds, or in which order.
        StringBuilder shown = new StringBuilder();
        StringBuilder identity = new StringBuilder();
        List<CollectionItem> items = new ArrayList<>();
        for (Object element : list)
        {
            if (element instanceof MdObject)
            {
                if (shown.length() > 0)
                {
                    shown.append(", "); //$NON-NLS-1$
                    identity.append(", "); //$NON-NLS-1$
                }
                shown.append(((MdObject)element).getName());
                String qualified = MetadataReferenceLabels.qualifiedName((EObject)element, ((MdObject)element).getName());
                identity.append(qualified);
                items.add(new CollectionItem(((MdObject)element).getName(), qualified));
            }
        }
        return shown.length() > 0 ? new Rendered(shown.toString(), identity.toString(), false, items)
            : Rendered.ABSENT;
    }

    /** Renders a many-valued enum to the same JSON array of literal names accepted on the wire. */
    static Rendered renderEnumList(Object value)
    {
        if (!(value instanceof EList<?>))
        {
            return Rendered.ABSENT;
        }
        JsonArray rendered = new JsonArray();
        for (Object element : (EList<?>)value)
        {
            if (!(element instanceof org.eclipse.emf.common.util.Enumerator))
            {
                return Rendered.ABSENT;
            }
            rendered.add(((org.eclipse.emf.common.util.Enumerator)element).getName());
        }
        return Rendered.array(rendered);
    }

    /**
     * Renders a field list as the JSON array of the addresses it stores, in stored order - the value
     * {@code modify_metadata} takes, so reading Current and sending it back names the same fields.
     *
     * <p>An empty list is {@code []}, a value like any other: the wire clears with {@code []}, so the
     * read must say so too (it is what {@link MetadataXdtoRead#renderMcoreValueList} answers for its empty list). An
     * entry whose address cannot be determined - a proxy that is no BM field URI - makes the whole
     * value a FAILED read, never a shorter list: a list that silently dropped an entry would compare
     * equal to one that never held it. The text is the identity: injective (Gson escapes) and
     * order-sensitive, because the order of the fields is part of the value.</p>
     *
     * @param value the feature value, expected to be an {@code EList}
     * @return the rendering, or {@link Rendered#READ_FAILED} for a list that could not be read
     */
    static Rendered renderFieldList(Object value)
    {
        if (!(value instanceof EList<?>))
        {
            return Rendered.READ_FAILED;
        }
        JsonArray rendered = new JsonArray();
        for (Object element : (EList<?>)value)
        {
            String address = FieldListSupport.addressOf(element);
            if (address == null)
            {
                return Rendered.READ_FAILED;
            }
            rendered.add(address);
        }
        return Rendered.array(rendered);
    }
}
