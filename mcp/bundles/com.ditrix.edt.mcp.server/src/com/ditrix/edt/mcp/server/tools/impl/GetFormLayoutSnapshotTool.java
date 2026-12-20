/**
 * Copyright (c) 2025 DitriX
 */
package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.ditrix.edt.mcp.server.utils.ReadToolExecution;

import com.ditrix.edt.mcp.server.protocol.JsonSchemaBuilder;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.form.FormLayoutSnapshotService;
import com.ditrix.edt.mcp.server.tools.form.FormToolArguments;
import com.ditrix.edt.mcp.server.utils.FormEditorAddress;

/**
 * Tool to extract calculated WYSIWYG layout data from an EDT form editor.
 */
public class GetFormLayoutSnapshotTool implements IMcpTool
{
    public static final String NAME = "get_form_layout_snapshot"; //$NON-NLS-1$

    /** Input param: form element whose calculated bounds must be in the snapshot. */
    private static final String KEY_SHOW_ELEMENT = "showElement"; //$NON-NLS-1$

    private final FormLayoutSnapshotService service = new FormLayoutSnapshotService();

    @Override
    public String getName()
    {
        return NAME;
    }

    @Override
    public String getDescription()
    {
        return "Inspect the calculated visual layout of an EDT form. Parameters and examples: " //$NON-NLS-1$
            + "get_tool_guide('get_form_layout_snapshot')."; //$NON-NLS-1$
    }

    @Override
    public String getInputSchema()
    {
        return JsonSchemaBuilder.object()
            .stringProperty("projectName", //$NON-NLS-1$
                "EDT project name. Required when fqn is specified.") //$NON-NLS-1$
            .stringProperty(McpKeys.FQN, FormToolArguments.EDITOR_FORM_FQN)
            .stringProperty(KEY_SHOW_ELEMENT,
                "Name of a form element (e.g. an element on a non-default page) whose calculated bounds " + //$NON-NLS-1$
                "the snapshot must contain; returned as shownElement, or an error when it has none.") //$NON-NLS-1$
            .booleanProperty("refresh", "Force WYSIWYG refresh before snapshot (default: true)") //$NON-NLS-1$ //$NON-NLS-2$
            .enumProperty("mode", //$NON-NLS-1$
                "Output mode: 'compact' (default, visible elements only) or 'full' (all nodes/properties)", //$NON-NLS-1$
                "compact", "full") //$NON-NLS-1$ //$NON-NLS-2$
            .build();
    }

    @Override
    public ResponseType getResponseType()
    {
        return ResponseType.TEXT;
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String fqn = JsonUtils.extractStringArgument(params, McpKeys.FQN);
        String rawMode = JsonUtils.extractStringArgument(params, "mode"); //$NON-NLS-1$
        String showElement = JsonUtils.extractStringArgument(params, KEY_SHOW_ELEMENT);
        String mode = service.normalizeMode(rawMode);
        boolean refresh = JsonUtils.extractBooleanArgument(params, "refresh", true); //$NON-NLS-1$

        if (mode == null)
        {
            return service.errorYaml("Invalid mode: " + rawMode + ". Expected 'compact' or 'full'."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        boolean formRequested = fqn != null && !fqn.isEmpty();
        if (formRequested && (projectName == null || projectName.isEmpty()))
        {
            return service.errorYaml("projectName is required when fqn is specified"); //$NON-NLS-1$
        }
        String unknown = FormToolArguments.activeEditorRefusal(NAME, getInputSchema(), formRequested, params);
        if (unknown != null)
        {
            return service.errorYaml(unknown);
        }
        FormEditorAddress target = formRequested
            ? FormEditorAddress.resolve(projectName, fqn, FormLayoutSnapshotService.PRODUCT) : null;
        if (target != null && !target.ok())
        {
            return service.errorYaml(target.error());
        }

        AtomicReference<String> resultRef = new AtomicReference<>();
        if (!ReadToolExecution.dispatchRendering(() -> resultRef.set(service.captureLayoutSnapshot(projectName, target, refresh, mode,
            showElement))))
        {
            return service.errorYaml("Display is not available"); //$NON-NLS-1$
        }
        return resultRef.get();
    }
}
