/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata;

import java.util.Collection;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.InternalEObject;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.dt.metadata.mdclass.AutoRegistrationChanges;
import com._1c.g5.v8.dt.metadata.mdclass.CommonAttributeContentItem;
import com._1c.g5.v8.dt.metadata.mdclass.ExchangePlanContentItem;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;

/** Formats common attribute and exchange plan membership, including unresolved proxies. */
final class MetadataMembership
{
    private MetadataMembership()
    {
    }

    /** Explicit marker for a common-attribute content item whose owner no longer resolves. */
    private static final String UNRESOLVED_METADATA = "[unresolved metadata]"; //$NON-NLS-1$

    /**
     * Formats the owners and per-owner use values of a common attribute. Owner FQNs use the same
     * {@code Type.Name} representation accepted by {@code modify_metadata}'s {@code content}
     * payload. A missing owner is rendered explicitly because an empty cell would make a dangling
     * content entry look valid.
     */
    static void formatCommonAttributeContentCollection(StringBuilder sb, String name, Collection<?> items)
    {
        MetadataTable.addSectionHeader(sb, name);
        MetadataTable.startTable(sb, "Metadata", "Use"); //$NON-NLS-1$ //$NON-NLS-2$

        for (Object item : items)
        {
            if (item instanceof CommonAttributeContentItem)
            {
                CommonAttributeContentItem contentItem = (CommonAttributeContentItem)item;
                MdObject metadata = contentItem.getMetadata();
                String metadataFqn = metadata == null ? UNRESOLVED_METADATA : MetadataScalarValues.formatEObjectReference(metadata);
                MetadataTable.addTableRow(sb, metadataFqn, MetadataScalarValues.formatEnum(contentItem.getUse()));
            }
        }
    }

    /**
     * Formats an exchange plan's content: one row per member with its address and its
     * {@code autoRecord} flag ({@code Allow} / {@code Deny}) - the pair {@code modify_metadata}'s
     * {@code content[]} payload writes ({@code metadata} / {@code autoRecord}), so a written content
     * list can be read back. The member is printed by {@link MetadataNodeResolver#addressOf} (the
     * {@code Type.Name} address, {@code CalculationRegister.R.Recalculation.X} for a recalculation).
     * A real plan can list thousands of members, so at most {@link AbstractMetadataFormatter#MAX_DYNAMIC_ROWS} rows are
     * printed in content order; the notice row then counts the omitted members by flag, so the
     * Allow / Deny totals stay complete.
     */
    static void formatExchangePlanContentCollection(StringBuilder sb, String name, Collection<?> items)
    {
        MetadataTable.addSectionHeader(sb, name);
        MetadataTable.startTable(sb, "Object", "AutoRecord"); //$NON-NLS-1$ //$NON-NLS-2$

        int rendered = 0;
        int omittedAllow = 0;
        int omittedDeny = 0;
        for (Object item : items)
        {
            if (!(item instanceof ExchangePlanContentItem))
            {
                continue;
            }
            ExchangePlanContentItem contentItem = (ExchangePlanContentItem)item;
            AutoRegistrationChanges autoRecord = contentItem.getAutoRecord();
            if (rendered >= AbstractMetadataFormatter.MAX_DYNAMIC_ROWS)
            {
                if (autoRecord == AutoRegistrationChanges.ALLOW)
                {
                    omittedAllow++;
                }
                else
                {
                    omittedDeny++;
                }
            }
            else
            {
                MetadataTable.addTableRow(sb, exchangePlanContentObject(contentItem.getMdObject()), MetadataScalarValues.formatEnum(autoRecord));
                rendered++;
            }
        }
        int omitted = omittedAllow + omittedDeny;
        if (omitted > 0)
        {
            MetadataTable.addTableRow(sb, "[truncated]", omitted + " more content items omitted (section capped at " //$NON-NLS-1$ //$NON-NLS-2$
                + AbstractMetadataFormatter.MAX_DYNAMIC_ROWS + "): " + omittedAllow + " Allow, " + omittedDeny + " Deny"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
    }

    /**
     * The Object cell of an exchange-plan content row. A member that no longer resolves is not
     * dropped and not printed as a plain address: it is marked {@link #UNRESOLVED_METADATA}, followed
     * by the address its stored reference still carries (the top-object FQN of a BM proxy URI, else
     * the raw URI), so a dangling entry cannot pass for a valid one.
     */
    private static String exchangePlanContentObject(MdObject member)
    {
        if (member == null)
        {
            return UNRESOLVED_METADATA;
        }
        if (member.eIsProxy())
        {
            URI uri = member instanceof InternalEObject ? ((InternalEObject)member).eProxyURI() : null;
            String carried = proxyAddress(uri);
            return carried == null ? UNRESOLVED_METADATA : UNRESOLVED_METADATA + " " + carried; //$NON-NLS-1$
        }
        return MetadataNodeResolver.addressOf(member);
    }

    /** The address a proxy URI carries: a BM URI's top-object FQN, otherwise the URI itself. */
    private static String proxyAddress(URI uri)
    {
        if (uri == null)
        {
            return null;
        }
        try
        {
            if (BmUriUtil.isBmUri(uri))
            {
                String fqn = BmUriUtil.extractTopObjectFqn(uri);
                if (fqn != null && !fqn.isEmpty())
                {
                    return fqn;
                }
            }
        }
        catch (RuntimeException e)
        {
            // Not a well-formed BM URI: fall back to the URI text below.
        }
        return uri.toString();
    }
}
