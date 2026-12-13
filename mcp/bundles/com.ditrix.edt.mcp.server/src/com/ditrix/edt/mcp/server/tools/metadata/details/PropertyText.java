/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.details;

/** Formats optional values in property tables. */
final class PropertyText
{
    private PropertyText()
    {
    }

    /** Placeholder for an absent/empty value in the type-specific property tables below. */
    static final String DASH = "-"; //$NON-NLS-1$

    /**
     * Renders a possibly-{@code null}/empty string, or {@link #DASH} when absent.
     */
    static String valueOrDash(String value)
    {
        return value != null && !value.isEmpty() ? value : DASH;
    }

    /**
     * Renders a boolean as {@code Yes}/{@code No}, matching the Yes/No Markdown convention the rest of
     * get_metadata_details uses. {@code false} is rendered as {@code No}, not omitted - it is a real,
     * meaningful value for these flags.
     */
    static String yesNo(boolean value)
    {
        return value ? "Yes" : "No"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Renders a nullable boolean flag as {@code Yes}/{@code No}, or {@link #DASH} when {@code null} (the
     * flag does not apply to this owner kind / this predefined-item kind) - the boolean counterpart of
     * {@link #valueOrDash}, used for the ChartOfAccounts {@code offBalance} and the
     * ChartOfCalculationTypes {@code actionPeriodIsBase} owner-specific rows (issue #296 Phase 2/3).
     */
    static String nullableYesNo(Boolean value)
    {
        return value == null ? DASH : yesNo(value.booleanValue());
    }

    /**
     * Renders an EMF enum's LITERAL name (its {@code toString()}, which the generated enum overrides to
     * return the literal), or {@link #DASH} when {@code null}. Never used on a plain {@link org.eclipse.emf.ecore.EObject}
     * (e.g. a ScheduledJob's Schedule) - only on an actual enum value.
     */
    static String enumLiteral(Object enumValue)
    {
        return enumValue != null ? enumValue.toString() : DASH;
    }
}
