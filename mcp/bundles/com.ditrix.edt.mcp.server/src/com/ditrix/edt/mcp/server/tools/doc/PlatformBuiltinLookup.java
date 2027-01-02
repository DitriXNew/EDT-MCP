/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.doc;

import java.util.function.Function;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.resource.IEObjectDescription;

import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.Method;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Finds global context methods in the platform model. */
final class PlatformBuiltinLookup
{
    private PlatformBuiltinLookup()
    {
    }

    /**
     * Internal implementation that runs on UI thread.
     *
     * @param projectName the project whose platform version is searched, or {@code null} for the first one
     */
    static String getBuiltinFunctionDocumentationInternal(String functionName, String projectName,
        boolean useRussian, boolean detailed)
    {
        return getBuiltinFunctionDocumentationInternal(functionName, projectName, useRussian, detailed,
            PlatformProjectContext::getProjectVersion,
            version -> IEObjectProvider.Registry.INSTANCE.get(McorePackage.Literals.METHOD, version));
    }

    static String getBuiltinFunctionDocumentationInternal(String functionName, String projectName, // NOSONAR the lookup inputs of the overload above plus its two platform reads
        boolean useRussian, boolean detailed, Function<String, Version> versions,
        Function<Version, IEObjectProvider> methodProviders)
    {
        Version version = versions.apply(projectName);
        if (version == null)
        {
            version = Version.LATEST;
        }

        // Get METHOD provider - this gives us global context methods (built-in functions)
        IEObjectProvider methodProvider = methodProviders.apply(version);

        if (methodProvider == null)
        {
            return ToolResult.error("Could not get method provider. Make sure EDT workspace is open.").toJson(); //$NON-NLS-1$
        }

        ResourceSet resourceSet = PlatformProjectContext.findAnyProjectResourceSet();

        // Search for the function. As on the type branch, each name the banner is about to print is
        // re-checked by actually resolving it: the METHOD provider hands out proxies too, and a name
        // that cannot resolve must not be advertised as available.
        ResourceSet proxyContext = resourceSet;
        PlatformNameIndex index = new PlatformNameIndex(functionName,
            candidate -> resolvesAsBuiltin(methodProvider, candidate, proxyContext));
        Method foundMethod = findBuiltinMethod(methodProvider, functionName, resourceSet, index);

        // If not found, show available methods
        if (foundMethod == null)
        {
            return index.buildNotFoundBanner("Built-in function not found: ", functionName, //$NON-NLS-1$
                "global methods", //$NON-NLS-1$
                "Searched platform version " + version + ": a function a later version added is not in it. " //$NON-NLS-1$ //$NON-NLS-2$
                    + "Pass projectName to search the version of another project. " //$NON-NLS-1$
                    + "Names are matched exactly (case-insensitive), in English or Russian. A method of a " //$NON-NLS-1$
                    + "platform TYPE is not a global function - pass category='type' with the type's " //$NON-NLS-1$
                    + "name and memberName instead."); //$NON-NLS-1$
        }

        return render(foundMethod, version, useRussian, detailed);
    }

    /**
     * The answer for a type lookup whose name is that of a global function: its documentation, or a banner when
     * members of it are asked for.
     *
     * @param name the looked-up name, English or Russian
     * @param version the platform version of the type lookup
     * @param members whether the caller filtered by member name or kind
     * @return the answer, or {@code null} when no global function has the name
     */
    static String documentationInsteadOfType(String name, Version version, boolean members, boolean useRussian,
        boolean detailed)
    {
        IEObjectProvider provider = IEObjectProvider.Registry.INSTANCE.get(McorePackage.Literals.METHOD, version);
        return provider == null ? null : documentationInsteadOfType(provider,
            PlatformProjectContext.findAnyProjectResourceSet(), name, version, members, useRussian, detailed);
    }

    static String documentationInsteadOfType(IEObjectProvider provider, ResourceSet resourceSet, String name, // NOSONAR the lookup inputs of the overload above plus its two platform reads
        Version version, boolean members, boolean useRussian, boolean detailed)
    {
        Method function = findBuiltinMethod(provider, name, resourceSet, new PlatformNameIndex(name));
        if (function == null)
        {
            return null;
        }
        return members ? "Error: '" + PlatformNameIndex.oneLine(name) + "' is a global built-in function, not a type, " //$NON-NLS-1$ //$NON-NLS-2$
            + "so it has no members. Repeat with category='builtin' and without memberName and memberType." //$NON-NLS-1$
            : render(function, version, useRussian, detailed);
    }

    private static String render(Method function, Version version, boolean useRussian, boolean detailed)
    {
        PlatformHelpService help;
        if (detailed)
        {
            help = new PlatformHelpService(version, useRussian ? "ru" : "en"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        else
        {
            help = PlatformHelpService.disabled();
        }
        return PlatformBuiltinMarkdown.buildBuiltinMethodDocumentation(function, useRussian, help);
    }

    /**
     * Whether {@code name} really answers a built-in lookup - the same resolution the tool would run
     * for it. Applied only to the handful of names about to be printed.
     *
     * @param provider the global-method provider
     * @param name the candidate name, exactly as it would be passed back
     * @param resourceSet resource set used to resolve the proxy (may be {@code null})
     * @return {@code true} when the lookup resolves
     */
    private static boolean resolvesAsBuiltin(IEObjectProvider provider, String name, ResourceSet resourceSet)
    {
        IEObjectDescription desc = provider.getEObjectDescription(name);
        return desc != null && resolveDescriptionAsMethod(desc, resourceSet) != null;
    }

    /**
     * Iterates the provider's descriptions looking for a global method named {@code functionName}
     * (case-insensitive, by last segment), feeding the names it sees into {@code index} for the
     * not-found banner. The model may keep a deprecated twin of a function, without its parameters; the current one
     * wins.
     *
     * @param resourceSet resource set used to resolve a matched proxy (may be {@code null})
     * @param index collects the names seen, for the not-found banner
     * @return the resolved (non-proxy) {@link Method}, or {@code null} when not found
     */
    static Method findBuiltinMethod(IEObjectProvider methodProvider, String functionName,
                                     ResourceSet resourceSet, PlatformNameIndex index)
    {
        Iterable<IEObjectDescription> descriptions = methodProvider.getEObjectDescriptions(null);
        if (descriptions == null)
        {
            return null;
        }
        Method deprecated = null;
        for (IEObjectDescription desc : descriptions)
        {
            String methodName = desc.getName().getLastSegment();
            if (methodName == null)
            {
                methodName = desc.getName().toString();
            }

            // Check if this is the function we're looking for (case-insensitive) // NOSONAR explanatory comment, not commented-out code
            if (methodName.equalsIgnoreCase(functionName))
            {
                Method resolvedMethod = resolveDescriptionAsMethod(desc, resourceSet);
                if (resolvedMethod != null && resolvedMethod.getDeprecatedSince() == null)
                {
                    return resolvedMethod;
                }
                deprecated = deprecated == null ? resolvedMethod : deprecated;
                // Matched and resolved nothing: never offer the caller its own query back.
                continue;
            }
            index.accept(methodName);
        }
        return deprecated;
    }

    /**
     * Resolves a matched description to a non-proxy {@link Method}, preferring the given
     * {@code resourceSet} and otherwise a temporary one for proxy resolution.
     *
     * @return the resolved {@link Method}, or {@code null} when the object is absent, not a Method,
     *         or stays a proxy
     */
    private static Method resolveDescriptionAsMethod(IEObjectDescription desc, ResourceSet resourceSet)
    {
        EObject resolved = desc.getEObjectOrProxy();
        if (resolved == null)
        {
            return null;
        }
        // Try to resolve proxy
        if (resolved.eIsProxy() && resourceSet != null)
        {
            resolved = EcoreUtil.resolve(resolved, resourceSet);
        }
        else if (resolved.eIsProxy())
        {
            // Try with temp resource set
            org.eclipse.emf.ecore.resource.impl.ResourceSetImpl tempResourceSet =
                new org.eclipse.emf.ecore.resource.impl.ResourceSetImpl();
            resolved = EcoreUtil.resolve(resolved, tempResourceSet);
        }

        if (resolved instanceof Method && !resolved.eIsProxy())
        {
            return (Method) resolved;
        }
        return null;
    }
}
