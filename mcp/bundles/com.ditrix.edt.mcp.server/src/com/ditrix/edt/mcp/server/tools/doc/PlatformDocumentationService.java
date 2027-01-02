/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.doc;

import java.util.concurrent.atomic.AtomicReference;

import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.doc.PlatformTypeLookup.DocumentedType;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;

/**
 * Service holding the domain logic for platform documentation lookup and
 * markdown rendering (types, methods, properties, constructors, events, and
 * built-in functions). Extracted verbatim from {@code GetPlatformDocumentationTool}
 * so the tool class keeps only its {@code IMcpTool} contract.
 */
public class PlatformDocumentationService
{
    private static final String TYPES = "types"; //$NON-NLS-1$

    /**
     * Whether a rendered doc is the soft "not found" banner (it begins
     * {@code "Error: <kind> not found: <name>"} followed by an available-items
     * list). Lives here, not in the tool, so the tool can detect/strip the banner
     * without embedding a bare {@code "Error:"} literal of its own — that literal
     * is the exact anti-pattern {@code BareErrorStringRatchetTest} scans tool
     * classes for, and this service is not a tool.
     *
     * @param rendered the rendered markdown returned by a get*Documentation call
     * @return {@code true} when it is a not-found banner rather than a real doc
     */
    public static boolean isNotFoundBanner(String rendered)
    {
        return rendered != null && rendered.startsWith("Error:"); //$NON-NLS-1$
    }

    /**
     * Strips the soft-banner {@code "Error:"} prefix, returning the actionable
     * body (the {@code "<kind> not found: <name>"} line plus the available-items
     * list) so the caller can wrap it in a real {@code ToolResult.error}.
     *
     * @param rendered a banner for which {@link #isNotFoundBanner} is true
     * @return the body without the leading {@code "Error:"} token
     */
    public static String stripNotFoundBanner(String rendered)
    {
        return rendered.substring("Error:".length()).trim(); //$NON-NLS-1$
    }

    /**
     * Gets documentation for a platform type (ValueTable, Array, etc.).
     */
    public String getTypeDocumentation(String typeName, String memberName, String memberType, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
                                        String projectName, int limit, boolean useRussian,
                                        boolean detailed)
    {
        AtomicReference<String> resultRef = new AtomicReference<>();

        ReadToolExecution.dispatch(() -> {
            try
            {
                String result = getTypeDocumentationInternal(typeName, memberName, memberType,
                                                              projectName, limit, useRussian, detailed);
                resultRef.set(result);
            }
            catch (Exception e)
            {
                Log.error("Error getting type documentation", e); //$NON-NLS-1$
                resultRef.set(ToolResult.error(e.getMessage()).toJson());
            }
        });

        return resultRef.get();
    }

    /**
     * Internal implementation that runs on UI thread.
     */
    private String getTypeDocumentationInternal(String typeName, String memberName, String memberType, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
                                                 String projectName, int limit, boolean useRussian,
                                                 boolean detailed)
    {
        // Get version for type provider
        Version version = PlatformProjectContext.getProjectVersion(projectName);
        if (version == null)
        {
            version = Version.LATEST;
        }

        // Note: For platform types like Array, ValueTable, the types are
        // directly available from IEObjectDescription without needing project ResourceSet.

        IEObjectProvider typeProvider = PlatformTypeLookup.selectTypeProvider(version);
        if (typeProvider == null)
        {
            return ToolResult.error("Could not get type provider. Make sure EDT workspace is open.").toJson(); //$NON-NLS-1$
        }

        // Find type by iterating through all type descriptions. The index re-checks each name it is
        // about to PRINT by actually resolving it, so the banner cannot advertise a name that then
        // fails - the loop issue #355 is about.
        IEObjectProvider provider = typeProvider;
        PlatformNameIndex index =
            new PlatformNameIndex(typeName, candidate -> PlatformTypeLookup.resolvesAsType(provider, candidate));
        DocumentedType foundType = PlatformTypeLookup.findType(typeProvider, typeName, index);

        // If not found, show available types
        if (foundType == null)
        {
            if (index.missReason() == PlatformNameIndex.MissReason.UNKNOWN_NAME)
            {
                boolean members = memberName != null && !memberName.isEmpty()
                    || memberType != null && !memberType.isEmpty() && !"all".equalsIgnoreCase(memberType); //$NON-NLS-1$
                String function = PlatformBuiltinLookup.documentationInsteadOfType(typeName, version, members,
                    useRussian, detailed);
                if (function != null)
                {
                    return function;
                }
            }
            return buildTypeNotFoundBanner(typeName, index);
        }

        // Build documentation from resolved Type
        return PlatformTypeMarkdown.buildTypeDocumentation(foundType, version,
            new PlatformMemberFilter(typeName, memberName), memberType, limit, useRussian, detailed);
    }

    /**
     * The soft banner for a type lookup that resolved nothing. Three different failures, three
     * different answers - telling a caller a name does not exist when the platform KNOWS it is a
     * different, wrong answer, and it is what sent agents round a loop of equivalent retries in
     * issue #355. The mirror-image mistake matters just as much: declaring "the platform documents
     * nothing for it" over a set whose target we merely failed to reach states a fact about the
     * platform that is not in evidence, and buries a condition a retry could clear.
     *
     * @param typeName the name that was looked up
     * @param index the names the scan collected
     * @return the rendered banner
     */
    private String buildTypeNotFoundBanner(String typeName, PlatformNameIndex index)
    {
        switch (index.missReason())
        {
        case DOCUMENTS_NOTHING:
            return index.buildNotFoundBanner("No documentation for type set: ", typeName, TYPES, //$NON-NLS-1$
                "A TYPE SET unions other types and declares no members of its own, so the platform " //$NON-NLS-1$
                    + "documents nothing for it. Ask for one of the type sets it unions " //$NON-NLS-1$
                    + "(CatalogRef, DocumentRef, EnumRef, ...) or for the concrete platform type."); //$NON-NLS-1$
        case TARGET_UNRESOLVED:
            return index.buildNotFoundBanner("Documentation unavailable for type set: ", typeName, //$NON-NLS-1$
                TYPES,
                "The platform publishes this type set and names the generic type that documents it, " //$NON-NLS-1$
                    + "but that type could not be resolved in this platform version's model - which " //$NON-NLS-1$
                    + "usually means the model is not fully loaded yet. Retry; if it persists, ask " //$NON-NLS-1$
                    + "for the concrete platform type instead."); //$NON-NLS-1$
        default:
            return index.buildNotFoundBanner("Type not found: ", typeName, TYPES, //$NON-NLS-1$
                "Names are matched exactly (case-insensitive) against the platform type names, in " //$NON-NLS-1$
                    + "English or Russian. An object of your own configuration is not a platform " //$NON-NLS-1$
                    + "type - use get_metadata_details for that; for a global built-in function " //$NON-NLS-1$
                    + "pass category='builtin'."); //$NON-NLS-1$
        }
    }

    /**
     * Gets documentation for built-in functions (Message, Format, FindFiles, etc.).
     * Uses McorePackage.Literals.METHOD provider to get global context methods.
     */
    public String getBuiltinFunctionDocumentation(String functionName, String projectName, boolean useRussian,
        boolean detailed)
    {
        AtomicReference<String> resultRef = new AtomicReference<>();

        ReadToolExecution.dispatch(() -> {
            try
            {
                String result = PlatformBuiltinLookup.getBuiltinFunctionDocumentationInternal(functionName, projectName,
                    useRussian, detailed);
                resultRef.set(result);
            }
            catch (Exception e)
            {
                Log.error("Error getting builtin function documentation", e); //$NON-NLS-1$
                resultRef.set(ToolResult.error(e.getMessage()).toJson());
            }
        });

        return resultRef.get();
    }
}
