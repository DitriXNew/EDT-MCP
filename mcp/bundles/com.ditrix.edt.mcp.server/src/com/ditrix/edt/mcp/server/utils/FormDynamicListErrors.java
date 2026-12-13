/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Formats actionable refusals for unsupported lists and unresolved tables. */
public final class FormDynamicListErrors
{
    private FormDynamicListErrors()
    {
    }

    /**
     * The main-table refusal for {@code mainTableFqn}, or {@code null} when it resolves (or when no
     * main table was requested). Lets a caller answer an unresolvable FQN BEFORE it asks the consent
     * gate: {@link FormDynamicListWriter#applyMainTable} raises the very same wording from inside the write callback, which
     * is too late - a destructive prompt would be shown for a write that can never be applied, and a
     * denial would come back instead of this error (issue #295 review). Single owner of the wording;
     * must run inside a BM transaction, like the resolution it wraps.
     *
     * @param config the configuration to resolve against
     * @param mainTableFqn the requested main-table FQN, or {@code null} / empty when none was asked for
     * @return a ready JSON error, or {@code null} when nothing is wrong
     */
    public static String mainTableResolutionError(Configuration config, String mainTableFqn)
    {
        if (mainTableFqn == null || mainTableFqn.isEmpty()
            || FormDynamicListWriter.resolveMainTableDbView(config, mainTableFqn) != null)
        {
            return null;
        }
        return mainTableNotResolvedJson(mainTableFqn);
    }

    /**
     * The refusal for a form model whose metamodel has no {@code DynamicListExtInfo} classifier, or
     * {@code null} when it has one. A pure metamodel lookup (nothing is created), so a caller can
     * answer it BEFORE the consent gate: {@link FormDynamicListWriter#convertPlainAttributeToDynamicList} otherwise raises
     * the same condition from inside the write, which is too late - it is decided by the form model,
     * never by the user's answer to a destructive prompt (issue #295 review).
     *
     * @param formModel the tx-bound form model
     * @return a ready JSON error, or {@code null} when a dynamic list can be built here
     */
    public static String dynamicListUnsupportedError(EObject formModel)
    {
        return FormModelAccess.formEClass(formModel, ECLASS_DYNAMIC_LIST_EXT_INFO) != null ? null
            : ToolResult.error(ERR_NO_DYNAMIC_LIST_CLASSIFIER).toJson();
    }

    /** Single wording: the form metamodel cannot represent a dynamic list at all. */
    static final String ERR_NO_DYNAMIC_LIST_CLASSIFIER =
        "The form model does not expose a DynamicListExtInfo classifier."; //$NON-NLS-1$

    /**
     * The refusal for a platform version whose {@code DynamicList} value type cannot be built, or
     * {@code null} when it can. The conversion would otherwise set the ext-info classifier and then
     * fail on the value type - and it fails identically whatever the user answers, so the caller runs
     * this BEFORE the consent gate. {@link FormDynamicListWriter#convertPlainAttributeToDynamicList} raises the same
     * wording from inside the write (issue #295 review).
     *
     * @param version the platform version the type is built for, may be {@code null}
     * @return a ready JSON error, or {@code null} when the type resolves
     */
    public static String dynamicListTypeUnavailableError(Version version)
    {
        try
        {
            return MetadataTypeObjects.dynamicListType(version) != null ? null
                : dynamicListTypeUnavailableJson();
        }
        catch (RuntimeException e) // NOSONAR createProxy THROWS for a name the provider does not know
        {
            // Documented behaviour of the platform provider (issue #262): an unknown type name raises
            // instead of answering null. A probe that propagated it would replace the deterministic
            // refusal with a generic failure - the very masking this pre-check exists to prevent.
            return dynamicListTypeUnavailableJson();
        }
    }

    /** Single wording of an unbuildable DynamicList value type, as a ready JSON error. */
    static String dynamicListTypeUnavailableJson()
    {
        return ToolResult.error(
            "Cannot build the DynamicList value type for this platform version, so the attribute " //$NON-NLS-1$
                + "would be left half-converted (a dynamic-list ext-info on its old type). Nothing " //$NON-NLS-1$
                + "was changed.").toJson(); //$NON-NLS-1$
    }

    /** The single wording of an unresolvable dynamic-list main table, as a ready JSON error. */
    static String mainTableNotResolvedJson(String mainTableFqn)
    {
        return ToolResult.error(
            "Cannot resolve the main table '" + mainTableFqn + "'. Pass the FQN of the object " //$NON-NLS-1$ //$NON-NLS-2$
                + "the list reads from, e.g. 'Catalog.Products' or 'Document.Order'.").toJson(); //$NON-NLS-1$
    }
}
