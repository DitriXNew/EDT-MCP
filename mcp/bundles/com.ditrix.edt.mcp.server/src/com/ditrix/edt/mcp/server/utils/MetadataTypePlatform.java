/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder.Result;
import static com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder.Result.platformError;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.platform.IEObjectProvider;

/** Distinguishes unsupported type names from platform provider failures. */
final class MetadataTypePlatform
{
    private MetadataTypePlatform()
    {
    }

    /**
     * Resolves a NO-QUALIFIER platform type (ValueStorage / UUID / ValueTable / ValueTree) by trying
     * each candidate proxy name in order and adding the first one that resolves to a real {@link TypeItem}.
     * {@code createProxy} THROWS for a name the provider does not know (verified in issue #262), so
     * each attempt is guarded; this tolerates a platform-version rename of the same type (the
     * candidate list is name-tolerance, never a retry of a DIFFERENT type). Mirrors the try/catch
     * idiom {@link FormEventCatalog#resolveType} already uses for the same reason.
     *
     * @param td the type description to append the resolved type to
     * @param provider the platform type provider
     * @param candidates the proxy names to try, in resolution order
     * @return {@code null} on success, or the platform failure naming every tried candidate name
     */
    static Result addSimplePlatformType(TypeDescription td, IEObjectProvider provider, String[] candidates)
    {
        RuntimeException crash = null;
        for (String candidate : candidates)
        {
            TypeProbe probe = probeTypeItem(provider, candidate);
            if (probe.item() != null)
            {
                td.getTypes().add(probe.item());
                return null;
            }
            if (crash == null)
            {
                crash = probe.crash();
            }
        }
        // A KNOWN kind the present provider built under none of its names is the platform's failure.
        return platformError(PLATFORM_TYPE_NOT_CREATED + " Tried: " + String.join(", ", candidates) + ".", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            crash);
    }

    /** Opens the error for a KNOWN kind the present provider did not build - a platform failure. */
    static final String PLATFORM_TYPE_NOT_CREATED = "Could not create the platform type."; //$NON-NLS-1$

    static String primitiveNotCreated(String primitive)
    {
        return PLATFORM_TYPE_NOT_CREATED + " Tried: " + primitive + "."; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A resolved object whose produced types the platform did not yield - not the spec's fault. */
    static final String PRODUCED_TYPES_UNAVAILABLE =
        "resolved, but its produced types are not available yet."; //$NON-NLS-1$

    /** A resolved reference kind whose produced Ref type the platform did not yield - not the spec's fault. */
    static final String REF_TYPE_UNAVAILABLE =
        "resolved, but its Ref type is not available yet."; //$NON-NLS-1$

    /** A produced type whose model type chain the platform did not yield - not the spec's fault. */
    static final String PRODUCED_TYPE_CHAIN_UNAVAILABLE = "/type chain is not available yet."; //$NON-NLS-1$

    /** An existing metadata type set whose produced chain the platform did not yield. */
    static final String CONTAINER_TYPE_CHAIN_UNAVAILABLE =
        "its producedTypes/containerType/typeSet chain is not available yet."; //$NON-NLS-1$

    /**
     * What the provider answered for one name: the built item, or the exception of a name it KNOWS
     * but failed to build; both {@code null} means the name is unknown (or there is no provider).
     */
    record TypeProbe(TypeItem item, RuntimeException crash)
    {
    }

    static TypeProbe probeTypeItem(IEObjectProvider provider, String name)
    {
        return probeTypeItem(provider, name, false);
    }

    static TypeProbe probeTypeItem(IEObjectProvider provider, String name, boolean known)
    {
        if (provider == null)
        {
            return new TypeProbe(null, null);
        }
        try
        {
            EObject proxy = provider.createProxy(name);
            return new TypeProbe((proxy instanceof TypeItem) ? (TypeItem)proxy : null, null);
        }
        catch (RuntimeException e)
        {
            return new TypeProbe(null, known || knowsName(provider, name, e) ? e : null);
        }
    }

    /**
     * Whether {@code <EnglishType>Ref} names a metadata type whose objects have a Ref type, read off the
     * metamodel ({@code <Type>.producedTypes.refType}), never a list kept here: {@code DocumentRef} yes,
     * {@code InformationRegisterRef} no.
     */
    static boolean hasRefType(String canonicalRefName)
    {
        String suffix = MetadataTypeCatalogue.refTypeSuffix().english;
        if (canonicalRefName == null || !canonicalRefName.endsWith(suffix))
        {
            return false;
        }
        EClassifier type = MdClassPackage.eINSTANCE
            .getEClassifier(canonicalRefName.substring(0, canonicalRefName.length() - suffix.length()));
        if (!(type instanceof EClass))
        {
            return false;
        }
        EStructuralFeature produced = ((EClass)type).getEStructuralFeature("producedTypes"); //$NON-NLS-1$
        return produced instanceof EReference
            && ((EReference)produced).getEReferenceType().getEStructuralFeature("refType") != null; //$NON-NLS-1$
    }

    /** Whether the provider indexes {@code name}; a lookup that itself fails counts as known. */
    private static boolean knowsName(IEObjectProvider provider, String name, RuntimeException failure)
    {
        try
        {
            return provider.getEObjectDescription(name) != null;
        }
        catch (RuntimeException e)
        {
            failure.addSuppressed(e);
            return true;
        }
    }
}
