/**
 * Copyright (c) 2025 DitriX
 */
package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.ditrix.edt.mcp.server.utils.ReadToolExecution;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.utils.EditorScreenshotHelper.CaptureResult;
import com.ditrix.edt.mcp.server.utils.PathSpelling;
import com.ditrix.edt.mcp.server.utils.TemplateScreenshotHelper;

/**
 * Tool to capture a PNG screenshot of a 1C template (макет) - a {@code SpreadsheetDocument}
 * print form - as EDT renders it. Resolves the template by FQN (a common template or an
 * object-owned template), reads its content SpreadsheetDocument from the model and rasterizes it
 * off-screen via a standalone moxel control (no editor is opened).
 */
public class GetTemplateScreenshotTool implements IMcpTool
{
    public static final String NAME = "get_template_screenshot"; //$NON-NLS-1$

    /** Input param: template FQN to open and capture. */
    private static final String KEY_TEMPLATE_PATH = "templatePath"; //$NON-NLS-1$
    private static final String KEY_PROJECT_NAME = "projectName"; //$NON-NLS-1$

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Visually inspect how a spreadsheet print template renders. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('get_template_screenshot')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty(KEY_PROJECT_NAME, "EDT project name.", true) //$NON-NLS-1$
            .stringProperty(KEY_TEMPLATE_PATH,
                "Template FQN: a common template 'CommonTemplate.<Name>' or an object-owned template " + //$NON-NLS-1$
                "'<Type>.<Owner>.Template.<Name>' (e.g. 'DataProcessor.Invoices.Template.Printout').", //$NON-NLS-1$
                true)
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.IMAGE;
    }

    @Override
    public String getResultFileName(Map<String, String> params)
    {
        String templatePath = params.get(KEY_TEMPLATE_PATH);
        if (templatePath != null && !templatePath.isEmpty())
        {
            String[] parts = templatePath.split("\\."); //$NON-NLS-1$
            if (parts.length > 0 && PathSpelling.isNameSegment(parts[parts.length - 1]))
            {
                return parts[parts.length - 1] + ".png"; //$NON-NLS-1$
            }
        }
        return "template.png"; //$NON-NLS-1$
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, KEY_PROJECT_NAME);
        String templatePath = JsonUtils.extractStringArgument(params, KEY_TEMPLATE_PATH);

        // Pure, Display-free validation up front so a bad call fails fast (and is unit-testable).
        if (projectName == null || projectName.isEmpty())
        {
            return ToolResult.error("projectName is required").toJson(); //$NON-NLS-1$
        }
        if (templatePath == null || templatePath.isEmpty())
        {
            return ToolResult.error("templatePath is required").toJson(); //$NON-NLS-1$
        }
        for (String part : templatePath.split("\\.", -1)) //$NON-NLS-1$
        {
            if (!PathSpelling.isNameSegment(part))
            {
                return ToolResult.error("templatePath '" + PathSpelling.display(templatePath) + "' is not a template FQN: each dotted " //$NON-NLS-1$ //$NON-NLS-2$
                    + "part must be a name without '/', '\\', ':' or control characters, e.g. " //$NON-NLS-1$
                    + "'CommonTemplate.Name' or 'Catalog.Products.Template.Name'.").toJson(); //$NON-NLS-1$
            }
        }

        AtomicReference<CaptureResult> resultRef = new AtomicReference<>();
        if (!ReadToolExecution.dispatchRendering(() -> resultRef.set(TemplateScreenshotHelper.capture(projectName, templatePath))))
        {
            return ToolResult.error("Display is not available").toJson(); //$NON-NLS-1$
        }

        CaptureResult result = resultRef.get();
        if (result == null)
        {
            return ToolResult.error("Template screenshot capture produced no result").toJson(); //$NON-NLS-1$
        }
        if (!result.isSuccess())
        {
            return result.getError();
        }
        return result.getBase64Data();
    }
}
