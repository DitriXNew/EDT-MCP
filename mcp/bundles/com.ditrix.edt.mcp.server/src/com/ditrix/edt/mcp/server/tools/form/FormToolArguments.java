/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.form;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.tools.UnknownArguments;

/** The {@code fqn} argument of the form and template tools: its descriptions and the active-editor guard. */
public final class FormToolArguments
{
    /** {@code fqn} of a tool that falls back to the active form editor. */
    public static final String EDITOR_FORM_FQN = "Form FQN, e.g. 'Catalog.Products.Form.ItemForm' or " //$NON-NLS-1$
        + "'CommonForm.MyForm'; if omitted, the active form editor is used."; //$NON-NLS-1$

    /** {@code fqn} of a tool that always names its form. */
    public static final String FORM_FQN = "Form FQN, e.g. 'Catalog.Products.Form.ItemForm' or " //$NON-NLS-1$
        + "'CommonForm.MyForm'."; //$NON-NLS-1$

    /** {@code fqn} of a template tool. */
    public static final String TEMPLATE_FQN = "Template FQN, e.g. 'CommonTemplate.Invoice' or " //$NON-NLS-1$
        + "'DataProcessor.Invoices.Template.Printout'."; //$NON-NLS-1$

    private FormToolArguments()
    {
    }

    /**
     * Refuses an active-editor call that carries an argument the tool does not declare: without {@code fqn} the
     * call would read whatever form editor is active, not the form the caller meant.
     *
     * @param toolName the tool name
     * @param inputSchema the tool's input schema
     * @param formRequested whether the call names a form
     * @param params the call's arguments
     * @return the refusal text, or {@code null} when the call names a form or carries no unknown argument
     */
    public static String activeEditorRefusal(String toolName, String inputSchema, boolean formRequested,
        Map<String, String> params)
    {
        List<String> unknown = formRequested || params == null ? List.of()
            : UnknownArguments.find(toolName, inputSchema, new LinkedHashMap<String, Object>(params));
        return unknown.isEmpty() ? null : UnknownArguments.refusal(toolName, inputSchema, unknown);
    }
}
