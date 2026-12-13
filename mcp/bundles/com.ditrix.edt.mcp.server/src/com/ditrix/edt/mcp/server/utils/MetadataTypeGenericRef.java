/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder.Result;
import static com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder.TypeTarget;
import static com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder.Result.error;
import static com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder.Result.platformError;
import static com.ditrix.edt.mcp.server.utils.MetadataTypePlatform.TypeProbe;

import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.platform.IEObjectProvider;

/** Resolves generic reference names and their platform type sets. */
final class MetadataTypeGenericRef
{
    private MetadataTypeGenericRef()
    {
    }

    /**
     * Adds the generic reference type set a {@code <Type>Ref} kind names without {@code ref} - the
     * platform's {@code DocumentRef} / {@code ДокументСсылка} "any document" type (issue #966). It is the
     * platform type provider's own {@code TypeSet} (the one EDT's type editor lists and a {@code .mdo}
     * stores as {@code <types>DocumentRef</types>}), never a list kept here: a name the provider does not
     * index as a type set is refused as unknown. Which FEATURE may hold it is EDT's call too
     * ({@link GenericReferenceTypeOffer} for a stored feature, the DefinedType category, the form type
     * picker); a data-composition parameter and an event-subscription source are not built here.
     */
    static Result addGenericReferenceType(TypeDescription td, String kind, IEObjectProvider provider,
        TypeTarget typeTarget)
    {
        if (typeTarget == TypeTarget.DCS_PARAMETER || typeTarget == TypeTarget.EVENT_SOURCE)
        {
            return error("Type kind '" + kind + "' without ref is the generic reference type (any object of " //$NON-NLS-1$ //$NON-NLS-2$
                + "that kind), which this tool does not build for " //$NON-NLS-1$
                + (typeTarget == TypeTarget.DCS_PARAMETER ? "a data-composition parameter" //$NON-NLS-1$
                    : "an event subscription's source") //$NON-NLS-1$
                + ". Name the object: {kind:'" + kind + "', ref:'Name'}."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        TypeProbe probe = genericProbe(kind, provider);
        if (probe.crash() != null)
        {
            return platformError(MetadataTypePlatform.PLATFORM_TYPE_NOT_CREATED + " Tried: " + kind + ".", probe.crash()); //$NON-NLS-1$ //$NON-NLS-2$
        }
        TypeItem item = probe.item();
        if (item == null || item.eClass() == null || !McorePackage.Literals.TYPE_SET.isSuperTypeOf(item.eClass()))
        {
            return error("Type kind '" + kind + "' without ref names no generic reference type this platform " //$NON-NLS-1$ //$NON-NLS-2$
                + "version knows. A generic reference is a reference kind such as {kind:'DocumentRef'} or " //$NON-NLS-1$
                + "{kind:'CatalogRef'} (also AnyRef, or the Russian spelling); a reference to one object is " //$NON-NLS-1$
                + "{kind:'" + kind + "', ref:'Name'} or {kind:'Ref', ref:'Type.Name'}."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        td.getTypes().add(item);
        return null;
    }

    private static TypeProbe genericProbe(String kind, IEObjectProvider provider)
    {
        String canonical = canonicalGenericReferenceName(kind);
        // A kind over a metadata type whose objects HAVE a Ref type names a generic reference the platform
        // declares, so the provider's throw on it is its own failure even when its lookup is empty (#970).
        boolean declared = canonical != null && MetadataTypePlatform.hasRefType(canonical);
        TypeProbe probe = MetadataTypePlatform.probeTypeItem(provider, kind, declared && canonical.equals(kind.trim()));
        if (probe.item() == null && probe.crash() == null && canonical != null && !canonical.equals(kind))
        {
            probe = MetadataTypePlatform.probeTypeItem(provider, canonical, declared);
        }
        return probe;
    }

    /**
     * The English name of the generic reference type a {@code <MetadataType>Ref} kind spells in any
     * language or case ({@code ДокументСсылка} / {@code documentref} name {@code DocumentRef}); {@code null}
     * when the prefix is no metadata type token ({@code AnyRef} is then looked up as spelled).
     */
    static String canonicalGenericReferenceName(String kind)
    {
        if (!MetadataTypeNames.isTypedRefKind(kind))
        {
            return null;
        }
        String k = kind.trim();
        String english = MetadataTypeUtils.toEnglishSingular(
            k.substring(0, k.length() - MetadataTypeCatalogue.matchingSuffixLength(k, MetadataTypeCatalogue.refTypeSuffix())));
        return english == null || MetadataTypeNames.DEFINED_TYPE_KIND.equals(english) ? null : english + MetadataTypeCatalogue.refTypeSuffix().english;
    }

    /**
     * The pointer appended when a literal {@code Ref} names a metadata TYPE rather than an object
     * ({@code {kind:'Ref', ref:'Document'}} or {@code ref:'DocumentRef'}): the generic reference to any
     * object of that kind is its own kind without ref - one grammar, not a second spelling of it (#966).
     */
    static String genericReferenceHint(String kind, String ref)
    {
        if (!"Ref".equalsIgnoreCase(kind.trim()) || ref == null || ref.trim().indexOf('.') >= 0) //$NON-NLS-1$
        {
            return ""; //$NON-NLS-1$
        }
        String token = ref.trim();
        String generic = canonicalGenericReferenceName(token);
        if (generic == null)
        {
            String english = MetadataTypeUtils.toEnglishSingular(token);
            generic = english == null || MetadataTypeNames.DEFINED_TYPE_KIND.equals(english) ? null
                : english + MetadataTypeCatalogue.refTypeSuffix().english;
        }
        return generic == null ? "" //$NON-NLS-1$
            : " '" + token + "' names a metadata type, not an object: the generic reference to any object " //$NON-NLS-1$ //$NON-NLS-2$
                + "of that kind is {kind:'" + generic + "'} without ref."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    static String objectAddressOfRefTypeName(String ref)
    {
        if (ref == null)
        {
            return null;
        }
        String candidate = ref.trim();
        int dot = candidate.indexOf('.');
        if (dot <= 0 || dot == candidate.length() - 1 || candidate.indexOf('.', dot + 1) >= 0)
        {
            return null;
        }
        String token = candidate.substring(0, dot);
        int suffixLength = MetadataTypeCatalogue.matchingSuffixLength(token, MetadataTypeCatalogue.refTypeSuffix());
        if (suffixLength < 0)
        {
            return null;
        }
        // A bare suffix leaves an empty prefix, which names no type.
        String englishType = MetadataTypeUtils.toEnglishSingular(token.substring(0, token.length() - suffixLength));
        if (englishType == null || MetadataTypeNames.DEFINED_TYPE_KIND.equals(englishType))
        {
            return null;
        }
        return englishType + candidate.substring(dot);
    }
}
