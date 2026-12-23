/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.details;

import java.util.List;

import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;
import com.ditrix.edt.mcp.server.utils.ConfigurationRoot;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;

/** Resolves addresses and describes resolution failures. */
public final class MetadataResolution
{
    private MetadataResolution()
    {
    }

    /** The failure reason of a nested-subsystem chain that addresses no existing subsystem. */
    public static final String NESTED_SUBSYSTEM_NOT_FOUND = "Subsystem not found - no subsystem exists at this " //$NON-NLS-1$
        + "chain. " + SubsystemUtils.addressingHint(); //$NON-NLS-1$

    /** The failure reason of a subsystem address that goes on past its name without being a chain. */
    static final String MALFORMED_SUBSYSTEM_CHAIN = "Not a subsystem address. " //$NON-NLS-1$
        + SubsystemUtils.addressingHint();

    /**
     * Resolves a single FQN to its metadata object, or {@code null} when the FQN
     * is malformed or the object does not exist. A {@code null} result is a
     * per-object failure (recorded in the machine-readable failures table), never
     * a whole-call failure.
     */
    static MdObject resolveObject(MetadataScope scope, String fqn)
    {
        // Parse FQN: Type.Name
        String[] parts = fqn.split("\\."); //$NON-NLS-1$
        if (parts.length < 2)
        {
            return null;
        }

        String mdType = parts[0];
        String mdName = parts[1];

        // Normalize metadata type to English singular form (supports Russian and plural forms)
        String normalized = MetadataTypeUtils.toEnglishSingular(mdType);
        if (normalized != null)
        {
            mdType = normalized;
        }

        return scope.findObject(mdType, mdName);
    }

    /** Explains an unhandled deeper address without silently substituting its owner. */
    static String memberAddressReason(MetadataScope scope, String normalizedFqn)
    {
        // The shared parsers discard trailing empty segments; these do not name an existing member.
        if (normalizedFqn.endsWith(".")) //$NON-NLS-1$
        {
            return describeResolutionFailure(normalizedFqn, scope);
        }
        // Exact resolution only: the routes this text points to (assignable: true, the owner's
        // Type.Name, the package view) resolve exactly, so a yo/ye-only match must not be called existing.
        MdObject member = MetadataNodeResolver.isValidArity(normalizedFqn.split("\\.", -1).length) //$NON-NLS-1$
            ? MetadataNodeResolver.resolveAddress(scope, normalizedFqn, false) : null;
        if (member instanceof BasicTemplate && isRenderedTemplateType(((BasicTemplate)member).getTemplateType()))
        {
            // A text or DCS template has its own plain view; it only lands here when that view could
            // not read the content (the BM model is not available yet), so the call is worth retrying.
            return "This template's content could not be read right now (the project model is not ready); " //$NON-NLS-1$
                + "retry the same call once the project is ready."; //$NON-NLS-1$
        }
        if (member instanceof BasicTemplate)
        {
            return templateKindReason(normalizedFqn, ((BasicTemplate)member).getTemplateType());
        }
        if (member != null)
        {
            String[] parts = normalizedFqn.split("\\.", 3); //$NON-NLS-1$
            String ownerFqn = parts[0] + "." + parts[1]; //$NON-NLS-1$
            MetadataNodeResolver.MetadataNode node = MetadataNodeResolver.resolveExisting(scope, normalizedFqn);
            if (node != null && node.owner instanceof MdObject)
            {
                String address = MetadataNodeResolver.resolvableAddressOf(renderableOwner((MdObject)node.owner));
                if (address != null)
                {
                    ownerFqn = address;
                }
            }
            return "This addresses a member of '" + ownerFqn //$NON-NLS-1$
                + "'; read its properties with assignable: true. The owner's details render from '" //$NON-NLS-1$
                + ownerFqn + "'."; //$NON-NLS-1$
        }
        return describeResolutionFailure(normalizedFqn, scope);
    }

    /**
     * The nearest ancestor this view renders: a containment-nested owner (a tabular section) is climbed
     * to its top object, while a referenced top object (an external data source's Table) is itself
     * renderable and stays. Package-visible for tests.
     */
    public static MdObject renderableOwner(MdObject owner)
    {
        MdObject current = owner;
        while (current.eContainer() instanceof MdObject && !(current.eContainer() instanceof Configuration))
        {
            current = (MdObject)current.eContainer();
        }
        return current;
    }

    /**
     * A template the plain view does not render: names its type and the tools that read it, so the caller
     * does not have to infer the kind from a generic member refusal. Package-visible for tests.
     */
    static String templateKindReason(String fqn, TemplateType type)
    {
        String kind = type == null ? "unset" : type.getLiteral(); //$NON-NLS-1$
        String readers = type == TemplateType.SPREADSHEET_DOCUMENT
            ? "Read its content with template_content or get_template_screenshot, its properties with assignable: true." //$NON-NLS-1$
            : "Read its properties with assignable: true."; //$NON-NLS-1$
        return "'" + fqn + "' is a template of type '" + kind //$NON-NLS-1$ //$NON-NLS-2$
            + "'; this view renders text and DCS templates only. " + readers; //$NON-NLS-1$
    }

    /** Template types the plain view renders itself (text and Data Composition Schema). */
    private static boolean isRenderedTemplateType(TemplateType type)
    {
        return type == TemplateType.TEXT_DOCUMENT || type == TemplateType.DATA_COMPOSITION_SCHEMA;
    }

    /**
     * Whether {@code fqn} starts with a subsystem type token and goes on past {@code Subsystem.<Name>}
     * without being a whole chain of subsystems - a chain cut short ({@code Subsystem.Sales.Subsystem})
     * or one with a foreign segment ({@code Subsystem.Sales.Attribute.Weight}). Below a subsystem
     * nothing but a nested subsystem has an address (its command interface is taken before this is
     * asked), so such an address names nothing - and {@link #resolveObject}, which reads only the
     * first two segments, would render its FIRST level for it. A chain with an empty or padded segment
     * ({@code Subsystem.Sales.Subsystem.Orders.}) counts too: it parses, but only by dropping what the
     * caller typed. Package-visible for tests.
     *
     * @param fqn the requested FQN (may be {@code null})
     * @return {@code true} for a subsystem address that no subsystem walk can take
     */
    public static boolean isMalformedSubsystemChain(String fqn)
    {
        // The shared rule every subsystem write refuses a chain request by (issue #897).
        return SubsystemUtils.malformedChainError(MetadataTypeUtils.normalizeFqn(fqn)) != null;
    }

    /**
     * Builds the machine-readable reason for a FQN that {@link #resolveObject}
     * could not resolve. The reason becomes data in the failures table, never
     * prose mixed into the data body.
     */
    public static String describeResolutionFailure(String fqn)
    {
        return describeResolutionFailure(fqn, null);
    }

    /**
     * The {@link #describeResolutionFailure(String)} variant that can say WHY the address cannot
     * resolve in THIS project - an external-objects type asked of a configuration, or the reverse
     * (issue #309). {@code scope} may be {@code null}, and the reason is then the generic one.
     *
     * @param fqn the FQN that did not resolve
     * @param scope the project's resolution root, or {@code null}
     * @return the machine-readable reason
     */
    public static String describeResolutionFailure(String fqn, MetadataScope scope)
    {
        String[] parts = fqn.split("\\."); //$NON-NLS-1$
        if (parts.length < 2)
        {
            return "Invalid FQN. Expected format: Type.Name (e.g. Catalog.Products); the configuration " //$NON-NLS-1$
                + "root itself is '" + ConfigurationRoot.FQN + "'"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        String unknownType = MetadataTypeUtils.unknownTypeTokenReason(fqn);
        if (unknownType != null)
        {
            return unknownType;
        }
        String hint = scope == null ? "" : scope.addressingHint(fqn); //$NON-NLS-1$
        // A short 'Subsystem.<Child>' of a subsystem that exists only nested names its chains (issue #929).
        String nested = SubsystemUtils.nestedNamesakesHint(scope, MetadataTypeUtils.normalizeFqn(fqn));
        return "Object not found - use get_metadata_objects to list valid FQNs" + nested + hint; //$NON-NLS-1$
    }

    /**
     * Renders the per-object failures as a dedicated, clearly-delimited
     * machine-readable section. Every cell goes through the shared table builder,
     * so an FQN or reason containing '|' or a newline cannot break the table. The
     * heading marker {@code ## Errors} lets a structural client locate failed
     * objects without scraping prose out of the data body.
     */
    public static String formatFailures(List<String[]> failures)
    {
        StringBuilder sb = new StringBuilder();
        sb.append("## Errors\n\n"); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableHeader("FQN", "Status", "Reason")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        for (String[] failure : failures)
        {
            sb.append(MarkdownUtils.tableRow(failure[0], "ERROR", failure[1])); //$NON-NLS-1$
        }
        return sb.toString();
    }
}
