/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormElementWriter.Kind;

import java.util.Collections;

import org.eclipse.emf.ecore.EObject;

/** Dispatches a validated form member request to the writer for its element kind. */
public final class FormMemberCreation
{
    private FormMemberCreation()
    {
    }

    /**
     * Creates a form member of {@code kind} named {@code name} on the editable {@code formModel}.
     * For a visual item (group / decoration) the optional {@code parentName} nests it under an
     * existing item (form root when {@code null}); {@code title} (with its language CODE) is applied
     * when given. Visual items receive the designer's defaults including the auto-children
     * (extended tooltip / context menu) whose name suffixes follow the configuration script variant
     * ({@code russianAutoNames}). Runs INSIDE a BM write transaction on the re-fetched content form.
     *
     * @return {@code null} on success, or a human-readable error message (the caller wraps it in
     *     {@code ToolResult.error}); the created element's concrete EClass name is returned via
     *     {@code createdKind} when non-null.
     */
    public static String createMember(EObject formModel, Kind kind, String name, String parentName, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        String bindTarget, String titleLanguage, String title, boolean russianAutoNames,
        String[] createdKind)
    {
        return createMember(formModel, kind, name, parentName, bindTarget, titleLanguage, title,
            russianAutoNames, createdKind, null, null);
    }

    /**
     * Creates a member with a separate table token for an additional column; bindTarget stays a
     * binding. A created additional column reports the canonical table path of the entry it landed in
     * through {@code createdTablePath[0]} (when the array is non-null), read from that entry itself.
     */
    public static String createMember(EObject formModel, Kind kind, String name, String parentName, // NOSONAR the out-parameters mirror createdKind
        String bindTarget, String titleLanguage, String title, boolean russianAutoNames,
        String[] createdKind, String tablePathToken, String[] createdTablePath)
    {
        switch (kind)
        {
            case ATTRIBUTE:
                return FormAttributeWriter.createAttribute(formModel, name, titleLanguage, title, createdKind);
            case COLUMN:
                // The owner comes from the address; the table token never aliases a binding.
                return tablePathToken == null
                    ? FormColumnWriter.createColumn(formModel, name, parentName, titleLanguage, title, createdKind)
                    : FormColumnWriter.createAdditionalColumn(formModel, name, parentName, tablePathToken,
                        titleLanguage, title, createdKind, createdTablePath);
            case COMMAND:
                return FormAttributeWriter.createCommand(formModel, name, titleLanguage, title, createdKind);
            case PARAMETER:
                return FormAttributeWriter.createParameter(formModel, name, title, createdKind);
            case FIELD:
                return FormFieldWriter.createField(formModel, name, parentName, bindTarget, titleLanguage, title,
                    russianAutoNames, createdKind);
            case BUTTON:
                return FormButtonWriter.createButton(formModel, name, parentName, bindTarget, titleLanguage, title,
                    russianAutoNames, createdKind);
            case TABLE:
                // Bare table (the bind slot carries its dataPath). The metadata-aware caller adds the
                // tabular-section columns via createTable(..., columnAttributeNames, ...).
                return FormTableWriter.createTable(formModel, name, parentName, bindTarget, Collections.emptyList(),
                    titleLanguage, title, russianAutoNames, createdKind);
            default:
                // Groups and decorations. For a GROUP the bind slot carries the optional explicit group type literal.
                return FormGroupWriter.createItem(formModel, kind, name, parentName, bindTarget, titleLanguage,
                    title, russianAutoNames, createdKind);
        }
    }
}
