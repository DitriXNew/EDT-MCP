/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.doc;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.resource.IEObjectDescription;

import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.host.Log;

/** Finds a documentable type in the platform provider and resolves type sets. */
final class PlatformTypeLookup
{
    private PlatformTypeLookup()
    {
    }

    /**
     * Selects the type provider for the given version: prefers TYPE (platform types like Array,
     * ValueTable) and falls back to TYPE_ITEM when the TYPE provider is empty (some EDT versions).
     *
     * @return the selected provider, or {@code null} when neither is available
     */
    static IEObjectProvider selectTypeProvider(Version version)
    {
        // Get type provider using TYPE (not TYPE_ITEM - TYPE gives us platform types like ValueTable)
        IEObjectProvider.Registry registry = IEObjectProvider.Registry.INSTANCE;

        // Try TYPE first (platform types like Array, ValueTable)
        IEObjectProvider typeProvider = registry.get(McorePackage.Literals.TYPE, version);
        boolean typeProviderHasContent = false;
        if (typeProvider != null)
        {
            Iterable<IEObjectDescription> typeDes = typeProvider.getEObjectDescriptions(null);
            if (typeDes != null && typeDes.iterator().hasNext())
            {
                typeProviderHasContent = true;
            }
        }

        // Fall back to TYPE_ITEM if TYPE is empty (some EDT versions)
        IEObjectProvider typeItemProvider = registry.get(McorePackage.Literals.TYPE_ITEM, version);

        // Select the best provider with actual types
        if (!typeProviderHasContent)
        {
            typeProvider = typeItemProvider; // Fall back to TYPE_ITEM
        }
        return typeProvider;
    }

    /**
     * A resolved documentation target: the platform {@link Type} whose members are rendered and,
     * when the caller named a metadata TYPE SET, how it was reached.
     */
    static final class DocumentedType
    {
        /** The type the documentation is built from. */
        final Type type;

        /** The type set the caller named ({@code "CatalogObject / СправочникОбъект"}), or {@code null}. */
        final String typeSetLabel;

        /**
         * The name the SYNTAX HELPER is asked with. For a type set that is the set's name, because
         * the help documents it under the set ({@code CatalogObject.<Catalog name>}) rather than
         * under the generic type the model resolves to. {@code null} => use the type's own name.
         */
        final String helpName;

        DocumentedType(Type type, String typeSetLabel, String helpName)
        {
            this.type = type;
            this.typeSetLabel = typeSetLabel;
            this.helpName = helpName;
        }
    }

    /**
     * Iterates the provider's descriptions looking for {@code typeName} (case-insensitive, matching
     * either the full qualified name or its last segment), feeding every name it does not match into
     * {@code index} for the not-found banner.
     *
     * @param index collects the RESOLVABLE names seen, for the not-found banner
     * @return the resolved documentation target, or {@code null} when not found
     */
    static DocumentedType findType(IEObjectProvider typeProvider, String typeName, PlatformNameIndex index)
    {
        Iterable<IEObjectDescription> descriptions = typeProvider.getEObjectDescriptions(null);
        if (descriptions == null)
        {
            return null;
        }
        for (IEObjectDescription desc : descriptions)
        {
            // Get last segment of qualified name (e.g., "DocumentRef" from "some.package.DocumentRef")
            String fullName = desc.getName().toString();
            String lastSegment = desc.getName().getLastSegment();
            String name = lastSegment != null ? lastSegment : fullName;

            // Check if this is the type we're looking for (case-insensitive, check both full and last segment) // NOSONAR explanatory comment, not commented-out code
            boolean matches = fullName.equalsIgnoreCase(typeName) || name.equalsIgnoreCase(typeName);

            if (matches)
            {
                DocumentedType resolved = resolveMatch(typeProvider, desc, name, index);
                if (resolved != null)
                {
                    return resolved;
                }
            }
            else if (PlatformTypeSets.isDocumentable(typeProvider, desc))
            {
                index.accept(name);
            }
        }
        return null;
    }

    static DocumentedType resolveMatch(IEObjectProvider typeProvider, IEObjectDescription desc,
        String name, PlatformNameIndex index)
    {
        if (!PlatformTypeSets.isDocumentable(typeProvider, desc))
        {
            // A missing English description does not prove the type set has no target.
            if (PlatformTypeSets.namesNoTarget(typeProvider, desc))
            {
                index.markDocumentsNothing();
            }
            else
            {
                index.markTargetUnresolved();
            }
            return null;
        }
        DocumentedType resolved = resolveDocumentedType(typeProvider, desc, name);
        if (resolved == null && McorePackage.Literals.TYPE_SET.equals(desc.getEClass()))
        {
            index.markTargetUnresolved();
        }
        return resolved;
    }

    /**
     * Whether {@code name} really answers a type lookup - the same resolution the tool would run for
     * it, so a name that passes this is a name the caller can copy out of the banner and query.
     * Applied only to the handful of names about to be printed.
     *
     * @param provider the type provider
     * @param name the candidate name, exactly as it would be passed back
     * @return {@code true} when the lookup resolves
     */
    static boolean resolvesAsType(IEObjectProvider provider, String name)
    {
        IEObjectDescription desc = provider.getEObjectDescription(name);
        return desc != null && resolveDocumentedType(provider, desc, name) != null;
    }

    /**
     * Resolves a matched description to the {@link Type} whose members are rendered.
     *
     * <p>Straightforward for a platform type (Array, ValueTable). A METADATA TYPE SET
     * ({@code CatalogObject} / {@code СправочникОбъект}, {@code DocumentRef}, {@code EnumRef}, ...)
     * is a {@code TypeSet} rather than a {@code Type} and carries no members at all, so the old
     * lookup rejected it and reported "not found" for a name it had itself just listed as available
     * (issue #355). The platform keeps the common API of such a set on a GENERIC type -
     * {@code CatalogObject} -> {@code CatalogObjectCatalogName}, the {@code Записать()} /
     * {@code ПолучитьОбъект()} members - and names that type in the description's user data, so one
     * more lookup in the SAME provider reaches it. No proxy games and no resource set: exactly the
     * mechanism that already resolves {@code ValueTable}.
     *
     * @param provider the provider the description came from (used for the second lookup)
     * @param desc the matched description
     * @param matchedName the name as the caller spelled it, for the rendered type-set label
     * @return the documentation target, or {@code null} when nothing resolves
     */
    static DocumentedType resolveDocumentedType(IEObjectProvider provider, IEObjectDescription desc,
        String matchedName)
    {
        Type direct = resolveDescriptionAsType(desc);
        if (direct != null)
        {
            return new DocumentedType(direct, null, null);
        }
        // Every candidate gets a turn: the first REGISTERED one is not necessarily the first that
        // resolves, and stopping at it would report a set as undocumented while a later candidate
        // would have answered.
        for (IEObjectDescription target : PlatformTypeSets.documentedTypeDescriptions(provider, desc))
        {
            Type resolved = resolveDescriptionAsType(target);
            if (resolved != null)
            {
                return new DocumentedType(resolved, typeSetLabel(provider, desc, matchedName), matchedName);
            }
        }
        return null;
    }

    /**
     * The bilingual label of the type set the caller named. The English description carries the
     * Russian name in its user data; the Russian one carries no counterpart, so its English half is
     * taken from the sibling the two share a URI with. Nothing is invented for a name the provider
     * does not publish.
     *
     * @param provider the provider the description came from
     * @param desc the matched type-set description
     * @param matchedName the name as it was matched
     * @return the label to render
     */
    private static String typeSetLabel(IEObjectProvider provider, IEObjectDescription desc,
        String matchedName)
    {
        String altName = desc.getUserData(PlatformTypeSets.USER_DATA_RU_NAME);
        if (altName == null || altName.isBlank())
        {
            IEObjectDescription sibling = PlatformTypeSets.englishSibling(provider, desc);
            altName = sibling != null ? sibling.getName().getLastSegment() : null;
        }
        if (altName == null || altName.isBlank() || altName.equalsIgnoreCase(matchedName))
        {
            return matchedName;
        }
        return matchedName + " / " + altName; //$NON-NLS-1$
    }

    /**
     * Resolves a matched description to a non-proxy {@link Type}, attempting EcoreUtil proxy
     * resolution via a temporary resource set when needed (errors are logged, not thrown).
     *
     * @return the resolved {@link Type}, or {@code null} when the object is not a Type or stays a proxy
     */
    private static Type resolveDescriptionAsType(IEObjectDescription desc)
    {
        // Get the object - for platform types from TYPE provider,
        // these should be fully resolved objects, not proxies
        EObject resolved = desc.getEObjectOrProxy();

        if (resolved instanceof Type)
        {
            // If still a proxy, we can use the EcoreUtil registry to resolve
            if (resolved.eIsProxy())
            {
                org.eclipse.emf.common.util.URI uri = desc.getEObjectURI();
                try
                {
                    // Try to resolve via platform resource
                    org.eclipse.emf.ecore.resource.impl.ResourceSetImpl tempResourceSet =
                        new org.eclipse.emf.ecore.resource.impl.ResourceSetImpl();
                    resolved = EcoreUtil.resolve(resolved, tempResourceSet);
                }
                catch (Exception e)
                {
                    Log.error("Error resolving type proxy: " + uri, e); //$NON-NLS-1$
                }
            }

            if (!resolved.eIsProxy())
            {
                return (Type) resolved;
            }
        }
        return null;
    }
}
