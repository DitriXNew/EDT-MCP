/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.form;

/** The {@code fqn} argument of the form and template tools: its descriptions. */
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
}
