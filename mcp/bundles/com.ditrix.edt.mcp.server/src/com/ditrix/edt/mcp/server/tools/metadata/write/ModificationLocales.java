/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.List;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModifyMetadataService.WriteProject;
import com.ditrix.edt.mcp.server.utils.MetadataLanguageUtils;
import com.ditrix.edt.mcp.server.utils.Refusals;

final class ModificationLocales
{
    private ModificationLocales() { }

    static List<String> externalLocalesForWrite(WriteProject ctx, List<String> declaredCodes)
    {
        return HostKind.current() == HostKind.HEADLESS && ctx.scope.isExternalObjects()
            ? WriteProject.readPreparation(ctx.project, () -> MetadataLanguageUtils.localesInUse(ctx.preparationScope().configuration(), declaredCodes)) : null;
    }

    static List<String> localesInUseDuringWrite(WriteProject ctx, IBmTransaction tx,
        List<String> declaredCodes, List<String> externalLocales)
    {
        if (HostKind.current() != HostKind.HEADLESS)
            return MetadataLanguageUtils.localesInUse(ctx.config, declaredCodes);
        if (ctx.scope.isExternalObjects()) return externalLocales;
        if (!(tx.getTopObjectByFqn("Configuration") instanceof Configuration config))
            throw Refusals.state("Configuration disappeared. Re-read get_metadata_details and retry.");
        return MetadataLanguageUtils.localesInUse(config, declaredCodes);
    }
}
