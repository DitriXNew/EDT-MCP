/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.details;

import java.util.List;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfAccounts;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCalculationTypes;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCharacteristicTypes;
import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.InformationRegister;
import com._1c.g5.v8.dt.metadata.mdclass.InformationRegisterDimension;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ScheduledJob;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.ScheduledJobScheduleSupport;

/** Adds properties omitted by the generic metadata formatter. */
public final class TypeSpecificProperties
{
    private TypeSpecificProperties()
    {
    }

    /**
     * Renders TYPE-SPECIFIC properties that the universal reflective formatter's DEFAULT
     * (non-{@code full}) view does not surface (issue #288): {@code modify_metadata} already WRITES
     * a ScheduledJob's execution properties (Schedule presence via {@code eIsSet} - EXPLICITLY set,
     * not a non-null default), a CommonModule's context-availability flags, and an
     * InformationRegister dimension's Indexing, but the basic details view rendered only Name /
     * Synonym for the first two, and no Indexing at all for the third - reading them back was
     * impossible. Appended right after the universal object section, before the ORIGIN footer.
     * <p>
     * The ScheduledJob/CommonModule "Properties" table is skipped when {@code full} is {@code true}:
     * {@code UniversalMetadataFormatter}'s full-mode "All Properties" reflective dump already lists
     * every plain {@code EAttribute} of both types (methodName / use / predefined /
     * restartCountOnFailure / restartIntervalOnFailure / key; server / serverCall / ... /
     * returnValuesReuse), so a second table here would only duplicate it.
     * <p>
     * The InformationRegister "Dimension Indexing" table is emitted regardless of {@code full}: the
     * generic attributes-table Indexing column (in {@code UniversalMetadataFormatter}) only
     * recognizes {@code com._1c.g5.v8.dt.metadata.mdclass.DbObjectAttribute}, while a register
     * dimension is a {@code com._1c.g5.v8.dt.metadata.mdclass.RegisterDimension} - a SEPARATE
     * sub-interface of {@code BasicFeature} - so a dimension never gets an Indexing value there in
     * EITHER mode; this is the only place Indexing is visible for a dimension.
     *
     * @param mdObject the resolved top object (a type this method does not handle is a no-op)
     * @param full the request's full-mode flag
     * @return the Markdown section to append (possibly empty)
     */
    public static String formatTypeSpecificProperties(MdObject mdObject, boolean full)
    {
        StringBuilder sb = new StringBuilder();
        // Render in BOTH basic and full mode. It would be tempting to skip these in full mode
        // (the generic "All Properties" dump repeats the scalar getters), but that dump does NOT
        // include the transient Schedule reference, so skipping in full mode silently LOSES the
        // Schedule row that basic mode shows (codex #288). A little overlap in full mode is
        // preferable to full mode carrying LESS information than basic.
        if (mdObject instanceof ScheduledJob)
        {
            appendScheduledJobProperties(sb, (ScheduledJob)mdObject);
        }
        else if (mdObject instanceof CommonModule)
        {
            appendCommonModuleProperties(sb, (CommonModule)mdObject);
        }
        else if (mdObject instanceof InformationRegister)
        {
            appendDimensionIndexing(sb, (InformationRegister)mdObject);
        }
        // Predefined items (issue #293, #296): rendered in BOTH basic and full modes - a mode must never
        // carry less (the #288 lesson above). A Catalog / ChartOfCharacteristicTypes / ChartOfAccounts /
        // ChartOfCalculationTypes with no predefined content yet renders nothing (PredefinedTree.listAll
        // returns an empty list).
        if (mdObject instanceof Catalog || mdObject instanceof ChartOfCharacteristicTypes
            || mdObject instanceof ChartOfAccounts || mdObject instanceof ChartOfCalculationTypes)
        {
            PredefinedRows.appendPredefinedItems(sb, mdObject);
        }
        return sb.toString();
    }

    /**
     * Renders a ScheduledJob's execution properties as a Property/Value table: the method it calls,
     * whether it is enabled/predefined, its failure-restart policy, its (import) key, and whether a
     * Schedule is attached. The Schedule is rendered as mere PRESENCE ("set" / {@link PropertyText#DASH}), never a
     * {@code toString()} dump - a {@code Schedule} is a cross-model {@code EObject} (not an
     * {@code MdObject}), so dumping it would print an unhelpful implementation-detail string instead of
     * a meaningful value. Presence is read via {@link #scheduledJobHasSchedule(ScheduledJob)}.
     */
    private static void appendScheduledJobProperties(StringBuilder sb, ScheduledJob job)
    {
        sb.append("\n### Properties\n\n"); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableHeader("Property", "Value")); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append(MarkdownUtils.tableRow("Method Name", PropertyText.valueOrDash(job.getMethodName()))); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableRow("Use", PropertyText.yesNo(job.isUse()))); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableRow("Predefined", PropertyText.yesNo(job.isPredefined()))); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableRow("Restart Count On Failure", //$NON-NLS-1$
            String.valueOf(job.getRestartCountOnFailure())));
        sb.append(MarkdownUtils.tableRow("Restart Interval On Failure", //$NON-NLS-1$
            String.valueOf(job.getRestartIntervalOnFailure())));
        sb.append(MarkdownUtils.tableRow("Key", PropertyText.valueOrDash(job.getKey()))); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableRow("Schedule", scheduledJobHasSchedule(job) ? "set" : PropertyText.DASH)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Returns whether the job has an EXPLICITLY-configured Schedule, via
     * {@link ScheduledJobScheduleSupport#hasSchedule} (a resolved, non-proxy Schedule). This deliberately
     * does NOT use {@code getSchedule() != null} or {@code eIsSet}: a {@code create_metadata}-made job can
     * carry a non-null DEFAULT schedule, and a reference may be set to a proxy of a missing file.
     */
    private static boolean scheduledJobHasSchedule(ScheduledJob job)
    {
        // A resolved Schedule, the same rule as isSet(): a create_metadata-made job's default schedule or
        // a proxy to a missing file is not an explicitly configured schedule.
        return ScheduledJobScheduleSupport.hasSchedule(job);
    }

    /**
     * Renders a CommonModule's context-availability flags and its return-values-reuse mode as a
     * Property/Value table. Every boolean is rendered directly (Yes/No) - {@code false} is a valid,
     * meaningful value here (the user wants to see e.g. server=No), not an "absent" marker. The
     * {@code returnValuesReuse} enum is rendered by its LITERAL name (via {@link PropertyText#enumLiteral(Object)}),
     * never a raw object dump.
     */
    private static void appendCommonModuleProperties(StringBuilder sb, CommonModule module)
    {
        sb.append("\n### Properties\n\n"); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableHeader("Property", "Value")); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append(MarkdownUtils.tableRow("Server", PropertyText.yesNo(module.isServer()))); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableRow("Server Call", PropertyText.yesNo(module.isServerCall()))); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableRow("Client (Managed Application)", //$NON-NLS-1$
            PropertyText.yesNo(module.isClientManagedApplication())));
        sb.append(MarkdownUtils.tableRow("Client (Ordinary Application)", //$NON-NLS-1$
            PropertyText.yesNo(module.isClientOrdinaryApplication())));
        sb.append(MarkdownUtils.tableRow("External Connection", PropertyText.yesNo(module.isExternalConnection()))); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableRow("Global", PropertyText.yesNo(module.isGlobal()))); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableRow("Privileged", PropertyText.yesNo(module.isPrivileged()))); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableRow("Return Values Reuse", //$NON-NLS-1$
            PropertyText.enumLiteral(module.getReturnValuesReuse())));
    }

    /**
     * Renders an InformationRegister's dimensions' Indexing as a small Dimension/Indexing table. A
     * no-op when the register has no dimensions. See {@link #formatTypeSpecificProperties} for why this
     * cannot be folded into the shared attributes table.
     */
    private static void appendDimensionIndexing(StringBuilder sb, InformationRegister register)
    {
        List<InformationRegisterDimension> dimensions = register.getDimensions();
        if (dimensions == null || dimensions.isEmpty())
        {
            return;
        }
        sb.append("\n### Dimension Indexing\n\n"); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableHeader("Dimension", "Indexing")); //$NON-NLS-1$ //$NON-NLS-2$
        for (InformationRegisterDimension dimension : dimensions)
        {
            sb.append(MarkdownUtils.tableRow(dimension.getName(), PropertyText.enumLiteral(dimension.getIndexing())));
        }
    }
}
