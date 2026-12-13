/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.doc;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.xtext.resource.IEObjectDescription;

import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.platform.IEObjectProvider;

/** Resolves bilingual type set descriptions and their generic targets. */
final class PlatformTypeSets
{
    private PlatformTypeSets()
    {
    }

    /**
     * Description user-data key naming the platform TYPE that documents a metadata TYPE SET
     * ({@code CatalogObject} -> {@code CatalogObjectCatalogName}). Mirrors
     * {@code com._1c.g5.v8.dt.platform.type.MdTypeSetLoader.CONTAINS_TYPE}; the constant itself is
     * not bound because its package is not among this bundle's imports, while the KEY is the stable
     * contract the provider publishes on every metadata type-set description. Issue #355.
     */
    private static final String USER_DATA_CONTAINS_TYPE = "containsType"; //$NON-NLS-1$

    /** Description user-data key carrying the Russian name of a platform type / type set. */
    static final String USER_DATA_RU_NAME = "ru_name"; //$NON-NLS-1$

    /**
     * Whether a description names something this tool can render documentation for. Only a TYPE SET
     * with no generic type behind it is refused - a set that unions other types and declares no
     * members of its own ({@code AnyRef} / {@code ЛюбаяСсылка}). Everything else is accepted,
     * including any description whose {@code EClass} an EDT version reports differently: a wrong
     * "documentable" costs one honest "not found", while a wrong refusal would silently hide the
     * whole vocabulary.
     *
     * @param provider the provider the description came from
     * @param desc the provider description
     * @return {@code true} when the name can answer a documentation lookup
     */
    static boolean isDocumentable(IEObjectProvider provider, IEObjectDescription desc)
    {
        if (!McorePackage.Literals.TYPE_SET.equals(desc.getEClass()))
        {
            return true;
        }
        return !documentedTypeDescriptions(provider, desc).isEmpty();
    }

    /**
     * The descriptions of the generic types that document a TYPE SET - the ones
     * {@link #containedTypeName} names, looked UP in the provider so the set is advertised only when
     * its target is really there.
     *
     * <p>A LIST, in declaration order, because {@code containsType} is a comma-separated field:
     * returning only the first registered candidate would report a set as undocumented whenever
     * that one fails to resolve while a later one would have. Callers that only need a yes/no take
     * the emptiness; the caller that renders takes the first that actually RESOLVES.
     *
     * <p>Checking the name is non-blank is not enough: it is the platform's own table, and a version
     * that renamed or dropped a generic type would have the set listed as available and then fail on
     * query - the very loop this change removes. The check stays a map lookup plus an EClass test, so
     * it costs nothing; deciding by an actual {@code EcoreUtil.resolve} is what would be unaffordable
     * (thousands of platform resources loaded on the UI thread for one not-found answer), and is not
     * needed - the provider registers a type only after its resource parsed at init.
     *
     * @param provider the provider the description came from
     * @param desc the type-set description
     * @return the target descriptions in declaration order, empty when the set documents nothing
     */
    static List<IEObjectDescription> documentedTypeDescriptions(IEObjectProvider provider,
        IEObjectDescription desc)
    {
        String contains = containedTypeName(provider, desc);
        if (contains == null)
        {
            return List.of();
        }
        List<IEObjectDescription> targets = new ArrayList<>();
        for (String candidate : contains.split(",")) //$NON-NLS-1$
        {
            String trimmed = candidate.trim();
            if (trimmed.isEmpty())
            {
                continue;
            }
            IEObjectDescription target = provider.getEObjectDescription(trimmed);
            if (target != null && !McorePackage.Literals.TYPE_SET.equals(target.getEClass()))
            {
                targets.add(target);
            }
        }
        return targets;
    }

    /**
     * The name of the generic platform type that documents a TYPE SET, or {@code null} when the
     * platform documents none (a set that only unions other sets, e.g. {@code AnyRef}).
     *
     * <p>The provider registers a set under BOTH its names against the SAME resource URI, but hangs
     * the metadata user data on the ENGLISH description only - the Russian one gets the plain
     * script-variant map. Read straight, that made {@code CatalogObject} resolve while
     * {@code СправочникОбъект} did not, which is exactly half of issue #355. The URI fragment carries
     * the English name ({@code .../mdTypeSets#/CatalogObject}), so the Russian description finds its
     * sibling through the provider instead of through a hand-maintained name table.
     *
     * @param provider the provider the description came from
     * @param desc the type-set description
     * @return the documented type's name, or {@code null}
     */
    private static String containedTypeName(IEObjectProvider provider, IEObjectDescription desc)
    {
        String contains = desc.getUserData(USER_DATA_CONTAINS_TYPE);
        if (contains != null && !contains.isBlank())
        {
            return contains;
        }
        IEObjectDescription sibling = englishSibling(provider, desc);
        contains = sibling != null ? sibling.getUserData(USER_DATA_CONTAINS_TYPE) : null;
        return contains != null && !contains.isBlank() ? contains : null;
    }

    /**
     * The description a type set is registered under with its ENGLISH name, reached from the URI
     * fragment both spellings share. {@code null} when this description already IS the English one,
     * or when the provider publishes no such fragment.
     *
     * @param provider the provider the description came from
     * @param desc the type-set description
     * @return the English sibling description, or {@code null}
     */
    static IEObjectDescription englishSibling(IEObjectProvider provider, IEObjectDescription desc)
    {
        String name = englishName(desc);
        if (name == null || name.equals(desc.getName().getLastSegment()))
        {
            return null;
        }
        return provider.getEObjectDescription(name);
    }

    /**
     * The ENGLISH name a type-set description's URI fragment carries
     * ({@code .../mdTypeSets#/CatalogObject}), or {@code null} when there is no usable fragment.
     *
     * @param desc the type-set description
     * @return the English name, or {@code null}
     */
    private static String englishName(IEObjectDescription desc)
    {
        org.eclipse.emf.common.util.URI uri = desc.getEObjectURI();
        String fragment = uri != null ? uri.fragment() : null;
        if (fragment == null || fragment.isEmpty())
        {
            return null;
        }
        String name = fragment.startsWith("/") ? fragment.substring(1) : fragment; //$NON-NLS-1$
        return name.isEmpty() ? null : name;
    }

    /**
     * Whether the absence of a {@code containsType} is a statement about the PLATFORM rather than
     * about our own reach - i.e. whether the description that carries the field was actually read.
     *
     * <p>The field lives on the ENGLISH description only. So a Russian one that named no target may
     * mean the set documents nothing ({@code ЛюбаяСсылка}), or merely that its English sibling was
     * out of reach - a missing URI fragment, a provider that does not currently hold it. Those two
     * deserve opposite answers ("never retry" vs "retry"), and telling them apart is only possible
     * here, where it is known WHY the lookup came back empty.
     *
     * @param provider the provider the description came from
     * @param desc the type-set description
     * @return {@code true} when the authoritative description was read and simply named no target
     */
    static boolean namesNoTarget(IEObjectProvider provider, IEObjectDescription desc)
    {
        if (containedTypeName(provider, desc) != null)
        {
            return false;
        }
        if (desc.getUserData(USER_DATA_CONTAINS_TYPE) != null)
        {
            // It carries the field itself (blank), so it IS the authoritative word on the matter.
            return true;
        }
        String name = englishName(desc);
        if (name == null)
        {
            return false;
        }
        // A fragment naming THIS description means it already is the English one - nothing to
        // fetch, and its silence is the platform's own answer.
        return name.equals(desc.getName().getLastSegment()) || provider.getEObjectDescription(name) != null;
    }
}
