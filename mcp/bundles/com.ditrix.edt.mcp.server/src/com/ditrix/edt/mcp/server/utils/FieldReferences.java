/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FieldListSupport.COMMON_ATTRIBUTE;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.InternalEObject;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.bm.core.IBmEngine;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.mcore.DerivedField;
import com._1c.g5.v8.dt.mcore.Field;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.McorePackage;

/** Maps BM containment URIs to symbolic field names and replaces references using fresh proxies. */
public final class FieldReferences
{
    private FieldReferences() { }

    /** Where a field sits inside its owner's BM URI: {@code /fields:}. */
    private static final String FIELDS_PATH = "/" + McorePackage.Literals.FIELD_SOURCE__FIELDS.getName() + ":"; //$NON-NLS-1$ //$NON-NLS-2$

    /**
     * The address of a stored proxy, decoded from its BM URI exactly as
     * {@code MdSymbolicNameServiceDelegate.generateFieldSymbolicName(URI)} does: the top object's FQN,
     * then the field id after {@code /fields:} split at its first colon.
     *
     * @param uri the proxy URI (may be {@code null})
     * @return the address, or {@code null} for anything that is not a field of a top object
     */
    static String addressOfUri(URI uri)
    {
        try
        {
            if (uri == null || !BmUriUtil.isBmUri(uri))
            {
                return null;
            }
            String top = BmUriUtil.extractTopObjectFqn(uri);
            String path = BmUriUtil.extractContainmentPath(uri);
            if (isBlank(top) || path == null || !path.startsWith(FIELDS_PATH))
            {
                return null;
            }
            return decodeField(top, path);
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    private static String decodeField(String top, String path)
    {
        String encoded = path.substring(FIELDS_PATH.length());
        if (encoded.isEmpty() || encoded.indexOf('/') >= 0)
        {
            return null;
        }
        String fieldId = BmUriUtil.decodeCollectionItemId(encoded);
        int colon = fieldId == null ? -1 : fieldId.indexOf(':');
        if (colon <= 0 || colon == fieldId.length() - 1)
        {
            return null;
        }
        return symbolicName(top, fieldId.substring(0, colon), fieldId.substring(colon + 1));
    }

    /**
     * The symbolic name of a field: {@code CommonAttribute.<name>} for a common attribute's field,
     * {@code <owner>.<prefix>.<name>} for every other.
     */
    static String symbolicName(String ownerAddress, String prefix, String name)
    {
        // A constant's derived field name is already the complete Constant.<Name> address.
        if ("Constant".equals(prefix)) return name;
        return COMMON_ATTRIBUTE.equals(prefix) ? COMMON_ATTRIBUTE + '.' + name
            : ownerAddress + '.' + prefix + '.' + name;
    }

    /**
     * The proxy URI of a field id in a top object - the platform's initializer recipe:
     * {@code createContainedBmObjectUri(engineId, topFqn, "/fields:" + encodeCollectionItemId(fieldId))}.
     */
    static URI proxyUri(String engineId, String topFqn, String fieldId)
    {
        return BmUriUtil.createContainedBmObjectUri(engineId, topFqn,
            FIELDS_PATH + BmUriUtil.encodeCollectionItemId(fieldId));
    }

    static void replaceFields(EObject target, EStructuralFeature feature, List<String> fieldIds,
        IBmObject top, IBmEngine engine)
    {
        String topFqn = engine != null ? top.bmGetFqn() : null;
        if (engine == null || isBlank(engine.getId()) || isBlank(topFqn))
        {
            throw new IllegalStateException("'" + feature.getName() //$NON-NLS-1$
                + "' can only be written to a top object attached to a BM engine, " //$NON-NLS-1$
                + "which addresses its fields"); //$NON-NLS-1$
        }
        List<URI> uris = new ArrayList<>();
        for (String fieldId : fieldIds)
        {
            uris.add(proxyUri(engine.getId(), topFqn, fieldId));
        }
        replace(target, feature, uris);
    }

    /**
     * Replaces the whole list by proxies of {@code proxyUris}, in order.
     *
     * <p>Deliberately NOT bracketed in {@code eSetDeliver(false)} / {@code eSetDeliver(true)} the way
     * AbstractBasicDbObjectInitializer.updateReferences is: the initializer fills a brand-new object,
     * while this changes an existing one, and the change notification is what tells BM's transaction
     * ({@code BmObject.eNotify} hands it to the transaction service) and EDT's onChange revalidation
     * rules for these features that the list changed.</p>
     */
    @SuppressWarnings("unchecked")
    static void replace(EObject target, EStructuralFeature feature, List<URI> proxyUris)
    {
        EList<EObject> list = (EList<EObject>)target.eGet(feature);
        List<EObject> proxies = new ArrayList<>();
        for (URI uri : proxyUris)
        {
            proxies.add(fieldProxy(uri));
        }
        list.clear();
        list.addAll(proxies);
    }

    /** EDT's choice-link picker includes surrounding tabular-section fields and other constants. */
    public static List<Field> choiceLinkTargets(EObject member)
    {
        List<Field> result = new ArrayList<>();
        for (Field field : com._1c.g5.v8.dt.md.FieldsSourceUtil.INSTANCE.getAllFieldsOf(member))
        {
            if (!(field instanceof DerivedField) || ((DerivedField)field).getSource() != member)
                result.add(field);
        }
        return result;
    }

    /** A fresh proxy to a derived field, using the same stable BM URI representation as field lists. */
    public static Field fieldProxy(URI uri)
    {
        Field proxy = McoreFactory.eINSTANCE.createField();
        ((InternalEObject)proxy).eSetProxyURI(uri);
        return proxy;
    }

    static boolean isBlank(String value)
    {
        return value == null || value.isEmpty();
    }
}
