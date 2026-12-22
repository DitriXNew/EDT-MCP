/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolAnnotations;
import com.ditrix.edt.mcp.server.tools.WorkmateSummaries;
import com.ditrix.edt.mcp.server.tools.WorkmateTools.Forwarded;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway.GatewayException;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway.Specification;

/** One registry function. Its argument object stays intact across the string-map boundary. */
public final class WorkmateTool implements Forwarded
{
    private final Specification specification;
    private final WorkmateGateway gateway;
    private final BiFunction<String, ConsentPreview, ConsentDecision> consent;

    public WorkmateTool(Specification specification, WorkmateGateway gateway,
        BiFunction<String, ConsentPreview, ConsentDecision> consent)
    {
        this.specification = specification;
        this.gateway = gateway;
        this.consent = consent;
    }

    @Override public String getName() { return WorkmateGateway.PREFIX + specification.name(); }
    @Override
    public String getDescription()
    {
        return WorkmateSummaries.describe(specification.name(), getName(), specification.description());
    }

    @Override public String getInputSchema() { return specification.schema(); }
    @Override public ResponseType getResponseType() { return ResponseType.TEXT; }
    @Override public String getGuide() { return specification.description(); }

    @Override
    public ToolAnnotations getAnnotations()
    {
        return new ToolAnnotations(null, false, true, false, true);
    }

    @Override
    public String execute(Map<String, String> params)
    {
        String arguments = params.getOrDefault("arguments", "{}");
        try
        {
            ConsentDecision decision = consent.apply(getName(), ConsentPreview.workmate(specification.name(), arguments));
            if (decision != ConsentDecision.ALLOW)
            {
                return ToolResult.error(DestructiveConsentGate.consentDeniedMessage(decision, getName())).toJson();
            }
            // Quote opaque text internally so even a file containing an error envelope remains a success.
            return GsonProvider.toJson(gateway.forward(specification.name(), arguments,
                TimeUnit.SECONDS.toMillis(AskWorkmateTool.DEFAULT_TIMEOUT_SECONDS)));
        }
        catch (GatewayException failure)
        {
            return ToolResult.error(failure.getDetail()).toJson();
        }
        catch (RuntimeException | LinkageError failure)
        {
            return ToolResult.error("Workmate call failed. Check Workmate before retrying.").toJson();
        }
    }
}
